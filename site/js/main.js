import { createClient } from './api.js'
import { uuid, toast, setGlobalStatus, errorText } from './ui.js'
import { mount as mountQuote } from './views/quote.js'
import { mount as mountOrders } from './views/orders.js'
import { mount as mountAdmin } from './views/admin.js'
import { mount as mountReport } from './views/report.js'
import { closeDrawer } from './views/evidence.js'

const SESSION_KEY = ['tti', 'v2', 'session'].join('.')
const OFFLINE_KEY = ['tti', 'v2', 'offline'].join('.')
const VIEW_NAMES = ['quote', 'orders', 'admin', 'report']
const VIEW_MOUNTERS = {
  quote: mountQuote,
  orders: mountOrders,
  admin: mountAdmin,
  report: mountReport,
}
const VIEW_TITLES = {
  quote: '产品试算',
  orders: '我的保单',
  admin: '运营看板',
  report: '评测报告',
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
    this.chat = {
      messages: [],
      route: null,
      sources: [],
      strategy: null,
      cache_hit: null,
      lastCard: null,
      topic: null,
    }
    this.lastSubmittedOrderId = null
    this.pendingAdvisorPrompt = null
    this.expandAdvisorOnLoad = false
    this.quoteSync = null
    this.advisorControl = null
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
    if (raw === 'advisor') {
      this.expandAdvisorOnLoad = true
      return 'quote'
    }
    return VIEW_NAMES.includes(raw) ? raw : 'quote'
  }

  async init() {
    const modeNode = document.getElementById('mode')
    try {
      const mode = await this.client.mode()
      this.sandbox = Boolean(mode && mode.sandbox)
    } catch {
      this.sandbox = false
    }
    const visitorBrief = `访客 ${this.session.visitor.slice(0, 8)}…`
    if (modeNode) {
      if (this.live) {
        modeNode.textContent = '本地联调'
        modeNode.classList.add('live')
        modeNode.title = this.sandbox
          ? `${visitorBrief} · 本地网关（支付宝沙箱模式）`
          : `${visitorBrief} · 已连接本地网关`
      } else {
        modeNode.textContent = '离线演示'
        modeNode.classList.remove('live')
        modeNode.title = `${visitorBrief} · 浏览器本地演示引擎`
      }
    }

    document.querySelectorAll('nav button[data-view]').forEach((button) => {
      button.addEventListener('click', () => this.navigate(button.dataset.view))
    })
    document.getElementById('reset').addEventListener('click', () => this.reset())
    window.addEventListener('hashchange', () => {
      const raw = (location.hash || '').replace(/^#\/?/, '').trim()
      if (raw === 'advisor') {
        this.navigate('quote', { expandAdvisor: true })
        return
      }
      const next = this.viewFromHash()
      if (next !== this.currentView) this.navigate(next)
    })

    await this.navigate(this.viewFromHash(), { initial: true })
    window.__TT = { app: this, client: this.client, mode: this.live ? 'live' : 'offline' }
  }

  async navigate(view, options = {}) {
    if (view === 'advisor') {
      view = 'quote'
      options = { ...options, expandAdvisor: true }
    }
    if (!VIEW_NAMES.includes(view)) view = 'quote'
    if (this.navigating) return
    this.navigating = true
    try {
      closeDrawer()
      if (this.currentView === view && view === 'quote' && this.advisorControl && options.expandAdvisor !== undefined) {
        this.advisorControl.setExpanded(Boolean(options.expandAdvisor))
        return
      }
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
      if (options.expandAdvisor) this.expandAdvisorOnLoad = true
      document.querySelectorAll('nav button[data-view]').forEach((button) => {
        const selected = button.dataset.view === view
        button.classList.toggle('selected', selected)
        if (selected) button.setAttribute('aria-current', 'page')
        else button.removeAttribute('aria-current')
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
      document.title = `${VIEW_TITLES[view] || '产品试算'} · 天天有保`
      if (!options.initial) {
        this.client.event({ id: uuid(), page: view, member: true }).catch(() => {})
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
      step: 3,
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
    if (this.advisorControl) this.advisorControl.setExpanded(false)
    toast(`已带入核保结论 ${card.underwritingId?.slice(0, 8)}…`, 'success')
    if (this.currentView === 'quote' && typeof this.quoteSync === 'function') {
      return this.quoteSync()
    }
    return this.navigate('quote')
  }

  startUnderwriting(productName) {
    const prompt = productName ? `帮我核保${productName}` : '帮我核保'
    if (this.currentView === 'quote' && this.advisorControl) {
      this.advisorControl.send(prompt)
      const card = document.getElementById('assistant-card')
      if (card && window.innerWidth <= 1020) {
        card.scrollIntoView({ behavior: 'smooth', block: 'start' })
      }
      return
    }
    this.pendingAdvisorPrompt = prompt
    return this.navigate('quote')
  }

  openProductQuote(productId) {
    this.session.quote = {
      step: 1,
      productId,
      planId: null,
      form: null,
      underwriting: null,
    }
    this.persistSession()
    if (this.advisorControl) this.advisorControl.setExpanded(false)
    if (this.currentView === 'quote' && typeof this.quoteSync === 'function') {
      return this.quoteSync()
    }
    return this.navigate('quote')
  }

  reset() {
    const ok = window.confirm('清除当前演示记录并开启新会话？')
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
