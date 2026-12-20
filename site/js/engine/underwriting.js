import {
  UNDERWRITING_SCOPES,
  DECISION_LABELS,
  PRODUCT_SHORT_NAMES,
  PRODUCT_NAMES,
} from './catalog-data.js'

export const CANCEL_RE =
  /^\s*(?:(?:我)?(?:要)?(?:取消|退出|结束)(?:核保)?|算了|不核保了?|不想核保了?|不查了|不用了)[吧啦了呢。.!！?？\s]*$/

export const KNOWLEDGE_QUESTION_RE =
  /等待期|免赔额?|责任免除|免责|保费|保额|条款|理赔|退保|现金价值|满期|赔付|报销|保障责任|保什么|能保什么|多久|多少钱|怎么赔|怎么报|推荐|怎么选|选哪|买什么|想买|查单|查保单|我的保单|我的投保单|待人工核保|保单列表/

const KIND_PATTERNS = [
  ['PENSION', /养老|退休/],
  ['CRITICAL_ILLNESS', /重疾|重大疾病|大病/],
  ['ACCIDENT', /意外/],
  ['LIFE', /定期寿|定寿|寿险/],
  ['ANNUITY', /储蓄|年金|理财|存钱/],
  ['HEALTH', /医疗|住院|健康险/],
]

export function normalizeText(text) {
  let value = String(text ?? '')
  try {
    value = value.normalize('NFKC')
  } catch {
    // ignore normalization failure
  }
  return value.trim()
}

export function isCancel(text) {
  return CANCEL_RE.test(normalizeText(text))
}

function containsAlias(haystack, alias) {
  if (!alias) return false
  if (/^[\x00-\x7f]+$/.test(alias)) {
    const escaped = alias.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
    return new RegExp(`(?<![a-z0-9])${escaped}(?![a-z0-9])`, 'i').test(haystack)
  }
  return haystack.includes(alias)
}

export function topicFromText(text) {
  const raw = normalizeText(text)
  const lowered = raw.toLowerCase()
  for (const productId of Object.keys(PRODUCT_SHORT_NAMES)) {
    const aliases = [PRODUCT_SHORT_NAMES[productId], PRODUCT_NAMES[productId], productId]
    for (const alias of aliases) {
      if (!alias) continue
      if (containsAlias(alias.toLowerCase() === alias ? lowered : raw, alias)) {
        return PRODUCT_SHORT_NAMES[productId]
      }
    }
  }
  return ''
}

export function matchProductMention(text, products, allowKind = true) {
  const raw = normalizeText(text)
  if (!raw || !products?.length) return null
  const lowered = raw.toLowerCase()
  const ordered = [...products].sort(
    (a, b) => String(b.name || '').length - String(a.name || '').length
  )
  for (const product of ordered) {
    const aliases = [
      String(product.id || ''),
      String(product.name || ''),
      PRODUCT_SHORT_NAMES[product.id] || '',
    ]
    for (const alias of aliases) {
      if (!alias) continue
      if (containsAlias(/^[\x00-\x7f]+$/.test(alias) ? lowered : raw, alias)) {
        return { ...product }
      }
    }
  }
  if (allowKind) {
    for (const [kind, pattern] of KIND_PATTERNS) {
      if (pattern.test(raw)) {
        const product = products.find((item) => item.kind === kind)
        if (product) return { ...product }
      }
    }
  }
  return null
}

export function selectProduct(text, products) {
  const raw = normalizeText(text)
  if (!raw || !products?.length || isCancel(raw)) return null
  if (KNOWLEDGE_QUESTION_RE.test(raw)) return null
  return matchProductMention(raw, products, true)
}

export function resolveProduct(text, topic, history, products) {
  let found = matchProductMention(text, products, true)
  if (found) return found
  if (topic) {
    found = matchProductMention(topic, products, true)
    if (found) return found
  }
  for (const previous of [...(history || [])].slice(-5).reverse()) {
    found = matchProductMention(previous, products, true)
    if (found) return found
  }
  return null
}

export function emptySlots() {
  return { age: null, occupationClass: null, admitted: null, diseases: {} }
}

export function missingFields(slots, scope) {
  if (!scope) return ['scope']
  const merged = slots || emptySlots()
  const missing = []
  if (merged.age == null) missing.push('age')
  if (merged.occupationClass == null) missing.push('occupationClass')
  if (merged.admitted == null) missing.push('admitted')
  const diseases = merged.diseases || {}
  if ((scope.tabooDiseases || []).some((disease) => !(disease in diseases))) {
    missing.push('diseases')
  }
  return missing
}

export function firstMissing(slots, scope) {
  const missing = missingFields(slots, scope)
  return missing.length ? missing[0] : null
}

export function remainingDiseases(slots, scope) {
  const diseases = (slots && slots.diseases) || {}
  return (scope?.tabooDiseases || []).filter((disease) => !(disease in diseases))
}

function ageChoices(scope) {
  let lo = Number(scope.ageMin ?? 18)
  let hi = Number(scope.ageMax ?? 60)
  if (hi < lo) [lo, hi] = [hi, lo]
  const candidates = [lo + 8, Math.floor((lo + hi) / 2), hi - 4]
  return [...new Set(candidates.map((value) => String(Math.max(lo, Math.min(hi, value)))))].sort()
}

function withNotice(notice, prompt) {
  return notice ? `${notice} ${prompt}` : prompt
}

export function buildProductCard(products, notice = '') {
  const names = (products || []).map((p) => p.name).filter(Boolean)
  const prompt = `请先选择要核保的在售产品：${names.length ? names.join('、') : '暂无在售产品'}`
  return {
    type: 'underwriting_slot',
    field: 'product',
    state: 'no_product',
    answer: withNotice(notice, prompt),
    choices: names,
  }
}

export function buildSlotCard(scope, slots, notice = '') {
  const field = firstMissing(slots, scope)
  if (!field) return null
  const productName = scope.productName || scope.productId || '该产品'
  const card = {
    type: 'underwriting_slot',
    field,
    state: 'need_confirm',
    productId: scope.productId,
    productName,
  }
  if (field === 'age') {
    card.answer = withNotice(
      notice,
      `请填写被保人年龄（周岁，0-120 的整数；本产品「${productName}」核保年龄范围为 ${scope.ageMin} 至 ${scope.ageMax} 岁）。`
    )
    card.choices = ageChoices(scope)
  } else if (field === 'occupationClass') {
    card.answer = withNotice(
      notice,
      `请选择职业等级（1 至 4 类，数字越小风险越低；本产品「${productName}」职业等级上限为 ${scope.occupationMax} 类）。`
    )
    card.choices = ['1', '2', '3', '4']
  } else if (field === 'admitted') {
    card.answer = withNotice(notice, '请确认被保人过去一年是否有过住院史（是否住过院）？')
    card.choices = ['是', '否']
  } else if (field === 'diseases') {
    const remaining = remainingDiseases(slots, scope)
    if (remaining.length === 1) {
      card.answer = withNotice(
        notice,
        `请确认被保人是否患有「${remaining[0]}」（本产品禁忌疾病清单内）。`
      )
      card.choices = ['有', '没有']
    } else {
      card.answer = withNotice(
        notice,
        `请确认被保人是否患有以下禁忌疾病：${remaining.join('、')}。可以回复「都没有」，或列出患有的疾病（例如「我有乙肝，其他都没有」）；不在本产品禁忌疾病清单内的疾病不会作为拒保依据。`
      )
      card.choices = ['都没有', ...remaining]
    }
    card.remaining = remaining
  }
  return card
}

// --- Deterministic natural-language slot parser ---------------------------

const CN_DIGITS = { 零: 0, 〇: 0, 一: 1, 二: 2, 两: 2, 三: 3, 四: 4, 五: 5, 六: 6, 七: 7, 八: 8, 九: 9 }

function cnNumber(token) {
  const value = String(token || '').trim()
  if (!value) return null
  if (/^\d+$/.test(value)) return Number(value)
  if ([...value].some((ch) => !(ch in CN_DIGITS) && ch !== '十' && ch !== '百')) return null
  let total = 0
  let current = 0
  for (const ch of value) {
    if (ch in CN_DIGITS) current = CN_DIGITS[ch]
    else if (ch === '十') {
      total += (current || 1) * 10
      current = 0
    } else if (ch === '百') {
      total += (current || 1) * 100
      current = 0
    }
  }
  return total + current
}

function parseAge(text, pending) {
  const raw = normalizeText(text)
  let match = raw.match(
    /(?:年龄|岁数|周岁)\s*[:：]?\s*(?:是|为|有)?\s*(\d{1,3})\s*(?:岁|周岁)?|(\d{1,3})\s*(?:岁|周岁)/
  )
  if (match) {
    const value = Number(match[1] || match[2])
    if (value >= 0 && value <= 120) return { value, note: '' }
    return { value: null, note: '年龄需为 0 至 120 的整数。' }
  }
  match = raw.match(/我\s*(?:今年|年龄)?\s*(\d{1,3})(?!\s*(?:类|级|岁|周岁|万|元|年))/)
  if (match) {
    const value = Number(match[1])
    if (value >= 0 && value <= 120) return { value, note: '' }
    return { value: null, note: '年龄需为 0 至 120 的整数。' }
  }
  match = raw.match(
    /(?:年龄|岁数|周岁)[:：]?\s*(?:是|为|有)?\s*([一二两三四五六七八九十百零〇]{1,4})\s*(?:岁|周岁)?|([一二两三四五六七八九十百零〇]{1,4})\s*(?:岁|周岁)/
  )
  if (match) {
    const value = cnNumber(match[1] || match[2])
    if (value != null) {
      if (value >= 0 && value <= 120) return { value, note: '' }
      return { value: null, note: '年龄需为 0 至 120 的整数。' }
    }
  }
  if (pending === 'age') {
    const compact = raw.replace(/^[\s。.!！?？]+|[\s。.!！?？]+$/g, '')
    match = compact.match(/^(\d{1,3})$/)
    if (match) {
      const value = Number(match[1])
      if (value >= 0 && value <= 120) return { value, note: '' }
      return { value: null, note: '年龄需为 0 至 120 的整数。' }
    }
    if (/^[一二两三四五六七八九十百零〇]{1,4}$/.test(compact)) {
      const value = cnNumber(compact)
      if (value != null) {
        if (value >= 0 && value <= 120) return { value, note: '' }
        return { value: null, note: '年龄需为 0 至 120 的整数。' }
      }
    }
  }
  return { value: null, note: '' }
}

const OCC_CN = { 一: 1, 二: 2, 两: 2, 三: 3, 四: 4 }

function occValue(token) {
  const value = String(token || '').trim()
  if (/^\d+$/.test(value)) return Number(value)
  return OCC_CN[value] ?? null
}

function parseOccupation(text, pending) {
  const raw = normalizeText(text)
  let match = raw.match(
    /(?:职业(?:等级|类别)?|职级|类别|等级)\s*(?:是|为|选|:|：)?\s*([0-9一二两三四五六七八九])\s*(?:类|级)?/
  )
  if (!match) {
    match = raw.match(/(?:^|[，,。;；\s]|我|是|为|选)([0-9一二两三四])\s*类/)
  }
  if (match) {
    const value = occValue(match[1])
    if (value != null && value >= 1 && value <= 4) return { value, note: '' }
    return { value: null, note: '职业等级需为 1 至 4 的整数。' }
  }
  if (pending === 'occupationClass') {
    const compact = raw.replace(/^[\s。.!！?？]+|[\s。.!！?？]+$/g, '')
    const pendingMatch = compact.match(
      /^(?:我|本人|是|对|职业(?:等级|类别)?|第)*([0-9一二两三四五六七八九])(?:类|级)?$/
    )
    if (pendingMatch) {
      const value = occValue(pendingMatch[1])
      if (value != null) {
        if (value >= 1 && value <= 4) return { value, note: '' }
        return { value: null, note: '职业等级需为 1 至 4 的整数。' }
      }
    }
  }
  return { value: null, note: '' }
}

function parseAdmitted(text, pending) {
  const raw = normalizeText(text)
  const compact = raw.replace(/\s+/g, '')
  const patterns = [/住过医院|住过院|住院过|曾住院|曾经住院|住过|入院过|住院史|入院/g]
  for (const pattern of patterns) {
    let match
    while ((match = pattern.exec(compact)) !== null) {
      const prefix = compact.slice(Math.max(0, match.index - 4), match.index)
      if (/没有|没|未|无|不曾|从未|从来没|不/.test(prefix)) return { value: false, note: '' }
      const suffix = compact.slice(match.index + match[0].length, match.index + match[0].length + 4)
      if (/^[:：]?(?:无|没有|否|阴性)/.test(suffix)) return { value: false, note: '' }
      return { value: true, note: '' }
    }
  }
  const second = /(?:没有|没|未|无|不曾|从未|从来没有|从没|不)(?:有)?住院|(?:曾|曾经|有过|有|去年|今年|前年|以前|之前)住院/g
  let match
  while ((match = second.exec(compact)) !== null) {
    if (/^(?:没有|没|未|无|不曾|从未|从来没有|从没|不)/.test(match[0])) {
      return { value: false, note: '' }
    }
    return { value: true, note: '' }
  }
  if (pending === 'admitted') {
    const token = compact.replace(/^[。.!！?？]+|[。.!！?？]+$/g, '')
    if (['是', '是的', '有', '有过', '对', '嗯', '住过', '住过院', '住院'].includes(token)) {
      return { value: true, note: '' }
    }
    if (['否', '没有', '没', '无', '不', '没有过', '没住过', '未', '不是', '没有住院'].includes(token)) {
      return { value: false, note: '' }
    }
  }
  return { value: null, note: '' }
}

const ALL_NEGATIVE_RE =
  /(?:其他|其它|其余|别的|剩下的?|以上|上述|这些|全部|全都|均|都)\s*(?:都)?\s*(?:没有|没|无|阴性)|没有(?:其他|其它|别的|上述|以上|这些)|无(?:其他|其它|别的|上述|以上|这些)|没有(?:任何)?(?:其他)?(?:禁忌)?疾病|无(?:任何)?(?:其他)?(?:禁忌)?疾病|全无|均无/

const BARE_NEGATIVES = new Set([
  '没有',
  '没',
  '无',
  '否',
  '都无',
  '全无',
  '都没有',
  '没有的',
  '没有啊',
  '没有呢',
  '没呢',
  '无啊',
  '阴性',
  '全部阴性',
  '都阴性',
])

const POLARITY_RE =
  /(?<neg>没有|没得|没患|不是|不伴|排除|未曾|未|无|没|不)|(?<pos>患有|得过|确诊|查出|检查出|携带|阳性|有|是)/g

const UNKNOWN_HINT_RE =
  /(?:轻微|轻度|慢性|早期|良性|甲状腺|乳腺|肺|肝|肾|胃)?(?:结节|囊肿|息肉|结石|高血压|糖尿病|高血脂|脂肪肝|胃炎|胃溃疡|肠炎|哮喘|支气管炎|鼻炎|咽炎|贫血|抑郁|焦虑|痔疮|痛风|关节炎|心律不齐|早搏|增生|肌瘤|白内障|青光眼|椎间盘突出)/g

const UNKNOWN_VERB_RE =
  /(?:患有|得过|确诊为?|查出|检查出|得了|伴有?|有)([\u4e00-\u9fa5]{2,12})/g

const UNKNOWN_STOPWORDS = new Set([
  '疾病', '问题', '症状', '病史', '住院史', '手术史', '其他', '其它', '其余', '别的',
  '什么', '哪些', '哪个', '哪里', '多久', '多少', '几天', '几个', '几种', '情况',
  '任何', '上述', '以上', '这些', '都', '保障', '责任', '免责', '等待期', '免赔额',
  '保费', '保额', '条款', '理赔', '产品', '方案', '内容', '范围', '限制', '条件',
])

function negatedBefore(clause, start) {
  const prefix = clause.slice(Math.max(0, start - 4), start)
  return /(没有|没|无|未|不是|不)\s*$/.test(prefix)
}

function diseaseClauseUpdates(clause, taboo) {
  const explicit = {}
  const positives = new Set()
  const compact = clause.replace(/\s+/g, '')
  if (!compact) return { explicit, allNegative: false, positives }
  const mentions = []
  for (const disease of taboo) {
    let start = 0
    while (true) {
      const index = compact.indexOf(disease, start)
      if (index < 0) break
      mentions.push([index, disease])
      start = index + disease.length
    }
  }
  mentions.sort((a, b) => a[0] - b[0])
  for (const [index, disease] of mentions) {
    const prefix = compact.slice(0, index)
    const markers = [...prefix.matchAll(POLARITY_RE)]
    let polarity = null
    if (markers.length) {
      const last = markers[markers.length - 1]
      polarity = last.groups.pos ? true : false
    }
    const suffix = compact.slice(index + disease.length, index + disease.length + 4)
    if (polarity == null) {
      if (/^(?:为|是)?(?:阴性|没有|无|没|未|-)/.test(suffix)) polarity = false
      else if (/^(?:为|是)?(?:阳性|有)/.test(suffix)) polarity = true
      else polarity = true
    }
    explicit[disease] = Boolean(polarity)
    if (polarity) positives.add(disease)
  }
  let allNegative = ALL_NEGATIVE_RE.test(compact)
  if (/住院|住过|入院/.test(compact)) allNegative = false
  return { explicit, allNegative, positives }
}

function unknownDiseases(clauses, taboo) {
  const found = []
  for (const clause of clauses) {
    const compact = clause.replace(/\s+/g, '')
    if (!compact || /住院|住过|入院/.test(compact)) continue
    for (const match of compact.matchAll(UNKNOWN_HINT_RE)) {
      const name = match[0]
      if (taboo.some((t) => name.includes(t))) continue
      if (negatedBefore(compact, match.index)) continue
      if (!found.includes(name)) found.push(name)
    }
    for (const match of compact.matchAll(UNKNOWN_VERB_RE)) {
      const before = compact.slice(Math.max(0, match.index - 2), match.index)
      if (/(没|无|未|不)$/.test(before)) continue
      let rawName = match[1]
      for (const stop of ['其他', '其它', '其余', '别的', '还有', '但是', '但', '不过']) {
        if (rawName.includes(stop)) rawName = rawName.split(stop)[0]
      }
      const name = rawName.replace(/^[，,。.;；:：]+|[，,。.;；:：]+$/g, '')
      if (
        name.length < 2 ||
        UNKNOWN_STOPWORDS.has(name) ||
        taboo.some((t) => name.includes(t)) ||
        ['岁', '类', '级', '年', '保', '单', '核保'].some((token) => name.includes(token))
      ) {
        continue
      }
      if (!found.includes(name)) found.push(name)
    }
  }
  return found.filter((name) => !found.some((other) => other !== name && other.includes(name)))
}

function parseDiseases(text, scope, pending, remaining) {
  const raw = normalizeText(text)
  const compactAll = raw.replace(/\s+/g, '')
  const taboo = [...(scope?.tabooDiseases || [])]
  if (!taboo.length) {
    return { explicit: {}, allNegative: false, positives: new Set(), recognized: false, notes: [] }
  }
  const clauses = raw.split(/[，,。.;；!！?？\n]+/).filter((clause) => clause.trim())
  const explicit = {}
  const positives = new Set()
  let allNegative = false
  for (const clause of clauses) {
    const result = diseaseClauseUpdates(clause, taboo)
    Object.assign(explicit, result.explicit)
    for (const disease of result.positives) positives.add(disease)
    allNegative = allNegative || result.allNegative
  }
  const token = compactAll.replace(/^[，,。.;；!！?？]+|[，,。.;；!！?？]+$/g, '')
  let ambiguousYes = false
  if (pending === 'diseases') {
    const remainingList = (remaining != null ? remaining : taboo).filter((d) => taboo.includes(d))
    if (remainingList.length === 1) {
      const only = remainingList[0]
      if (['有', '是', '是的', '阳性', '患', '患有', '嗯'].includes(token)) {
        explicit[only] = true
        positives.add(only)
      } else if (['没有', '否', '没', '无', '阴性', '不是', '都没有'].includes(token)) {
        allNegative = true
      }
    } else if (remainingList.length > 1 && ['有', '是', '是的', '阳性'].includes(token)) {
      ambiguousYes = true
    }
    if (BARE_NEGATIVES.has(token)) allNegative = true
    if (taboo.includes(token)) {
      explicit[token] = true
      positives.add(token)
    }
  }
  const unknown = unknownDiseases(clauses, taboo)
  const notes = []
  if (unknown.length) {
    notes.push(
      `${unknown.join('、')}不在本产品禁忌疾病清单内，不构成拒保依据，请放心；仍请确认其余禁忌疾病。`
    )
  }
  if (ambiguousYes) notes.push('请说明具体疾病名称，或回复「都没有」。')
  const recognized = Boolean(Object.keys(explicit).length) || allNegative || unknown.length > 0 || ambiguousYes
  return { explicit, allNegative, positives, recognized, notes }
}

export function parseUnderwritingText(text, scope = null, pending = null, remaining = null) {
  const raw = normalizeText(text)
  const updates = {}
  const notes = []
  let recognized = false
  const age = parseAge(raw, pending)
  if (age.value != null) {
    updates.age = age.value
    recognized = true
  } else if (age.note) {
    notes.push(age.note)
    recognized = true
  }
  const occupation = parseOccupation(raw, pending)
  if (occupation.value != null) {
    updates.occupationClass = occupation.value
    recognized = true
  } else if (occupation.note) {
    notes.push(occupation.note)
    recognized = true
  }
  const admitted = parseAdmitted(raw, pending)
  if (admitted.value != null) {
    updates.admitted = admitted.value
    recognized = true
  } else if (admitted.note) {
    notes.push(admitted.note)
    recognized = true
  }
  let allNegative = false
  if (scope) {
    const diseaseResult = parseDiseases(raw, scope, pending, remaining)
    if (Object.keys(diseaseResult.explicit).length) updates.diseases = diseaseResult.explicit
    allNegative = diseaseResult.allNegative
    if (diseaseResult.recognized) recognized = true
    notes.push(...diseaseResult.notes)
  }
  return { updates, allNegative, notes, recognized }
}

export function applyParseResult(slots, parsed, scope = null) {
  const merged = {
    ...emptySlots(),
    ...(slots || {}),
    diseases: { ...((slots && slots.diseases) || {}) },
  }
  const updates = parsed.updates || {}
  for (const key of ['age', 'occupationClass', 'admitted']) {
    if (updates[key] != null) merged[key] = updates[key]
  }
  const explicit = updates.diseases || {}
  if (Object.keys(explicit).length) {
    for (const [name, positive] of Object.entries(explicit)) {
      merged.diseases[name] = Boolean(positive)
    }
  }
  const positives = new Set(Object.entries(explicit).filter(([, v]) => v).map(([k]) => k))
  if (parsed.allNegative && scope) {
    for (const disease of scope.tabooDiseases || []) {
      if (positives.has(disease)) continue
      if (disease in explicit) continue
      if (merged.diseases[disease] === true) continue
      merged.diseases[disease] = false
    }
  }
  return merged
}

export function scopeFor(productId) {
  const scope = UNDERWRITING_SCOPES[productId]
  return scope ? { ...scope, tabooDiseases: [...scope.tabooDiseases] } : null
}

export function evaluateRules(scope, input) {
  const { age, occupationClass, admitted } = input
  const diseases = []
  for (const raw of input.diseases || []) {
    const cleaned = String(raw ?? '').trim()
    if (cleaned && !diseases.includes(cleaned)) diseases.push(cleaned)
  }
  const diseaseText = diseases.length ? `|${diseases.join('|')}|` : ''
  for (const disease of scope.tabooDiseases) {
    if (diseaseText.includes(`|${disease}|`)) {
      return {
        decision: 'DECLINED',
        matchedRules: [`禁忌疾病-${disease}`],
        summary: `命中禁忌疾病：${disease}`,
      }
    }
  }
  if (age < scope.ageMin || age > scope.ageMax) {
    return {
      decision: 'DECLINED',
      matchedRules: ['年龄超出承保范围'],
      summary: `年龄超出${scope.ageMin}-${scope.ageMax}周岁承保范围`,
    }
  }
  if (occupationClass > scope.occupationMax) {
    return {
      decision: 'DECLINED',
      matchedRules: ['职业等级超出承保范围'],
      summary: `职业等级超过本产品上限${scope.occupationMax}级`,
    }
  }
  if (admitted === true) {
    return {
      decision: 'MANUAL_REVIEW',
      matchedRules: ['既往住院史需人工复核'],
      summary: '存在既往住院史，需人工复核',
    }
  }
  if (age >= scope.reviewAge) {
    return {
      decision: 'MANUAL_REVIEW',
      matchedRules: ['高龄需人工复核'],
      summary: `年龄达到${scope.reviewAge}周岁及以上，需人工复核`,
    }
  }
  return {
    decision: 'APPROVED',
    matchedRules: ['标准承保'],
    summary: '符合标准承保条件',
  }
}

const PLAN_SUMMARY_KEYS = [
  'id', 'productId', 'name', 'enabled', 'rate', 'waitDays', 'deductible',
  'amountMin', 'amountMax', 'amountStep', 'ageMin', 'ageMax', 'occupationMax',
  'periodOptions',
]

export function buildResultCard(scope, slots, record, detail) {
  const productId =
    record?.productId || scope?.productId || detail?.id || ''
  const productName = scope?.productName || detail?.name || PRODUCT_NAMES[productId] || productId
  const decision = String(record?.decision || '').toUpperCase()
  const plans = (detail?.plans || [])
    .filter((plan) => plan && plan.id)
    .map((plan) => {
      const summary = {}
      for (const key of PLAN_SUMMARY_KEYS) {
        if (key in plan) summary[key] = plan[key]
      }
      return summary
    })
  const defaultPlanId =
    plans.find((plan) => plan.enabled !== false)?.id || plans[0]?.id || null
  const age = record?.age ?? slots?.age
  const occupationClass = record?.occupationClass ?? slots?.occupationClass
  const admitted = record?.admitted ?? slots?.admitted
  let diseases = record?.diseases
  if (!Array.isArray(diseases)) {
    diseases = (scope?.tabooDiseases || []).filter((d) => slots?.diseases?.[d] === true)
  }
  const order = {
    product: productId,
    age,
    occupationClass,
    underwritingId: record?.underwritingId,
  }
  if (defaultPlanId) order.planId = defaultPlanId
  return {
    type: 'underwriting_result',
    underwritingId: record?.underwritingId,
    decision,
    decisionLabel: DECISION_LABELS[decision] || decision,
    summary: record?.summary || '',
    matchedRules: [...(record?.matchedRules || [])],
    productId,
    productName,
    age,
    occupationClass,
    admitted,
    diseases: [...diseases],
    createdAt: record?.createdAt,
    expiresAt: record?.expiresAt,
    canApply: decision === 'APPROVED' || decision === 'MANUAL_REVIEW',
    defaultPlanId,
    planId: defaultPlanId,
    plans,
    order,
  }
}
