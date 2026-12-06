(() => {
  'use strict';
  const $ = (s, r = document) => r.querySelector(s);
  const $$ = (s, r = document) => [...r.querySelectorAll(s)];
  const clamp = (v, a = 0, b = 1) => Math.min(b, Math.max(a, v));
  const lerp = (a, b, t) => a + (b - a) * t;
  const ease = t => t < .5 ? 4 * t * t * t : 1 - Math.pow(-2 * t + 2, 3) / 2;
  const reduced = matchMedia('(prefers-reduced-motion: reduce)').matches;
  const mobile = () => innerWidth <= 860;
  // The page is the drive in the clips: the Jaarbeurs, Utrecht to the Rijksmuseum, Amsterdam (Valhalla route).
  const TRIP_KM = 39.5, TRIP_MIN = 40;

  /* ---------- language ---------- */
  const NL = {
    skip: 'Naar de inhoud',
    nav_lanes: 'Rijstroken', nav_ar: 'AR', nav_traffic: 'Verkeer', nav_voice: 'Spraak', nav_open: 'Open', nav_dl: 'Download',
    hero_kicker: 'Navigatie voor Android, gebouwd op OpenStreetMap',
    hero_t1: 'Zie de weg', hero_t2: 'voordat je', hero_t3: 'erover rijdt.',
    hero_title_aria: 'Zie de weg voordat je erover rijdt.',
    hero_sub: 'Drivr tekent elke rijstrook, elke pijl en de strook waar jij moet zijn, rechtstreeks uit de rijstrookdata van OpenStreetMap. Gratis en open. Geen account, geen API-sleutels.',
    cta_top: 'Download voor Android', cta_film: 'Bekijk de rit',
    osm_h: 'De kaart lijkt op de straat waar je rijdt.',
    osm_p: 'Elke straat, elk gebouw en elke rijstrook komt uit OpenStreetMap. De omgeving blijft rustig, zodat die ene blauwe lijn het eerste is wat je ziet.',
    osm_f1k: 'Rijstroken uit', osm_f2k: 'Kaartdata', osm_f3k: 'Camera', osm_f3v: '60° kanteling, zoomt uit met je snelheid',
    osm_cap: 'Utrecht, langs de Jaarbeurs: OSM-gebouwen en -straten in Drivrs eigen kaartstijl.',
    tr_h: 'Files, op jouw rijstrook.',
    tr_p: 'Files, ongelukken en afsluitingen komen live van NDW, de open data van de Nederlandse wegbeheerders. Drivr rangschikt er je routes mee voor vertrek en biedt een snellere aan als de weg verderop verandert.',
    tr_cap: 'File op de A2 bij Vinkeveen: de waarschuwing, de vertraging in je aankomsttijd en dan de aftelling erdoorheen.',
    tr_t1k: 'Drie routes', tr_t1v: 'bij vertrek gerangschikt met live verkeer',
    tr_t2k: 'Snellere route', tr_t2v: 'aangeboden onderweg, nooit stiekem gewisseld',
    tr_t3k: 'File-aftelling', tr_t3v: 'meters te gaan en minuten vertraging',
    jn_h: 'Vier stroken. Twee richtingen. Niks gokken.',
    jn_p: 'Net voorbij Utrecht splitst de A2: de rechter twee stroken buigen af, de linker twee gaan door naar Amsterdam. Drivr licht de linker twee op, zegt op tijd “nu naar links” en tekent de splitsing op de kaart voordat je er bent.',
    ln_h: 'Rijstroken, geen lijntjes.',
    ln_s1: 'Drivr telt hoeveel strookwissels je in het slechtste geval nodig hebt en waarschuwt op tijd. Hier: nu naar rechts, tot vier stroken.',
    ln_s2: 'De strookbalk is getekend zoals de rijbaan zelf, met jouw strook onderstreept.',
    ln_s3: 'Zit je goed, dan wordt de balk rustig. Alleen nog het blauw volgen.',
    ln_s4k: 'Afrit', ln_s4: 'Amsterdam-Centrum. Genomen.',
    ln_man: 'Neem de afrit', ln_dest: 'Amsterdam · Centrum',
    ar_h: 'Het blauwe tapijt, op de echte weg.',
    ar_p: 'Zet je telefoon in een houder en Drivr legt de route over het camerabeeld, vastgezet op de strooklijnen die hij een paar meter voor je vindt. Hij tekent alleen als het klopt: niet als de camera het dashboard ziet, niet bij zwakke GPS.',
    ar_c1: 'Laagstaande zon, auto voor je', ar_c2: 'Rechtsaf over 300 m', ar_c3: '20 m, de pijl groeit', ar_c4: 'Rechtdoor, in de regen', ar_c5: 'Richting de afrit', ar_c6: 'Spookrijden: meteen rood',
    fu_h: 'Rijdt door als GPS stopt.',
    fu_p: 'In een tunnel nemen de gyroscoop en versnellingsmeter het over, zoals de ingebouwde navigatie van een auto. Drivr leert tijdens de rit hoe je telefoon in de houder zit, dus elke houder werkt.',
    fu_tunnel: 'Tunnel 2,5 km · 45 s file',
    fu_s1: 'gemiddelde positiefout, tunnel van 2,5 km met 45 s file', fu_s2: '25 s zonder GPS door een bocht, zonder route', fu_s3: 'rommelige rit door de stad, geen sprongen',
    fu_src: 'Gemeten op gesimuleerde ritten in de testsuite van de app.',
    vo_p: 'Handen aan het stuur. Spraak wordt op je telefoon herkend en nergens heen gestuurd. In het Engels, Nederlands, Duits, Frans en Spaans, in de taal waarin Drivr staat.',
    ex_h: 'De rest van de rit, geregeld.',
    ex_round: 'Na zonsondergang wordt de kaart vanzelf donker. Linksaf bij het Rijksmuseum.',
    ex_cam: 'Flitsers en trajectcontroles', ex_cam_p: 'Uit OpenStreetMap, met je gemiddelde over het traject.',
    ex_fuel: 'Tanken langs de route', ex_fuel_p: 'Op rijvolgorde, met één tik als tussenstop.',
    ex_music: 'Je muziek, één regel', ex_music_p: 'Spotify of elke andere speler, zonder de kaart te verlaten.',
    ex_border: 'Grenscontroles naar Duitsland', ex_border_p: 'Uit de feed van Autobahn GmbH, met een weg eromheen.',
    ex_turns: 'Een afslagenlijst als bewegwijzering', ex_turns_p: 'Schildjes, bestemmingen en “gebruik strook 4 & 5 van 5”.',
    ex_lang: 'Vijf talen', ex_lang_p: 'Menu’s, balken en de gesproken stem volgen je telefoon.',
    op_h: 'Alleen gebouwd uit open onderdelen.',
    op_p: 'Geen betaalde diensten en geen API-sleutels, dus geen account om aan te maken en niets om op in te loggen. De broncode staat op GitHub.',
    op_src: 'Bekijk de broncode',
    op_r1: 'Kaartweergave', op_r2: 'Routes, strookadvies', op_r3: 'Turn-by-turn', op_r4: 'Kaartdata, plekken, flitsers', op_r5: 'Vector tiles', op_r6: 'Live verkeer (NL)', op_r7: 'Zoeken', op_r8: '“Hey Drivr”, op de telefoon',
    op_free: 'gratis', op_open: 'open data',
    ar_done: 'Je bent aangekomen.',
    in_1: 'Open de gedownloade <code>drivr.apk</code> op je telefoon.',
    in_2: 'Sta je browser toe apps te installeren als Android daarom vraagt.',
    in_3: 'Werkt op Android 8.0 of nieuwer. Updates via dezelfde link.',
    ft_r: 'Routes', ft_t: 'Tiles', ft_tr: 'Verkeer',
    ft_film: 'De clips zijn gerenderd met de eigen kaartstijl, lagen en schermen van de app op een echte Valhalla-route; de rit en de file zijn gesimuleerd.',
    odo_arr: 'AANKOMST', close: 'Sluiten'
  };
  const EN = {};
  $$('[data-i18n]').forEach(el => { EN[el.dataset.i18n] = el.innerHTML; });
  $$('[data-i18n-aria]').forEach(el => { EN[el.dataset.i18nAria] = el.getAttribute('aria-label'); });

  const SAY = {
    en: ['when do I arrive?', 'avoid tolls', 'any traffic?', 'take me home', 'find fuel'],
    nl: ['hoe laat ben ik er?', 'vermijd tol', 'is er file?', 'naar huis', 'tankstation'],
    de: ['wann bin ich da?', 'Maut vermeiden', 'gibt es Stau?', 'nach Hause'],
    fr: ['à quelle heure j’arrive ?', 'éviter les péages', 'il y a des bouchons ?'],
    es: ['¿a qué hora llego?', 'evitar peajes', '¿hay tráfico?', 'llévame a casa']
  };

  let lang = 'en';
  const dec = v => lang === 'nl' ? String(v).replace('.', ',') : String(v);
  function setLang(l) {
    lang = l;
    document.documentElement.lang = l;
    const dict = l === 'nl' ? NL : EN;
    $$('[data-i18n]').forEach(el => { const v = dict[el.dataset.i18n]; if (v != null) el.innerHTML = v; });
    $$('[data-i18n-aria]').forEach(el => { const v = dict[el.dataset.i18nAria]; if (v != null) el.setAttribute('aria-label', v); });
    $$('.lang button').forEach(b => b.setAttribute('aria-pressed', String(b.dataset.lang === l)));
    $$('.stat .big span').forEach(el => {
      if (!el.dataset.en) el.dataset.en = el.textContent;
      el.textContent = l === 'nl' ? el.dataset.en.replace(/(\d)\.(\d)/g, '$1,$2') : el.dataset.en;
    });
    try { localStorage.setItem('drivr-lang', l); } catch (e) {}
    if (typeof langVideos === 'function') langVideos();
    onScroll(true);
  }
  $$('.lang button').forEach(b => b.addEventListener('click', () => setLang(b.dataset.lang)));

  /* ---------- reveal ---------- */
  const io = new IntersectionObserver(es => es.forEach(e => {
    if (e.isIntersecting) { e.target.classList.add('in'); io.unobserve(e.target); }
  }), { rootMargin: '0px 0px -8% 0px', threshold: .12 });
  $$('.rv, .arrive').forEach(el => io.observe(el));

  /* ---------- videos: load near view, play only in view ---------- */
  // Clips with the app's banners come in English and Dutch (data-src-nl / data-poster-nl).
  const vids = $$('video.lazyvid');
  const vidSrc = v => (lang === 'nl' && v.dataset.srcNl) || v.dataset.src;
  const vio = new IntersectionObserver(es => es.forEach(e => {
    const v = e.target;
    v.inView = e.isIntersecting;
    if (e.isIntersecting) {
      if (!v.getAttribute('src') && v.dataset.src) { v.src = vidSrc(v); }
      if (!reduced) v.play().catch(() => {});
    } else if (!v.paused) v.pause();
  }), { rootMargin: '200px 0px' });
  vids.forEach(v => { if (!v.dataset.posterEn) v.dataset.posterEn = v.getAttribute('poster') || ''; vio.observe(v); });
  function langVideos() {
    vids.forEach(v => {
      if (!v.dataset.srcNl) return;
      v.poster = (lang === 'nl' && v.dataset.posterNl) || v.dataset.posterEn;
      const want = vidSrc(v);
      if (v.getAttribute('src') && v.getAttribute('src') !== want) {
        v.src = want;
        if (v.inView && !reduced) v.play().catch(() => {});
      }
    });
  }

  /* ---------- film ---------- */
  const film = $('#film'), filmV = $('#filmVideo');
  $$('[data-film]').forEach(b => b.addEventListener('click', () => {
    const s = filmV.querySelector('source');
    if (!s.src) { s.src = s.dataset.src; filmV.load(); }
    // Captions in the page's language.
    [...filmV.textTracks].forEach(t => { t.mode = t.language === lang ? 'showing' : 'disabled'; });
    film.showModal(); filmV.play().catch(() => {});
  }));
  film.addEventListener('close', () => filmV.pause());
  film.addEventListener('click', e => { if (e.target === film) film.close(); });

  /* ---------- lanes simulator ---------- */
  const lanesSec = $('#lanes');
  const car = $('#simCar'), carpet = $('#simCarpet'), ramp = $('#simRamp'), dash = $('#simDash');
  const dist = $('#simDist'), hint = $('#simHint'), lanesEl = $$('#simLanes span'), steps = $$('.steps li');
  const speedEl = $('#simSpeed'), prog = $('#simProg');
  const LANE = [68, 124, 180, 236, 292];
  function laneX(l) { const i = Math.min(3, Math.floor(l)); return lerp(LANE[i], LANE[i + 1] || LANE[4], ease(clamp(l - i))); }
  function fmtDist(m) {
    if (m >= 1000) return dec((Math.round(m / 100) / 10).toFixed(1)) + ' km';
    if (m <= 0) return '0 m';
    return (m > 300 ? Math.round(m / 50) * 50 : Math.round(m / 10) * 10) + ' m';
  }
  function renderSim(p) {
    const l = clamp((p - .1) / .55) * 4;
    const cx = laneX(l), cy = 470;
    car.setAttribute('transform', `translate(${cx.toFixed(1)} ${cy})`);
    dash.setAttribute('stroke-dashoffset', (-p * 2200).toFixed(1));
    const ry = lerp(-430, 40, ease(clamp((p - .35) / .6)));
    ramp.setAttribute('transform', `translate(0 ${ry.toFixed(1)})`);
    const sy = 330 + ry, top = Math.min(cy - 150, sy);
    let d = `M${cx.toFixed(1)} ${cy} C${cx.toFixed(1)} ${cy - 90} 292 ${cy - 90} 292 ${top.toFixed(1)}`;
    if (sy < cy - 150) d += ` L292 ${sy.toFixed(1)}`;
    d += ` C292 ${(250 + ry).toFixed(1)} 330 ${(190 + ry).toFixed(1)} 430 ${(120 + ry).toFixed(1)}`;
    carpet.setAttribute('d', d);
    const m = Math.round(1500 * (1 - clamp(p / .97)));
    dist.textContent = fmtDist(m);
    const cur = Math.round(l);
    lanesEl.forEach((s, i) => s.classList.toggle('cur', i === cur));
    const left = 4 - cur;
    if (left > 0) {
      hint.classList.remove('ok');
      hint.textContent = lang === 'nl' ? `Nu naar rechts · tot ${left} ${left === 1 ? 'strook' : 'stroken'}` : `Move right now · up to ${left} lane${left === 1 ? '' : 's'}`;
    } else {
      hint.classList.add('ok');
      hint.textContent = lang === 'nl' ? 'Je zit goed · rechter strook' : 'You’re in the right lane';
    }
    speedEl.textContent = Math.round(lerp(103, 74, ease(clamp((p - .6) / .4))));
    const si = p < .3 ? 0 : p < .6 ? 1 : p < .9 ? 2 : 3;
    steps.forEach((s, i) => s.classList.toggle('on', i === si));
    prog.style.transform = `scaleX(${p.toFixed(4)})`;
  }

  /* ---------- AR rail (desktop: scroll-driven horizontal) ---------- */
  const rail = $('#arRail'), track = $('#arTrack');
  let railRange = 0;
  function sizeRail() {
    if (mobile() || reduced) { rail.classList.remove('pinned'); rail.style.height = ''; track.style.transform = ''; railRange = 0; return; }
    rail.classList.add('pinned');
    railRange = Math.max(0, track.scrollWidth - innerWidth);
    rail.style.height = (innerHeight + railRange) + 'px';
  }

  /* ---------- odometer ---------- */
  const odo = $('#odo'), odoKm = $('#odoKm'), odoPlace = $('#odoPlace'), odoBar = $('#odoBar');
  const marks = $$('[data-km]');
  const junction = $('.junction-media video');
  const nav = $('#nav');

  let ticking = false;
  function onScroll(force) {
    if (ticking && !force) return;
    ticking = true;
    requestAnimationFrame(() => {
      ticking = false;
      const y = scrollY, vh = innerHeight, probe = y + vh * .5;
      nav.classList.toggle('solid', y > 40);

      // km by interpolating between section tops
      let km = 0, place = marks[0].dataset.place;
      for (let i = 0; i < marks.length; i++) {
        const top = marks[i].offsetTop, k = +marks[i].dataset.km;
        if (probe >= top) {
          place = marks[i].dataset.place;
          const next = marks[i + 1];
          km = next ? lerp(k, +next.dataset.km, clamp((probe - top) / (next.offsetTop - top))) : k;
        }
      }
      const rest = Math.max(0, TRIP_KM - km);
      const min = Math.round(rest / TRIP_KM * TRIP_MIN);
      odoKm.textContent = `${dec(rest < 10 ? rest.toFixed(1) : Math.round(rest))} km · ${min} min`;
      odoPlace.textContent = place;
      odoBar.style.transform = `scaleX(${(km / TRIP_KM).toFixed(4)})`;
      const endTop = $('#download').offsetTop;
      odo.classList.toggle('show', y > vh * .6 && probe < endTop + 80);

      // lanes
      const ls = lanesSec.offsetTop, lh = lanesSec.offsetHeight - vh;
      renderSim(clamp((y - ls) / lh));

      // AR rail
      if (railRange) {
        const rt = rail.getBoundingClientRect().top + y;
        const p = clamp((y - rt) / railRange);
        track.style.transform = `translate3d(${(-p * railRange).toFixed(1)}px,0,0)`;
      }

      // junction slow zoom
      if (junction && !reduced) {
        const jr = junction.parentElement.getBoundingClientRect();
        const jp = clamp(1 - jr.bottom / (vh + jr.height));
        junction.style.setProperty('--js', (1.14 - jp * .14).toFixed(4));
      }
    });
  }

  /* ---------- tunnel animation ---------- */
  const tunnel = $('#tunnel'), ghost = $('#ghost'), fused = $('#fused'), sig = $('#signalTxt');
  let tunnelOn = false, t0 = 0;
  const tio = new IntersectionObserver(es => es.forEach(e => {
    tunnelOn = e.isIntersecting;
    if (tunnelOn) { t0 = performance.now(); requestAnimationFrame(tunnelFrame); }
  }), { threshold: .2 });
  tio.observe(tunnel);
  // true position over a 9 s loop: drive in, queue (stand still) in the middle, drive out
  function truePos(t) {
    if (t < 3.2) return lerp(30, 300, t / 3.2);
    if (t < 4.2) return lerp(300, 330, ease((t - 3.2) / 1));
    if (t < 5.4) return 330;                       // queue
    if (t < 6.4) return lerp(330, 360, ease((t - 5.4) / 1));
    return lerp(360, 610, (t - 6.4) / 2.6);
  }
  let lastGps = 30;
  function tunnelFrame(now) {
    if (!tunnelOn) return;
    const t = ((now - t0) / 1000) % 9;
    const x = truePos(t);
    const inT = x > 172 && x < 468;
    if (!inT) lastGps = x + Math.sin(now / 90) * 3;
    fused.setAttribute('transform', `translate(${x.toFixed(1)} 140)`);
    ghost.setAttribute('transform', `translate(${lastGps.toFixed(1)} 128)`);
    ghost.style.opacity = inT ? .55 : 1;
    sig.textContent = inT ? (lang === 'nl' ? 'GPS weg · gyro + versnelling' : 'GPS lost · gyro + accelerometer') : 'GPS ●●●●';
    sig.style.fill = inT ? '#F5C04A' : '';
    requestAnimationFrame(tunnelFrame);
  }
  if (reduced) { fused.setAttribute('transform', 'translate(330 140)'); ghost.setAttribute('transform', 'translate(180 128)'); }

  /* ---------- voice typewriter ---------- */
  const sayEl = $('#sayText'), langLis = $$('#langs li'), vImgs = $$('#voiceStack img');
  const order = ['en', 'nl', 'de', 'fr', 'es'];
  let vi = 0, vOn = false, vTimer;
  function showVoiceLang(l) {
    langLis.forEach(li => li.classList.toggle('on', li.dataset.l === l));
    vImgs.forEach(im => im.classList.toggle('on', im.dataset.l === l));
  }
  async function type(text) {
    for (let i = sayEl.textContent.length; i >= 0; i--) { sayEl.textContent = sayEl.textContent.slice(0, i); await wait(18); }
    for (let i = 1; i <= text.length; i++) { sayEl.textContent = text.slice(0, i); await wait(38 + Math.random() * 40); }
  }
  const wait = ms => new Promise(r => (vTimer = setTimeout(r, ms)));
  let running = false;
  async function voiceLoop() {
    if (running) return; running = true;
    while (vOn) {
      const l = order[vi % order.length];
      const list = SAY[l];
      showVoiceLang(l);
      await type(list[Math.floor(vi / order.length) % list.length]);
      await wait(1900);
      vi++;
    }
    running = false;
  }
  if (!reduced) new IntersectionObserver(es => es.forEach(e => { vOn = e.isIntersecting; if (vOn) voiceLoop(); }), { threshold: .3 }).observe($('#voice'));
  else showVoiceLang('en');

  /* ---------- language tile cycle ---------- */
  const lc = $$('#langCycle img'); let li = 0;
  if (!reduced) setInterval(() => { if (document.hidden) return; lc[li].classList.remove('on'); li = (li + 1) % lc.length; lc[li].classList.add('on'); }, 2200);

  /* ---------- arrival route length ---------- */
  const tp = $('#tripPath'); if (tp) tp.style.setProperty('--len', Math.ceil(tp.getTotalLength()));

  /* ---------- init ---------- */
  addEventListener('scroll', () => onScroll(), { passive: true });
  addEventListener('resize', () => { sizeRail(); onScroll(true); });
  addEventListener('load', () => { sizeRail(); onScroll(true); });
  sizeRail();
  let saved = null; try { saved = localStorage.getItem('drivr-lang'); } catch (e) {}
  setLang(saved || ((navigator.language || '').toLowerCase().startsWith('nl') ? 'nl' : 'en'));
})();
