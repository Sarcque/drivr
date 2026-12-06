// Scroll-driven scenes in the app's own map style: zoom by speed, a jam on the route, a tunnel.
// Each is drawn on a canvas as a pitched map (60°, like the driving camera) and follows the scroll
// position of its section, the same way the lanes simulator does.
(() => {
  'use strict';
  const $ = (s, r = document) => r.querySelector(s);
  const $$ = (s, r = document) => [...r.querySelectorAll(s)];
  const clamp = (v, a = 0, b = 1) => Math.min(b, Math.max(a, v));
  const lerp = (a, b, t) => a + (b - a) * t;
  const smooth = t => { t = clamp(t); return t * t * (3 - 2 * t); };
  const nl = () => document.documentElement.lang === 'nl';
  const dec = v => nl() ? String(v).replace('.', ',') : String(v);
  const fmtD = m => {
    if (m >= 1000) return dec((Math.round(m / 100) / 10).toFixed(1)) + ' km';
    if (m <= 0) return '0 m';
    return (m > 300 ? Math.round(m / 50) * 50 : Math.round(m / 10) * 10) + ' m';
  };
  const hash = (a, b) => { let h = Math.imul(a | 0, 374761393) ^ Math.imul(b | 0, 668265263); h = Math.imul(h ^ (h >>> 13), 1274126177); return ((h ^ (h >>> 16)) >>> 0) / 4294967296; };

  // Drivr's day map style (style/drivr-style.json) and app colours.
  const C = {
    land: '#eef0ea', farm: '#e4ebdc', resi: '#e7eae3', grass: '#d7e3c9', wood: '#cad8bb', water: '#b9d1e4',
    bTop: '#f6f7f4', bFront: '#d9dcd6', bSide: '#e3e5e0',
    casing: '#b3bbc5', motorway: '#c3cad3', minor: '#d6dbe1', mark: '#ffffff',
    tunnel: '#e4e7ea', tCasing: '#b3bbc5',
    route: '#3D7FF2', routeCase: '#1446A8', jam: '#D7262E', slow: '#F08A24'
  };

  // Port of DrivingZoom.targetZoom (android/app/src/main/java/app/drivr/ui/DrivingZoom.kt).
  const CRUISE = [[0, 17.6], [30, 17.6], [50, 17.2], [80, 16.5], [100, 16.0], [130, 15.5]];
  const AT_TURN = [[0, 17.9], [50, 17.7], [80, 17.2], [100, 16.9], [130, 16.6]];
  function interp(t, x) {
    if (x <= t[0][0]) return t[0][1];
    for (let i = 1; i < t.length; i++) if (x <= t[i][0]) { const [x0, y0] = t[i - 1], [x1, y1] = t[i]; return y0 + (y1 - y0) * (x - x0) / (x1 - x0); }
    return t[t.length - 1][1];
  }
  function targetZoom(kmh, toM) {
    const cruise = interp(CRUISE, kmh);
    if (toM == null || toM < 0) return cruise;
    const approach = clamp(kmh / 3.6 * 15, 200, 1200);
    if (toM >= approach) return cruise;
    return cruise + (interp(AT_TURN, kmh) - cruise) * smooth(1 - toM / approach);
  }

  // Distance driven as a function of scroll: integrates speed(p) so the map moves at the speed shown.
  function distTable(speed, metresPerKmhUnit) {
    const n = 600, t = new Float64Array(n + 1);
    for (let i = 1; i <= n; i++) t[i] = t[i - 1] + speed((i - .5) / n) * metresPerKmhUnit / n;
    return p => { const f = clamp(p) * n, i = Math.min(n - 1, Math.floor(f)); return lerp(t[i], t[i + 1], f - i); };
  }

  /* ---------- pitched map view ---------- */
  function View(canvas) {
    const ctx = canvas.getContext('2d');
    const PITCH = 60 * Math.PI / 180, SN = Math.sin(PITCH), CS = Math.cos(PITCH);
    const CAM = 100, K = -.36; // camera height (view units), car's place on screen (below centre)
    const BACK = CAM * (SN + K * CS) / (CS - K * SN);
    let W = 1, H = 1, F = 1, CY = 1, s = 1, d = 0, cx = 0, dpr = 1;
    function size() {
      const r = canvas.getBoundingClientRect();
      dpr = Math.min(2, devicePixelRatio || 1);
      W = Math.max(1, r.width); H = Math.max(1, r.height);
      canvas.width = Math.round(W * dpr); canvas.height = Math.round(H * dpr);
      F = Math.max(H * 1.05, W * 1.2);
      CY = H * .80 + F * K; // the car sits at 80% of the height
    }
    // world point (x across, y up, z along the route, metres) -> screen
    function P(x, y, z) {
      const dz = (z - d) * s + BACK, dy = y * s - CAM, xx = (x - cx) * s;
      const depth = dz * SN - dy * CS, up = dz * CS + dy * SN;
      return [W / 2 + F * xx / depth, CY - F * up / depth, depth];
    }
    const near = () => d - (BACK + CAM * CS / SN * .7) / s;
    const far = () => d + (CAM * 9) / s;
    function poly(pts, fill, stroke, lw) {
      ctx.beginPath();
      for (let i = 0; i < pts.length; i++) { const q = pts[i]; if (q[2] <= 1) return; i ? ctx.lineTo(q[0], q[1]) : ctx.moveTo(q[0], q[1]); }
      ctx.closePath();
      if (fill) { ctx.fillStyle = fill; ctx.fill(); }
      if (stroke) { ctx.strokeStyle = stroke; ctx.lineWidth = lw || 1; ctx.stroke(); }
    }
    // flat rectangle on the ground, clipped to what is in front of the camera
    function rect(x0, x1, z0, z1, fill) {
      z0 = Math.max(z0, near()); z1 = Math.min(z1, far());
      if (z1 <= z0) return;
      poly([P(x0, 0, z0), P(x1, 0, z0), P(x1, 0, z1), P(x0, 0, z1)], fill);
    }
    // a box standing on the ground: the faces the camera sees, then the roof
    function box(x0, x1, z0, z1, h, cTop, cFront, cSide) {
      if (z1 < near() || z0 > far()) return;
      if (z0 < near()) z0 = near();
      if (z0 > d - 2 / s) poly([P(x0, 0, z0), P(x1, 0, z0), P(x1, h, z0), P(x0, h, z0)], cFront);
      if (x0 > cx) poly([P(x0, 0, z0), P(x0, 0, z1), P(x0, h, z1), P(x0, h, z0)], cSide);
      else if (x1 < cx) poly([P(x1, 0, z0), P(x1, 0, z1), P(x1, h, z1), P(x1, h, z0)], cSide);
      poly([P(x0, h, z0), P(x1, h, z0), P(x1, h, z1), P(x0, h, z1)], cTop);
    }
    // a band of width w along a centre line x = fx(z), between z0 and z1
    function ribbon(fx, w, z0, z1, fill, step) {
      z0 = Math.max(z0, near()); z1 = Math.min(z1, far());
      if (z1 <= z0) return;
      const st = step || Math.max(2, 6 / s), L = [], R = [];
      for (let z = z0; ; z += st) {
        const zz = Math.min(z, z1), x = fx(zz), dx = (fx(zz + .5) - fx(zz - .5));
        const n = Math.hypot(dx, 1), ox = w / 2 / n, oz = w / 2 * dx / n;
        L.push(P(x - ox, 0, zz + oz)); R.push(P(x + ox, 0, zz - oz));
        if (zz >= z1) break;
      }
      poly(L.concat(R.reverse()), fill);
    }
    // the chevron puck, flat on the map like the app's (pitch-aligned)
    function puck(x, z, color) {
      const r = 5.5 / s;
      ctx.save();
      const c = P(x, 0, z);
      ctx.beginPath(); ctx.fillStyle = 'rgba(61,127,242,.18)';
      const halo = [];
      for (let a = 0; a < 24; a++) { const t = a / 24 * Math.PI * 2; halo.push(P(x + Math.cos(t) * r * 1.9, 0, z + Math.sin(t) * r * 1.9)); }
      poly(halo, 'rgba(61,127,242,.16)');
      poly([P(x, 0, z + r * 1.25), P(x + r, 0, z - r), P(x, 0, z - r * .45), P(x - r, 0, z - r)], color || '#fff', C.routeCase, 2.5);
      ctx.restore();
      return c;
    }
    function begin(dist, scale, camX, bg) {
      d = dist; s = scale; cx = camX || 0;
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
      ctx.fillStyle = bg || C.land; ctx.fillRect(0, 0, W, H);
      ctx.lineJoin = 'round';
    }
    size();
    return { size, begin, rect, box, ribbon, puck, poly, P, ctx, near, far, get s() { return s; }, get d() { return d; }, get W() { return W; }, get H() { return H; } };
  }

  // Base scale: view units per metre at zoom 17.6; one zoom step out halves it.
  const S0 = 1.0;
  const scaleFor = zoom => S0 * Math.pow(2, zoom - 17.6);

  /* ---------- shared: lane markings ---------- */
  function dashes(v, x, z0, z1, len, gap) {
    const st = len + gap, a = Math.max(z0, Math.floor(v.near() / st) * st), b = Math.min(z1, v.far());
    for (let z = a; z < b; z += st) v.rect(x - .09, x + .09, Math.max(z, z0), Math.min(z + len, z1), C.mark);
  }
  function motorway(v, z0, z1, lanes, routeX) {
    const half = lanes * 1.75;
    v.rect(-half - 1.4, half + 1.4, z0, z1, C.casing);
    v.rect(-half - 1.0, half + 1.0, z0, z1, C.motorway);
    v.rect(-half - .2, -half - .05, z0, z1, C.mark); v.rect(half + .05, half + .2, z0, z1, C.mark);
    for (let i = 1; i < lanes; i++) dashes(v, -half + i * 3.5, z0, z1, 9, 12);
    // the other carriageway, beyond a grass median
    v.rect(-half - 16, -half - 5, z0, z1, C.casing); v.rect(-half - 15.6, -half - 5.4, z0, z1, C.motorway);
    for (let i = 1; i < 3; i++) dashes(v, -half - 15.6 + i * 3.4, z0, z1, 9, 12);
  }
  function fields(v, side, x0, cellZ, seed, z0, z1) {
    const a = Math.floor(Math.max(z0, v.near()) / cellZ), b = Math.ceil(Math.min(z1, v.far()) / cellZ);
    for (let i = a; i <= b; i++) {
      for (let j = 0; j < 14; j++) {
        const h = hash(i * 7 + seed, j + side * 31), w = 40 + h * 60, xs = x0 + j * 105;
        const col = h < .2 ? C.wood : h < .55 ? C.farm : C.grass;
        const x = side > 0 ? [xs, xs + w] : [-xs - w, -xs];
        v.rect(x[0], x[1], i * cellZ + 4, i * cellZ + cellZ - 4, col);
        if (h > .82) { const bx = x[0] + w * .3; v.box(bx, bx + 14, i * cellZ + 20, i * cellZ + 32, 6, C.bTop, C.bFront, C.bSide); }
      }
      // ditch along each field row
      v.rect(side > 0 ? x0 - 3 : -x0 + 1.6, side > 0 ? x0 - 1.6 : -x0 + 3, i * cellZ, i * cellZ + cellZ, C.water);
    }
  }

  /* =========================================================
     Scene 1 · zoom follows speed
     ========================================================= */
  function zoomScene(sec) {
    const v = View($('canvas', sec));
    const TOWN = 640, MOTOR = 820;
    const speed = p => p < .22 ? 30 : p < .42 ? lerp(30, 80, smooth((p - .22) / .2)) : p < .62 ? lerp(80, 130, smooth((p - .42) / .2)) : 130;
    const D = distTable(speed, 40.4);
    const EXIT = D(1) + 160;
    const split = EXIT - 300;
    const rampX = z => z < split ? 3.5 : 3.5 + 90 * Math.pow(clamp((z - split) / 520), 2);
    const routeX = z => z < EXIT - 560 ? 0 : z < split ? 3.5 * smooth((z - (EXIT - 560)) / 220) : rampX(z);
    const zoomEl = $('[data-z=zoom]', sec), mulEl = $('[data-z=mul]', sec), spdEl = $('[data-z=speed]', sec), limEl = $('[data-z=limit]', sec);
    const ban = $('.banner', sec), bDist = $('[data-z=dist]', sec);
    function town(lo, hi) {
      const z1 = Math.min(hi, TOWN + 60);
      if (lo > z1) return;
      // blocks: residential ground, buildings, parks
      const BZ = 84, BX = 92;
      const a = Math.floor(Math.max(lo, v.near()) / BZ) - 1, b = Math.ceil(z1 / BZ);
      const objs = [];
      for (let i = a; i <= b; i++) for (let j = -4; j <= 4; j++) {
        if (j === 0) continue;
        const x0 = j > 0 ? 12 + (j - 1) * BX + 5 : -(12 + (-j) * BX) + 5, x1 = x0 + BX - 10;
        const z0 = i * BZ + 6, zz1 = Math.min(i * BZ + BZ - 6, TOWN + 40);
        if (zz1 <= z0) continue;
        const h = hash(i, j);
        if (h < .14) { v.rect(x0, x1, z0, zz1, C.grass); continue; }
        v.rect(x0, x1, z0, zz1, C.resi);
        for (let q = 0; q < 4; q++) {
          const hq = hash(i * 13 + q, j * 7 - q);
          const bx0 = x0 + 4 + (q % 2) * (BX - 10) / 2, bz0 = z0 + 4 + (q >> 1) * (zz1 - z0) / 2;
          const bw = (BX - 10) / 2 - 8 - hq * 10, bd = (zz1 - z0) / 2 - 8 - hash(q, i) * 10;
          if (bd < 6 || bw < 6) continue;
          objs.push([bx0, bx0 + bw, bz0, bz0 + bd, 7 + hq * 15]);
        }
      }
      // streets: across every block, and parallel to the main street
      for (let i = a; i <= b; i++) { const z = i * BZ; if (z < z1) v.rect(-420, 420, z - 5, z + 5, C.casing), v.rect(-420, 420, z - 4.2, z + 4.2, C.minor); }
      for (let j = 1; j <= 4; j++) for (const sg of [-1, 1]) {
        const x = sg * (12 + j * BX);
        v.rect(x - 5, x + 5, lo - 200, z1, C.casing); v.rect(x - 4.2, x + 4.2, lo - 200, z1, C.minor);
      }
      // main street
      v.rect(-9, 9, lo - 200, z1, C.casing); v.rect(-8.2, 8.2, lo - 200, z1, C.minor);
      dashes(v, 0, lo - 200, z1, 4, 6);
      objs.sort((p, q) => q[2] - p[2] || Math.abs(q[0] + q[1]) - Math.abs(p[0] + p[1]));
      return objs;
    }
    function render(p) {
      const kmh = speed(p), d = D(p), toExit = EXIT - d;
      const zoom = targetZoom(kmh, p > .7 ? toExit : null);
      const s = scaleFor(zoom);
      v.begin(d, s, lerp(0, routeX(d), .6));
      const lo = v.near(), hi = v.far();
      // countryside beyond the town
      if (hi > TOWN) { fields(v, 1, 60, 150, 3, TOWN + 80, hi); fields(v, -1, 60, 150, 9, TOWN + 80, hi); }
      if (hi > MOTOR - 200) motorway(v, Math.max(MOTOR - 200, lo), hi, 3);
      // link from the main street up to the motorway
      if (lo < MOTOR && hi > TOWN) { v.rect(-9, 9, TOWN, MOTOR - 200, C.casing); v.rect(-8.2, 8.2, TOWN, MOTOR - 200, C.minor); }
      // exit ramp
      if (hi > split - 260) {
        const r0 = split - 260;
        v.ribbon(z => z < split ? 6.8 - 1.6 * (1 - smooth((z - r0) / 260)) : rampX(z) + 3.3, 6.2, r0, EXIT + 900, C.casing);
        v.ribbon(z => z < split ? 6.8 - 1.6 * (1 - smooth((z - r0) / 260)) : rampX(z) + 3.3, 5.4, r0, EXIT + 900, C.motorway);
      }
      const objs = town(lo, hi) || [];
      // route line: casing, then fill, from just behind the car
      v.ribbon(routeX, Math.max(4.6, 7 / s), d - 14, Math.min(hi, EXIT + 900), C.routeCase);
      v.ribbon(routeX, Math.max(3.4, 5 / s), d - 14, Math.min(hi, EXIT + 900), C.route);
      for (const o of objs) v.box(o[0], o[1], o[2], o[3], o[4], C.bTop, C.bFront, C.bSide);
      v.puck(routeX(d), d);
      // overlays
      zoomEl.textContent = dec(zoom.toFixed(1));
      const mul = Math.pow(2, 17.6 - zoom);
      mulEl.textContent = '×' + dec(mul < 1.05 ? '1' : mul.toFixed(1));
      spdEl.textContent = Math.round(kmh);
      limEl.textContent = d < TOWN ? 50 : d < MOTOR ? 80 : 130;
      const showBan = toExit < 1300;
      ban.classList.toggle('off', !showBan);
      if (showBan) bDist.textContent = fmtD(Math.max(0, toExit));
    }
    render.v = v;
    return render;
  }

  /* =========================================================
     Scene 2 · a jam on the route (A2 near Vinkeveen)
     ========================================================= */
  function jamScene(sec) {
    const v = View($('canvas', sec));
    const J0 = 2000, J1 = 4400;
    const speed = p => p < .22 ? 100 : p < .3 ? lerp(100, 18, smooth((p - .22) / .08)) : p < .82 ? 14 + 8 * Math.sin(p * 40) ** 2 : lerp(22, 100, smooth((p - .82) / .14));
    // scroll is not time: the jam gets a long stretch of scroll without the map crawling to a stop
    const D = p => p < .3 ? lerp(0, J0, smooth(p / .3) * .5 + p / .3 * .5) : p < .82 ? lerp(J0, J1, (p - .3) / .52) : lerp(J1, J1 + 1100, (p - .82) / .18);
    const card = $('.tcard', sec), t1 = $('[data-j=t1]', sec), t2 = $('[data-j=t2]', sec), bar = $('[data-j=bar]', sec), barI = $('[data-j=bar] i', sec);
    const arr = $('[data-j=arr]', sec), chip = $('[data-j=chip]', sec), spdEl = $('[data-j=speed]', sec);
    function lake(lo, hi) {
      // the Vinkeveense Plassen: long strips of water west of the A2
      const st = 220, a = Math.floor(lo / st), b = Math.ceil(hi / st);
      for (let i = a; i <= b; i++) {
        const h = hash(i, 77);
        if (i * st < 600 || i * st > 6200) continue;
        v.rect(-150 - h * 40, -40, i * st + 20, i * st + st - 30, C.water);
        v.rect(-360, -170 - h * 30, i * st + 40 + h * 30, i * st + st - 10, C.water);
        v.rect(-170 - h * 40 + 4, -150 - h * 40 + 0, i * st + 10, i * st + st - 20, C.wood);
      }
    }
    function render(p) {
      const kmh = speed(p), d = D(p);
      const s = scaleFor(targetZoom(kmh, null));
      v.begin(d, s, 0);
      const lo = v.near(), hi = v.far();
      fields(v, 1, 40, 170, 5, lo - 200, hi);
      lake(lo, hi);
      motorway(v, lo, hi, 3);
      // route: blue, orange where it slows, red in the jam
      const rx = () => 0;
      v.ribbon(rx, Math.max(4.6, 7 / s), d - 14, hi, C.routeCase);
      v.ribbon(rx, Math.max(3.4, 5 / s), d - 14, hi, C.route);
      v.ribbon(rx, Math.max(3.4, 5 / s), Math.max(d - 14, J0 - 250), Math.min(hi, J1 + 150), C.slow);
      v.ribbon(rx, Math.max(3.4, 5 / s), Math.max(d - 14, J0), Math.min(hi, J1), C.jam);
      v.puck(0, d);
      // traffic card, as the app shows it
      const n = nl();
      if (d < J0) {
        card.classList.remove('off', 'in');
        t1.textContent = (n ? 'File over ' : 'Traffic jam in ') + fmtD(J0 - d);
        t2.textContent = (n ? fmtD(J1 - J0) + ' file · +6 min' : fmtD(J1 - J0) + ' jam · +6 min');
        bar.hidden = true;
      } else if (d < J1) {
        card.classList.remove('off'); card.classList.add('in');
        t1.textContent = n ? 'File · nog ' + fmtD(J1 - d) : 'Traffic jam · ' + fmtD(J1 - d) + ' to go';
        const pr = (d - J0) / (J1 - J0);
        t2.textContent = n ? Math.round(pr * 100) + '% gehad' : Math.round(pr * 100) + '% through';
        bar.hidden = false; barI.style.transform = `scaleX(${pr.toFixed(3)})`;
      } else card.classList.add('off');
      arr.textContent = '10:52';
      chip.hidden = d >= J1;
      spdEl.textContent = Math.round(kmh);
    }
    render.v = v;
    return render;
  }

  /* =========================================================
     Scene 3 · through a tunnel without GPS
     ========================================================= */
  function tunnelScene(sec) {
    const v = View($('canvas', sec));
    const T0 = 380, T1 = 2880, Q = 1250; // portal, exit, where the queue stands
    const speed = p => p < .15 ? 80 : p < .42 ? lerp(80, 50, smooth((p - .15) / .27)) : p < .47 ? lerp(50, 0, smooth((p - .42) / .05)) : p < .62 ? 0 : p < .67 ? lerp(0, 60, smooth((p - .62) / .05)) : 80;
    const D = p => p < .42 ? lerp(0, Q - 60, p / .42) : p < .47 ? lerp(Q - 60, Q, smooth((p - .42) / .05)) : p < .62 ? Q : p < .9 ? lerp(Q, T1 + 40, smooth((p - .62) / .28) * .4 + (p - .62) / .28 * .6) : lerp(T1 + 40, T1 + 500, (p - .9) / .1);
    const gpsEl = $('[data-t=gps]', sec), fusEl = $('[data-t=fused]', sec), sigEl = $('[data-t=sig]', sec), spdEl = $('[data-t=speed]', sec), clockEl = $('[data-t=clock]', sec);
    function render(p) {
      const kmh = speed(p), d = D(p);
      // inside, the camera pulls back so both arrows fit: where GPS left you, and where you are
      const back = smooth((d - T0) / 400) * (1 - smooth((d - T1) / 250));
      const s = scaleFor(lerp(targetZoom(kmh, null), 14.6 - Math.log2(Math.max(1, (d - T0) / 750)), back));
      v.begin(lerp(d, T0 + 60, back), s, 0);
      const lo = v.near(), hi = v.far();
      fields(v, 1, 34, 160, 11, lo - 100, hi);
      fields(v, -1, 34, 160, 4, lo - 100, Math.min(hi, 1500));
      // the river the tunnel goes under
      v.rect(-4000, 4000, 1500, 2350, C.water);
      v.rect(-4000, 4000, 1470, 1500, C.grass); v.rect(-4000, 4000, 2350, 2380, C.grass);
      // motorway outside, tunnel inside: lighter, with dashed casings as in the map style
      motorway(v, lo, T0, 3); motorway(v, T1, hi, 3);
      const zs = Math.max(T0, lo), ze = Math.min(T1, hi);
      if (ze > zs) {
        v.rect(-6.6, 6.6, zs, ze, C.tunnel);
        for (const x of [-6.6, 6.6]) dashes(v, x, zs, ze, 6, 5);
        dashes(v, -1.75, zs, ze, 9, 12); dashes(v, 1.75, zs, ze, 9, 12);
        v.rect(-21.6, -11.4, zs, ze, C.tunnel);
      }
      // portals: a concrete frame over the carriageway
      for (const z of [T0, T1]) {
        v.box(-23, -6.8, z - 2, z + 2, 6.5, '#d9dcd6', '#c3c8c2', '#ccd0ca');
        v.box(6.8, 9, z - 2, z + 2, 6.5, '#d9dcd6', '#c3c8c2', '#ccd0ca');
      }
      v.ribbon(() => 1.75, Math.max(4.6, 7 / s), d - 14, hi, C.routeCase);
      v.ribbon(() => 1.75, Math.max(3.4, 5 / s), d - 14, hi, C.route);
      // where GPS alone would put you: frozen at the portal while inside
      const inT = d > T0 && d < T1;
      const gz = inT ? T0 : d;
      const fusedErr = inT ? Math.round(lerp(0, 31, (d - T0) / (T1 - T0)) * (1 + .15 * Math.sin(d / 90))) : 0;
      if (inT) {
        const g = [];
        const gr = 9 / s;
        for (let a = 0; a < 20; a++) { const t = a / 20 * Math.PI * 2; g.push(v.P(1.75 + Math.cos(t) * gr, 0, gz + Math.sin(t) * gr)); }
        v.poly(g, 'rgba(138,146,156,.25)', '#5E6670', 2);
        const c = v.P(1.75, 0, gz);
        if (c[2] > 1) { v.ctx.fillStyle = '#4b525b'; v.ctx.font = '600 12px "Overpass Mono", monospace'; v.ctx.textAlign = 'center'; v.ctx.fillText('GPS', c[0], c[1] - 16); }
      }
      v.puck(1.75, d);
      const n = nl();
      gpsEl.textContent = inT ? fmtD(d - T0) : '0 m';
      fusEl.textContent = fusedErr + ' m';
      sigEl.textContent = inT ? (n ? 'GPS weg · gyro + versnelling' : 'GPS lost · gyro + accelerometer') : 'GPS ●●●●';
      sigEl.classList.toggle('lost', inT);
      spdEl.textContent = Math.round(kmh);
      // the queue: a 45 s clock while standing still
      const qs = clamp((p - .47) / .15);
      clockEl.hidden = !(p > .45 && p < .66);
      clockEl.textContent = (n ? 'Stilstand ' : 'Standing ') + Math.round(qs * 45) + ' s';
    }
    render.v = v;
    return render;
  }

  /* ---------- wiring ---------- */
  const scenes = [];
  const add = (id, make) => {
    const sec = document.getElementById(id);
    if (!sec) return;
    const render = make(sec);
    scenes.push({ sec, render, steps: $$('.steps li', sec), prog: $('.lanes-progress i', sec), cuts: (sec.dataset.cuts || '').split(',').map(Number), last: -1 });
  };
  add('zoom', zoomScene);
  add('jam', jamScene);
  add('tunnel', tunnelScene);

  let ticking = false;
  function tick(force) {
    if (ticking && !force) return;
    ticking = true;
    requestAnimationFrame(() => {
      ticking = false;
      const y = scrollY, vh = innerHeight;
      for (const sc of scenes) {
        const top = sc.sec.offsetTop, h = sc.sec.offsetHeight - vh;
        if (!force && (y < top - vh || y > top + h + vh)) continue;
        const p = clamp((y - top) / h);
        if (!force && Math.abs(p - sc.last) < 1e-4) continue;
        sc.last = p;
        sc.render(p);
        let si = 0; sc.cuts.forEach((c, i) => { if (p >= c) si = i + 1; });
        sc.steps.forEach((s, i) => s.classList.toggle('on', i === si));
        if (sc.prog) sc.prog.style.transform = `scaleX(${p.toFixed(4)})`;
      }
    });
  }
  scenes.forEach(sc => {
    const c = $('canvas', sc.sec);
    new ResizeObserver(() => { sc.render.v.size(); sc.last = -1; tick(true); }).observe(c);
  });
  addEventListener('scroll', () => tick(), { passive: true });
  addEventListener('resize', () => tick(true));
  new MutationObserver(() => tick(true)).observe(document.documentElement, { attributes: true, attributeFilter: ['lang'] });
  if (document.fonts) document.fonts.ready.then(() => tick(true));
  tick(true);
})();
