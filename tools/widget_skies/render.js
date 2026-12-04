// Renders tools/widget_skies/out/*.svg to PNG at 2.5x (1175x630), enough for the widget at its largest.
const {chromium} = require('playwright');
const fs = require('fs'), path = require('path');
(async () => {
  const out = path.join(__dirname, 'out');
  const b = await chromium.launch();
  const p = await b.newPage({deviceScaleFactor: 2.5, viewport: {width: 470, height: 252}});
  for (const f of fs.readdirSync(out).filter(f => f.endsWith('.svg'))) {
    await p.setContent(`<html><body style="margin:0">${fs.readFileSync(path.join(out, f), 'utf8')}</body></html>`);
    await p.screenshot({path: path.join(out, f.replace('.svg', '.png')), clip: {x: 0, y: 0, width: 470, height: 252}});
  }
  await b.close();
})();
