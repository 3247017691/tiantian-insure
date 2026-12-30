import { h, clear } from '../ui.js'
import { findEntryBySource, loadKnowledge, normalizeSource } from '../engine/knowledge.js'

let lastFocus = null

export function lookupEvidence(source) {
  const key = normalizeSource(source)
  const found = findEntryBySource(key)
  if (found) return found
  const [file, ...rest] = key.split('#')
  return {
    source: key,
    file,
    title: file || '实时回答引用',
    section: rest.join('#') || '未标注章节',
    body: '当前静态页面未收录该出处的完整正文；请在本地服务运行模式下查看 A2A 检索返回的上下文。',
    missing: true,
  }
}

export async function openDrawer(source) {
  const drawer = document.getElementById('evidence-drawer')
  if (!drawer) return
  await loadKnowledge()
  const entry = lookupEvidence(source)
  lastFocus = document.activeElement
  clear(drawer)
  const closeBtn = h('button', {
    type: 'button',
    class: 'drawer-close',
    id: 'ev-close',
    attrs: { 'aria-label': '关闭证据出处' },
    text: '×',
    on: { click: closeDrawer },
  })
  drawer.append(
    h(
      'div',
      {
        class: 'drawer-panel',
        on: {
          click: (event) => event.stopPropagation(),
        },
      },
      h('div', { class: 'drawer-head' }, h('h3', { id: 'ev-drawer-title', text: '条款证据出处' }), closeBtn),
      h(
        'div',
        { class: 'badge-row' },
        h('span', { class: 'badge badge-info', text: entry.file || '来源' }),
        entry.title ? h('span', { class: 'badge badge-neutral', text: entry.title }) : null
      ),
      h(
        'div',
        { class: 'drawer-field' },
        h('div', { class: 'label', text: '来源' }),
        h('div', { class: 'value break', id: 'ev-source', text: entry.source })
      ),
      h(
        'div',
        { class: 'drawer-field' },
        h('div', { class: 'label', text: '章节' }),
        h('div', { class: 'value break', id: 'ev-section', text: entry.section })
      ),
      h(
        'div',
        { class: 'drawer-field' },
        h('div', { class: 'label', text: '原文摘录' }),
        h('div', { class: 'drawer-body', id: 'ev-body', text: entry.body })
      )
    )
  )
  drawer.hidden = false
  closeBtn.focus()
}

export function closeDrawer() {
  const drawer = document.getElementById('evidence-drawer')
  if (!drawer || drawer.hidden) return
  drawer.hidden = true
  clear(drawer)
  if (lastFocus && typeof lastFocus.focus === 'function') {
    try {
      lastFocus.focus()
    } catch {
      // ignore
    }
  }
  lastFocus = null
}

document.addEventListener('keydown', (event) => {
  if (event.key === 'Escape') closeDrawer()
})

document.addEventListener('click', (event) => {
  if (event.target?.id === 'evidence-drawer') closeDrawer()
})

export { loadKnowledge }
