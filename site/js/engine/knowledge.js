let knowledgePromise = null
let knowledgeEntries = null

export function loadKnowledge() {
  if (knowledgeEntries) return Promise.resolve(knowledgeEntries)
  if (!knowledgePromise) {
    knowledgePromise = fetch(new URL('data/knowledge.json', document.baseURI))
      .then((response) => {
        if (!response.ok) throw new Error('knowledge index unavailable')
        return response.json()
      })
      .then((payload) => {
        knowledgeEntries = Array.isArray(payload?.entries) ? payload.entries : []
        return knowledgeEntries
      })
      .catch(() => {
        knowledgeEntries = []
        return knowledgeEntries
      })
  }
  return knowledgePromise
}

export function getEntries() {
  return knowledgeEntries || []
}

export function normalizeSource(source) {
  return String(source || '').replace(/#\d+$/, '')
}

export function findEntryBySource(source) {
  const key = normalizeSource(source)
  const entries = getEntries()
  let found = entries.find((entry) => entry.source === key)
  if (!found) {
    const [file, ...rest] = key.split('#')
    const section = rest.join('#')
    found = entries.find(
      (entry) =>
        entry.file === file &&
        entry.section &&
        section &&
        (entry.section === section || entry.section.endsWith('/' + section))
    )
  }
  return found || null
}

export function findEntries(file, section) {
  const entries = getEntries()
  return entries.filter(
    (entry) =>
      (!file || entry.file === file) &&
      (!section || entry.section === section || entry.section.endsWith('/' + section))
  )
}

export function firstSection(file, section) {
  const found = findEntries(file, section)[0] || null
  return found
}

export function searchEntries(query, file = null) {
  const entries = getEntries().filter((entry) => !file || entry.file === file)
  const text = String(query || '').replace(/[？?。.,，;；:：!！\s]/g, '')
  const terms = new Set()
  for (let i = 0; i < text.length - 1; i += 1) {
    const gram = text.slice(i, i + 2)
    if (!/[的了和与及是有在吗呢多少如何什么请问]/.test(gram)) terms.add(gram)
  }
  const scored = []
  for (const entry of entries) {
    const haystack = `${entry.title} ${entry.section} ${entry.body}`
    let score = 0
    for (const term of terms) {
      if (haystack.includes(term)) score += 1
    }
    if (score > 0) scored.push({ entry, score })
  }
  scored.sort((a, b) => b.score - a.score)
  return scored.map((item) => item.entry)
}
