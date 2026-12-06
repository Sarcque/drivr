const { chromium } = require('playwright-core');
const fs = require('fs');
const path = require('path');
(async () => {
  const browser = await chromium.launch({ args: ['--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist'] });
  for (const lang of ['nl', 'de', 'fr', 'es']) {
    const page = await browser.newPage({ viewport: { width: 404, height: 900 }, deviceScaleFactor: 449 / 404 });
    await page.goto('http://localhost:8765/render.html');
    const route = JSON.parse(fs.readFileSync(path.join(__dirname, `route-utrecht-amsterdam.${lang == 'nl' ? 'nl' : 'en'}.json`)));
    await page.evaluate(c => window.setup(c), { route, lang, ui: 'portrait', startClock: [10, 12] });
    for (let w = 0; w < 4; w++) await page.evaluate(f => window.frame(f), { s: 34040 + w * 3, kmh: 96, dt: 0.5, snap: w == 0, limit: 100 });
    await page.screenshot({ path: `out/lang-${lang}.png` });
    await page.close();
  }
  await browser.close();
})();
