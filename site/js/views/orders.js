import {
  h,
  mount as mountDom,
  clear,
  money,
  formatTime,
  countdown,
  badge,
  toast,
  errorText,
  stateLabel,
  statusTone,
} from '../ui.js'
import { renderSnapshot } from './snapshot.js'

function renderProgress(order) {
  const manual =
    order.state === 'UNDERWRITING_REVIEW' ||
    order.snapshot?.underwriting?.decision === 'MANUAL_REVIEW'
  const steps = manual
    ? ['UNDERWRITING_REVIEW', 'PENDING', 'ISSUED']
    : ['QUEUED', 'PENDING', 'ISSUED']
  const activeIndex = steps.indexOf(order.state)
  const wrap = h('div', { class: 'state-progress', dataset: { state: order.state } })
  steps.forEach((code, index) => {
    if (index > 0) wrap.append(h('span', { class: 'progress-arrow', text: '→' }))
    let cls = 'progress-node'
    if (order.state === 'CLOSED') {
      cls += ''
    } else if (index < activeIndex) {
      cls += ' done'
    } else if (index === activeIndex) {
      cls += ' active'
      if (code === 'PENDING') cls += ' warning'
      if (code === 'UNDERWRITING_REVIEW') cls += ' review'
    }
    wrap.append(
      h('span', {
        class: cls,
        dataset: { node: code },
        text: stateLabel(code),
      })
    )
  })
  if (order.state === 'CLOSED') {
    wrap.append(
      h('span', { class: 'progress-arrow', text: '→' }),
      h('span', {
        class: 'progress-node active danger',
        dataset: { node: 'CLOSED' },
        text: stateLabel('CLOSED'),
      })
    )
  }
  return wrap
}

export function mount(root, app) {
  let orders = []
  let disposed = false
  let refreshing = false
  let timer = null
  let ticker = null
  let payingId = null
  let actionError = ''
  let expiredRefreshScheduled = false

  const countsBox = h('div', { class: 'badge-row', id: 'orders-counts' })
  const refreshBtn = h('button', {
    type: 'button',
    class: 'ghost',
    id: 'orders-refresh',
    text: '刷新',
    on: { click: () => refresh() },
  })
  const goQuoteBtn = h('button', {
    type: 'button',
    class: 'ghost',
    text: '去试算',
    on: { click: () => app.navigate('quote') },
  })
  const errorBox = h('div', { class: 'error-box', id: 'orders-error', hidden: true })
  const listBox = h('div', { class: 'orders-list', id: 'orders-list' })

  mountDom(
    root,
    h(
      'div',
      { class: 'panel' },
      h(
        'div',
        { class: 'orders-head' },
        h(
          'div',
          {},
          h('h2', { class: 'section-title', text: '投保单与保单中心' }),
          h('p', {
            class: 'section-sub',
            text: `访客 ${app.session.visitor.slice(0, 8)}… · 投保单状态机：QUEUED → PENDING → ISSUED / CLOSED，人工复核分支 UNDERWRITING_REVIEW`,
          })
        ),
        h('div', { class: 'section-actions' }, countsBox, refreshBtn, goQuoteBtn)
      )
    ),
    errorBox,
    listBox
  )

  function renderCounts() {
    clear(countsBox)
    const groups = [
      ['全部', orders.length, 'neutral'],
      [stateLabel('PENDING'), orders.filter((o) => o.state === 'PENDING').length, 'warning'],
      [stateLabel('UNDERWRITING_REVIEW'), orders.filter((o) => o.state === 'UNDERWRITING_REVIEW').length, 'review'],
      [stateLabel('ISSUED'), orders.filter((o) => o.state === 'ISSUED').length, 'success'],
      [stateLabel('CLOSED'), orders.filter((o) => o.state === 'CLOSED').length, 'muted'],
    ]
    for (const [label, count, tone] of groups) {
      countsBox.append(h('span', { class: `badge badge-${tone}`, text: `${label} ${count}` }))
    }
  }

  function showError(message) {
    errorBox.textContent = message
    errorBox.hidden = !message
  }

  function renderTicker() {
    for (const node of root.querySelectorAll('.countdown[data-expires]')) {
      const expires = Number(node.dataset.expires)
      const remaining = expires - Date.now()
      node.textContent = countdown(remaining)
      if (remaining <= 0 && !node.dataset.expired) {
        node.dataset.expired = '1'
        node.textContent = '00:00'
        if (!expiredRefreshScheduled) {
          expiredRefreshScheduled = true
          setTimeout(() => {
            expiredRefreshScheduled = false
            refresh({ silent: true })
          }, 900)
        }
      }
    }
  }

  async function payOrder(order, button) {
    if (payingId) return
    payingId = order.id
    actionError = ''
    showError('')
    if (button) {
      button.disabled = true
      button.textContent = '支付处理中…'
    }
    try {
      if (app.live && app.sandbox) {
        const result = await app.client.sandboxPay(order.id)
        const url = result?.url || ''
        if (!url.startsWith('https://openapi-sandbox.dl.alipaydev.com/')) {
          throw new Error('沙箱地址异常')
        }
        location.assign(url)
        return
      }
      const updated = await app.client.simulatePay(order.id)
      toast(
        updated?.policy
          ? `支付确认成功，保单号 ${updated.policy}`
          : '支付确认成功',
        'success'
      )
      await refresh({ silent: true })
    } catch (err) {
      actionError = errorText(err)
      showError(actionError)
      toast(actionError, 'error')
    } finally {
      payingId = null
      if (!disposed) render()
    }
  }

  function renderOrder(order) {
    const card = h('article', {
      class: `panel order-card${app.lastSubmittedOrderId === order.id ? ' highlight' : ''}`,
      dataset: { orderId: order.id, state: order.state },
    })
    const policy = order.policy
    const badgeNode = h('span', {
      class: `badge badge-${statusTone(order.state)} state-badge`,
      dataset: { state: order.state },
      text: stateLabel(order.state),
    })
    const top = h(
      'div',
      { class: 'order-top' },
      h(
        'div',
        {},
        h(
          'div',
          { class: 'order-title' },
          h('h3', { text: order.title }),
          badgeNode,
          order.state === 'ISSUED' ? badge('保单已生效', 'success') : null
        ),
        h('div', {
          class: 'order-sub break',
          text: `投保单号 ${order.id} · 提交时间 ${formatTime(order.snapshot?.capturedAt)} · 幂等请求号已防重`,
        })
      ),
      h(
        'div',
        { class: 'order-side' },
        h('span', { class: 'order-price', text: `¥ ${money(order.premium)}` }),
        h('span', { class: 'field-hint', text: '锁定年交保费' })
      )
    )
    card.append(top, renderProgress(order))

    if (order.state === 'UNDERWRITING_REVIEW') {
      card.append(
        h('div', {
          class: 'review-hint',
          text: '等待运营人工审核：审核通过后流转为 PENDING 并重置支付过期窗口；审核拒绝或复核超时（到达 expires 截止时间）则关单为 CLOSED。待人工核保期间禁止模拟支付与支付宝沙箱下单。',
        })
      )
    }

    if (order.state === 'PENDING') {
      const expired = order.expires <= Date.now()
      const payBtn = h('button', {
        type: 'button',
        class: 'primary',
        dataset: { testid: 'pay-order', orderId: order.id },
        disabled: expired || Boolean(payingId),
        text: expired ? '已过期等待关单' : app.sandbox && app.live ? '沙箱支付' : '模拟支付',
      })
      payBtn.addEventListener('click', () => payOrder(order, payBtn))
      card.append(
        h(
          'div',
          { class: 'pay-row' },
          h('span', { text: '请在支付期限内完成确认：' }),
          h('span', {
            class: 'countdown',
            dataset: { expires: String(order.expires) },
            text: countdown(order.expires - Date.now()),
          }),
          h('span', { text: `（截止 ${formatTime(order.expires)}）` }),
          payBtn
        )
      )
    } else if (order.state === 'QUEUED') {
      card.append(
        h(
          'div',
          { class: 'pay-row' },
          h('span', { text: '异步受理中，等待进入 PENDING；' }),
          h('span', {
            class: 'countdown',
            dataset: { expires: String(order.expires) },
            text: countdown(order.expires - Date.now()),
          }),
          h('button', {
            type: 'button',
            class: 'primary',
            dataset: { testid: 'pay-order', orderId: order.id },
            disabled: true,
            text: '等待受理…',
          })
        )
      )
    } else if (order.state === 'UNDERWRITING_REVIEW') {
      card.append(
        h(
          'div',
          { class: 'pay-row' },
          h('button', {
            type: 'button',
            class: 'primary',
            dataset: { testid: 'pay-order', orderId: order.id },
            disabled: true,
            text: '待人工核保（暂不可支付）',
          }),
          h('span', { text: '运营审核通过后可继续支付；当前支付动作已禁用。' })
        )
      )
    } else if (order.state === 'ISSUED') {
      card.append(
        h(
          'div',
          { class: 'policy-box' },
          h(
            'div',
            {},
            h('div', { class: 'field-hint', text: '保单号（唯一凭证）' }),
            h('div', { class: 'policy-no', text: policy || `TT-${order.id}` })
          ),
          h('div', {
            class: 'field-hint',
            text: '支付确认成功并生成唯一保单；同一投保单重复确认不会产生第二份保单。',
          })
        )
      )
    } else if (order.state === 'CLOSED') {
      card.append(
        h('div', {
          class: 'info-box',
          text: '投保单已关闭（CLOSED）：支付超时、人工复核拒绝或复核超时；关单不影响已出单的 ISSUED 保单。',
        })
      )
    }

    const details = h('details', { class: 'snapshot-details', open: true })
    details.append(
      h(
        'summary',
        {},
        h('span', { text: '锁价快照（不可变）' }),
        h('span', {
          class: 'field-hint',
          text: `v${order.snapshot?.version ?? 1} · 固化于 ${formatTime(
            order.snapshot?.capturedAt
          )} · 锁定保费 ¥ ${money(order.premium)}${
            order.snapshot?.underwriting
              ? ` · 核保 ${order.snapshot.underwriting.decision}`
              : ''
          }`,
        })
      ),
      renderSnapshot(order.snapshot)
    )
    card.append(details)
    return card
  }

  function render() {
    renderCounts()
    clear(listBox)
    if (!orders.length) {
      listBox.append(
        h(
          'div',
          { class: 'panel empty-state' },
          h('b', { text: '还没有投保单或保单' }),
          h('span', {
            text: '前往产品试算选择保障方案并提交投保单，或在 AI 顾问完成核保后一键带入投保。',
          }),
          h('button', {
            type: 'button',
            class: 'primary',
            text: '去试算第一份投保单',
            on: { click: () => app.navigate('quote') },
          })
        )
      )
      return
    }
    for (const order of orders) {
      listBox.append(renderOrder(order))
    }
    renderTicker()
  }

  function schedule() {
    clearTimeout(timer)
    if (disposed) return
    if (orders.some((order) => order.state === 'QUEUED')) {
      timer = setTimeout(() => refresh({ silent: true }), 600)
    } else if (orders.some((order) => order.state === 'PENDING')) {
      timer = setTimeout(() => refresh({ silent: true }), 2500)
    } else if (orders.some((order) => order.state === 'UNDERWRITING_REVIEW')) {
      timer = setTimeout(() => refresh({ silent: true }), 5000)
    }
  }

  async function refresh(options = {}) {
    if (disposed || refreshing) return
    refreshing = true
    try {
      const list = await app.client.listOrders()
      if (disposed) return
      orders = Array.isArray(list) ? list : []
      actionError = ''
      showError('')
      render()
      schedule()
    } catch (err) {
      if (disposed) return
      showError(errorText(err))
      schedule()
    } finally {
      refreshing = false
    }
  }

  ticker = setInterval(renderTicker, 250)
  refresh()

  return {
    unmount() {
      disposed = true
      clearTimeout(timer)
      clearInterval(ticker)
    },
  }
}
