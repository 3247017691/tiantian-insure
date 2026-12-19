import { createClient } from './api.js'
import { uuid, toast, setGlobalStatus, errorText } from './ui.js'
import { mount as mountQuote } from './views/quote.js'
import { mount as mountAdvisor } from './views/advisor.js'
import { mount as mountOrders } from './views/orders.js'
import { mount as mountAdmin } from './views/admin.js'
import { mount as mountReport } from './views/report.js'
import { closeDrawer } from './views/evidence.js'

const SESSION_KEY = ['tti', 'v2', 'session'].join('.')
const OFFLINE_KEY = ['tti', 'v2', 'offline'].join('.')
const VIEW_NAMES = ['quote', 'advisor', 'orders', 'admin', 'report']
const VIEW_MOUNTERS = {
  quote: mountQuote,
  advisor: mountAdvisor,
  orders: mountOrders,
  admin: mountAdmin,
  report: mountReport,
}

function loadSession() {
  try {
    const raw = localStorage.getItem(SESSION_KEY)
    const parsed = raw ? JSON.parse(raw) : null
    if (parsed && typeof parsed === 'object') return parsed
  } catch {
    // fall through to defaults
  }
  return {}
}

class WorkbenchApp {
  constructor() {
    const saved = loadSession()
    this.session = {
      visitor: saved.visitor || uuid(),
      quote: saved.quote || null,
      adminToken: saved.adminToken || '',
      adminKnownPlans: saved.adminKnownPlans || {},
      retry: saved.retry || null,
    }
    this.persistSession()
    this.client = createClient(this.session.visitor)
    this.live = this.client.live
    this.sandbox = false
    this.currentView = null
    this.currentHandle = null
    this.chat = { messages: [], route: null, sources: [], strategy: null, cache_hit: null, lastCard: null, topic: null }
    this.lastSubmittedOrderId = null
    this.navigating = false
  }

  persistSession() {
    try {
      localStorage.setItem(
        SESSION_KEY,
        JSON.stringify({
          visitor: this.session.visitor,
          quote: this.session.quote,
          adminToken: this.session.adminToken,
          adminKnownPlans: this.session.adminKnownPlans,
          retry: this.session.retry,
        })
      )
    } catch {
      // ignore storage failures
    }
  }

  viewFromHash() {
    const raw = (location.hash || '').replace(/^#\/?/, '').trim()
    return VIEW_NAMES.includes(raw) ? raw : 'quote'
  }

  async init() {
    const modeNode = document.getElementById('mode')
    const hintNode = document.getElementById('hint')
    const visitorNode = document.getElementById('visitor-tag')
    try {
      const mode = await this.client.mode()
      this.sandbox = Boolean(mode && mode.sandbox)
    } catch {
      this.sandbox = false
    }
    if (this.live) {
      modeNode.textContent = '本地联调 · Gateway 8180'
      modeNode.classList.add('live')
      hintNode.textContent = this.sandbox
        ? '已连接本地网关（支付宝沙箱模式）。使用虚构资料，问题可能发送到已配置的模型服务。'
        : '已连接本地网关与真实服务（试算、核保、助手与运营接口）。使用虚构资料，请勿输入真实个人信息。'
    } else {
      modeNode.textContent = 'GitHub Pages 离线演示'
      modeNode.classList.remove('live')
      hintNode.textContent =
        '零后端本地演示引擎：V2 产品、四步试算、URule 核保模拟、投保状态机与消融报告均在本机运行，数据保存在浏览器 localStorage。'
    }
    visitorNode.textContent = `访客 ${this.session.visitor.slice(0, 8)}…`
    visitorNode.title = this.session.visitor

    document.querySelectorAll('nav button[data-view]').forEach((button) => {
      button.addEventListener('click', () => this.navigate(button.dataset.view))
    })
    document.getElementById('reset').addEventListener('click', () => this.reset())
    window.addEventListener('hashchange', () => {
      const next = this.viewFromHash()
      if (next !== this.currentView) this.navigate(next)
    })

    await this.navigate(this.viewFromHash(), { initial: true })
    window.__TT = { app: this, client: this.client, mode: this.live ? 'live' : 'offline' }
  }

  async navigate(view, options = {}) {
    if (!VIEW_NAMES.includes(view)) view = 'quote'
    if (this.navigating) return
    this.navigating = true
    try {
      closeDrawer()
      if (this.currentHandle && typeof this.currentHandle.unmount === 'function') {
        try {
          this.currentHandle.unmount()
        } catch {
          // ignore cleanup errors
        }
      }
      this.currentView = view
      this.currentHandle = null
      this.lastSubmittedOrderId = options.highlightOrderId || null
      document.querySelectorAll('nav button[data-view]').forEach((button) => {
        const selected = button.dataset.view === view
        button.classList.toggle('selected', selected)
        button.setAttribute('aria-current', selected ? 'page' : 'false')
      })
      document.querySelectorAll('section.view').forEach((section) => {
        section.hidden = section.id !== `view-${view}`
      })
      if (location.hash !== `#${view}`) {
        history.replaceState(null, '', `#${view}`)
      }
      const root = document.getElementById(`view-${view}`)
      if (root) {
        root.replaceChildren()
        const mounter = VIEW_MOUNTERS[view]
        this.currentHandle = (await mounter(root, this)) || null
      }
      document.title = `天天有保 V2 · ${
        { quote: '产品试算', advisor: 'AI 顾问', orders: '投保单 / 保单', admin: '运营看板', report: '评测报告' }[view]
      }`
      if (!options.initial) {
        this.client
          .event({ id: uuid(), page: view, member: true })
          .catch(() => {})
      }
      setGlobalStatus('')
    } catch (err) {
      setGlobalStatus(errorText(err), 'error')
      toast(errorText(err), 'error')
    } finally {
      this.navigating = false
    }
  }

  async submitOrder(body) {
    const key = JSON.stringify(body)
    if (!this.session.retry || this.session.retry.key !== key) {
      this.session.retry = { key, id: uuid() }
      this.persistSession()
    }
    const order = await this.client.submitOrder(body, this.session.retry.id)
    this.session.retry = null
    this.persistSession()
    this.lastSubmittedOrderId = order.id
    return order
  }

  applyUnderwriting(card) {
    if (!card) return
    const order = card.order || {}
    const productId = card.productId || order.product
    const planId = card.planId || card.defaultPlanId || order.planId || null
    const age = card.age ?? order.age ?? 28
    const occupationClass = card.occupationClass ?? order.occupationClass ?? 1
    const existing = this.session.quote || {}
    this.session.quote = {
      ...existing,
      productId,
      planId,
      underwriting: {
        underwritingId: card.underwritingId,
        decision: card.decision,
        decisionLabel: card.decisionLabel,
        summary: card.summary,
        matchedRules: card.matchedRules || [],
        productId,
        age,
        occupationClass,
      },
      form: {
        ...(existing.form || {}),
        age,
        occupationClass,
      },
      prefill: {
        productId,
        planId,
        age,
        occupationClass,
      },
    }
    this.persistSession()
    toast(`已带入核保结论 ${card.underwritingId?.slice(0, 8)}…，可继续试算并提交投保单`, 'success')
    return this.navigate('quote')
  }

  openProductQuote(productId) {
    this.session.quote = {
      productId,
      planId: null,
      form: null,
      underwriting: null,
    }
    this.persistSession()
    return this.navigate('quote')
  }

  reset() {
    const ok = window.confirm(
      '清除当前浏览器的演示记录并切换为新访客？已提交到本地服务的记录不会被删除。'
    )
    if (!ok) return
    try {
      localStorage.removeItem(SESSION_KEY)
      localStorage.removeItem(OFFLINE_KEY)
    } catch {
      // ignore
    }
    location.hash = '#quote'
    location.reload()
  }
}

const app = new WorkbenchApp()
app.init().catch((err) => {
  const node = document.getElementById('status')
  if (node) {
    node.textContent = errorText(err)
    node.className = 'global-status status-error'
  }
  document.body.dataset.appError = '1'
})
