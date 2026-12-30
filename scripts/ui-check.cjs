#!/usr/bin/env node
'use strict'

/**
 * Headless browser checks for the zero-build workbench.
 *
 * Offline (default): serves ./site over a local static HTTP server and exercises
 * the full GitHub Pages demo engine at desktop and mobile viewports.
 * Live (--live): targets a running local stack (default http://127.0.0.1:8180/)
 * and exercises the same critical paths against the real gateway APIs.
 */

const assert = require('node:assert/strict')
const fs = require('node:fs')
const http = require('node:http')
const path = require('node:path')

const ROOT = path.resolve(__dirname, '..')
const SITE = path.join(ROOT, 'site')
const SHOTS = path.join(ROOT, '.runtime', 'ui-check')
const PUPPETEER_PATH = process.env.PUPPETEER_CORE || 'puppeteer-core'
const CHROME_PATH =
  process.env.CHROME_PATH ||
  (process.platform === 'win32'
    ? 'C:/Program Files/Google/Chrome/Application/chrome.exe'
    : process.platform === 'darwin'
      ? '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome'
      : '/usr/bin/google-chrome')
let puppeteer
try {
  puppeteer = require(PUPPETEER_PATH)
} catch (err) {
  console.error(
    '无法加载 puppeteer-core：请设置 PUPPETEER_CORE 指向本地 puppeteer-core 目录，或在仓库外安装后重试。'
  )
  process.exit(1)
}

const args = process.argv.slice(2)
const LIVE = args.includes('--live')
const ARG_URL = (() => {
  const i = args.indexOf('--url')
  return i >= 0 ? args[i + 1] : process.env.UI_URL || ''
})()
const DESKTOP = { width: 1440, height: 960 }
const MOBILE = { width: 390, height: 844, isMobile: true, hasTouch: true }

const MIME = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'application/javascript; charset=utf-8',
  '.mjs': 'application/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.ico': 'image/x-icon',
  '.txt': 'text/plain; charset=utf-8',
  '.pdf': 'application/pdf',
}

function startStaticServer() {
  const server = http.createServer((req, res) => {
    try {
      const rawUrl = (req.url || '/').split('?')[0]
      let rel = decodeURIComponent(rawUrl)
      if (rel === '/' || rel === '') rel = '/index.html'
      const target = path.resolve(SITE, '.' + rel)
      if (!target.startsWith(SITE)) {
        res.writeHead(403)
        res.end('forbidden')
        return
      }
      if (!fs.existsSync(target) || fs.statSync(target).isDirectory()) {
        res.writeHead(404, { 'content-type': 'text/plain; charset=utf-8' })
        res.end('not found')
        return
      }
      const ext = path.extname(target).toLowerCase()
      res.writeHead(200, {
        'content-type': MIME[ext] || 'application/octet-stream',
        'cache-control': 'no-store',
      })
      fs.createReadStream(target).pipe(res)
    } catch (err) {
      res.writeHead(500)
      res.end(String(err))
    }
  })
  return new Promise((resolve) => {
    server.listen(0, '127.0.0.1', () => {
      const { port } = server.address()
      resolve({ server, url: `http://127.0.0.1:${port}/` })
    })
  })
}

const expectedNetworkNoise = []

function attachErrorWatch(page, errors) {
  page.on('pageerror', (err) => errors.push(`pageerror: ${err.message}`))
  page.on('console', (msg) => {
    if (msg.type() !== 'error') return
    const message = msg.text()
    if (
      LIVE &&
      /Failed to load resource: the server responded with a status of (400|403|409|422)\b/.test(
        message
      )
    ) {
      // Intentional negative-path API checks (400 validation, 403 admin token,
      // 409 idempotency/state conflict, 422 underwriting mismatch) are logged
      // by Chrome as failed network resources; they are expected in live mode.
      expectedNetworkNoise.push(message)
      return
    }
    errors.push(`console: ${message}`)
  })
  page.on('requestfailed', (req) => {
    const failure = req.failure()
    errors.push(`requestfailed: ${req.url()} ${failure ? failure.errorText : ''}`)
  })
}

const text = (page, selector) =>
  page.$eval(selector, (node) => (node.innerText || node.textContent || '').trim())

const exists = async (page, selector) => (await page.$(selector)) !== null

async function waitText(page, selector, pattern, timeout = 30000) {
  await page.waitForFunction(
    (sel, source, flags) => {
      const node = document.querySelector(sel)
      if (!node) return false
      const value = node.innerText || node.textContent || ''
      return new RegExp(source, flags).test(value)
    },
    { timeout },
    selector,
    pattern.source,
    pattern.flags
  )
}

async function waitFor(page, fn, timeout = 30000, ...args) {
  await page.waitForFunction(fn, { timeout }, ...args)
}

async function click(page, selector, timeout = 15000) {
  await page.waitForSelector(selector, { visible: true, timeout })
  await page.click(selector)
}

async function setValue(page, selector, value) {
  await page.waitForSelector(selector, { timeout: 15000 })
  await page.$eval(
    selector,
    (node, next) => {
      const proto =
        node.tagName === 'SELECT'
          ? window.HTMLSelectElement.prototype
          : node.tagName === 'TEXTAREA'
            ? window.HTMLTextAreaElement.prototype
            : window.HTMLInputElement.prototype
      const setter = Object.getOwnPropertyDescriptor(proto, 'value').set
      setter.call(node, String(next))
      node.dispatchEvent(new Event('input', { bubbles: true }))
      node.dispatchEvent(new Event('change', { bubbles: true }))
    },
    value
  )
}

async function typeAndSend(page, textValue) {
  await setValue(page, '#chat-input', textValue)
  await click(page, '#chat-send')
}

async function assistantCount(page) {
  return page.$$eval(
    '#chat-messages .bubble:not(.me):not(.pending)',
    (nodes) => nodes.length
  )
}

async function latestAssistantText(page) {
  return page.evaluate(() => {
    const bubbles = [
      ...document.querySelectorAll('#chat-messages .bubble:not(.me):not(.pending)'),
    ]
    return bubbles.length ? bubbles[bubbles.length - 1].innerText || '' : ''
  })
}

async function waitAssistantCount(page, expected, timeout = 60000) {
  await page.waitForFunction(
    (count) => {
      const ready =
        document.querySelectorAll('#chat-messages .bubble:not(.me):not(.pending)')
          .length >= count
      const input = document.querySelector('#chat-input')
      return ready && input && !input.disabled
    },
    { timeout },
    expected
  )
}

async function sendChat(page, message, timeout = 60000) {
  const before = await assistantCount(page)
  await typeAndSend(page, message)
  await waitAssistantCount(page, before + 1, timeout)
  return latestAssistantText(page)
}

async function clickChoice(page, label, timeout = 60000) {
  const before = await assistantCount(page)
  const clicked = await page.evaluate((wanted) => {
    const bubbles = [
      ...document.querySelectorAll('#chat-messages .bubble:not(.me):not(.pending)'),
    ]
    const last = bubbles[bubbles.length - 1]
    if (!last) return false
    const button = [...last.querySelectorAll('.slot-card .choice-btn')].find(
      (node) => (node.innerText || '').trim() === wanted
    )
    if (!button) return false
    button.click()
    return true
  }, label)
  assert.ok(clicked, `slot choice "${label}" should be clickable`)
  await waitAssistantCount(page, before + 1, timeout)
  return latestAssistantText(page)
}

async function lastBubbleInfo(page) {
  return page.evaluate(() => {
    const bubbles = [
      ...document.querySelectorAll('#chat-messages .bubble:not(.me):not(.pending)'),
    ]
    const last = bubbles[bubbles.length - 1]
    if (!last) return null
    const card = last.querySelector('.uw-card')
    const apply = card?.querySelector('[data-testid="apply-underwriting"]')
    return {
      text: last.innerText || '',
      route: last.querySelector('[data-testid="route-badge"]')?.dataset.intent || '',
      strategy: last.querySelector('[data-testid="strategy-badge"]')?.innerText || '',
      cache: last.querySelector('[data-testid="cache-badge"]')?.innerText || '',
      sources: [...last.querySelectorAll('.source-chip')].map((n) => n.dataset.source),
      slotCount: last.querySelectorAll('.slot-card').length,
      choices: [...last.querySelectorAll('.slot-card .choice-btn')].map((n) =>
        (n.innerText || '').trim()
      ),
      card: card
        ? {
            decision: card.dataset.decision || '',
            id: card.querySelector('.uw-id')?.innerText || '',
            applyExists: Boolean(apply),
            applyDisabled: apply ? apply.disabled : null,
          }
        : null,
      recCount: last.querySelectorAll('.rec-card').length,
    }
  })
}

async function noOverflow(page, label) {
  const result = await page.evaluate(() => {
    const width = window.innerWidth
    const scrollWidth = document.documentElement.scrollWidth
    const bodyWidth = document.body.scrollWidth
    return { width, scrollWidth, bodyWidth }
  })
  assert.ok(
    result.scrollWidth <= result.width + 1 && result.bodyWidth <= result.width + 1,
    `${label}: horizontal overflow ${JSON.stringify(result)}`
  )
}

async function shot(page, name, fullPage = true) {
  fs.mkdirSync(SHOTS, { recursive: true })
  await page.screenshot({ path: path.join(SHOTS, name), fullPage })
}

async function gotoView(page, view) {
  await page.click(`nav button[data-view="${view}"]`)
  await page.waitForFunction(
    (name) => {
      const section = document.querySelector(`#view-${name}`)
      return section && !section.hidden
    },
    { timeout: 15000 },
    view
  )
}

async function quoteForm(page, values) {
  if (
    values.gender !== undefined ||
    values.occupationClass !== undefined ||
    values.socialInsurance !== undefined
  ) {
    await page.evaluate(() => {
      const more = document.querySelector('#q-more-factors')
      if (more && !more.open) more.open = true
    })
  }
  const mapping = [
    ['age', '#q-age'],
    ['gender', '#q-gender'],
    ['occupationClass', '#q-occupation'],
    ['socialInsurance', '#q-social'],
    ['coveragePeriod', '#q-coverage'],
    ['paymentPeriod', '#q-payment'],
    ['amount', '#q-amount'],
  ]
  for (const [key, selector] of mapping) {
    if (values[key] === undefined) continue
    await setValue(page, selector, values[key])
  }
}

async function waitPremium(page, value, timeout = 20000) {
  await page.waitForFunction(
    (wanted) => {
      const node = document.querySelector('#q-premium')
      if (!node) return false
      return (node.innerText || '').replace(/,/g, '').trim().includes(wanted)
    },
    { timeout },
    value
  )
}

async function selectProduct(page, productId) {
  await click(page, `[data-product="${productId}"]`)
  await page.waitForFunction(
    (id) => document.querySelector(`[data-product="${id}"]`)?.classList.contains('selected'),
    { timeout: 15000 },
    productId
  )
}

async function selectPlan(page, planId) {
  await click(page, `[data-plan="${planId}"]`)
  await page.waitForFunction(
    (id) => document.querySelector(`[data-plan="${id}"]`)?.classList.contains('selected'),
    { timeout: 15000 },
    planId
  )
}

// ---------------------------------------------------------------------------
// Test slices
// ---------------------------------------------------------------------------

async function gotoQuoteStep(page, step) {
  await click(page, `[data-step-btn="${step}"]`)
  await page.waitForFunction(
    (target) => {
      const panel = document.querySelector(`#q-step-${target}`)
      return panel && !panel.hidden
    },
    { timeout: 15000 },
    step
  )
}

async function openBreakdown(page) {
  await page.evaluate(() => {
    const details = document.querySelector('#q-breakdown-details')
    if (details && !details.open) details.open = true
  })
}

async function gotoAdminTab(page, tab) {
  await click(page, `[data-admin-tab="${tab}"]`)
  await page.waitForFunction(
    (target) => {
      const panel = document.querySelector(`#admin-panel-${target}`)
      return panel && !panel.hidden
    },
    { timeout: 15000 },
    tab
  )
}

async function gotoReportTab(page, tab) {
  await click(page, `[data-report-tab="${tab}"]`)
  await page.waitForFunction(
    (target) => {
      const panel = document.querySelector(`#report-panel-${target}`)
      return panel && !panel.hidden
    },
    { timeout: 15000 },
    tab
  )
}

async function testQuoteDesktop(page) {
  console.log('· quote wizard: step 1 catalog, step 2 pricing & factors, step 3 confirm')
  await gotoView(page, 'quote')
  await page.waitForSelector('#q-step-1', { visible: true, timeout: 30000 })
  await page.waitForSelector('#q-premium', { timeout: 30000 })
  await waitPremium(page, '360.00')

  const navCount = await page.$$eval('nav button[data-view]', (nodes) => nodes.length)
  assert.equal(navCount, 4, 'expected four workbench views')
  const modeText = await text(page, '#mode')
  assert.match(modeText, /离线演示|本地联调/, 'mode badge should describe current engine')

  // Six kinds/products are switchable on Step 1, each with its own SVG hero banner.
  const productIds = ['harbor', 'peak', 'grove', 'breeze', 'tide', 'pine']
  for (const id of productIds) {
    await selectProduct(page, id)
    await page.waitForFunction(
      () => {
        const img = document.querySelector('#q-hero img')
        return img && img.complete && img.naturalWidth > 0
      },
      { timeout: 10000 }
    )
  }
  assert.equal(await page.$$eval('[data-product]', (nodes) => nodes.length), 6)
  await selectProduct(page, 'harbor')
  await page.waitForFunction(
    () => {
      const img = document.querySelector('#q-hero img')
      return img && img.complete && img.naturalWidth > 0
    },
    { timeout: 10000 }
  )

  // Plan comparison includes both plans.
  const compare = await text(page, '#q-compare')
  assert.match(compare, /基础版/)
  assert.match(compare, /尊享版/)
  assert.match(compare, /等待期/)
  assert.match(compare, /免赔额/)
  await noOverflow(page, 'desktop quote step 1')
  await shot(page, 'desktop-quote-step1.png')

  await selectPlan(page, 'harbor-plus')
  // Advance via the guided Step 1 footer button -> Step 2.
  await click(page, '#q-next-1')
  await page.waitForFunction(
    () => !document.querySelector('#q-step-2')?.hidden,
    { timeout: 15000 }
  )
  const moreStartsClosed = await page.$eval('#q-more-factors', (d) => !d.open)
  assert.equal(moreStartsClosed, true, 'secondary factors should start collapsed')
  await quoteForm(page, {
    age: 28,
    gender: 'MALE',
    occupationClass: '1',
    socialInsurance: 'true',
    coveragePeriod: '1',
    paymentPeriod: '1',
    amount: '300000',
  })
  await waitPremium(page, '504.00')

  // Switch back to harbor-basic via Step 1 to exercise worked examples.
  await gotoQuoteStep(page, 1)
  await selectPlan(page, 'harbor-basic')
  await click(page, '#q-next-1')
  await page.waitForFunction(
    () => !document.querySelector('#q-step-2')?.hidden,
    { timeout: 15000 }
  )
  await quoteForm(page, {
    age: 31,
    gender: 'MALE',
    occupationClass: '1',
    socialInsurance: 'true',
    amount: '300000',
  })
  await waitPremium(page, '540.00')
  // Actuarial breakdown starts collapsed by default.
  const startsClosed = await page.$eval('#q-breakdown-details', (d) => !d.open)
  assert.equal(startsClosed, true, 'breakdown accordion should start collapsed')
  await openBreakdown(page)
  const steps = await text(page, '#q-steps')
  assert.match(steps, /ProtectionPricingStrategy/)
  assert.match(steps, /PROTECTION/)
  assert.match(steps, /参数校验/)
  assert.match(steps, /因子明细/)
  assert.match(steps, /31-35/)
  const factorRows = await page.$$eval('#q-factors tbody tr', (rows) => rows.length)
  assert.equal(factorRows, 6, 'six factor dimensions should be listed')

  await quoteForm(page, {
    age: 28,
    gender: 'FEMALE',
    occupationClass: '2',
    socialInsurance: 'false',
    coveragePeriod: '1',
    paymentPeriod: '1',
    amount: '300000',
  })
  await waitPremium(page, '470.25')
  const resultText = await text(page, '#q-result')
  assert.match(resultText, /240,000\.00|240000\.00/, 'coverage benefit amount')
  assert.match(resultText, /180,000\.00|180000\.00/, 'coverages')

  // peak-basic worked example with 20/20 periods.
  await gotoQuoteStep(page, 1)
  await selectProduct(page, 'peak')
  await selectPlan(page, 'peak-basic')
  await gotoQuoteStep(page, 2)
  const peakPeriods = await page.$$eval('#q-coverage option', (options) =>
    options.map((o) => o.value)
  )
  assert.deepEqual(peakPeriods, ['10', '20', '30'])
  await quoteForm(page, {
    age: 40,
    gender: 'MALE',
    occupationClass: '2',
    socialInsurance: 'true',
    coveragePeriod: '20',
    paymentPeriod: '20',
    amount: '300000',
  })
  await waitPremium(page, '1454.52')
  await openBreakdown(page)
  assert.match(await text(page, '#q-factors'), /20 年/)

  // Invalid input returns a readable error and disables advancing.
  await quoteForm(page, { age: '60' })
  await waitText(page, '#q-error', /年龄/)
  assert.equal(
    await page.$eval('#q-next-2', (b) => b.disabled),
    true,
    'next step disabled while quote is invalid'
  )
  await quoteForm(page, { age: '40' })
  await waitPremium(page, '1454.52')

  // grove + breeze worked examples.
  await gotoQuoteStep(page, 1)
  await selectProduct(page, 'grove')
  await selectPlan(page, 'grove-basic')
  await gotoQuoteStep(page, 2)
  await quoteForm(page, {
    age: 35,
    gender: 'MALE',
    occupationClass: '1',
    socialInsurance: 'true',
    coveragePeriod: '30',
    paymentPeriod: '30',
    amount: '500000',
  })
  await waitPremium(page, '720.00')

  await gotoQuoteStep(page, 1)
  await selectProduct(page, 'breeze')
  await selectPlan(page, 'breeze-basic')
  await gotoQuoteStep(page, 2)
  await quoteForm(page, {
    age: 28,
    gender: 'MALE',
    occupationClass: '2',
    socialInsurance: 'true',
    coveragePeriod: '1',
    paymentPeriod: '1',
    amount: '200000',
  })
  await waitPremium(page, '129.60')

  // Savings product: benefit schedule table and worked examples.
  await gotoQuoteStep(page, 1)
  await selectProduct(page, 'tide')
  await selectPlan(page, 'tide-standard')
  await gotoQuoteStep(page, 2)
  await quoteForm(page, {
    age: 26,
    gender: 'MALE',
    occupationClass: '1',
    socialInsurance: 'true',
    coveragePeriod: '5',
    paymentPeriod: '5',
    amount: '10000',
  })
  await waitPremium(page, '10000.00')
  await waitText(page, '#q-maturity', /52,765\.68|52765\.68/)
  await openBreakdown(page)
  const schedule = await page.$$eval('#q-schedule tbody tr', (rows) =>
    rows.map((row) => [...row.querySelectorAll('td')].map((cell) => cell.innerText.trim()))
  )
  assert.equal(schedule.length, 5, 'five-year benefit schedule rows')
  assert.match(schedule[0].join(' '), /10,180\.00|10180\.00/)
  assert.match(schedule[4].join(' '), /52,765\.68|52765\.68/)
  const stepsSavings = await text(page, '#q-steps')
  assert.match(stepsSavings, /SavingsPricingStrategy/)
  assert.match(stepsSavings, /SAVINGS/)

  await quoteForm(page, {
    age: 40,
    gender: 'FEMALE',
    occupationClass: '3',
    socialInsurance: 'false',
    coveragePeriod: '5',
    paymentPeriod: '5',
    amount: '20000',
  })
  await waitPremium(page, '20805.92')
  await waitText(page, '#q-maturity', /109,783\.85|109783\.85/)

  // Pension worked examples.
  await gotoQuoteStep(page, 1)
  await selectProduct(page, 'pine')
  await selectPlan(page, 'pine-basic')
  await gotoQuoteStep(page, 2)
  await quoteForm(page, {
    age: 50,
    gender: 'MALE',
    occupationClass: '2',
    socialInsurance: 'true',
    coveragePeriod: '10',
    paymentPeriod: '10',
    amount: '10000',
  })
  await waitPremium(page, '10706.00')
  await waitText(page, '#q-maturity', /119,572\.26|119572\.26/)
  await openBreakdown(page)
  const pineSchedule = await page.$$eval('#q-schedule tbody tr', (rows) =>
    rows.map((row) => [...row.querySelectorAll('td')].map((cell) => cell.innerText.trim()))
  )
  assert.equal(pineSchedule.length, 10)
  assert.match(pineSchedule[0].join(' '), /10,920\.12|10920\.12/)

  await gotoQuoteStep(page, 1)
  await selectPlan(page, 'pine-plus')
  await gotoQuoteStep(page, 2)
  await quoteForm(page, {
    age: 30,
    gender: 'MALE',
    occupationClass: '1',
    socialInsurance: 'true',
    coveragePeriod: '20',
    paymentPeriod: '20',
    amount: '10000',
  })
  await waitPremium(page, '9000.00')
  await waitText(page, '#q-maturity', /233,064\.19|233064\.19/)

  // Return to harbor-basic Step 2 (collapsed) for clean desktop screenshot.
  await gotoQuoteStep(page, 1)
  await selectProduct(page, 'harbor')
  await selectPlan(page, 'harbor-basic')
  await gotoQuoteStep(page, 2)
  await page.evaluate(() => {
    const details = document.querySelector('#q-breakdown-details')
    if (details) details.open = false
    const more = document.querySelector('#q-more-factors')
    if (more) more.open = false
  })
  await quoteForm(page, {
    age: 28,
    coveragePeriod: '1',
    paymentPeriod: '1',
    amount: '300000',
  })
  await waitPremium(page, '360.00')
  await noOverflow(page, 'desktop quote step 2')
  await shot(page, 'desktop-quote.png')

  // Step 3 confirmation view.
  await click(page, '#q-next-2')
  await page.waitForFunction(
    () => !document.querySelector('#q-step-3')?.hidden,
    { timeout: 15000 }
  )
  assert.equal(await page.$eval('#q-submit', (b) => b.disabled), false)
  await noOverflow(page, 'desktop quote step 3')
  await shot(page, 'desktop-quote-step3.png')
}


async function testAdvisorDesktop(page) {
  console.log('· embedded XiaoBao assistant: expand, routes, drawer, slot cards, in-place apply')
  await gotoView(page, 'quote')
  await page.waitForSelector('#assistant-card #chat-messages', { timeout: 15000 })

  // Verify expand/collapse toggle works cleanly.
  await click(page, '#chat-expand')
  await page.waitForFunction(
    () => document.querySelector('#q-split')?.classList.contains('assistant-expanded'),
    { timeout: 10000 }
  )

  // Knowledge answer with strategy/cache badges and clickable evidence drawer.
  let reply = await sendChat(page, '晴湾的等待期和免赔额是多少？')
  if (!LIVE) {
    assert.match(reply, /30/)
    assert.match(reply, /1000|1,000/)
  } else {
    assert.ok(reply.length > 12, `live knowledge answer too short: ${reply}`)
  }
  let info = await lastBubbleInfo(page)
  assert.equal(info.route, 'knowledge')
  assert.ok(info.strategy.length > 0, 'strategy badge should be rendered')
  assert.match(info.cache, /未命中/)
  assert.ok(
    info.sources.length >= 1,
    `unexpected sources: ${JSON.stringify(info.sources)}`
  )
  if (!LIVE) {
    assert.match(info.strategy, /DIRECT/)
    assert.ok(info.sources[0].includes('harbor-terms.md#等待期与免赔额'))
  }
  await page.evaluate(() => {
    const bubbles = [
      ...document.querySelectorAll('#chat-messages .bubble:not(.me):not(.pending)'),
    ]
    bubbles[bubbles.length - 1].querySelector('.source-chip').click()
  })
  await page.waitForSelector('#ev-body', { visible: true, timeout: 15000 })
  if (!LIVE) {
    assert.match(await text(page, '#ev-source'), /harbor-terms\.md#等待期与免赔额/)
    assert.match(await text(page, '#ev-section'), /等待期与免赔额/)
    const evidenceBody = await text(page, '#ev-body')
    assert.match(evidenceBody, /30/)
    assert.match(evidenceBody, /1000|1,000/)
  } else {
    assert.ok((await text(page, '#ev-source')).length > 0)
    assert.ok((await text(page, '#ev-section')).length > 0)
    assert.ok((await text(page, '#ev-body')).length > 10)
  }
  await click(page, '#ev-close')
  await page.waitForFunction(
    () => document.querySelector('#evidence-drawer')?.hidden === true
  )

  // Identical question hits the FAQ cache (offline engine / live A2A memory cache).
  reply = await sendChat(page, '晴湾的等待期和免赔额是多少？')
  info = await lastBubbleInfo(page)
  assert.match(info.cache, /缓存命中/)

  // Recommend + follow-up pronoun resolution.
  reply = await sendChat(page, '推荐医疗险')
  assert.match(reply, /晴湾/)
  info = await lastBubbleInfo(page)
  assert.equal(info.route, 'recommend')
  assert.equal(info.recCount, 1)
  reply = await sendChat(page, '它的等待期和免赔额是多少')
  if (!LIVE) {
    assert.match(reply, /30/)
    assert.match(reply, /1000|1,000/)
  } else {
    assert.ok(reply.length > 12, `live follow-up answer too short: ${reply}`)
  }

  // Guardrail refusal.
  reply = await sendChat(page, '今天天气如何')
  assert.match(reply, /非保险|只回答保险/)
  info = await lastBubbleInfo(page)
  assert.equal(info.route, 'chitchat')

  // Cancel an active underwriting slot flow.
  reply = await sendChat(page, '帮我核保峰岚')
  assert.match(reply, /年龄/)
  info = await lastBubbleInfo(page)
  assert.equal(info.slotCount, 1)
  assert.equal(info.choices.length, 4)
  reply = await clickChoice(page, '取消')
  assert.match(reply, /取消/)

  // One-shot deterministic underwriting -> APPROVED result card.
  reply = await sendChat(
    page,
    '帮我核保晴湾，26岁，职业1类，没有住过院，其他都没有'
  )
  assert.match(reply, /标准承保/)
  info = await lastBubbleInfo(page)
  assert.equal(info.route, 'underwrite')
  assert.ok(info.card, 'underwriting result card should be rendered')
  assert.equal(info.card.decision, 'APPROVED')
  assert.match(
    info.card.id,
    /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i
  )
  assert.match(info.text, /标准承保/)
  assert.match(info.text, /符合标准承保条件/)
  assert.equal(info.card.applyExists, true)
  assert.equal(info.card.applyDisabled, false)
  await shot(page, 'desktop-advisor.png')

  // One-click apply collapses assistant and updates left card in place to Step 3.
  await page.evaluate(() => {
    const bubbles = [
      ...document.querySelectorAll('#chat-messages .bubble:not(.me):not(.pending)'),
    ]
    bubbles[bubbles.length - 1]
      .querySelector('[data-testid="apply-underwriting"]')
      .click()
  })
  await page.waitForFunction(
    () =>
      !document.querySelector('#view-quote')?.hidden &&
      !document.querySelector('#q-split')?.classList.contains('assistant-expanded') &&
      !document.querySelector('#q-step-3')?.hidden &&
      !!document.querySelector('#q-underwriting'),
    { timeout: 30000 }
  )
  await waitPremium(page, '360.00')
  const banner = await text(page, '#q-underwriting')
  assert.match(banner, /APPROVED|标准承保/)
  assert.match(
    banner,
    /[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/i
  )
  assert.equal(await page.$eval('#q-submit', (b) => b.disabled), false)
  // Step back to verify prefilled parameters in Step 2.
  await click(page, '#q-prev-3')
  await page.waitForFunction(
    () => !document.querySelector('#q-step-2')?.hidden,
    { timeout: 15000 }
  )
  assert.equal(await page.$eval('#q-age', (node) => node.value), '26')
  assert.equal(await page.$eval('#q-occupation', (node) => node.value), '1')
  await click(page, '#q-next-2')
  await page.waitForFunction(
    () => !document.querySelector('#q-step-3')?.hidden,
    { timeout: 15000 }
  )
  await noOverflow(page, 'desktop quote with underwriting')
  await shot(page, 'desktop-quote-underwriting.png')
}


async function testAdvisorChoiceFlow(browser, baseUrl, errors) {
  console.log('· advisor view (fresh visitor): clickable product/slot cards, cancel, apply')
  const context = await browser.createBrowserContext()
  try {
    const page = await context.newPage()
    attachErrorWatch(page, errors)
    page.setDefaultTimeout(30000)
    await page.setViewport(DESKTOP)
    await page.goto(baseUrl, { waitUntil: 'networkidle2', timeout: 60000 })
    await page.waitForSelector('nav button[data-view="quote"]', { timeout: 30000 })
    await page.waitForSelector('#assistant-card #chat-messages', { timeout: 15000 })

    let reply = await sendChat(page, '帮我核保')
    assert.match(reply, /在售产品/)
    let info = await lastBubbleInfo(page)
    assert.equal(info.choices.length, 7)
    for (const name of [
      '晴湾住院医疗险',
      '峰岚重大疾病保险',
      '青林定期寿险',
      '微风意外伤害保险',
      '潮汐五年储蓄险',
      '松年养老年金保险',
      '取消',
    ]) {
      assert.ok(info.choices.includes(name), `missing product choice ${name}`)
    }
    reply = await clickChoice(page, '晴湾住院医疗险')
    assert.match(reply, /年龄/)
    info = await lastBubbleInfo(page)
    assert.deepEqual(info.choices, ['26', '39', '56', '取消'])
    // Cancel button in a fresh slot flow must cleanly end underwriting.
    reply = await clickChoice(page, '取消')
    assert.match(reply, /取消/)
    reply = await sendChat(page, '帮我核保晴湾')
    assert.match(reply, /年龄/)
    reply = await clickChoice(page, '26')
    assert.match(reply, /职业等级/)
    reply = await clickChoice(page, '1')
    assert.match(reply, /住院史/)
    reply = await clickChoice(page, '否')
    assert.match(reply, /禁忌疾病/)
    info = await lastBubbleInfo(page)
    assert.ok(info.choices.includes('都没有'))
    assert.ok(info.choices.includes('乙肝'))
    assert.ok(info.choices.includes('取消'))
    reply = await clickChoice(page, '都没有')
    assert.match(reply, /标准承保/)
    info = await lastBubbleInfo(page)
    assert.equal(info.card.decision, 'APPROVED')
    assert.equal(info.card.applyExists, true)
    assert.equal(info.card.applyDisabled, false)
    await page.evaluate(() => {
      const bubbles = [
        ...document.querySelectorAll('#chat-messages .bubble:not(.me):not(.pending)'),
      ]
      bubbles[bubbles.length - 1]
        .querySelector('[data-testid="apply-underwriting"]')
        .click()
    })
    await page.waitForFunction(
      () =>
        !document.querySelector('#view-quote')?.hidden &&
        !!document.querySelector('#q-underwriting'),
      { timeout: 30000 }
    )
    await waitPremium(page, '360.00')
  } finally {
    await context.close()
  }
}


async function testAdvisorEdges(browser, baseUrl, errors) {
  console.log('· advisor view (fresh visitor): unknown disease note, declined boundary')
  const context = await browser.createBrowserContext()
  try {
    const page = await context.newPage()
    attachErrorWatch(page, errors)
    page.setDefaultTimeout(30000)
    await page.setViewport(DESKTOP)
    await page.goto(baseUrl, { waitUntil: 'networkidle2', timeout: 60000 })
    await page.waitForSelector('nav button[data-view="quote"]', { timeout: 30000 })
    await page.waitForSelector('#assistant-card #chat-messages', { timeout: 15000 })

    let reply = await sendChat(page, '帮我核保晴湾，35岁，职业1类，没有住过院')
    assert.match(reply, /禁忌疾病/)
    let info = await lastBubbleInfo(page)
    assert.equal(info.slotCount, 1)
    reply = await sendChat(page, '我有轻微结节')
    assert.match(reply, /不在本产品禁忌疾病清单内/)
    info = await lastBubbleInfo(page)
    assert.equal(info.slotCount, 1)
    reply = await sendChat(page, '都没有')
    assert.match(reply, /标准承保/)
    info = await lastBubbleInfo(page)
    assert.equal(info.card.decision, 'APPROVED')

    reply = await sendChat(
      page,
      '帮我核保晴湾，28岁，职业1类，没有住过院，我有乙肝，其他都没有'
    )
    assert.match(reply, /拒保/)
    assert.match(reply, /禁忌疾病-乙肝/)
    info = await lastBubbleInfo(page)
    assert.equal(info.card.decision, 'DECLINED')
    assert.equal(info.card.applyExists, false)
    await page.evaluate(() => {
      const bubbles = [
        ...document.querySelectorAll('#chat-messages .bubble:not(.me):not(.pending)'),
      ]
      const last = bubbles[bubbles.length - 1]
      return last.innerText
    })
  } finally {
    await context.close()
  }
}


async function testOrdersDesktop(page) {
  console.log('· orders view: idempotent submit, state machine, countdown, pay, policy, snapshot')
  await gotoView(page, 'quote')
  await waitPremium(page, '360.00')
  assert.match(await text(page, '#q-underwriting'), /APPROVED|标准承保/)
  const underwritingId = (await text(page, '#q-underwriting .mono')).trim()
  assert.match(
    underwritingId,
    /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i
  )
  await shot(page, 'desktop-quote-apply.png')
  await click(page, '#q-submit')
  await page.waitForFunction(
    () => !document.querySelector('#view-orders')?.hidden && !!document.querySelector('.order-card'),
    { timeout: 20000 }
  )

  // Order progresses QUEUED -> PENDING with an enabled pay button and countdown.
  await page.waitForFunction(
    () => {
      const card = document.querySelector('.order-card')
      if (!card) return false
      const button = card.querySelector('[data-testid="pay-order"]')
      return card.dataset.state === 'PENDING' && button && !button.disabled
    },
    { timeout: 20000 }
  )
  const orderId = await page.$eval('.order-card', (node) => node.dataset.orderId)
  assert.match(orderId, /^[0-9a-f-]{36}$/i)
  const progressText = await text(page, '.order-card .state-progress')
  assert.match(progressText, /受理中/)
  assert.match(progressText, /待支付/)
  assert.match(progressText, /已出单/)
  const c1 = await text(page, '.order-card .countdown')
  assert.match(c1, /^\d{2}:\d{2}$/)
  await new Promise((resolve) => setTimeout(resolve, 1300))
  const c2 = await text(page, '.order-card .countdown')
  assert.notEqual(c1, c2, 'countdown should tick down')

  // Snapshot details start collapsed by default.
  const snapStartsClosed = await page.$eval('.order-card .snapshot-details', (d) => !d.open)
  assert.equal(snapStartsClosed, true, 'order snapshot should start collapsed')
  await click(page, '.order-card .snapshot-details > summary')
  const snapshotText = await text(page, '.order-card .snapshot-details')
  assert.match(snapshotText, /锁价.*快照/)
  assert.match(snapshotText, /基础版/)
  assert.match(snapshotText, /harbor-basic/)
  assert.match(snapshotText, /26 岁/)
  assert.match(snapshotText, /年龄段/)
  assert.match(snapshotText, /26-30 岁/)
  assert.match(snapshotText, /360\.00/)
  assert.match(snapshotText, /住院医疗费用报销/)
  assert.match(snapshotText, /240,000\.00/)
  assert.match(snapshotText, new RegExp(underwritingId, 'i'))
  assert.match(snapshotText, /APPROVED|标准承保/)
  await shot(page, 'desktop-orders-pending.png')

  // Simulate payment -> ISSUED with unique policy number TT-<orderId>.
  await click(page, '[data-testid="pay-order"]')
  await page.waitForFunction(
    (id) => {
      const card = document.querySelector(`.order-card[data-order-id="${id}"]`)
      return (
        card &&
        card.dataset.state === 'ISSUED' &&
        card.querySelector('.policy-no')?.innerText.includes(`TT-${id}`)
      )
    },
    { timeout: 20000 },
    orderId
  )
  const issuedText = await text(page, `.order-card[data-order-id="${orderId}"]`)
  assert.match(issuedText, /已出单/)
  assert.match(issuedText, new RegExp(`TT-${orderId}`))
  assert.match(issuedText, /保单号/)
  assert.match(issuedText, /锁价.*快照/)
  assert.equal(
    await page.$(
      `.order-card[data-order-id="${orderId}"] [data-testid="pay-order"]`
    ),
    null,
    'pay button disappears after issuance'
  )

  // Idempotency: same key + same body replays the original order; changed body -> 409.
  const idem = await page.evaluate(async () => {
    const { client } = window.__TT
    const key = crypto.randomUUID()
    const body = {
      product: 'breeze',
      planId: 'breeze-basic',
      age: 28,
      gender: 'MALE',
      occupationClass: 2,
      socialInsurance: true,
      coveragePeriod: 1,
      paymentPeriod: 1,
      amount: 20000,
    }
    const a = await client.submitOrder(body, key)
    const b = await client.submitOrder(body, key)
    let conflict = null
    try {
      await client.submitOrder({ ...body, age: 30 }, key)
    } catch (err) {
      conflict = { status: err.status, code: err.code, message: err.message }
    }
    return {
      aId: a.id,
      bId: b.id,
      aState: a.state,
      aPremium: a.premium,
      conflict,
    }
  })
  assert.equal(idem.aId, idem.bId, 'idempotent replay returns original order')
  assert.equal(idem.aState, 'QUEUED')
  assert.equal(idem.aPremium, 12.96)
  assert.equal(idem.conflict.status, 409)
  assert.equal(idem.conflict.code, 'CONFLICT')

  // Offline engine: PENDING expiry auto-closes and rejects payment.
  if (!LIVE) {
    const expiry = await page.evaluate(async () => {
      const engine = window.__TT.client.engine
      const order = engine.state.orders.find(
        (item) => item.snapshot?.params?.product === 'breeze'
      )
      order.state = 'PENDING'
      order.expires = Date.now() - 1000
      engine.save()
      engine.tick()
      const view = engine.listOrders().find((item) => item.id === order.id)
      let code = null
      try {
        engine.simulatePay(order.id)
      } catch (err) {
        code = err.status
      }
      return { state: view?.state, code }
    })
    assert.equal(expiry.state, 'CLOSED')
    assert.equal(expiry.code, 409)
  }

  // Manual review order via embedded advisor (age 52 >= reviewAge 50) -> UNDERWRITING_REVIEW.
  await gotoView(page, 'quote')
  await page.waitForSelector('#chat-messages .bubble:not(.me):not(.pending)', {
    timeout: 15000,
  })
  const reply = await sendChat(
    page,
    '帮我核保晴湾，52岁，职业1类，没有住过院，其他都没有'
  )
  assert.match(reply, /人工复核/)
  const info = await lastBubbleInfo(page)
  assert.equal(info.card.decision, 'MANUAL_REVIEW')
  assert.equal(info.card.applyExists, true)
  await page.evaluate(() => {
    const bubbles = [
      ...document.querySelectorAll('#chat-messages .bubble:not(.me):not(.pending)'),
    ]
    bubbles[bubbles.length - 1]
      .querySelector('[data-testid="apply-underwriting"]')
      .click()
  })
  await page.waitForFunction(
    () =>
      !document.querySelector('#view-quote')?.hidden &&
      !document.querySelector('#q-step-3')?.hidden &&
      !!document.querySelector('#q-underwriting'),
    { timeout: 30000 }
  )
  await waitPremium(page, '1440.00')
  assert.match(await text(page, '#q-underwriting'), /人工复核|MANUAL_REVIEW/)
  await click(page, '#q-submit')
  await page.waitForFunction(
    () =>
      !document.querySelector('#view-orders')?.hidden &&
      !!document.querySelector('.order-card[data-state="UNDERWRITING_REVIEW"]'),
    { timeout: 20000 }
  )
  const reviewId = await page.$eval(
    '.order-card[data-state="UNDERWRITING_REVIEW"]',
    (node) => node.dataset.orderId
  )
  const reviewCard = await text(
    page,
    `.order-card[data-order-id="${reviewId}"]`
  )
  assert.match(reviewCard, /待人工核保/)
  assert.match(reviewCard, /等待人工核保审核/)
  const reviewPayDisabled = await page.$eval(
    `.order-card[data-order-id="${reviewId}"] [data-testid="pay-order"]`,
    (button) => button.disabled
  )
  assert.equal(reviewPayDisabled, true)
  const reviewPay = await page.evaluate(async (id) => {
    try {
      await window.__TT.client.simulatePay(id)
      return { ok: true }
    } catch (err) {
      return { ok: false, status: err.status, message: err.message }
    }
  }, reviewId)
  assert.equal(reviewPay.ok, false)
  assert.equal(reviewPay.status, 409)
  await page.evaluate(
    ({ approvedId, reviewOrderId, uwId }) => {
      window.__approvedOrderId = approvedId
      window.__reviewOrderId = reviewOrderId
      window.__underwritingId = uwId
    },
    { approvedId: orderId, reviewOrderId: reviewId, uwId: underwritingId }
  )
  await noOverflow(page, 'desktop orders')
  await shot(page, 'desktop-orders-review.png')
}


async function testAdminDesktop(page) {
  console.log('· admin view: token 403/400, reprice, factor, plan edit, enabled, manual review, metrics')
  await gotoView(page, 'admin')
  await page.waitForSelector('#admin-rate', { timeout: 20000 })
  await page.waitForFunction(
    () => document.querySelector('#admin-plan')?.value === 'harbor-basic',
    { timeout: 15000 }
  )
  const originalRate = await page.$eval('#admin-rate', (node) => Number(node.value))
  assert.equal(originalRate, 0.001)

  // Wrong token -> HTTP 403 surfaced in the message area.
  await setValue(page, '#admin-token', 'wrong-token')
  await setValue(page, '#admin-rate', '0.002')
  await click(page, '#admin-rate-save')
  await waitText(page, '#admin-message', /管理令牌无效|令牌/)
  assert.match(await page.$eval('#admin-message', (n) => n.className), /error/)

  // Offline hint exposes the demo admin token; live mode passes it through env.
  let token = ''
  if (!LIVE) {
    token = await page.$eval('#admin-token-hint-code', (node) => node.innerText.trim())
  } else {
    token = process.env.UI_ADMIN_TOKEN || ''
  }
  assert.ok(token, 'admin token should be available for the UI check')
  await setValue(page, '#admin-token', token)
  await click(page, '#admin-refresh')
  await page.waitForFunction(
    () =>
      document.querySelector('#admin-queue .review-row') ||
      document.querySelector('#admin-queue .empty-state'),
    { timeout: 20000 }
  )

  // Invalid rate 0 -> HTTP 400 with readable message.
  await setValue(page, '#admin-rate', '0')
  await click(page, '#admin-rate-save')
  await waitText(page, '#admin-message', /费率/)
  assert.match(await page.$eval('#admin-message', (n) => n.className), /error/)

  // Valid reprice -> 0.0020, cache immediately invalidated for subsequent quotes.
  await setValue(page, '#admin-rate', '0.002')
  await click(page, '#admin-rate-save')
  await waitText(page, '#admin-message', /费率已保存|缓存已失效/)
  await gotoView(page, 'quote')
  await gotoQuoteStep(page, 2)
  await quoteForm(page, {
    age: 28,
    gender: 'MALE',
    occupationClass: '1',
    socialInsurance: 'true',
    coveragePeriod: '1',
    paymentPeriod: '1',
    amount: '300000',
  })
  await waitPremium(page, '720.00')

  // Old issued order keeps its locked snapshot (360.00) after reprice.
  await gotoView(page, 'orders')
  const approvedId = await page.evaluate(() => window.__approvedOrderId)
  await page.waitForSelector(`.order-card[data-order-id="${approvedId}"]`, {
    timeout: 15000,
  })
  await click(
    page,
    `.order-card[data-order-id="${approvedId}"] .snapshot-details > summary`
  )
  const approvedSnapshot = await text(
    page,
    `.order-card[data-order-id="${approvedId}"] .snapshot-details`
  )
  assert.match(approvedSnapshot, /360\.00/)
  assert.match(approvedSnapshot, /harbor-basic/)
  assert.doesNotMatch(
    approvedSnapshot,
    /720\.00/,
    'old order snapshot must not adopt repriced premium'
  )
  const approvedCard = await text(
    page,
    `.order-card[data-order-id="${approvedId}"]`
  )
  assert.match(approvedCard, /360\.00/)

  // Factor edit: AGE_BAND 26-30 multiplier 1.5 -> 900.00 after the rate change.
  await gotoView(page, 'admin')
  await page.waitForSelector('#admin-factor-dim', { timeout: 15000 })
  await page.waitForFunction(
    () => document.querySelector('#admin-plan')?.value === 'harbor-basic',
    { timeout: 15000 }
  )
  await setValue(page, '#admin-factor-dim', 'AGE_BAND')
  await setValue(page, '#admin-factor-value', '26-30')
  await setValue(page, '#admin-factor-mult', '1.5')
  await click(page, '#admin-factor-save')
  await waitText(page, '#admin-message', /试算因子|缓存已失效/)
  await gotoView(page, 'quote')
  await gotoQuoteStep(page, 2)
  await quoteForm(page, {
    age: 28,
    gender: 'MALE',
    occupationClass: '1',
    socialInsurance: 'true',
    coveragePeriod: '1',
    paymentPeriod: '1',
    amount: '300000',
  })
  await waitPremium(page, '900.00')

  // Plan parameter edit: waitDays 45 saves; invalid ageMax 17 -> 400; restore.
  await gotoView(page, 'admin')
  await page.waitForSelector('#admin-plan-wait', { timeout: 15000 })
  await setValue(page, '#admin-plan-wait', '45')
  await click(page, '#admin-plan-save')
  await waitText(page, '#admin-message', /方案参数已保存|缓存已失效/)
  assert.match(await text(page, '#admin-plan-editor .admin-plan-summary'), /45 天/)
  await setValue(page, '#admin-plan-age-max', '17')
  await click(page, '#admin-plan-save')
  await waitText(page, '#admin-message', /年龄上限|投保年龄/)
  assert.match(await page.$eval('#admin-message', (n) => n.className), /error/)
  await setValue(page, '#admin-plan-age-max', '60')
  await setValue(page, '#admin-plan-wait', '30')
  await click(page, '#admin-plan-save')
  await waitText(page, '#admin-message', /方案参数已保存|缓存已失效/)

  // Enable/disable a plan: harbor-plus disappears from quotes then returns.
  await setValue(page, '#admin-plan', 'harbor-plus')
  await page.waitForFunction(
    () => document.querySelector('#admin-rate')?.value !== undefined &&
      Math.abs(Number(document.querySelector('#admin-rate').value) - 0.0014) < 1e-9,
    { timeout: 15000 }
  )
  await click(page, '#admin-toggle-enabled')
  await waitText(page, '#admin-message', /已下架/)
  await page.waitForFunction(
    () =>
      [...document.querySelectorAll('#admin-plan option')].some(
        (option) => option.value === 'harbor-plus' && option.textContent.includes('已下架')
      ),
    { timeout: 15000 }
  )
  await gotoView(page, 'quote')
  await gotoQuoteStep(page, 1)
  await page.waitForFunction(
    () => document.querySelectorAll('#q-compare .plan-option').length === 1,
    { timeout: 15000 }
  )
  assert.doesNotMatch(await text(page, '#q-compare'), /尊享版/)
  await gotoView(page, 'admin')
  await page.waitForSelector('#admin-plan', { timeout: 15000 })
  await setValue(page, '#admin-plan', 'harbor-plus')
  await page.waitForFunction(
    () => document.querySelector('#admin-toggle-enabled')?.innerText.includes('启用'),
    { timeout: 15000 }
  )
  await click(page, '#admin-toggle-enabled')
  await waitText(page, '#admin-message', /已启用/)
  await gotoView(page, 'quote')
  await gotoQuoteStep(page, 1)
  await page.waitForFunction(
    () => document.querySelectorAll('#q-compare .plan-option').length === 2,
    { timeout: 15000 }
  )
  assert.match(await text(page, '#q-compare'), /尊享版/)

  // Restore rate 0.0010 and factor 1.2 -> baseline 360.00.
  await gotoView(page, 'admin')
  await page.waitForSelector('#admin-plan', { timeout: 15000 })
  await setValue(page, '#admin-plan', 'harbor-basic')
  await page.waitForFunction(
    () => Math.abs(Number(document.querySelector('#admin-rate')?.value) - 0.002) < 1e-9,
    { timeout: 15000 }
  )
  await setValue(page, '#admin-rate', '0.001')
  await click(page, '#admin-rate-save')
  await waitText(page, '#admin-message', /费率已保存/)
  await page.waitForSelector('#admin-factor-dim', { timeout: 15000 })
  await setValue(page, '#admin-factor-dim', 'AGE_BAND')
  await setValue(page, '#admin-factor-value', '26-30')
  await setValue(page, '#admin-factor-mult', '1.2')
  await click(page, '#admin-factor-save')
  await waitText(page, '#admin-message', /试算因子/)
  await gotoView(page, 'quote')
  await waitPremium(page, '360.00')

  // Manual review queue: switch to review tab and approve our order.
  const reviewId = await page.evaluate(() => window.__reviewOrderId)
  await gotoView(page, 'admin')
  await gotoAdminTab(page, 'review')
  await page.waitForSelector(`#admin-queue .review-row[data-order-id="${reviewId}"]`, {
    timeout: 20000,
  })
  const queueText = await text(
    page,
    `#admin-queue .review-row[data-order-id="${reviewId}"]`
  )
  assert.match(queueText, /人工复核|人工核保|MANUAL_REVIEW/)
  assert.match(queueText, /待人工核保|UNDERWRITING_REVIEW/)
  await click(
    page,
    `#admin-queue .review-row[data-order-id="${reviewId}"] [data-testid="approve-order"]`
  )
  await waitText(page, '#admin-message', /已审核通过|PENDING/)
  await page.waitForFunction(
    (id) => !document.querySelector(`#admin-queue .review-row[data-order-id="${id}"]`),
    { timeout: 15000 },
    reviewId
  )

  await gotoView(page, 'orders')
  await page.waitForFunction(
    (id) => {
      const card = document.querySelector(`.order-card[data-order-id="${id}"]`)
      const button = card?.querySelector('[data-testid="pay-order"]')
      return card?.dataset.state === 'PENDING' && button && !button.disabled
    },
    { timeout: 20000 },
    reviewId
  )
  await click(
    page,
    `.order-card[data-order-id="${reviewId}"] [data-testid="pay-order"]`
  )
  await page.waitForFunction(
    (id) =>
      document
        .querySelector(`.order-card[data-order-id="${id}"]`)
        ?.dataset.state === 'ISSUED',
    { timeout: 20000 },
    reviewId
  )

  // Reject flow (offline demo button creates a second review order) -> CLOSED.
  await gotoView(page, 'admin')
  await gotoAdminTab(page, 'review')
  if (!LIVE) {
    await page.waitForSelector('#admin-demo-review', { timeout: 15000 })
    await page.waitForSelector('#admin-queue .review-row, #admin-queue .empty-state', {
      timeout: 15000,
    })
    await click(page, '#admin-demo-review')
    await page.waitForSelector('#admin-queue .review-row', { timeout: 15000 })
    const demoRowId = await page.$eval(
      '#admin-queue .review-row',
      (node) => node.dataset.orderId
    )
    assert.notEqual(demoRowId, reviewId)
    await click(
      page,
      `#admin-queue .review-row[data-order-id="${demoRowId}"] [data-testid="reject-order"]`
    )
    await waitText(page, '#admin-message', /已审核拒绝|CLOSED/)
    await page.waitForFunction(
      (id) => !document.querySelector(`#admin-queue .review-row[data-order-id="${id}"]`),
      { timeout: 15000 },
      demoRowId
    )
    const rejected = await page.evaluate(
      async ({ id, adminToken }) => {
        const rows = await window.__TT.client.adminListOrders(null, adminToken)
        return rows.find((row) => row.id === id)?.state || null
      },
      { id: demoRowId, adminToken: token }
    )
    assert.equal(rejected, 'CLOSED')
  } else {
    await page.waitForSelector('#admin-rate', { timeout: 15000 })
  }

  // Metrics trend view + idempotent event dedupe.
  await gotoAdminTab(page, 'metrics')
  await click(page, '#admin-refresh')
  await page.waitForFunction(
    () => {
      const rows = document.querySelectorAll('#admin-metrics-table tbody tr').length
      return rows >= 1
    },
    { timeout: 30000 }
  )
  const metricsText = await text(page, '#admin-metrics')
  assert.match(metricsText, /PV/)
  assert.match(metricsText, /UV/)
  assert.match(metricsText, /DAU/)
  assert.match(metricsText, /浏览量/)
  assert.match(metricsText, /活跃会员/)
  const trendBars = await page.$$eval('.trend-chart .trend-day', (nodes) => nodes.length)
  assert.ok(trendBars >= 1)
  if (!LIVE) {
    const dedupe = await page.evaluate(async () => {
      const { client } = window.__TT
      const beforeRows = await client.metrics()
      const before = Number(
        beforeRows.find((row) => row.day_key === beforeRows[0].day_key)?.pv || 0
      )
      const id = crypto.randomUUID()
      await client.event({ id, page: 'admin', member: true })
      const midRows = await client.metrics()
      const mid = Number(
        midRows.find((row) => row.day_key === midRows[0].day_key)?.pv || 0
      )
      await client.event({ id, page: 'admin', member: true })
      const afterRows = await client.metrics()
      const after = Number(
        afterRows.find((row) => row.day_key === afterRows[0].day_key)?.pv || 0
      )
      return { before, mid, after }
    })
    assert.equal(dedupe.mid, dedupe.before + 1)
    assert.equal(dedupe.after, dedupe.mid)
  }
  await noOverflow(page, 'desktop admin')
  await shot(page, 'desktop-admin.png')
  await gotoAdminTab(page, 'catalog')
  await shot(page, 'desktop-admin-catalog.png')
}


async function testReportDesktop(page) {
  console.log('· report view: RAG four-metric chart, hit/refusal/cache tables, bad cases, benchmarks')
  await gotoView(page, 'report')
  await page.waitForSelector('#report-content [data-testid="metrics-chart"]', {
    timeout: 20000,
  })
  const groupCount = await page.$$eval(
    '[data-testid="metrics-chart"] .metric-group',
    (nodes) => nodes.length
  )
  assert.equal(groupCount, 4)
  const bars = await page.$$eval(
    '[data-testid="metrics-chart"] .metric-bar-col',
    (nodes) =>
      nodes.map((node) => ({
        config: node.dataset.config,
        metric: node.dataset.metric,
        value: Number(node.dataset.value),
      }))
  )
  assert.equal(bars.length, 12)
  assert.deepEqual([...new Set(bars.map((b) => b.config))].sort(), [
    'bm25',
    'dense',
    'hybrid',
  ])
  const byKey = Object.fromEntries(
    bars.map((bar) => [`${bar.config}:${bar.metric}`, bar.value])
  )
  assert.ok(Math.abs(byKey['bm25:faithfulness'] - 0.7718) < 0.01)
  assert.ok(Math.abs(byKey['dense:faithfulness'] - 0.8024) < 0.01)
  assert.ok(Math.abs(byKey['hybrid:answer_relevancy'] - 0.9451) < 0.01)
  assert.ok(Math.abs(byKey['hybrid:context_recall'] - 0.9722) < 0.01)

  const contentText = await text(page, '#report-content')
  for (const needle of [
    'BM25',
    'Dense-Only',
    'Hybrid + Rerank',
    'Faithfulness',
    'Answer Relevancy',
    'Context Precision',
    'Context Recall',
    'Hit@1',
    'Hit@3',
    '拒答',
    '拦截',
    '缓存提速',
  ]) {
    assert.ok(contentText.includes(needle), `report content missing ${needle}`)
  }
  const metaText = await text(page, '#report-meta')
  assert.match(metaText, /50 题/)
  assert.match(metaText, /80 切片/)
  assert.match(metaText, /deepseek-flash/)
  assert.match(metaText, /5\.66 \/ 9\.5|5\.66/)
  const overall = await text(page, '#report-metrics-table')
  for (const value of [
    '0.772', '0.895', '0.704', '0.940',
    '0.802', '0.922', '0.694',
    '0.764', '0.945', '0.743', '0.972',
    '0.639', '0.528', '0.694',
  ]) {
    assert.ok(overall.includes(value), `metrics table missing ${value}`)
  }
  const hitTable = await text(page, '#report-hit-table')
  assert.match(hitTable, /1\.000/)
  const latencyTable = await text(page, '#report-latency-table')
  assert.match(latencyTable, /MemoryCache/)
  assert.match(latencyTable, /3,?335\.7/)
  assert.match(latencyTable, /80,?002\.8/)
  assert.match(latencyTable, /51,?502\.1/)
  assert.match(contentText, /3,?335\.7/)
  await assert.doesNotReject(() => gotoReportTab(page, 'cases'))
  assert.equal(await page.$$eval('#report-bad-cases .bad-case', (nodes) => nodes.length), 4)
  const badCases = await text(page, '#report-bad-cases')
  for (const id of ['M01', 'M08', 'M11', 'S16']) {
    assert.ok(badCases.includes(id), `bad case ${id} missing`)
  }
  assert.match(badCases, /改进验证通过/)
  assert.match(badCases, /仍需优化/)
  assert.match(badCases, /现象/)
  assert.match(badCases, /错误原因/)
  assert.match(badCases, /改进措施/)
  assert.equal(
    await page.$$eval('#report-category-table tbody tr', (nodes) => nodes.length),
    15
  )
  assert.equal(
    await page.$$eval('#report-cases-table tbody tr', (nodes) => nodes.length),
    50
  )
  await gotoReportTab(page, 'benchmarks')
  const benchmarks = await text(page, '#report-benchmarks')
  assert.match(contentText, /性能基准/)
  assert.match(benchmarks, /生成时间/)
  const benchmarkRows = await page.$$eval(
    '#report-benchmarks-table tbody tr',
    (nodes) => nodes.length
  )
  assert.ok(benchmarkRows >= 6, `benchmark table rows expected >= 6, got ${benchmarkRows}`)
  assert.match(benchmarks, /同步入库/)
  assert.match(benchmarks, /实时聚合/)
  assert.match(benchmarks, /未命中/)
  assert.match(benchmarks, /P50/)
  assert.match(benchmarks, /P95/)
  await gotoReportTab(page, 'ablation')
  await noOverflow(page, 'desktop report')
  await shot(page, 'desktop-report.png')
}


async function testMobile(browser, errors, baseUrl) {
  console.log('· mobile viewport (390x844): all views, drawer, no horizontal overflow')
  const context = await browser.createBrowserContext()
  try {
    const page = await context.newPage()
    attachErrorWatch(page, errors)
    page.setDefaultTimeout(30000)
    await page.setViewport(MOBILE)
    await page.goto(baseUrl, { waitUntil: 'networkidle2', timeout: 60000 })
    await page.waitForSelector('nav button[data-view="quote"]', { timeout: 30000 })
    await page.waitForSelector('#q-premium', { timeout: 30000 })
    await waitPremium(page, '360.00')
    const visibleNav = await page.$$eval('nav button[data-view]', (nodes) =>
      nodes.map((node) => ({ view: node.dataset.view, visible: node.offsetParent !== null }))
    )
    assert.equal(visibleNav.length, 4)
    assert.ok(visibleNav.every((item) => item.visible), 'all four nav tabs should be reachable')
    await noOverflow(page, 'mobile quote')
    await shot(page, 'mobile-quote.png')

    // Savings schedule on mobile uses an inner scroll container, not page overflow.
    await click(page, '[data-product="tide"]')
    await waitPremium(page, '10000.00')
    await waitText(page, '#q-maturity', /52,765\.68|52765\.68/)
    await gotoQuoteStep(page, 2)
    await noOverflow(page, 'mobile quote savings')
    await shot(page, 'mobile-quote-savings.png')

    // Embedded assistant knowledge + drawer + result card fit within 390px.
    await page.waitForSelector('#assistant-card #chat-messages', { timeout: 15000 })
    await noOverflow(page, 'mobile advisor')
    let reply = await sendChat(page, '晴湾的等待期和免赔额是多少？')
    if (!LIVE) assert.match(reply, /30/)
    else assert.ok(reply.length > 12, `live mobile knowledge reply too short: ${reply}`)
    await page.evaluate(() => {
      const bubbles = [
        ...document.querySelectorAll('#chat-messages .bubble:not(.me):not(.pending)'),
      ]
      bubbles[bubbles.length - 1].querySelector('.source-chip').click()
    })
    await page.waitForSelector('#ev-body', { visible: true, timeout: 15000 })
    await noOverflow(page, 'mobile evidence drawer')
    const drawerWidth = await page.$eval('.drawer-panel', (node) => node.getBoundingClientRect().width)
    assert.ok(drawerWidth <= 391, `drawer width ${drawerWidth} should fit mobile viewport`)
    await shot(page, 'mobile-drawer.png', false)
    await click(page, '#ev-close')
    await page.waitForFunction(
      () => document.querySelector('#evidence-drawer')?.hidden === true
    )
    reply = await sendChat(
      page,
      '帮我核保晴湾，28岁，职业1类，没有住过院，其他都没有'
    )
    assert.match(reply, /标准承保/)
    const cardText = await text(page, '.uw-card')
    assert.match(cardText, /核保编号/)
    await noOverflow(page, 'mobile underwriting card')
    await shot(page, 'mobile-advisor.png')

    // Orders, admin and report views at mobile width.
    await gotoView(page, 'orders')
    await page.waitForSelector('#orders-list', { timeout: 15000 })
    await page.waitForFunction(
      () =>
        document.querySelector('#orders-list .empty-state') ||
        document.querySelector('#orders-list .order-card'),
      { timeout: 15000 }
    )
    await noOverflow(page, 'mobile orders')
    await shot(page, 'mobile-orders.png')

    await gotoView(page, 'admin')
    await page.waitForSelector('#admin-rate', { timeout: 15000 })
    await page.waitForSelector('#admin-metrics-table tbody tr', { timeout: 20000 })
    await noOverflow(page, 'mobile admin')
    await shot(page, 'mobile-admin.png')

    await gotoView(page, 'report')
    await page.waitForSelector('#report-content [data-testid="metrics-chart"]', {
      timeout: 20000,
    })
    await noOverflow(page, 'mobile report')
    await shot(page, 'mobile-report.png')
  } finally {
    await context.close()
  }
}

async function main() {
  fs.mkdirSync(SHOTS, { recursive: true })
  let staticServer = null
  let baseUrl = ARG_URL
  if (!LIVE) {
    staticServer = await startStaticServer()
    baseUrl = staticServer.url
  } else if (!baseUrl) {
    baseUrl = 'http://127.0.0.1:8180/'
  }

  const browser = await puppeteer.launch({
    headless: true,
    executablePath: CHROME_PATH,
    args: ['--no-sandbox', '--disable-dev-shm-usage', '--hide-scrollbars'],
  })
  const errors = []
  try {
    const page = await browser.newPage()
    attachErrorWatch(page, errors)
    page.setDefaultTimeout(30000)
    await page.setViewport(DESKTOP)
    await page.goto(baseUrl, { waitUntil: 'networkidle2', timeout: 60000 })
    await page.waitForSelector('nav button[data-view="quote"]', { timeout: 30000 })
    if (!LIVE) {
      await testQuoteDesktop(page)
      await testAdvisorDesktop(page)
      await testAdvisorChoiceFlow(browser, baseUrl, errors)
      await testAdvisorEdges(browser, baseUrl, errors)
      await testOrdersDesktop(page)
      await testAdminDesktop(page)
      await testReportDesktop(page)
      await testMobile(browser, errors, baseUrl)
    } else {
      await testQuoteDesktop(page)
      await testAdvisorDesktop(page)
      await testAdvisorChoiceFlow(browser, baseUrl, errors)
      await testAdvisorEdges(browser, baseUrl, errors)
      await testOrdersDesktop(page)
      await testAdminDesktop(page)
      await testReportDesktop(page)
      await testMobile(browser, errors, baseUrl)
    }

    assert.deepEqual(errors, [], `browser errors detected:\n${errors.join('\n')}`)
    if (LIVE) {
      console.log(
        `· live negative-path HTTP 4xx responses observed (expected): ${expectedNetworkNoise.length}`
      )
    }
    console.log(LIVE ? 'UI LIVE OK' : 'UI OFFLINE OK')
  } finally {
    await browser.close()
    if (staticServer) staticServer.server.close()
  }
}

function LiveFlagFromUrl(url) {
  try {
    const parsed = new URL(url)
    return (
      ['127.0.0.1', 'localhost'].includes(parsed.hostname) &&
      parsed.port === '8180'
    )
  } catch {
    return false
  }
}

main().catch((err) => {
  console.error(err)
  process.exitCode = 1
})
