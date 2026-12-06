/* Drivr frame renderer: the app's map (Drivr MapLibre style + the app's own route, turn arrow,
 * puck and traffic layers) and its landscape driving overlay, ported 1:1 from the Kotlin/Compose
 * sources (RouteLine.kt, ManeuverArrow.kt, ChevronPuck.kt, InstructionBanner.kt, LaneGuidance.kt,
 * LaneArrow.kt, TripCards.kt, TrafficUi.kt, DrivingZoom.kt, NavigationScene.kt). */
'use strict';

const C = { card:'#15181D', band:'#22262D', accent:'#3478F6', text:'#FFFFFF', muted:'#A7AFB9', inactive:'#5E6670',
  casing:'#1446A8', fill:'#3D7FF2', jam:'#D7262E', slow:'#F08A24', sweep:'#9CC2FF' };

const STR = {
  en: { keep_left:'Keep left', keep_right:'Keep right', exit:'Take the exit', ramp:'Take the ramp', merge:'Merge',
    bear_left:'Bear left', bear_right:'Bear right', uturn:'Make a U-turn', turn_left:'Turn left', turn_right:'Turn right',
    roundabout:'At the roundabout', arrive:'Arrive', arrival:'ARRIVAL',
    now_right:'Move right now · %s', now_left:'Move left now · %s', now:'Change lanes now · %s',
    soon_right:'Keep right soon · %s', soon_left:'Keep left soon · %s', soon:'Prepare to change lanes · %s',
    use_one:'Use lane %d', use_range:'Use lanes %d–%d',
    changes:n=> n==1?`${n} lane`:`up to ${n} lanes`,
    use_right:n=> n==1?'Use the right lane':`Use the right ${n} lanes`,
    use_left:n=> n==1?'Use the left lane':`Use the left ${n} lanes`,
    min:m=>`${m} min`, hmin:(h,m)=>`${h} h ${m} min`, delay:'incl. +%s traffic',
    jam:'Traffic jam', in_dist:'%s in %s', long:'%s long', plus:'+%d min', to_go:'%s · %s to go', about:'~%d min',
    through:'%d% through', jam_len:'%s jam', dec:'.' },
  nl: { keep_left:'Links aanhouden', keep_right:'Rechts aanhouden', exit:'Neem de afrit', ramp:'Neem de oprit', merge:'Invoegen',
    bear_left:'Flauwe bocht links', bear_right:'Flauwe bocht rechts', uturn:'Keer om', turn_left:'Sla linksaf', turn_right:'Sla rechtsaf',
    roundabout:'Op de rotonde', arrive:'Aankomst', arrival:'AANKOMST',
    now_right:'Nu naar rechts · %s', now_left:'Nu naar links · %s', now:'Nu van rijstrook wisselen · %s',
    soon_right:'Straks rechts houden · %s', soon_left:'Straks links houden · %s', soon:'Bereid je voor op wisselen · %s',
    use_one:'Neem rijstrook %d', use_range:'Neem rijstrook %d–%d',
    changes:n=> n==1?`${n} rijstrook`:`tot ${n} rijstroken`,
    use_right:n=> n==1?'Neem de rechterrijstrook':`Neem de rechter ${n} rijstroken`,
    use_left:n=> n==1?'Neem de linkerrijstrook':`Neem de linker ${n} rijstroken`,
    min:m=>`${m} min`, hmin:(h,m)=>`${h} u ${m} min`, delay:'incl. +%s door verkeer',
    jam:'File', in_dist:'%s over %s', long:'%s lang', plus:'+%d min', to_go:'%s · nog %s', about:'~%d min',
    through:'%d% gehad', jam_len:'%s file', dec:',' },
};

STR.de = Object.assign({}, STR.en, { turn_right:'Rechts abbiegen', turn_left:'Links abbiegen', exit:'Ausfahrt nehmen', keep_left:'Links halten', arrival:'ANKUNFT',
  now_right:'Jetzt nach rechts · %s', now_left:'Jetzt nach links · %s', use_one:'Spur %d nehmen', use_range:'Spuren %d–%d nehmen',
  changes:n=> n==1?`${n} Spur`:`bis zu ${n} Spuren`, use_right:n=> n==1?'Rechte Spur nehmen':`Die rechten ${n} Spuren nehmen`,
  use_left:n=> n==1?'Linke Spur nehmen':`Die linken ${n} Spuren nehmen`, hmin:(h,m)=>`${h} Std. ${m} min`, dec:',' });
STR.fr = Object.assign({}, STR.en, { turn_right:'Tournez à droite', turn_left:'Tournez à gauche', exit:'Prenez la sortie', keep_left:'Serrez à gauche', arrival:'ARRIVÉE',
  now_right:'Passez à droite maintenant · %s', now_left:'Passez à gauche maintenant · %s', use_one:'Prenez la voie %d', use_range:'Prenez les voies %d à %d',
  changes:n=> n==1?`${n} voie`:`jusqu'à ${n} voies`, use_right:n=> n==1?'Prenez la voie de droite':`Prenez les ${n} voies de droite`,
  use_left:n=> n==1?'Prenez la voie de gauche':`Prenez les ${n} voies de gauche`, dec:',' });
STR.es = Object.assign({}, STR.en, { turn_right:'Gira a la derecha', turn_left:'Gira a la izquierda', exit:'Toma la salida', keep_left:'Mantente a la izquierda', arrival:'LLEGADA',
  now_right:'Cámbiate a la derecha ya · %s', now_left:'Cámbiate a la izquierda ya · %s', use_one:'Usa el carril %d', use_range:'Usa los carriles %d–%d',
  changes:n=> n==1?`${n} carril`:`hasta ${n} carriles`, use_right:n=> n==1?'Usa el carril derecho':`Usa los ${n} carriles de la derecha`,
  use_left:n=> n==1?'Usa el carril izquierdo':`Usa los ${n} carriles de la izquierda`, dec:',' });
let S = STR.en;
const fmt = (s, ...a) => { let i = 0; return s.replace(/%[sd]/g, () => a[i++]); };

/* ---------- geometry ---------- */
function decode6(str) {
  let idx = 0, lat = 0, lng = 0; const out = [];
  while (idx < str.length) {
    for (const k of [0, 1]) {
      let b, shift = 0, res = 0;
      do { b = str.charCodeAt(idx++) - 63; res |= (b & 0x1f) << shift; shift += 5; } while (b >= 0x20);
      const d = (res & 1) ? ~(res >> 1) : (res >> 1);
      if (k == 0) lat += d; else lng += d;
    }
    out.push([lng / 1e6, lat / 1e6]);
  }
  return out;
}
const RAD = Math.PI / 180;
function distM(a, b) {
  const k = Math.cos((a[1] + b[1]) / 2 * RAD);
  const dx = (b[0] - a[0]) * k * 111320, dy = (b[1] - a[1]) * 110540;
  return Math.hypot(dx, dy);
}
function bearingDeg(a, b) {
  const k = Math.cos((a[1] + b[1]) / 2 * RAD);
  const dx = (b[0] - a[0]) * k, dy = (b[1] - a[1]);
  return (Math.atan2(dx, dy) / RAD + 360) % 360;
}
class Line {
  constructor(pts) {
    this.p = pts; this.cum = [0];
    for (let i = 1; i < pts.length; i++) this.cum.push(this.cum[i - 1] + distM(pts[i - 1], pts[i]));
    this.len = this.cum[this.cum.length - 1];
  }
  idx(s) { let lo = 0, hi = this.cum.length - 1; while (hi - lo > 1) { const m = (lo + hi) >> 1; if (this.cum[m] <= s) lo = m; else hi = m; } return lo; }
  at(s) {
    s = Math.max(0, Math.min(this.len, s));
    const i = this.idx(s), a = this.p[i], b = this.p[Math.min(i + 1, this.p.length - 1)];
    const seg = this.cum[i + 1] - this.cum[i] || 1, t = (s - this.cum[i]) / seg;
    return [a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t];
  }
  slice(s0, s1) {
    s0 = Math.max(0, s0); s1 = Math.min(this.len, s1); if (s1 <= s0) return [];
    const out = [this.at(s0)];
    for (let i = this.idx(s0) + 1; i < this.p.length && this.cum[i] < s1; i++) out.push(this.p[i]);
    out.push(this.at(s1));
    return out;
  }
  // Nearest distance-along for a point (first match after `from`).
  project(pt, from = 0) {
    let best = 1e18, at = 0;
    for (let i = 0; i < this.p.length - 1; i++) {
      if (this.cum[i + 1] < from - 5) continue;
      const a = this.p[i], b = this.p[i + 1];
      const k = Math.cos(pt[1] * RAD);
      const ax = (a[0] - pt[0]) * k * 111320, ay = (a[1] - pt[1]) * 110540;
      const bx = (b[0] - pt[0]) * k * 111320, by = (b[1] - pt[1]) * 110540;
      const dx = bx - ax, dy = by - ay, l2 = dx * dx + dy * dy;
      const t = l2 ? Math.max(0, Math.min(1, (-ax * dx - ay * dy) / l2)) : 0;
      const d = Math.hypot(ax + t * dx, ay + t * dy);
      if (d < best - 0.01) { best = d; at = this.cum[i] + t * Math.sqrt(l2); }
    }
    return at;
  }
}
const fc = (features) => ({ type: 'FeatureCollection', features });
const lineF = (coords, props = {}) => ({ type: 'Feature', geometry: { type: 'LineString', coordinates: coords }, properties: props });
const ptF = (c, props = {}) => ({ type: 'Feature', geometry: { type: 'Point', coordinates: c }, properties: props });
const EMPTY = fc([]);

/* ---------- route model ---------- */
let R; // {line, steps[], totalS}
function prepRoute(json) {
  const rt = json.routes[0];
  const line = new Line(decode6(rt.geometry));
  const steps = rt.legs[0].steps.map(st => ({ raw: st, type: st.maneuver.type, modifier: st.maneuver.modifier, name: st.name,
    distance: st.distance, duration: st.duration, banners: (st.bannerInstructions || []).slice().sort((a, b) => b.distanceAlongGeometry - a.distanceAlongGeometry),
    loc: st.maneuver.location }));
  let from = 0;
  for (const st of steps) { st.startM = Math.min(line.len, line.project(st.loc, from)); from = st.startM; }
  for (let i = 0; i < steps.length; i++) steps[i].endM = i + 1 < steps.length ? steps[i + 1].startM : line.len;
  let t = 0; for (const st of steps) { st.t0 = t; t += st.duration; }
  return { line, steps, totalS: t, totalM: line.len };
}
function stepAt(s) { let i = 0; while (i + 1 < R.steps.length && R.steps[i + 1].startM <= s + 0.01) i++; return i; }
function timeLeft(s) {
  const i = stepAt(s), st = R.steps[i];
  const f = st.endM > st.startM ? (s - st.startM) / (st.endM - st.startM) : 1;
  return R.totalS - (st.t0 + st.duration * Math.min(1, Math.max(0, f)));
}

/* ---------- UI helpers (InstructionBanner.kt etc.) ---------- */
function formatDistance(m) {
  if (m >= 10000) return `${Math.round(m / 1000)} km`;
  if (m >= 1000) return `${(m / 1000).toFixed(1).replace('.', S.dec)} km`;
  if (m >= 100) return `${Math.round(m / 50) * 50} m`;
  return `${Math.round(m / 10) * 10} m`;
}
function formatDuration(sec) {
  const min = Math.max(1, Math.round(sec / 60));
  return min < 60 ? S.min(min) : S.hmin(Math.floor(min / 60), min % 60);
}
function actionPhrase(type, mod) {
  const side = /left/.test(mod || '') ? false : /right/.test(mod || '') ? true : null;
  const sided = (l, r) => side == null ? null : S[side ? r : l];
  switch (type) {
    case 'fork': return sided('keep_left', 'keep_right');
    case 'off ramp': return S.exit;
    case 'on ramp': return S.ramp;
    case 'merge': return S.merge;
    case 'turn': case 'end of road':
      if (mod == 'slight left' || mod == 'slight right') return sided('bear_left', 'bear_right');
      if (mod == 'uturn') return S.uturn;
      return sided('turn_left', 'turn_right');
    case 'roundabout': case 'rotary': return S.roundabout;
    case 'arrive': return S.arrive;
  }
  return null;
}
const refRe = /^[AENS]\d+[a-zA-Z]?$/;
function parseSignText(text) {
  const colon = text.indexOf(':');
  if (colon <= 0) return { refs: [], label: text };
  const tokens = text.slice(0, colon).split(/[,/;]/).flatMap(t => t.trim().split(' ')).filter(Boolean);
  const refs = tokens.filter(t => refRe.test(t));
  if (!refs.length) return { refs: [], label: text };
  const rest = tokens.filter(t => !refRe.test(t));
  const dest = text.slice(colon + 1).trim().split(',').map(s => s.trim()).filter(Boolean);
  return { refs, label: [...rest, ...dest].join(' · ') };
}
function laneAngle(d) {
  return ({ 'straight':0,'through':0,'none':0,'':0,'slight left':-40,'slight right':40,'left':-90,'right':90,'sharp left':-135,'sharp right':135,
    'uturn':-180,'merge to left':-25,'merge to right':25 })[(d || '').trim().toLowerCase().replace('_', ' ')] ?? 0;
}
/* LaneArrow.kt drawLaneArrow, as an SVG path in a w×h box. */
function arrowSvg(angle, color, sw, w, h) {
  const cx = w / 2, by = h * 0.94, head = sw * 2.1, half = sw * 1.35;
  const headPath = (tx, ty, dx, dy) => {
    const bx = tx - dx * head, byy = ty - dy * head, px = -dy, py = dx;
    return `<path d="M${tx} ${ty}L${bx + px * half} ${byy + py * half}L${bx - px * half} ${byy - py * half}Z" fill="${color}"/>`;
  };
  if (angle == 0) {
    const ty = h * 0.06;
    return `<path d="M${cx} ${by}L${cx} ${ty + head * 0.6}" stroke="${color}" stroke-width="${sw}" fill="none"/>` + headPath(cx, ty, 0, -1);
  }
  const r = angle * RAD, sx = Math.sin(r), cy = Math.cos(r);
  const bendY = h * 0.62, ctrl = [cx, h * 0.16];
  const tip = [cx + sx * w * 0.36, h * 0.18 + (1 - cy) * h * 0.14];
  let tx = tip[0] - ctrl[0], ty = tip[1] - ctrl[1]; const tl = Math.hypot(tx, ty) || 1; tx /= tl; ty /= tl;
  const stop = [tip[0] - tx * head * 0.6, tip[1] - ty * head * 0.6];
  return `<path d="M${cx} ${by}L${cx} ${bendY}Q${ctrl[0]} ${ctrl[1]} ${stop[0]} ${stop[1]}" stroke="${color}" stroke-width="${sw}" fill="none" stroke-linejoin="round"/>` + headPath(tip[0], tip[1], tx, ty);
}
/* Maneuver icon for the banner (white arrow; the road not taken in grey, like Ferrostar's icons). */
function maneuverSvg(type, mod) {
  const W = 64, ghost = 'rgba(255,255,255,.35)';
  const a = laneAngle(mod || 'straight');
  let body = '';
  if (type == 'arrive') {
    body = `<path d="M22 56V10" stroke="#fff" stroke-width="5" stroke-linecap="round"/><path d="M24 11h22l-5 8 5 8H24z" fill="#fff"/>`;
  } else if (type == 'fork' || type == 'off ramp') {
    const other = type == 'fork' ? arrowSvg(-Math.sign(a) * 25 || 0, ghost, 6, W, W) : `<path d="M${a > 0 ? 18 : 46} 60V6" stroke="${ghost}" stroke-width="5"/>`;
    body = other + arrowSvg(a > 0 ? 40 : -40, '#fff', 7, W, W);
  } else if (type == 'end of road') {
    body = `<path d="M6 14H58" stroke="${ghost}" stroke-width="6"/>` + arrowSvg(a, '#fff', 7, W, W);
  } else {
    body = arrowSvg(type == 'depart' || type == 'continue' || type == 'new name' ? 0 : a, '#fff', 7, W, W);
  }
  return `<svg viewBox="0 0 ${W} ${W}">${body}</svg>`;
}
/* LaneGuidance.kt */
function laneChangesNeeded(lanes) {
  const act = lanes.map((l, i) => l.active ? i : -1).filter(i => i >= 0);
  if (!act.length || act.length == lanes.length) return 0;
  return Math.max(...lanes.map((_, i) => i).filter(i => !act.includes(i)).map(i => Math.min(...act.map(a => Math.abs(a - i)))));
}
function laneSide(lanes) {
  const act = lanes.map((l, i) => l.active ? i : -1).filter(i => i >= 0);
  if (!act.length) return null;
  if (act[act.length - 1] == lanes.length - 1 && act[0] > 0) return 'right';
  if (act[0] == 0 && act[act.length - 1] < lanes.length - 1) return 'left';
  return null;
}
function laneHint(lanes) {
  const act = lanes.map((l, i) => l.active ? i : -1).filter(i => i >= 0);
  if (!act.length || act.length == lanes.length) return null;
  const n = act.length;
  if (act[n - 1] == lanes.length - 1 && act[0] == lanes.length - n) return S.use_right(n);
  if (act[0] == 0 && act[n - 1] == n - 1) return S.use_left(n);
  return n == 1 ? fmt(S.use_one, act[0] + 1) : fmt(S.use_range, act[0] + 1, act[n - 1] + 1);
}
function laneAdvice(lanes, d, motorway) {
  const hint = laneHint(lanes); if (!hint) return null;
  const ch = laneChangesNeeded(lanes);
  if (d == null || ch == 0) return { text: hint, urgent: false };
  const side = laneSide(lanes), start = ch <= 0 ? 0 : 500 + ch * 400, w = S.changes(ch);
  if (d <= 500) return { text: hint, urgent: ch > 1 };
  if (d <= start) return { text: fmt(S[side == 'right' ? 'now_right' : side == 'left' ? 'now_left' : 'now'], w), urgent: true };
  if (motorway && d <= start + 1500) return { text: fmt(S[side == 'right' ? 'soon_right' : side == 'left' ? 'soon_left' : 'soon'], w), urgent: false };
  return { text: hint, urgent: false };
}

/* ---------- map ---------- */
let map, CFG, ui;
const sleep = ms => new Promise(r => setTimeout(r, ms));

function chevronPuckImage(px) {
  const c = document.createElement('canvas'); c.width = c.height = px; const g = c.getContext('2d');
  const w = px, h = px;
  g.fillStyle = 'rgba(52,120,246,.18)'; g.beginPath(); g.arc(w / 2, h / 2, w * 0.48, 0, 7); g.fill();
  const P = pts => { g.beginPath(); pts.forEach(([x, y], i) => i ? g.lineTo(x * w, y * h) : g.moveTo(x * w, y * h)); g.closePath(); };
  g.fillStyle = C.accent; P([[.5,.70],[.80,.84],[.80,.76],[.5,.62],[.20,.76],[.20,.84]]); g.fill();
  g.fillStyle = 'rgba(0,0,0,.18)'; P([[.5,.14],[.80,.76],[.5,.62],[.20,.76]]); g.fill();
  g.fillStyle = '#fff'; g.fill();
  return g.getImageData(0, 0, px, px);
}
function arrowHeadImage(px) {
  const c = document.createElement('canvas'); c.width = c.height = px; const g = c.getContext('2d');
  const w = px, h = px;
  g.beginPath(); g.moveTo(w * .5, h * .06); g.lineTo(w * .94, h * .86); g.lineTo(w * .5, h * .74); g.lineTo(w * .06, h * .86); g.closePath();
  g.lineJoin = 'round'; g.lineWidth = w * 0.11; g.strokeStyle = C.casing; g.stroke(); g.fillStyle = '#fff'; g.fill();
  g.fillRect(w * .32, h * .62, w * .36, h * .38);
  return g.getImageData(0, 0, px, px);
}
const dpInterp = (z0, v0, z1, v1) => ['interpolate', ['exponential', 1.5], ['zoom'], z0, v0, z1, v1];

window.setup = async function (cfg) {
  CFG = cfg; S = STR[cfg.lang || 'en'];
  R = prepRoute(cfg.route);
  const style = await (await fetch(cfg.night ? 'drivr-style-night.json' : 'drivr-style.json')).json();
  map = new maplibregl.Map({ container: 'map', style, interactive: false, attributionControl: false, fadeDuration: 0,
    pitch: 60, zoom: 17, center: R.line.p[0], preserveDrawingBuffer: true, maxPitch: 85, pixelRatio: window.devicePixelRatio });
  await new Promise(r => map.on('load', r));
  const dpr = window.devicePixelRatio;
  map.addImage('puck', chevronPuckImage(Math.round(64 * dpr)), { pixelRatio: dpr });
  map.addImage('arrowhead', arrowHeadImage(Math.round(48 * dpr)), { pixelRatio: dpr });
  const routeFC = fc([lineF(R.line.p)]);
  map.addSource('route', { type: 'geojson', data: routeFC });
  map.addLayer({ id: 'drivr-route-casing', type: 'line', source: 'route', layout: { 'line-cap': 'round', 'line-join': 'round' },
    paint: { 'line-color': C.casing, 'line-width': dpInterp(10, 9, 18, 34) } });
  map.addLayer({ id: 'drivr-route-fill', type: 'line', source: 'route', layout: { 'line-cap': 'round', 'line-join': 'round' },
    paint: { 'line-color': C.fill, 'line-width': dpInterp(10, 6, 18, 24) } });
  map.addLayer({ id: 'drivr-route-chevrons', type: 'symbol', source: 'route', layout: { 'symbol-placement': 'line', 'symbol-spacing': 90,
    'text-field': '›', 'text-font': ['Noto Sans Bold'], 'text-size': dpInterp(10, 18, 18, 40), 'text-keep-upright': false,
    'text-allow-overlap': true, 'text-ignore-placement': true, 'text-rotation-alignment': 'map', 'text-pitch-alignment': 'map' },
    paint: { 'text-color': '#fff' } });
  // Overview: numbered maneuvers (maxZoom 14).
  const pts = R.steps.slice(1).map((st, i) => ptF(R.line.at(st.startM), { label: String(i + 1), action: actionPhrase(st.type, st.modifier) || '' }));
  map.addSource('mpoints', { type: 'geojson', data: fc(pts) });
  map.addLayer({ id: 'drivr-maneuver-dot', type: 'circle', source: 'mpoints', maxzoom: 14,
    paint: { 'circle-color': C.casing, 'circle-radius': 11, 'circle-stroke-color': '#fff', 'circle-stroke-width': 2 } });
  map.addLayer({ id: 'drivr-maneuver-label', type: 'symbol', source: 'mpoints', maxzoom: 14,
    layout: { 'text-field': ['get', 'label'], 'text-font': ['Noto Sans Bold'], 'text-size': 12, 'text-allow-overlap': true }, paint: { 'text-color': '#fff' } });
  for (const id of ['arrow', 'arrowhead', 'sweep', 'traffic', 'puck']) map.addSource(id, { type: 'geojson', data: EMPTY });
  map.addLayer({ id: 'drivr-turn-arrow-casing', type: 'line', source: 'arrow', layout: { 'line-cap': 'butt', 'line-join': 'round' },
    paint: { 'line-color': C.casing, 'line-width': dpInterp(12, 6, 18, 30) } });
  map.addLayer({ id: 'drivr-turn-arrow-head', type: 'symbol', source: 'arrowhead', layout: { 'icon-image': 'arrowhead',
    'icon-size': dpInterp(12, 0.21, 18, 1.15), 'icon-anchor': 'bottom', 'icon-rotate': ['get', 'bearing'], 'icon-pitch-alignment': 'map',
    'icon-rotation-alignment': 'map', 'icon-allow-overlap': true, 'icon-ignore-placement': true } });
  map.addLayer({ id: 'drivr-turn-arrow', type: 'line', source: 'arrow', layout: { 'line-cap': 'butt', 'line-join': 'round' },
    paint: { 'line-color': '#fff', 'line-width': dpInterp(12, 4, 18, 20) } });
  map.addLayer({ id: 'drivr-turn-arrow-sweep', type: 'line', source: 'sweep', layout: { 'line-cap': 'round', 'line-join': 'round' },
    paint: { 'line-color': C.sweep, 'line-width': dpInterp(12, 2, 18, 13), 'line-blur': 2 } });
  map.addLayer({ id: 'drivr-traffic-lines', type: 'line', source: 'traffic', minzoom: 8, layout: { 'line-cap': 'round', 'line-join': 'round' },
    paint: { 'line-color': ['get', 'color'], 'line-width': dpInterp(8, 3, 18, 16) } });
  map.addLayer({ id: 'drivr-puck', type: 'symbol', source: 'puck', layout: { 'icon-image': 'puck', 'icon-anchor': 'center',
    'icon-rotate': ['get', 'bearing'], 'icon-pitch-alignment': 'map', 'icon-rotation-alignment': 'map', 'icon-allow-overlap': true, 'icon-ignore-placement': true } });
  if (cfg.jam) {
    map.getSource('traffic').setData(fc([lineF(R.line.slice(cfg.jam.fromM, cfg.jam.toM), { color: C.jam })]));
  }
  ui = document.getElementById('ui');
  ST = { zoom: null, speed: null, bearing: null, arrowKey: null, arrowT0: 0, t: 0 };
  await idle();
  return { totalM: R.totalM, totalS: R.totalS, steps: R.steps.map(s => ({ startM: s.startM, type: s.type, modifier: s.modifier, name: s.name, duration: s.duration, distance: s.distance })) };
};

function idle() {
  return new Promise(res => {
    let done = false; const fin = () => { if (!done) { done = true; res(); } };
    map.once('idle', fin); map.triggerRepaint(); setTimeout(fin, 30000);
  });
}

/* ---------- per-frame state ---------- */
let ST;
const CRUISE = [[0, 17.6], [30, 17.6], [50, 17.2], [80, 16.5], [100, 16.0], [130, 15.5]];
const AT_TURN = [[0, 17.9], [50, 17.7], [80, 17.2], [100, 16.9], [130, 16.6]];
function interp(tab, x) {
  if (x <= tab[0][0]) return tab[0][1];
  for (let i = 1; i < tab.length; i++) if (x <= tab[i][0]) { const [x0, y0] = tab[i - 1], [x1, y1] = tab[i]; return y0 + (y1 - y0) * (x - x0) / (x1 - x0); }
  return tab[tab.length - 1][1];
}
function targetZoom(kmh, toM) {
  const cruise = interp(CRUISE, kmh);
  if (toM == null || toM < 0) return cruise;
  const approach = Math.max(200, Math.min(1200, kmh / 3.6 * 15));
  if (toM >= approach) return cruise;
  const t = 1 - toM / approach, e = t * t * (3 - 2 * t);
  return cruise + (interp(AT_TURN, kmh) - cruise) * e;
}
const angDiff = (a, b) => ((b - a + 540) % 360) - 180;

/* f: {s, kmh, dt (s of easing time), t (video time s), overview?, limit?, hideArrow?} */
window.frame = async function (f) {
  const s = Math.max(0, Math.min(R.totalM - 0.5, f.s));
  const dt = f.dt ?? 1 / 30;
  ST.t = f.t ?? (ST.t + dt);
  const i = stepAt(s), st = R.steps[i], next = R.steps[i + 1];
  const toManeuver = next ? next.startM - s : R.totalM - s;
  const kmh = f.kmh;
  // Zoom (DrivingZoom.kt): eased with a 1.6 s time constant, at most 0.5 zoom/s.
  ST.speed = ST.speed == null ? kmh : ST.speed + (kmh - ST.speed) * (1 - Math.exp(-dt / 0.8));
  const goal = targetZoom(ST.speed, next && next.type != 'arrive' ? toManeuver : null);
  if (ST.zoom == null || f.snap) ST.zoom = goal;
  else { let step = (goal - ST.zoom) * (1 - Math.exp(-dt / 1.6)); const mx = 0.5 * dt; ST.zoom += Math.max(-mx, Math.min(mx, step)); }
  if (f.zoom != null) ST.zoom = f.zoom;
  // Course: along the route, corners rounded by looking a few metres back and ahead.
  const look = Math.max(6, Math.min(40, kmh / 3.6 * 0.6));
  const course = bearingDeg(R.line.at(s - look), R.line.at(s + look));
  if (ST.bearing == null || f.snap) ST.bearing = course;
  else ST.bearing = (ST.bearing + angDiff(ST.bearing, course) * (1 - Math.exp(-dt / 0.35)) + 360) % 360;
  const car = R.line.at(s);
  map.getSource('puck').setData(fc([ptF(car, { bearing: ST.bearing })]));

  // Turn arrow (ManeuverArrow.kt): next real turn, 32/24 m around it, scaled with zoom; draws in, then sweeps.
  let arrowFC = EMPTY, headFC = EMPTY, sweepFC = EMPTY;
  const showArrow = next && !f.hideArrow && !['arrive', 'depart'].includes(st.banners[0]?.primary?.type || next.type) && next.type != 'arrive';
  if (showArrow) {
    const key = i;
    if (ST.arrowKey !== key) { ST.arrowKey = key; ST.arrowT0 = ST.t; }
    const scale = Math.pow(2, Math.max(0, Math.min(2, 17.6 - ST.zoom)));
    const full = R.line.slice(next.startM - 32 * scale, next.startM + 24 * scale);
    const L = new Line(full);
    const g = Math.min(1, (ST.t - ST.arrowT0) / 0.7), grow = 1 - Math.pow(1 - g, 3);
    const shown = grow >= 1 ? full : L.slice(0, L.len * grow);
    if (shown.length >= 2) {
      arrowFC = fc([lineF(shown)]);
      const a = shown[shown.length - 2], b = shown[shown.length - 1];
      headFC = fc([ptF(b, { bearing: bearingDeg(a, b) })]);
      if (toManeuver < 300) {
        const tt = ((ST.t - ST.arrowT0) % 2.4) / 0.9;
        if (tt <= 1) { const SL = new Line(shown); const head = SL.len * tt * 0.92; const seg = SL.slice(Math.max(0, head - 12 * scale), head); if (seg.length >= 2) sweepFC = fc([lineF(seg)]); }
      }
    }
  }
  map.getSource('arrow').setData(arrowFC);
  map.getSource('arrowhead').setData(headFC);
  map.getSource('sweep').setData(sweepFC);

  // Camera.
  const W = window.innerWidth, H = window.innerHeight;
  if (f.overview) {
    const b = new maplibregl.LngLatBounds(); R.line.p.forEach(p => b.extend(p));
    const cam = map.cameraForBounds(b, { padding: { left: (CFG.ui == 'landscape' ? 404 : 0) + 40, right: 80, top: 40, bottom: 40 } });
    map.jumpTo({ center: cam.center, zoom: cam.zoom, bearing: 0, pitch: 0, padding: { left: 0, right: 0, top: 0, bottom: 0 } });
  } else {
    const pad = CFG.ui == 'landscape' ? { left: 392 + 12, right: 0, top: Math.max(0, H - 24 - 220), bottom: 24 }
              : CFG.ui == 'portrait' ? { left: 0, right: 0, top: Math.max(0, H - 94 - 220), bottom: 94 }
                                      : { left: 0, right: 0, top: Math.round(H * 0.42), bottom: Math.round(H * 0.06) };
    if (CFG.padding) Object.assign(pad, CFG.padding);
    map.jumpTo({ center: car, zoom: ST.zoom, bearing: ST.bearing, pitch: f.pitch ?? 60, padding: pad });
  }

  // Overlay.
  if (CFG.ui == 'landscape' || CFG.ui == 'portrait') drawUi(s, i, toManeuver, kmh, f);
  else ui.innerHTML = '';
  await idle();
  return { zoom: ST.zoom, step: i, toManeuver };
};

function chooseBanner(st, toM) {
  let pick = null;
  for (const b of st.banners) if (b.distanceAlongGeometry >= toM - 0.5) pick = b; // sorted desc: the closest trigger still ahead
  return pick || st.banners[0];
}
function drawUi(s, i, toM, kmh, f) {
  const st = R.steps[i];
  const b = chooseBanner(st, toM);
  let banner = '';
  if (b) {
    const p = b.primary;
    const laneOf = bb => ((bb.sub && bb.sub.components) || []).filter(c => c.type == 'lane').map(c => ({ active: !!c.active, dirs: c.directions || [], ad: c.active_direction }));
    let lanes = laneOf(b);
    // stepLanes: lanes for this maneuver from any of the step's banners, so they show from the start.
    if (!lanes.length) for (const bb of st.banners) { const l = laneOf(bb); if (l.length) { lanes = l; break; } }
    const motorway = p.type == 'off ramp' || p.type == 'fork' || lanes.length >= 3;
    const sign = parseSignText(p.text || '');
    const action = actionPhrase(p.type, p.modifier);
    const shields = sign.refs.map(r => `<span class="shield ${r[0].toUpperCase()}">${r}</span>`).join('');
    const sub = [action != null ? sign.label : null, b.secondary && b.secondary.text].filter(x => x && x.trim()).join(' · ');
    let laneHtml = '';
    if (lanes.length) {
      const lw = lanes.length > 5 ? 34 : 42;
      const adv = laneAdvice(lanes.map(l => ({ active: l.active })), toM, motorway);
      laneHtml = `<div class="lanes"><div class="lane-row">${lanes.map(l => {
        const dir = l.active ? (l.ad || l.dirs[0] || 'straight') : (l.dirs[0] || 'straight');
        return `<div class="lane ${l.active ? 'on' : ''}" style="width:${lw}px"><svg viewBox="0 0 42 40">${arrowSvg(laneAngle(dir), l.active ? C.text : C.inactive, 4, 42, 40)}</svg><i></i></div>`;
      }).join('')}</div>${adv ? `<div class="advice ${adv.urgent ? 'urgent' : ''}">${adv.text}</div>` : ''}</div>`;
    }
    banner = `<div class="card banner"><div class="b-top"><div class="b-icon">${maneuverSvg(p.type, p.modifier)}</div><div class="b-txt">
      <div class="b-dist">${formatDistance(toM)}</div>
      <div class="b-act"><span>${action ?? sign.label}</span>${shields}</div>
      ${sub ? `<div class="b-sub">${sub}</div>` : ''}</div></div>${laneHtml}</div>`;
  }
  // Traffic ahead / jam countdown (TrafficUi.kt).
  let alert = '', delay = 0;
  const jam = CFG.jam;
  if (jam && s < jam.toM) {
    delay = jam.delayS;
    const len = jam.toM - jam.fromM;
    if (s < jam.fromM && jam.fromM - s < 12000) {
      alert = `<div class="card alert"><div class="dot">!</div><div style="margin-left:12px"><div class="t1">${fmt(S.in_dist, S.jam, formatDistance(jam.fromM - s))}</div>
        <div class="t2">${fmt(S.long, formatDistance(len))} · ${fmt(S.plus, Math.round(jam.delayS / 60))}</div></div></div>`;
    } else if (s >= jam.fromM) {
      const p = (s - jam.fromM) / len, left = jam.toM - s;
      delay = jam.delayS * (1 - p);
      alert = `<div class="card jam"><div class="r1"><span>${fmt(S.to_go, S.jam, formatDistance(left))}</span><b>${fmt(S.about, Math.max(1, Math.round(delay / 60 + left / 13.9 / 60)))}</b></div>
        <div class="bar"><div class="tr"><i style="flex:${p};background:${C.inactive}"></i><i style="flex:${1 - p};background:${C.jam}"></i></div><div class="knob" style="left:calc((100% - 18px) * ${p})"></div></div>
        <div class="r3"><span>${fmt(S.through, Math.round(p * 100))}</span><span>${fmt(S.jam_len, formatDistance(len))}</span></div></div>`;
    }
  }
  const left = timeLeft(s) + delay;
  const clock = CFG.startClock; // [h, m] at s = 0
  const arriveMin = clock[0] * 60 + clock[1] + Math.round((R.totalS + (jam ? jam.delayS : 0)) / 60);
  const hh = String(Math.floor(arriveMin / 60) % 24).padStart(2, '0'), mm = String(arriveMin % 60).padStart(2, '0');
  const limit = f.limit;
  const trip = `<div class="trip"><div class="card speed">${limit ? `<div class="limit" style="font-size:${limit >= 100 ? 16 : 19}px">${limit}</div>` : ''}
      <div class="spd"><b style="color:${limit && kmh > limit + 3 ? '#FF5A5F' : '#fff'}">${Math.round(kmh)}</b><small>km/h</small></div></div>
    <div class="card arr"><div><div class="k">${S.arrival}</div><div class="t">${hh}:${mm}</div></div>
      <div class="r"><div>${formatDistance(R.totalM - s)} · ${formatDuration(left)}</div>${delay >= 60 ? `<div class="d">${fmt(S.delay, formatDuration(delay))}</div>` : ''}</div></div></div>`;
  const btn = (svg) => `<div class="btn">${svg}</div>`;
  const icons = [
    `<svg viewBox="0 0 22 22"><circle cx="9" cy="9" r="6" stroke="#fff" stroke-width="2.2" fill="none"/><path d="M13.5 13.5 19 19" stroke="#fff" stroke-width="2.4" stroke-linecap="round"/></svg>`,
    `<svg viewBox="0 0 22 22"><path d="M4 18C9 18 7 6 17 5" stroke="#fff" stroke-width="2.2" fill="none" stroke-linecap="round"/><circle cx="17" cy="5" r="2.6" fill="${C.accent}"/><circle cx="4" cy="18" r="2" fill="#fff"/></svg>`,
    `<svg viewBox="0 0 22 22"><circle cx="4.5" cy="11" r="2" fill="#fff"/><circle cx="11" cy="11" r="2" fill="#fff"/><circle cx="17.5" cy="11" r="2" fill="#fff"/></svg>`,
  ];
  if (CFG.ui == 'portrait') {
    ui.innerHTML = `<div class="ptop">${banner}${alert}</div><div class="pbtns">${icons.map(btn).join('')}</div><div class="pbot">${trip}</div>`;
    return;
  }
  ui.innerHTML = `<div class="side">${f.overview ? '' : banner}${f.overview ? '' : alert}<div class="grow"></div>${trip}</div>
    <div class="btns">${icons.map(btn).join('')}</div>`;
}
