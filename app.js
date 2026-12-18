'use strict'
const el = (id) => document.getElementById(id)
const live = ['127.0.0.1', 'localhost'].includes(location.hostname) && location.port === '8180'
const uid = () => crypto.randomUUID()
const storage = 'tiantian.v1'
const session = JSON.parse(localStorage.getItem(storage) || 'null') || {
  visitor: uid(),
  orders: [],
  views: 0,
  catalog: [
    { id: 'harbor', name: '晴湾住院医疗险', kind: 'HEALTH', rate: 0.0012 },
    { id: 'grove', name: '青林定期寿险', kind: 'LIFE', rate: 0.0008 },
    { id: 'tide', name: '潮汐五年储蓄险', kind: 'SAVING', rate: 0.018 },
  ],
}
const save = () => localStorage.setItem(storage, JSON.stringify(session))
const labels = { HEALTH: '住院医疗', LIFE: '定期寿险', SAVING: '五年储蓄' }
const intros = {
  HEALTH: '一年保障，住院费用按约定报销。',
  LIFE: '十年保障，为家庭预留一份支持。',
  SAVING: '每年年初缴费，查看五年期满金额。',
}
const money = (x) =>
  Number(x).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
const states = { QUEUED: '正在受理', PENDING: '待支付', ISSUED: '已出单', CLOSED: '已关闭' }
let product,
  catalog,
  sandbox = false,
  page = 'home',
  revision = 0,
  timer,
  pending = '',
  topic = ''
function node(tag, text, parent, cls = '') {
  const n = document.createElement(tag)
  n.textContent = text
  n.className = cls
  parent.append(n)
  return n
}
async function api(path, body, headers = {}, method = body ? 'POST' : 'GET') {
  const res = await fetch('/api/' + path, {
    method,
    headers: { 'Content-Type': 'application/json', 'X-Visitor': session.visitor, ...headers },
    body: body ? JSON.stringify(body) : undefined,
  })
  if (!res.ok)
    throw new Error(
      { 403: '管理令牌无效或未启用此功能。', 409: '订单状态已改变，请刷新。', 400: '请检查输入参数。' }[
        res.status
      ] || '服务暂不可用，请检查本地服务。'
    )
  const text = await res.text()
  return text ? JSON.parse(text) : null
}
function error(e) {
  el('status').textContent = e.message
}
function pick(p) {
  product = p
  const saving = p.kind === 'SAVING'
  el('type').textContent = saving ? '储蓄计划' : '保障计划'
  el('title').textContent = p.name
  el('intro').textContent = intros[p.kind]
  el('amountLabel').textContent = saving ? '每年缴费' : '保障额度'
  el('amount').replaceChildren()
  for (const val of saving ? [5000, 10000, 20000] : [100000, 300000, 500000]) {
    el('amount').add(new Option(val.toLocaleString('zh-CN') + ' 元', val))
  }
  el('amount').selectedIndex = 1
  for (const n of el('catalog').children) {
    n.classList.toggle('selected', n.dataset.id === p.id)
    n.setAttribute('aria-pressed', n.dataset.id === p.id)
  }
  quote()
}
function input() {
  return { product: product.id, age: Number(el('age').value), amount: Number(el('amount').value) }
}
async function quote() {
  const current = ++revision
  const { age, amount } = input()
  el('apply').disabled = true
  el('status').textContent = ''
  el('price').textContent = '—'
  el('formula').textContent = ''
  if (!el('quote').checkValidity()) return
  const saving = product.kind === 'SAVING'
  const factor = age <= 30 ? 1 : age <= 45 ? 1.5 : 2.4
  let maturity = 0
  for (let i = 0; i < 5; i++) maturity = (maturity + amount) * (1 + product.rate)
  try {
    const result = live
      ? await api('quote', input())
      : { premium: saving ? amount : amount * product.rate * factor, maturity }
    if (revision !== current) return
    el('price').textContent = money(result.premium)
    el('formula').textContent = saving
      ? '每年年初缴费，按 ' +
        Number((product.rate * 100).toFixed(4)) +
        '% 逐年累积，五年期满示例为 ¥' +
        money(result.maturity) +
        '。'
      : '保额 ' +
        amount +
        ' 元 × 基础费率 ' +
        Number((product.rate * 100).toFixed(4)) +
        '% × 年龄系数 ' +
        factor +
        '。'
    el('quote').querySelector('details').open = saving
    el('apply').disabled = false
  } catch (e) {
    error(e)
  }
}
el('quote').oninput = quote
el('quote').onsubmit = async (e) => {
  e.preventDefault()
  if (el('apply').disabled) return
  el('apply').disabled = true
  const body = input()
  const key = JSON.stringify(body)
  if (session.retry?.key !== key) session.retry = { key, id: uid() }
  save()
  try {
    if (live) await api('orders', body, { 'Idempotency-Key': session.retry.id })
    else
      session.orders.unshift({
        id: uid(),
        title: product.name,
        premium: Number(el('price').textContent.replaceAll(',', '')),
        state: 'PENDING',
        expires: Date.now() + 900000,
      })
    delete session.retry
    save()
    await navigate('orders')
  } catch (e) {
    error(e)
  } finally {
    el('apply').disabled = false
  }
}
async function orders() {
  if (live) return api('orders')
  session.orders.forEach((o) => {
    if (o.state === 'PENDING' && o.expires <= Date.now()) o.state = 'CLOSED'
  })
  save()
  return session.orders
}
async function showOrders() {
  clearTimeout(timer)
  const list = el('orderList')
  const data = await orders()
  if (page !== 'orders') return
  list.replaceChildren()
  if (!data.length) node('button', '去试算第一份保单', list, 'order').onclick = () => navigate('home')
  for (const o of data) {
    const row = node('div', '', list, 'order')
    const text = node('div', '', row)
    node('b', o.title + ' · ' + states[o.state], text)
    node('small', '¥' + money(o.premium) + ' / 年　' + (o.policy || '申请尾号 ' + o.id.slice(-6)), text)
    if (o.state === 'PENDING') {
      node('small', '请于 ' + new Date(o.expires).toLocaleTimeString() + ' 前完成支付', text)
      const pay = node('button', sandbox ? '沙箱支付' : '模拟支付', row, 'primary')
      pay.onclick = async () => {
        pay.disabled = true
        try {
          if (sandbox) {
            const { url } = await api('orders/' + o.id + '/sandbox', {})
            if (new URL(url).origin !== 'https://openapi-sandbox.dl.alipaydev.com')
              throw Error('沙箱地址异常')
            location.assign(url)
            return
          }
          if (live) await api('orders/' + o.id + '/simulate', {})
          else if (o.expires > Date.now()) {
            o.state = 'ISSUED'
            o.policy = 'TT-' + o.id
            save()
          }
          await showOrders()
        } catch (e) {
          error(e)
          pay.disabled = false
        }
      }
    }
  }
  if (data.some((o) => ['PENDING', 'QUEUED'].includes(o.state))) {
    timer = setTimeout(
      () => showOrders().catch(error),
      data.some((o) => o.state === 'QUEUED') ? 750 : 5000
    )
  }
}
async function dashboard() {
  const rows = live ? await api('metrics') : [{ pv: session.views, uv: 1, dau: 1 }]
  el('metricNote').textContent = live
    ? '最近一次日汇总，数据可能延迟。'
    : '当前浏览器累计访问，使用一个虚构会员。'
  const box = el('metrics')
  box.replaceChildren()
  if (!rows.length) node('p', '还没有汇总记录，请稍后再查看。', box)
  for (const v of rows) {
    const row = node('div', '', box, 'stat')
    if (v.day_key) node('small', v.day_key, row)
    for (const [key, label] of [
      ['pv', '浏览量'],
      ['uv', '访客数'],
      ['dau', '活跃会员'],
    ]) {
      node('strong', v[key], node('div', label, row))
    }
  }
  el('edit').value = product.id
  el('edit').onchange()
}
el('edit').onchange = () => (el('rate').value = catalog.find((p) => p.id === el('edit').value).rate)
el('manage').onsubmit = async (e) => {
  e.preventDefault()
  const item = catalog.find((p) => p.id === el('edit').value)
  const rate = Number(el('rate').value)
  try {
    if (live) await api('products', { ...item, rate }, { 'X-Admin': el('token').value }, 'PUT')
    item.rate = rate
    save()
    await quote()
    el('status').textContent = '费率已保存。'
  } catch (e) {
    error(e)
  }
}
async function navigate(next) {
  clearTimeout(timer)
  page = next
  el('status').textContent = ''
  for (const b of document.querySelectorAll('nav button')) {
    b.classList.toggle('selected', b.dataset.page === page)
    el(b.dataset.page).hidden = b.dataset.page !== page
  }
  try {
    if (live) await api('events', { id: uid(), page, member: true })
    else {
      session.views++
      save()
    }
    if (page === 'orders') await showOrders()
    if (page === 'admin') await dashboard()
  } catch (e) {
    error(e)
  }
}
document.querySelectorAll('nav button').forEach((b) => (b.onclick = () => navigate(b.dataset.page)))
el('reset').onclick = () => {
  if (confirm('清除当前浏览器的演示记录并切换为新访客？本地服务中的旧记录不会被删除。')) {
    localStorage.removeItem(storage)
    location.reload()
  }
}
function sample(q) {
  if (q === '取消') {
    pending = ''
    return { answer: '已结束初筛。' }
  }
  if (pending === 'age' && /^(1[89]|[2-5][0-9]|60)$/.test(q)) {
    topic = Number(q)
    pending = 'history'
  } else if (pending === 'history' && ['是', '否'].includes(q)) {
    pending = ''
    return {
      answer:
        topic > 55 || q === '是'
          ? '演示结果为转人工复核。'
          : '演示初筛通过。支付确认后才会出具演示保单。',
    }
  }
  if (pending === 'history') return { answer: '虚构人物过去一年是否住过院？', choices: ['是', '否'] }
  if (pending === 'age' || /核保|初筛/.test(q)) {
    pending = 'age'
    return { answer: '请选择虚构年龄，或输入 18 至 60 的整数。', choices: ['28', '42', '56'] }
  }
  if (/保单|查单/.test(q))
    return {
      answer:
        '本次体验已出单 ' + session.orders.filter((o) => o.policy).length + ' 份，详见「我的保单」。',
    }
  if (/推荐|怎么选/.test(q)) return { answer: '想看住院保障，可以试算晴湾。想了解储蓄，可以试算潮汐。' }
  if (/晴湾|等待期|免赔/.test(q))
    return { answer: '晴湾的演示等待期为 30 天，免赔额为 1000 元。', sources: ['虚构条款 · 晴湾'] }
  if (/储蓄|潮汐/.test(q)) return { answer: '潮汐按年初缴费模拟五年累积，试算过程会列出示例期满金额。' }
  if (/青林|寿险/.test(q)) return { answer: '青林是十年定期寿险，示例没有到期储蓄金。' }
  return { answer: '这里是浏览器交互样例。试试下面的问题，完整的检索与模型功能请运行本地服务。' }
}
function say(text, mine = false, sources = []) {
  const n = node('div', text, el('messages'), mine ? 'bubble me' : 'bubble')
  if (sources?.length) node('small', sources.join(' · '), n)
  el('messages').scrollTop = el('messages').scrollHeight
  return n
}
function choices(list) {
  el('quick').replaceChildren()
  for (const q of list ? [...list, '取消'] : ['晴湾等待期多久？', '帮我核保', '推荐产品', '查保单']) {
    node('button', q, el('quick')).onclick = () => ask(q)
  }
}
async function ask(text) {
  if (!text || el('text').disabled) return
  el('text').value = ''
  el('text').disabled = true
  el('quick').replaceChildren()
  say(text, true)
  const temp = say('正在处理…')
  try {
    const result = live ? await api('chat', { text }) : sample(text)
    temp.remove()
    say(result.answer, false, result.sources)
    choices(result.choices)
  } catch (e) {
    temp.remove()
    say('当前无法取得回答。' + e.message)
    choices()
  } finally {
    el('text').disabled = false
  }
}
el('chat').onsubmit = (e) => {
  e.preventDefault()
  ask(el('text').value.trim())
}
async function init() {
  if (live) {
    el('mode').textContent = '本地联调'
    el('chatMode').textContent = 'LangGraph · 本地服务'
    el('hint').textContent = '使用虚构资料。全栈模式下，问题可能发送到已配置的模型服务。'
    el('keyLabel').hidden = false
    sandbox = (await api('mode')).sandbox
  }
  catalog = live ? await api('products') : session.catalog
  if (!catalog.length) throw Error('暂无上架产品。')
  for (const p of catalog) {
    const b = node('button', labels[p.kind], el('catalog'))
    b.dataset.id = p.id
    b.onclick = () => pick(p)
    el('edit').add(new Option(p.name, p.id))
  }
  pick(catalog.find((p) => p.id === 'harbor') || catalog[0])
  say('你好，我是小保。\n想了解条款，还是体验一次核保？你可以直接选下面的问题。')
  choices()
  await navigate('home')
}
init().catch(error)
