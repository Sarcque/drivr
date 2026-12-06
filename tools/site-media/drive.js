// Renders one shot of the Utrecht → Amsterdam drive to an MP4.
// usage: node drive.js '<json shot>'   (with render.html served on http://localhost:8765, see README.md)
const { chromium } = require('playwright-core');
const { spawn } = require('child_process');
const fs = require('fs');
const path = require('path');

const shot = JSON.parse(process.argv[2]);
const FPS = shot.fps || 30;

function speedModel(info, jam) {
  const steps = info.steps;
  const mw = steps.map(st => st.distance / Math.max(1, st.duration) * 3.6 > 60);
  const base = steps.map((st, i) => mw[i] ? 100 : Math.max(22, Math.min(46, st.distance / Math.max(1, st.duration) * 3.6 * 1.4)));
  const turnV = (i) => { // speed through the maneuver at the start of step i
    const st = steps[i]; if (!st) return 0;
    if (st.type == 'arrive') return 0;
    if (mw[i] && mw[i - 1]) return 90;
    if (st.type == 'fork' || /slight/.test(st.modifier || '')) return 40;
    if (st.type == 'continue' || st.type == 'new name') return 30;
    return 18;
  };
  const a = 1.1; // m/s²
  return (s) => {
    let i = 0; while (i + 1 < steps.length && steps[i + 1].startM <= s) i++;
    const st = steps[i];
    let v = base[i] / 3.6;
    const vIn = i == 0 ? 0 : turnV(i) / 3.6, vOut = turnV(i + 1) / 3.6;
    const endM = steps[i + 1] ? steps[i + 1].startM : info.totalM;
    v = Math.min(v, Math.sqrt(vIn * vIn + 2 * a * Math.max(0, s - st.startM)) + (i == 0 ? 1.5 : 0));
    v = Math.min(v, Math.sqrt(vOut * vOut + 2 * a * Math.max(0, endM - s)));
    if (jam) {
      if (s >= jam.fromM && s <= jam.toM) v = Math.min(v, (16 + 6 * Math.sin(s / 90)) / 3.6);
      else if (s < jam.fromM) v = Math.min(v, Math.sqrt(Math.pow(16 / 3.6, 2) + 2 * 0.9 * (jam.fromM - s)));
    }
    return { kmh: v * 3.6, limit: mw[i] || (st.type == 'on ramp') ? 100 : 50 };
  };
}

(async () => {
  const browser = await chromium.launch({ args: ['--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist'] });
  const page = await browser.newPage({ viewport: { width: 904, height: 508 }, deviceScaleFactor: 1280 / 904 });
  page.on('pageerror', e => console.log('pageerror:', e.message));
  await page.goto('http://localhost:8765/render.html');
  const route = JSON.parse(fs.readFileSync(path.join(__dirname, `route-utrecht-amsterdam.${shot.lang == 'nl' ? 'nl' : 'en'}.json`)));
  const info = await page.evaluate(c => window.setup(c), { route, lang: shot.lang, ui: shot.ui, night: !!shot.night, startClock: [10, 12], jam: shot.jam || null });
  const model = speedModel(info, shot.jam);
  const ff = spawn('ffmpeg', ['-y', '-loglevel', 'error', '-f', 'image2pipe', '-framerate', String(FPS), '-c:v', 'mjpeg', '-i', '-',
    '-c:v', 'libx264', '-preset', 'slow', '-crf', String(shot.crf || 24), '-vf', 'scale=1280:720', '-pix_fmt', 'yuv420p', '-movflags', '+faststart', '-an', shot.out], { stdio: ['pipe', 'inherit', 'inherit'] });
  let s = shot.s0, t = 0;
  const frames = Math.round(shot.dur * FPS);
  // Warm-up: run the easing for a second of drive time before the first frame, so zoom/bearing are settled.
  for (let w = 0; w < 3; w++) { const m = model(s); await page.evaluate(f => window.frame(f), { s, kmh: m.kmh, dt: 0.5, snap: w == 0, limit: m.limit, overview: shot.overview }); }
  const t0 = Date.now();
  for (let n = 0; n < frames; n++) {
    const m = model(s);
    const k = typeof shot.k == 'number' ? shot.k : 1;
    await page.evaluate(f => window.frame(f), { s, kmh: m.kmh, dt: Math.min(1, k) / FPS * (shot.ease || 1), t: t, limit: m.limit, overview: shot.overview });
    const buf = await page.screenshot({ type: 'jpeg', quality: 92 });
    if (!ff.stdin.write(buf)) await new Promise(r => ff.stdin.once('drain', r));
    s += m.kmh / 3.6 * k / FPS; t += 1 / FPS;
    if (shot.still && n == 0 && shot.posterOut) fs.writeFileSync(shot.posterOut, buf);
    if (n == Math.round(frames * (shot.posterAt ?? 0.4)) && shot.posterOut) fs.writeFileSync(shot.posterOut, buf);
    if (n % 60 == 0) console.log(shot.out, n, '/', frames, 's=', Math.round(s), Math.round(m.kmh) + 'km/h', ((Date.now() - t0) / (n + 1)).toFixed(0) + 'ms/f');
  }
  ff.stdin.end();
  await new Promise(r => ff.on('close', r));
  console.log('done', shot.out, 'end s=', Math.round(s));
  await browser.close();
})();
