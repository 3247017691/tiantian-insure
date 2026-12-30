import {
  h,
  mount as mountDom,
  clear,
  badge,
  toast,
  errorText,
  formatTime,
  decisionMeta,
} from '../ui.js'
import { openDrawer } from './evidence.js'

const ROUTE_LABELS = {
  knowledge: '条款问答',
  underwrite: '智能核保',
  recommend: '产品推荐',
  policy: '保单查询',
  chitchat: '日常咨询',
}

const FIELD_LABELS = {
  product: '选择产品',
  age: '被保人年龄',
  occupationClass: '职业等级',
  admitted: '既往住院史',
  diseases: '健康告知',
}

const QUICK_PROMPTS = [
  '晴湾等待期多久？',
  '帮我核保',
  '推荐医疗险',
  '查我的保单',
]

function ensureChat(app) {
  if (!app.chat.messages) app.chat.messages = []
  if (!app.chat.route) app.chat.route = null
  if (!app.chat.sources) app.chat.sources = []
  return app.chat
}

function acceptanceBadge(decision) {
  const meta = decisionMeta(decision)
  return badge(meta.label || decision || '未知', meta.tone)
}

function renderSlotCard(result, onChoose) {
  const card = h('div', { class: 'slot-card', dataset: { field: result.field || '' } })
  const header = h(
    'div',
    { class: 'badge-row' },
    badge(FIELD_LABELS[result.field] || result.field, 'info'),
    result.productName ? badge(result.productName, 'neutral') : null,
    result.remaining?.length ? badge(`剩余 ${result.remaining.length} 项`, 'neutral') : null
  )
  const choices = h('div', { class: 'choice-grid' })
  for (const choice of result.choices || []) {
    choices.append(
      h('button', {
        type: 'button',
        class: 'choice-btn',
        dataset: { choice },
        text: choice,
        on: { click: () => onChoose(choice) },
      })
    )
  }
  choices.append(
    h('button', {
      type: 'button',
      class: 'choice-btn cancel',
      dataset: { cancel: 'true' },
      text: '取消',
      on: { click: () => onChoose('取消') },
    })
  )
  card.append(
    header,
    h('div', { class: 'field-hint', text: '点击选项或直接输入回答。' }),
    choices
  )
  return card
}

function renderResultCard(card, onApply) {
  const meta = decisionMeta(card.decision)
  const node = h('div', {
    class: `uw-card${meta.cardClass}`,
    dataset: { decision: card.decision || '' },
  })
  const actions = h('div', { class: 'badge-row' })
  if (meta.canApply) {
    actions.append(
      h('button', {
        type: 'button',
        class: 'primary',
        dataset: { testid: 'apply-underwriting', underwritingId: card.underwritingId },
        text: '带入投保',
        on: { click: () => onApply(card) },
      })
    )
  } else {
    actions.append(
      h('span', { class: 'field-hint', text: '核保未通过，暂不可提交投保。' })
    )
  }
  node.append(
    h(
      'div',
      { class: 'uw-card-head' },
      h('span', { class: 'uw-card-title', text: '核保结论' }),
      h('span', { class: 'badge-row' }, acceptanceBadge(card.decision), actions)
    ),
    h(
      'div',
      { class: 'uw-meta' },
      h(
        'div',
        { class: 'span-full' },
        h('span', { text: '核保编号' }),
        h('b', { class: 'mono uw-id', text: card.underwritingId || '—' })
      ),
      h(
        'div',
        {},
        h('span', { text: '核保结论' }),
        h('b', { text: card.decisionLabel || meta.label || card.decision })
      ),
      h(
        'div',
        {},
        h('span', { text: '产品' }),
        h('b', { text: card.productName || card.productId || '—' })
      ),
      h(
        'div',
        {},
        h('span', { text: '被保人' }),
        h('b', {
          text: `${card.age ?? '—'} 岁 · ${card.occupationClass ?? '—'} 类 · ${
            card.admitted ? '有住院史' : '无住院史'
          }`,
        })
      ),
      h(
        'div',
        {},
        h('span', { text: '健康告知阳性项' }),
        h('b', { text: card.diseases?.length ? card.diseases.join('、') : '无' })
      ),
      h(
        'div',
        {},
        h('span', { text: '命中规则' }),
        h('b', { text: (card.matchedRules || []).join('、') || '—' })
      ),
      h('div', {}, h('span', { text: '结论说明' }), h('b', { text: card.summary || '—' })),
      h(
        'div',
        {},
        h('span', { text: '可选方案' }),
        h('b', { text: `${(card.plans || []).length} 个在售方案` })
      ),
      h('div', {}, h('span', { text: '有效期至' }), h('b', { text: formatTime(card.expiresAt) }))
    )
  )
  return node
}

export function mountAssistant(container, app, options = {}) {
  const chat = ensureChat(app)
  let disposed = false
  let busy = false
  let expanded = Boolean(options.initialExpanded)

  if (!chat.messages.length) {
    chat.messages.push({
      role: 'assistant',
      greeting: true,
      text: '你好，我是小保。\n想了解保障条款、办理健康核保，或查看产品推荐与保单？可以直接点下方问题。',
      result: { route: 'chitchat', answer: '', sources: [] },
    })
  }

  const expandBtn = h('button', {
    type: 'button',
    class: 'expand-btn',
    id: 'chat-expand',
    text: expanded ? '收起对话' : '放大对话',
    attrs: { 'aria-pressed': expanded ? 'true' : 'false' },
    on: { click: () => setExpanded(!expanded) },
  })

  const messagesBox = h('div', {
    class: 'chat-messages',
    id: 'chat-messages',
    attrs: { role: 'log', 'aria-label': '小保助手对话' },
  })

  const quickBox = h('div', { class: 'chat-quick', id: 'chat-quick' })
  for (const prompt of QUICK_PROMPTS) {
    quickBox.append(
      h('button', {
        type: 'button',
        class: 'quick-btn',
        text: prompt,
        on: { click: () => sendMessage(prompt) },
      })
    )
  }

  const input = h('input', {
    id: 'chat-input',
    type: 'text',
    attrs: {
      maxlength: '300',
      autocomplete: 'off',
      placeholder: '问问小保…',
      'aria-label': '向小保提问',
    },
  })
  const sendBtn = h('button', {
    type: 'submit',
    class: 'primary',
    id: 'chat-send',
    attrs: { 'aria-label': '发送' },
    text: '↑',
  })
  const form = h('form', { class: 'chat-form', id: 'chat-form' }, input, sendBtn)

  const card = h(
    'div',
    { class: 'assistant-card', id: 'assistant-card' },
    h(
      'div',
      { class: 'chat-header' },
      h(
        'div',
        { class: 'chat-title' },
        h('div', {
          class: 'advisor-avatar',
          attrs: { 'aria-hidden': 'true' },
          html: `<svg width="38" height="38" viewBox="0 0 46 46"><circle cx="23" cy="23" r="23" fill="#d8f1eb"/><path d="M8 26q0-14 15-14t15 14v7H8Z" fill="#0c665d"/><rect x="12" y="20" width="22" height="10" rx="5" fill="#fff"/><path d="M19 24v2m8-2v2M23 12V8" stroke="#084d46" stroke-width="2.5" stroke-linecap="round"/><circle cx="23" cy="8" r="3" fill="#f59e0b"/></svg>`,
        }),
        h(
          'div',
          {},
          h('h2', { text: '小保助手' }),
          h('small', { text: '条款问答 · 健康核保' })
        )
      ),
      expandBtn
    ),
    messagesBox,
    quickBox,
    form
  )

  mountDom(container, card)

  function setExpanded(next) {
    expanded = Boolean(next)
    expandBtn.textContent = expanded ? '收起对话' : '放大对话'
    expandBtn.setAttribute('aria-pressed', expanded ? 'true' : 'false')
    if (typeof options.onToggleExpand === 'function') {
      options.onToggleExpand(expanded)
    }
    scrollMessagesToBottom()
  }

  function renderAssistantBubble(message) {
    const result = message.result || {
      route: 'chitchat',
      answer: message.text,
      sources: [],
    }
    const bubble = h('div', { class: 'bubble' })
    bubble.append(h('div', { text: message.text || result.answer || '' }))

    if (!message.greeting && result.route) {
      const meta = h('div', { class: 'bubble-meta' })
      meta.append(
        h('span', {
          class: `badge ${result.route === 'underwrite' ? 'badge-info' : 'badge-neutral'}`,
          dataset: { testid: 'route-badge', intent: result.route },
          text: ROUTE_LABELS[result.route] || result.route,
        })
      )
      if (result.strategy) {
        meta.append(
          h('span', {
            class: 'badge badge-info',
            dataset: { testid: 'strategy-badge' },
            text: `策略 ${result.strategy}`,
          })
        )
      }
      if (result.cache_hit !== undefined && result.cache_hit !== null) {
        meta.append(
          h('span', {
            class: `badge ${result.cache_hit ? 'badge-success' : 'badge-neutral'}`,
            dataset: { testid: 'cache-badge' },
            text: result.cache_hit ? '缓存命中' : '缓存未命中',
          })
        )
      }
      for (const source of result.sources || []) {
        meta.append(
          h('button', {
            type: 'button',
            class: 'source-chip',
            dataset: { source },
            title: `查看出处：${source}`,
            text: source,
            on: { click: () => openDrawer(source) },
          })
        )
      }
      if (meta.childNodes.length) bubble.append(meta)
    }

    if (result.type === 'underwriting_slot' || (result.field && result.choices)) {
      bubble.append(renderSlotCard(result, (choice) => sendMessage(choice)))
    } else if (result.type === 'underwriting_result' && result.card) {
      bubble.append(renderResultCard(result.card, (c) => app.applyUnderwriting(c)))
    } else if (result.type === 'underwriting_error') {
      bubble.append(
        h('div', { class: 'error-box', text: result.answer || '核保评估失败，请稍后重试。' })
      )
    }

    if (result.recommendations?.length) {
      const list = h('div', { class: 'rec-list' })
      for (const rec of result.recommendations) {
        list.append(
          h(
            'div',
            { class: 'rec-card' },
            h(
              'div',
              {},
              h('b', { text: rec.name }),
              h('div', { class: 'field-hint', text: rec.kindLabel || rec.kind })
            ),
            h('button', {
              type: 'button',
              class: 'ghost',
              text: '去试算',
              on: { click: () => app.openProductQuote(rec.id) },
            })
          )
        )
      }
      bubble.append(list)
    }

    if (result.route === 'policy') {
      const policies = result.policies || []
      const manual = result.manualReviewOrders || []
      const box = h('div', { class: 'policy-card' })
      box.append(
        h(
          'div',
          { class: 'badge-row' },
          badge(`已出单 ${policies.length}`, 'success'),
          badge(`待人工核保 ${manual.length}`, 'review')
        ),
        h(
          'div',
          { class: 'field-hint' },
          policies.length
            ? `保单：${policies.map((o) => `${o.title}（${o.policy}）`).join('、')}`
            : '暂无已出单保单'
        ),
        manual.length
          ? h('div', {
              class: 'field-hint',
              text: `待人工核保：${manual
                .map((o) => `${o.title}（尾号 ${String(o.id).slice(-6)}）`)
                .join('、')}`,
            })
          : null,
        h('button', {
          type: 'button',
          class: 'ghost',
          text: '查看我的保单',
          on: { click: () => app.navigate('orders') },
        })
      )
      bubble.append(box)
    }
    return bubble
  }

  function renderMessages() {
    clear(messagesBox)
    for (const message of chat.messages) {
      if (message.role === 'user') {
        messagesBox.append(h('div', { class: 'bubble me', text: message.text }))
      } else if (message.pending) {
        messagesBox.append(
          h('div', { class: 'bubble pending', text: message.text || '正在思考…' })
        )
      } else {
        messagesBox.append(renderAssistantBubble(message))
      }
    }
  }

  function scrollMessagesToBottom() {
    messagesBox.scrollTop = messagesBox.scrollHeight
    if (typeof requestAnimationFrame === 'function') {
      requestAnimationFrame(() => {
        messagesBox.scrollTop = messagesBox.scrollHeight
      })
    }
  }

  async function sendMessage(rawText) {
    const textValue = String(rawText ?? '').trim()
    if (!textValue || busy) return
    busy = true
    input.disabled = true
    sendBtn.disabled = true
    chat.messages.push({ role: 'user', text: textValue })
    const pending = { role: 'assistant', pending: true, text: '正在思考…' }
    chat.messages.push(pending)
    renderMessages()
    scrollMessagesToBottom()
    try {
      const result = await app.client.chat(textValue)
      const index = chat.messages.indexOf(pending)
      if (index >= 0) chat.messages.splice(index, 1)
      const answer = result?.answer || '（无回答）'
      chat.messages.push({ role: 'assistant', text: answer, result })
      chat.route = result?.route || 'chitchat'
      chat.sources = result?.sources || []
      chat.strategy = result?.strategy || null
      chat.cacheHit = result?.cache_hit ?? null
      chat.lastCard = result?.card || null
      if (result?.topic) chat.topic = result.topic
    } catch (err) {
      const index = chat.messages.indexOf(pending)
      if (index >= 0) chat.messages.splice(index, 1)
      const messageText = `当前无法取得回答。${errorText(err)}`
      chat.messages.push({
        role: 'assistant',
        text: messageText,
        result: { route: 'chitchat', answer: messageText, sources: [] },
      })
      chat.route = 'chitchat'
      chat.sources = []
      toast(messageText, 'error')
    } finally {
      busy = false
      input.disabled = false
      sendBtn.disabled = false
      if (!disposed) {
        input.value = ''
        renderMessages()
        scrollMessagesToBottom()
        input.focus()
      }
    }
  }

  form.addEventListener('submit', (event) => {
    event.preventDefault()
    const value = input.value
    input.value = ''
    sendMessage(value)
  })

  renderMessages()
  scrollMessagesToBottom()
  setExpanded(expanded)

  app.advisorControl = {
    send: (text) => sendMessage(text),
    setExpanded,
  }

  if (app.pendingAdvisorPrompt) {
    const pending = app.pendingAdvisorPrompt
    app.pendingAdvisorPrompt = null
    sendMessage(pending)
  }

  return {
    unmount() {
      disposed = true
      chat.messages = chat.messages.filter((message) => !message.pending)
      if (app.advisorControl) app.advisorControl = null
    },
  }
}

export function mount(root, app) {
  return mountAssistant(root, app, { initialExpanded: true })
}
