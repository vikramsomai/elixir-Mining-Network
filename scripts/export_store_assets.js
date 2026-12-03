const puppeteer = require('./node_modules/puppeteer');
const fs = require('fs');
const path = require('path');

const htmlFile = path.resolve(__dirname, '..', 'Lynx Network - Google Play Store Graphics.html');
const outDir = path.resolve(__dirname, '..', 'store_assets');
fs.mkdirSync(outDir, { recursive: true });

(async () => {
  const fileUrl = 'file:///' + htmlFile.replace(/\\/g, '/');
  const browser = await puppeteer.launch({
    headless: 'new',
    args: ['--no-sandbox', '--disable-setuid-sandbox']
  });

  const page = await browser.newPage();

  // ---- 1. App Icon (exact 512 x 512) ----
  console.log('Exporting App Icon (512x512)...');
  await page.setViewport({ width: 512, height: 512, deviceScaleFactor: 1 });
  await page.goto(fileUrl, { waitUntil: 'networkidle0' });
  await page.evaluate(() => {
    const el = document.getElementById('app-icon');
    el.style.margin = '0';
    el.style.border = 'none';
    el.style.boxShadow = 'none';
    el.style.width = '512px';
    el.style.height = '512px';
    document.body.style.margin = '0';
    document.body.style.padding = '0';
    document.body.style.overflow = 'hidden';
    document.body.innerHTML = '';
    document.body.appendChild(el);
  });
  await page.screenshot({
    path: path.join(outDir, 'icon-512x512.png'),
    omitBackground: false
  });
  console.log('✓ Exported icon-512x512.png');

  // ---- 2. Feature Graphic (exact 1024 x 500) ----
  console.log('Exporting Feature Graphic (1024x500)...');
  await page.setViewport({ width: 1024, height: 500, deviceScaleFactor: 1 });
  await page.goto(fileUrl, { waitUntil: 'networkidle0' });
  await page.evaluate(() => {
    const el = document.querySelector('.feature-container');
    el.style.margin = '0';
    el.style.border = 'none';
    el.style.boxShadow = 'none';
    el.style.maxWidth = '1024px';
    el.style.width = '1024px';
    el.style.height = '500px';
    document.body.style.margin = '0';
    document.body.style.padding = '0';
    document.body.style.overflow = 'hidden';
    document.body.innerHTML = '';
    document.body.appendChild(el);
  });
  await page.screenshot({
    path: path.join(outDir, 'feature-graphic-1024x500.png'),
    omitBackground: false
  });
  console.log('✓ Exported feature-graphic-1024x500.png');

  // ---- 3. Screenshots (exact 1080 x 1920 each via 3x deviceScaleFactor) ----
  console.log('Exporting 5 Play Store Screenshots (1080x1920)...');
  for (let i = 0; i < 5; i++) {
    await page.setViewport({ width: 360, height: 640, deviceScaleFactor: 3 });
    await page.goto(fileUrl, { waitUntil: 'networkidle0' });
    await page.evaluate((idx) => {
      const el = document.querySelectorAll('.ss-container')[idx];
      el.style.borderRadius = '0';
      el.style.border = 'none';
      el.style.boxShadow = 'none';
      el.style.margin = '0';
      el.style.width = '360px';
      el.style.height = '640px';
      document.body.style.margin = '0';
      document.body.style.padding = '0';
      document.body.style.overflow = 'hidden';
      document.body.innerHTML = '';
      document.body.appendChild(el);
    }, i);

    const outPath = path.join(outDir, `screenshot-${i + 1}.png`);
    await page.screenshot({
      path: outPath,
      omitBackground: false
    });
    console.log(`✓ Exported screenshot-${i + 1}.png (1080x1920)`);
  }

  await browser.close();
  console.log('\nAll Google Play Store assets exported successfully.');
})();
