const puppeteer = require('./node_modules/puppeteer');
const path = require('path');
const fs = require('fs');

(async () => {
  const browser = await puppeteer.launch({ headless: 'new', args: ['--no-sandbox'] });
  const page = await browser.newPage();
  await page.setViewport({ width: 1280, height: 800, deviceScaleFactor: 3 });
  const htmlPath = path.resolve(__dirname, '..', 'store_assets', 'logo_swiss_designs.html');
  await page.goto('file:///' + htmlPath.replace(/\\/g, '/'), { waitUntil: 'networkidle0' });

  const targets = [
    { selector: '#sample-a .icon-stage', file: 'concept_a_swiss_hex.png' },
    { selector: '#sample-b .icon-stage', file: 'concept_b_monomark.png' },
    { selector: '#sample-c .icon-stage', file: 'concept_c_origami.png' },
    { selector: '#sample-d .icon-stage', file: 'concept_d_token_coin.png' }
  ];

  const artifactDir = 'C:/Users/vikram somai/.gemini/antigravity/brain/282031c9-3812-4988-b3af-b5cdc4431da1';
  const outDir = path.resolve(__dirname, '..', 'store_assets');

  for (const t of targets) {
    const el = await page.$(t.selector);
    if (el) {
      await el.screenshot({ path: path.join(outDir, t.file) });
      await el.screenshot({ path: path.join(artifactDir, t.file) });
      console.log('✓ Exported ' + t.file);
    }
  }
  await browser.close();
})();
