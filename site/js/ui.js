/** Small DOM, formatting and feedback helpers shared by the workbench views. */

export function h(tag, props = {}, ...children) {
  const node = document.createElement(tag)
  if (props) {
    for (const [key, value] of Object.entries(props)) {
      if (value == null || value === false) continue
      if (key === 'class') node.className = value
      else if (key === 'text') node.textContent = value
      else if (key === 'dataset') Object.assign(node.dataset, value)
      else if (key === 'on') {
        for (const [event, handler] of Object.entries(value)) {
          node.addEventListener(event, handler)
        }
      } else if (key === 'html') node.innerHTML = value
      else if (key === 'style') {
        if (typeof value === 'string') node.setAttribute('style', value)
        else Object.assign(node.style, value)
      } else if (key === 'value') {
        node.value = value
      } else if (
        key === 'checked' ||
        key === 'disabled' ||
        key === 'selected' ||
        key === 'hidden' ||
        key === 'open' ||
        key === 'required'
      ) {
        node[key] = Boolean(value)
      } else if (key === 'attrs') {
        for (const [attr, attrValue] of Object.entries(value)) {
          if (attrValue != null) node.setAttribute(attr, String(attrValue))
        }
      } else {
        node.setAttribute(key, String(value))
      }
    }
  }
  append(node, children)
  return node
}

export function append(parent, children) {
  for (const child of children.flat(Infinity)) {
    if (child == null || child === false || child === undefined) continue
    parent.append(child instanceof Node ? child : document.createTextNode(String(child)))
  }
}

export function clear(node) {
  while (node.firstChild) node.removeChild(node.firstChild)
  return node
}

export function mount(root, ...children) {
  clear(root)
  append(root, children)
  return root
}

export function money(value, digits = 2) {
  if (value == null || value === '' || Number.isNaN(Number(value))) return '—'
  return Number(value).toLocaleString('zh-CN', {
    minimumFractionDigits: digits,
    maximumFractionDigits: digits,
  })
}

export function plainNumber(value, maxDigits = 6) {
  if (value == null || value === '') return '—'
  const num = Number(value)
  if (Number.isNaN(num)) return String(value)
  return String(Number(num.toFixed(maxDigits)))
}

export function percent(value, digits = 1) {
  if (value == null || Number.isNaN(Number(value))) return '—'
  return `${(Number(value) * 100).toFixed(digits)}%`
}

export function uuid() {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID()
  }
  const bytes = new Uint8Array(16)
  if (typeof crypto !== 'undefined' && crypto.getRandomValues) {
    crypto.getRandomValues(bytes)
  } else {
    for (let i = 0; i < bytes.length; i += 1) bytes[i] = Math.floor(Math.random() * 256)
  }
  bytes[6] = (bytes[6] & 0x0f) | 0x40
  bytes[8] = (bytes[8] & 0x3f) | 0x80
  const hex = [...bytes].map((b) => b.toString(16).padStart(2, '0'))
  return `${hex.slice(0, 4).join('')}-${hex.slice(4, 6).join('')}-${hex
    .slice(6, 8)
    .join('')}-${hex.slice(8, 10).join('')}-${hex.slice(10).join('')}`
}

export function formatTime(ms) {
  if (!ms) return '—'
  return new Date(ms).toLocaleString('zh-CN', {
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
    hour12: false,
  })
}

export function formatClock(ms) {
  if (!ms) return '—'
  return new Date(ms).toLocaleTimeString('zh-CN', { hour12: false })
}

export function countdown(ms) {
  if (ms == null) return '—'
  const total = Math.max(0, Math.floor(ms / 1000))
  const minutes = Math.floor(total / 60)
  const seconds = total % 60
  return `${String(minutes).padStart(2, '0')}:${String(seconds).padStart(2, '0')}`
}

export function badge(label, tone = 'neutral') {
  return h('span', { class: `badge badge-${tone}`, text: label })
}

export function chip(label, tone = 'neutral') {
  return h('span', { class: `chip chip-${tone}`, text: label })
}

let toastTimer = null
export function toast(message, tone = 'info') {
  const node = document.getElementById('toast')
  if (!node) return
  node.textContent = message
  node.className = `toast visible toast-${tone}`
  clearTimeout(toastTimer)
  toastTimer = setTimeout(() => {
    node.className = 'toast'
  }, 3600)
}

export function setGlobalStatus(message, tone = 'info') {
  const node = document.getElementById('status')
  if (!node) return
  node.textContent = message || ''
  node.className = `global-status status-${tone}`
}

export function sectionTitle(title, subtitle, ...actions) {
  return h(
    'div',
    { class: 'section-head' },
    h(
      'div',
      {},
      h('h2', { class: 'section-title', text: title }),
      subtitle ? h('p', { class: 'section-sub', text: subtitle }) : null
    ),
    actions.length ? h('div', { class: 'section-actions' }, ...actions) : null
  )
}

export function field(labelText, control, hint) {
  return h(
    'label',
    { class: 'field-block' },
    h('span', { class: 'field-label', text: labelText }),
    control,
    hint ? h('span', { class: 'field-hint', text: hint }) : null
  )
}

export function errorText(err) {
  if (!err) return ''
  return err.message || String(err)
}

export function statusTone(state) {
  switch (state) {
    case 'ISSUED':
      return 'success'
    case 'PENDING':
      return 'warning'
    case 'UNDERWRITING_REVIEW':
      return 'review'
    case 'CLOSED':
      return 'muted'
    case 'QUEUED':
      return 'info'
    default:
      return 'neutral'
  }
}

export const STATE_LABELS = {
  QUEUED: '排队/已提交',
  PENDING: '待支付',
  UNDERWRITING_REVIEW: '待人工核保',
  ISSUED: '已出单',
  CLOSED: '已关闭',
}

export function stateLabel(state) {
  const descriptor = STATE_LABELS[state]
  return descriptor ? `${state} · ${descriptor}` : String(state || '')
}

export const DECISION_TONES = {
  APPROVED: 'success',
  MANUAL_REVIEW: 'warning',
  DECLINED: 'danger',
}
