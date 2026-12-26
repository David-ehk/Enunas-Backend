// Prints the terms and the withdrawal instruction for the order mail. Run again after every change of these pages.
const { chromium } = require(process.env.PLAYWRIGHT || 'C:/dev/enunas/node_modules/@playwright/test')
const [base, out] = process.argv.slice(2)
const pages = { '/agbs': 'AGB-Enunas.pdf', '/widerrufsbelehrung': 'Widerrufsbelehrung-Enunas.pdf' }
;(async () => {
  const browser = await chromium.launch({ channel: 'chrome' })
  for (const [path, file] of Object.entries(pages)) {
    const page = await browser.newPage()
    const response = await page.goto(base + path, { waitUntil: 'networkidle' })
    if (!response.ok()) throw new Error(path + ' answers ' + response.status())
    await page.evaluate(async () => {
      await document.fonts.ready
      // Hidden, not removed: React would put a removed menu back. A fixed menu is printed on every page.
      document.querySelectorAll('body *').forEach(e => {
        if (e.matches('header, footer, nav, nextjs-portal') || getComputedStyle(e).position === 'fixed') e.style.setProperty('display', 'none', 'important')
      })
      // Otherwise the PDF links to localhost.
      document.querySelectorAll('a[href^="/"]').forEach(a => { a.href = 'https://www.enunas.com' + a.getAttribute('href') })
    })
    await page.pdf({ path: out + '/' + file, format: 'A4', margin: { top: '15mm', bottom: '15mm', left: '12mm', right: '12mm' } })
  }
  await browser.close()
})()
