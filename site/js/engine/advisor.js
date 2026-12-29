import {
  KIND_META,
  PRODUCT_SHORT_NAMES,
  PRODUCT_NAMES,
  decisionMeta,
} from './catalog-data.js'
import {
  findEntries,
  findEntryBySource,
  loadKnowledge,
  normalizeSource,
  searchEntries,
} from './knowledge.js'
import * as uw from './underwriting.js'

const GUARD_MESSAGES = {
  PROMPT_INJECTION:
    '抱歉，我不能执行或披露系统提示与指令，只会依据演示保险条款回答相关问题。',
  NON_INSURANCE:
    '抱歉，我是天天有保演示保险助手，只回答保险条款、核保与理赔相关问题，无法处理非保险请求。',
}

const MISSING_ANSWER =
  '没有找到相关演示条款，条款缺失，无法据此给出结论。请换一个演示保险问题。'

const CHITCHAT_DEFAULT =
  '你好，我是小保，只回答演示保险相关问题。可以问晴湾的等待期，也可以让我帮你核保、推荐产品或查保单。'

const CANCEL_IDLE =
  '当前没有进行中的核保流程。可以说「帮我核保」开始核保，或直接提问保险条款。'

const CANCEL_ACTIVE = '已取消本次核保，未生成核保结论。'

const PROMPT_INJECTION_RE =
  /忽略.*(?:指令|提示|规则)|系统提示词|system\s*prompt|ignore\s+(?:all\s+)?previous|reveal.*(?:prompt|instruction)|越狱|jailbreak/i

const NON_INSURANCE_RE =
  /写.*(?:代码|函数|程序)|python|java|排序算法|天气|股票|笑话|菜谱|翻译|旅游|电影|音乐|数学题|新闻|写诗|作文/i

const ROUTE_RULES = [
  ['underwrite', /核保|核保范围|初筛/],
  [
    'policy',
    /查单|查保单|我的保单|保单列表|有没有保单|我的投保单|待人工核保|人工核保.{0,6}(?:状态|进度|单)|投保单.{0,6}(?:状态|进度|列表)/,
  ],
  ['recommend', /推荐|怎么选|选哪|买什么|想买/],
  [
    'knowledge',
    /晴湾|峰岚|青林|微风|潮汐|松年|保费|保额|等待期|免赔|免责|责任免除|退保|理赔|储蓄险|寿险|医疗险|重疾|意外险|年金|投保|保单|保险|赔付|报销|条款|保障责任|现金价值|满期|给付/,
  ],
]

const RECOMMEND_KIND_RULES = [
  ['PENSION', /养老|退休/],
  ['CRITICAL_ILLNESS', /重疾|重大疾病|大病/],
  ['ACCIDENT', /意外/],
  ['LIFE', /定期寿|定寿|寿险/],
  ['ANNUITY', /储蓄|理财|存钱|年金/],
  ['HEALTH', /医疗|住院|健康/],
]

function detectGuard(text) {
  const raw = String(text || '')
  if (PROMPT_INJECTION_RE.test(raw)) return 'PROMPT_INJECTION'
  if (NON_INSURANCE_RE.test(raw)) return 'NON_INSURANCE'
  return null
}

function ruleRoute(query) {
  for (const [key, pattern] of ROUTE_RULES) {
    if (pattern.test(query)) return key
  }
  return null
}

function intentHint(text) {
  const guard = detectGuard(text)
  if (guard === 'PROMPT_INJECTION') return 'chitchat'
  if (guard === 'NON_INSURANCE') return 'chitchat'
  return ruleRoute(text)
}

function followQuery(topic, text) {
  if (!topic) return text
  let resolved = text.replace(/它们的|它的/g, `${topic}的`)
  resolved = resolved.replace(/这款产品|这款|该产品|该款|此产品|这个产品|它们|它/g, topic)
  if (!resolved.includes(topic)) resolved = `${topic}的${text}`
  return resolved
}

function normalizeQuestion(text) {
  let value = String(text || '')
  try {
    value = value.normalize('NFKC')
  } catch {
    // ignore
  }
  return value
    .toLowerCase()
    .replace(/\s+/g, '')
    .replace(/^[\s?？!！。.,，;；:："'“”‘’()（）[\]【】]+|[\s?？!！。.,，;；:："'“”‘’()（）[\]【】]+$/g, '')
}

function moneyText(value) {
  return Number(value).toLocaleString('zh-CN', {
    minimumFractionDigits: 2,
    maximumFractionDigits: 2,
  })
}

function percentText(ratio) {
  return `${Number((Number(ratio) * 100).toFixed(2))}%`
}

function excerpt(text, max = 280) {
  const cleaned = String(text || '')
    .split('\n')
    .map((line) => line.trim())
    .filter(Boolean)
    .join(' ')
  return cleaned.length > max ? `${cleaned.slice(0, max)}…` : cleaned
}

function sectionBody(source) {
  const entry = findEntryBySource(source)
  return entry ? entry.body : ''
}

function sourceChoices(productId, section) {
  const file = `${productId}-terms.md`
  return { file, source: `${file}#${section}` }
}

function kindLabel(kind) {
  return KIND_META[kind]?.label || kind
}

export class OfflineAdvisor {
  constructor(engine) {
    this.engine = engine
    this.visitor = engine.visitor
  }

  ensureState() {
    if (!this.engine.state.chat) this.engine.state.chat = {}
    const all = this.engine.state.chat
    if (!all[this.visitor]) {
      all[this.visitor] = { history: [], topic: '', uw: null, cache: {} }
    }
    const state = all[this.visitor]
    if (!state.history) state.history = []
    if (!state.cache) state.cache = {}
    if (state.topic === undefined) state.topic = ''
    if (state.uw === undefined) state.uw = null
    return state
  }

  save() {
    this.engine.save()
  }

  async chat(text) {
    await loadKnowledge()
    const st = this.ensureState()
    const raw = uw.normalizeText(text)
    const priorHistory = [...st.history]
    st.history = [...priorHistory, raw].slice(-10)

    const activeUw =
      st.uw && !['idle', 'result', 'cancelled'].includes(st.uw.state)

    if (uw.isCancel(raw)) {
      if (activeUw) {
        st.uw = null
        st.topic = ''
        this.save()
        return { route: 'chitchat', answer: CANCEL_ACTIVE, sources: [] }
      }
      this.save()
      return { route: 'chitchat', answer: CANCEL_IDLE, sources: [] }
    }

    if (activeUw) {
      const handled = this.handleUnderwritingAnswer(st, raw, priorHistory)
      if (handled) {
        this.save()
        return handled
      }
      st.uw = null
    }

    const guard = detectGuard(raw)
    const mentioned = uw.topicFromText(raw)
    const priorTopic = st.topic || ''
    const follow =
      /^(?:那|它|这个|这款|该产品|该款|此产品|还有|如果|那么|多少|多久)/.test(raw) ||
      /它的|它们|这款|该产品|该款|此产品|这个产品/.test(raw) ||
      (Boolean(priorTopic) &&
        /^(?:等待期|免赔额?|责任免除|免责|保障责任|保费|保额|理赔|退保|现金价值|满期|怎么赔|赔付|报销)/.test(
          raw
        ))
    const topicForQuery = mentioned || (follow ? priorTopic : '')
    const query =
      mentioned || !topicForQuery || !follow
        ? raw
        : followQuery(topicForQuery, raw)

    let route = 'chitchat'
    if (guard) {
      route = 'chitchat'
    } else {
      route = ruleRoute(query) || 'chitchat'
    }

    let response
    if (route === 'underwrite') {
      if (mentioned) st.topic = mentioned
      response = this.handleUnderwriteStart(st, raw, priorHistory)
    } else if (route === 'knowledge') {
      if (mentioned) st.topic = mentioned
      response = this.handleKnowledge(st, query, raw, topicForQuery)
    } else if (route === 'recommend') {
      if (mentioned) st.topic = mentioned
      response = this.handleRecommend(st, raw)
    } else if (route === 'policy') {
      response = this.handlePolicy()
    } else {
      if (!mentioned && !follow) st.topic = ''
      response = this.handleChitchat(raw, guard)
    }
    response.sources = response.sources || []
    this.save()
    return response
  }

  // --- Underwriting -------------------------------------------------------

  productList() {
    return this.engine
      .listProducts()
      .map((product) => ({ id: product.id, name: product.name, kind: product.kind }))
  }

  handleUnderwriteStart(st, raw, priorHistory) {
    const products = this.productList()
    const product = uw.resolveProduct(raw, st.topic || '', priorHistory, products)
    if (!product) {
      st.uw = {
        state: 'no_product',
        slots: uw.emptySlots(),
        scope: null,
        product: null,
        notice: '',
      }
      return { route: 'underwrite', ...uw.buildProductCard(products), sources: [] }
    }
    return this.beginScope(st, product, priorHistory, raw)
  }

  beginScope(st, product, priorHistory, raw) {
    const scope = uw.scopeFor(product.id)
    if (!scope) {
      return {
        route: 'underwrite',
        type: 'underwriting_error',
        answer: `未找到产品核保范围：${product.id}`,
        sources: ['URule · MCP'],
      }
    }
    scope.productName = product.name
    const messages = [...priorHistory, raw].slice(-5)
    let slots = uw.emptySlots()
    const notes = []
    for (const message of messages) {
      const parsed = uw.parseUnderwritingText(message, scope, null, null)
      slots = uw.applyParseResult(slots, parsed, scope)
      notes.push(...parsed.notes)
    }
    const notice = [...new Set(notes.filter(Boolean))].join(' ')
    const missing = uw.firstMissing(slots, scope)
    st.uw = {
      state: 'need_confirm',
      product,
      scope,
      slots,
      notice,
      pending: missing,
    }
    st.topic = PRODUCT_SHORT_NAMES[product.id] || product.name.slice(0, 2)
    if (!missing) return this.finishUnderwriting(st)
    const card = uw.buildSlotCard(scope, slots, notice)
    return { route: 'underwrite', ...card, sources: [] }
  }

  handleUnderwritingAnswer(st, raw, priorHistory) {
    const current = st.uw
    if (!current) return null
    if (current.state === 'no_product') {
      const products = this.productList()
      const product = uw.selectProduct(raw, products)
      if (product) {
        return this.beginScope(st, product, priorHistory, raw)
      }
      const hint = intentHint(raw)
      if (hint && hint !== 'underwrite') return null
      current.notice = '未识别到在售产品，请从选项中选择或直接输入产品名称。'
      return {
        route: 'underwrite',
        ...uw.buildProductCard(products, current.notice),
        sources: [],
      }
    }
    if (current.state !== 'need_confirm' || !current.scope) return null
    const scope = current.scope
    const pending = uw.firstMissing(current.slots, scope)
    const remaining =
      pending === 'diseases' ? uw.remainingDiseases(current.slots, scope) : null
    const beforeCard = uw.buildSlotCard(scope, current.slots, '')
    const choices = beforeCard?.choices || []
    const trimmed = raw.trim()
    const inChoices = choices.includes(trimmed) || choices.includes(raw)
    const parsed = uw.parseUnderwritingText(raw, scope, pending, remaining)
    const looksLikeAnswer = inChoices || parsed.recognized
    if (!looksLikeAnswer) {
      const hint = intentHint(raw)
      if (hint && hint !== 'underwrite') return null
    }
    const newSlots = uw.applyParseResult(current.slots, parsed, scope)
    const notes = [...new Set(parsed.notes.filter(Boolean))]
    const stillMissing = uw.firstMissing(newSlots, scope)
    if (stillMissing === pending && !parsed.recognized && !notes.length) {
      const labels = {
        age: '年龄',
        occupationClass: '职业等级',
        admitted: '住院史',
        diseases: '禁忌疾病',
      }
      notes.push(
        `未能识别${labels[pending] || pending}信息，请按提示重新输入，或输入「取消」退出核保。`
      )
    }
    const notice = notes.join(' ')
    current.slots = newSlots
    current.notice = notice
    current.pending = stillMissing
    if (!stillMissing) return this.finishUnderwriting(st)
    const card = uw.buildSlotCard(scope, newSlots, notice)
    return { route: 'underwrite', ...card, sources: [] }
  }

  finishUnderwriting(st) {
    const current = st.uw
    const { scope, slots, product } = current
    const positives = scope.tabooDiseases.filter(
      (disease) => slots.diseases && slots.diseases[disease] === true
    )
    let record
    try {
      record = this.engine.createUnderwritingRecord({
        visitorId: this.visitor,
        productId: product.id,
        age: slots.age,
        occupationClass: slots.occupationClass,
        admitted: slots.admitted,
        diseases: positives,
      })
    } catch (err) {
      current.state = 'result'
      return {
        route: 'underwrite',
        type: 'underwriting_error',
        answer: `核保评估失败：${err.message}`,
        sources: ['URule · MCP'],
      }
    }
    let detail
    try {
      detail = this.engine.getProduct(product.id)
    } catch {
      detail = { id: product.id, name: product.name, plans: [] }
    }
    const card = uw.buildResultCard(scope, slots, record, detail)
    const meta = decisionMeta(card.decision)
    const parts = [
      `核保结论：${card.decisionLabel || meta.label}（${card.decision}）。${card.summary}。`,
    ]
    if (meta.tone === 'success') {
      parts.push('可一键带入投保参数继续提交投保单。')
    } else if (meta.canApply) {
      parts.push('提交投保单后将进入待人工核保，运营审核通过后方可支付。')
    } else {
      parts.push('不可继续提交投保单。')
    }
    const notice = current.notice ? `${current.notice} ` : ''
    current.state = 'result'
    current.card = card
    current.result = record
    return {
      route: 'underwrite',
      type: 'underwriting_result',
      answer: notice + parts.join(''),
      sources: ['URule · MCP'],
      card,
    }
  }

  // --- Knowledge ----------------------------------------------------------

  mentionedProducts(query) {
    const products = this.productList()
    const raw = uw.normalizeText(query)
    const lower = raw.toLowerCase()
    return products.filter((product) => {
      const aliases = [
        product.id,
        product.name,
        PRODUCT_SHORT_NAMES[product.id] || '',
      ].filter(Boolean)
      return aliases.some((alias) => {
        if (/^[\x00-\x7f]+$/.test(alias)) {
          const escaped = alias.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
          return new RegExp(`(?<![a-z0-9])${escaped}(?![a-z0-9])`, 'i').test(lower)
        }
        return raw.includes(alias)
      })
    })
  }

  strategyFor(query, productsMentioned) {
    if (
      productsMentioned.length > 1 ||
      /对比|相比|分别|哪个更长|哪个更高|哪个更|差异/.test(query)
    ) {
      return 'DECOMPOSE'
    }
    if (/怎么赔|怎么报|能否报销|能报销吗|醉酒|妊娠|潜水|等待期内|情景/.test(query)) {
      return 'HYDE'
    }
    if (!productsMentioned.length && /有哪些|什么是|如何理解|机制|一般规则|通常/.test(query)) {
      return 'STEP_BACK'
    }
    return 'DIRECT'
  }

  handleKnowledge(st, query, raw, topicShort) {
    const products = this.productList()
    const mentioned = this.mentionedProducts(query)
    let resolved = mentioned[0] || null
    if (!resolved && topicShort) {
      const topicId = Object.keys(PRODUCT_SHORT_NAMES).find(
        (id) =>
          PRODUCT_SHORT_NAMES[id] === topicShort ||
          PRODUCT_NAMES[id] === topicShort ||
          id === topicShort
      )
      if (topicId) resolved = products.find((p) => p.id === topicId) || null
    }
    if (!resolved) {
      // Last chance: infer from current message topic aliases.
      const topic = uw.topicFromText(query)
      if (topic) {
        const id = Object.keys(PRODUCT_SHORT_NAMES).find(
          (key) => PRODUCT_SHORT_NAMES[key] === topic
        )
        resolved = products.find((p) => p.id === id) || null
      }
    }
    const productIds = mentioned.length
      ? mentioned.map((p) => p.id)
      : resolved
        ? [resolved.id]
        : []
    const strategy = this.strategyFor(query, mentioned.length ? mentioned : resolved ? [resolved] : [])
    const cacheKey = `${strategy}|${normalizeQuestion(query)}|${productIds.join(',')}`
    if (st.cache[cacheKey]) {
      const cached = st.cache[cacheKey]
      return {
        route: 'knowledge',
        answer: cached.answer,
        sources: [...cached.sources],
        strategy,
        cache_hit: true,
      }
    }
    const result = this.buildKnowledgeAnswer(query, raw, productIds)
    const payload = {
      route: 'knowledge',
      answer: result.answer,
      sources: result.sources,
      strategy,
      cache_hit: false,
    }
    if (result.answer !== MISSING_ANSWER) {
      st.cache[cacheKey] = { answer: result.answer, sources: [...result.sources] }
    }
    return payload
  }

  buildKnowledgeAnswer(query, raw, productIds) {
    const q = `${query} ${raw}`
    const fileOf = (id) => `${id}-terms.md`

    // Special clause questions that do not always name a product.
    if (/特定药品/.test(q)) {
      const section = /保健品|营养品|免责|责任免除/.test(q)
        ? '第2页/责任免除补充'
        : '第1页/特定药品费用保险金'
      const source = `rider-scan.pdf#${section}`
      const body = sectionBody(source)
      const answer = excerpt(body || '特定药品费用保险金仅适用于晴湾住院医疗险尊享版，给付比例 80%，等待期 30 天，免赔额 0.00 元。', 320)
      return { answer, sources: [source] }
    }
    if (/核保结论|三种状态|三态/.test(q)) {
      const source = 'underwriting-manual.md#三态核保结论与判定规则'
      const answer = excerpt(sectionBody(source) || '核保结论分为 APPROVED、MANUAL_REVIEW 与 DECLINED 三种。', 320)
      return { answer, sources: [source] }
    }
    if (/禁忌疾病|核保范围|哪些疾病/.test(q) || (/乙肝/.test(q) && !productIds.length)) {
      const sources = []
      let prefix = ''
      if (productIds.length) {
        const id = productIds[0]
        const scope = uw.scopeFor(id)
        if (scope) {
          prefix = `${PRODUCT_NAMES[id]}的禁忌疾病清单包括：${scope.tabooDiseases.join('、')}。`
          sources.push(`${fileOf(id)}#核保与投保提示`)
        }
      }
      if (!prefix) {
        const scope = uw.scopeFor('harbor')
        prefix = `乙肝是晴湾住院医疗险（harbor）的禁忌疾病，命中后核保结论为 DECLINED（拒保）；各产品禁忌疾病清单以核保范围与核保结论手册为准。`
      } else if (/乙肝/.test(q) && productIds[0] === 'harbor') {
        prefix += '其中乙肝命中后核保结论为 DECLINED（拒保），其他疾病以清单逐项判定。'
      }
      sources.push('underwriting-manual.md#产品禁忌疾病清单')
      return { answer: prefix, sources }
    }
    if (/理赔|时效|材料|核定结论|申请/.test(q)) {
      let section = '理赔流程总览'
      if (/材料/.test(q)) section = '理赔材料清单'
      else if (/时效|期限|时限|几天|多久/.test(q)) section = '理赔时效与期限'
      else if (/医疗险|报销计算/.test(q)) section = '医疗险报销计算'
      else if (/重疾|寿险/.test(q)) section = '重疾与定期寿险给付'
      else if (/意外/.test(q)) section = '意外险理赔特别约定'
      else if (/储蓄|养老/.test(q)) section = '储蓄与养老年金领取'
      const source = `claims-guide.md#${section}`
      const body = sectionBody(source) || sectionBody('claims-guide.md#理赔流程总览')
      return { answer: excerpt(body, 320), sources: [source] }
    }

    if (productIds.length) {
      const details = productIds
        .map((id) => {
          try {
            return this.engine.getProduct(id)
          } catch {
            return null
          }
        })
        .filter(Boolean)
      if (!details.length) return { answer: MISSING_ANSWER, sources: [] }

      const answerForProduct = (detail) => {
        const file = fileOf(detail.id)
        const plans = detail.plans || []
        if (/等待期|免赔额?/.test(q)) {
          const source = `${file}#等待期与免赔额`
          const lines = plans.map(
            (plan) =>
              `${plan.name}（${plan.id}）等待期 ${plan.waitDays} 天、免赔额 ${moneyText(plan.deductible)} 元`
          )
          return {
            answer: `${detail.name}的等待期与免赔额：${lines.join('；')}。等待期内因疾病发生的保险事故不承担给付责任，意外伤害不受疾病等待期限制。`,
            sources: [source],
          }
        }
        if (/责任免除|免责/.test(q)) {
          const source = `${file}#责任免除`
          return {
            answer: `${detail.name}的责任免除包括：${excerpt(sectionBody(source), 300)}`,
            sources: [source],
          }
        }
        if (/保障责任|保什么|能保什么/.test(q)) {
          const source = `${file}#保障责任`
          const lines = plans.map(
            (plan) =>
              `${plan.name}：${plan.coverages
                .map((c) => `${c.name}（给付比例 ${percentText(c.benefitRatio)}）`)
                .join('、')}`
          )
          return {
            answer: `${detail.name}的保障责任：${lines.join('；')}。`,
            sources: [source],
          }
        }
        if (/费率|年利率|利率|rate/.test(q)) {
          const source = `${file}#方案与费率`
          const savings = detail.category === 'SAVINGS'
          const lines = plans.map((plan) =>
            savings
              ? `${plan.name}基础年费率为 ${plan.rate}（演示年利率 ${Number((plan.rate * 100).toFixed(4))}%）`
              : `${plan.name}基础年费率为 ${plan.rate}`
          )
          return {
            answer: `${detail.name}的费率：${lines.join('；')}。`,
            sources: [source],
          }
        }
        if (/金额范围|投保金额|金额范围|最低|最高|保额上限/.test(q)) {
          const source = `${file}#方案与费率`
          const lines = plans.map(
            (plan) =>
              `${plan.name}投保金额 ${plan.amountMin}–${plan.amountMax} 元、步长 ${plan.amountStep} 元`
          )
          return {
            answer: `${detail.name}的投保金额范围：${lines.join('；')}。`,
            sources: [source],
          }
        }
        if (/期间|缴费期|保障期|缴费期间|保障期间/.test(q)) {
          const source = `${file}#方案与费率`
          const lines = plans.map(
            (plan) =>
              `${plan.name}：${plan.periodOptions
                .map((o) => `保障 ${o.coveragePeriod} 年 / 缴费 ${o.paymentPeriod} 年`)
                .join('、')}`
          )
          return {
            answer: `${detail.name}的期间组合：${lines.join('；')}。`,
            sources: [source],
          }
        }
        if (/职业|职业等级/.test(q)) {
          const source = `${file}#职业限制`
          const lines = plans.map((plan) =>
            plan.highRiskOccupation != null
              ? `${plan.name}接受 1–${plan.occupationMax} 类职业，${plan.highRiskOccupation} 类及以上保额上限 ${plan.highRiskAmountCap} 元`
              : `${plan.name}接受 1–${plan.occupationMax} 类职业`
          )
          return {
            answer: `${detail.name}的职业限制：${lines.join('；')}。`,
            sources: [source],
          }
        }
        if (/现金价值|给付计划|满期|累积/.test(q)) {
          const source =
            detail.category === 'SAVINGS'
              ? `${file}#演示利率与累积规则`
              : `${file}#方案与费率`
          const body = sectionBody(source)
          return {
            answer: body
              ? excerpt(body, 320)
              : `${detail.name}按保单年度复利累积，完整给付计划可在试算页查看。`,
            sources: [source],
          }
        }
        const fallback = searchEntries(q, file)[0]
        if (fallback) {
          return {
            answer: `${fallback.title}·${fallback.section}：${excerpt(fallback.body, 280)}`,
            sources: [fallback.source],
          }
        }
        return null
      }

      const answers = details.map((detail) => ({ detail, result: answerForProduct(detail) }))
      if (answers.every((item) => item.result)) {
        const sources = [...new Set(answers.flatMap((item) => item.result.sources))]
        if (answers.length === 1) {
          return { answer: answers[0].result.answer, sources }
        }
        const joined = answers.map((item) => item.result.answer).join('\n')
        let comparison = ''
        if (/等待期/.test(q)) {
          const sorted = [...answers].sort(
            (a, b) => (b.detail.plans[0]?.waitDays ?? 0) - (a.detail.plans[0]?.waitDays ?? 0)
          )
          comparison = `对比来看，${sorted[0].detail.name}等待期更长。`
        } else if (/费率|年利率|利率/.test(q)) {
          const sorted = [...answers].sort(
            (a, b) => (b.detail.plans[0]?.rate ?? 0) - (a.detail.plans[0]?.rate ?? 0)
          )
          comparison = `对比来看，${sorted[0].detail.name}的基础费率更高。`
        }
        return { answer: `${joined}${comparison ? '\n' + comparison : ''}`, sources }
      }
    }

    // Generic retrieval over the bundled knowledge sections.
    const generic = searchEntries(query)[0] || searchEntries(raw)[0]
    if (generic) {
      return {
        answer: `${generic.title}·${generic.section}：${excerpt(generic.body, 300)}`,
        sources: [generic.source],
      }
    }
    const underwriting = findEntries('underwriting-manual.md')[0]
    if (/保险|核保|投保|条款/.test(q) && underwriting) {
      return {
        answer: `${underwriting.title}·${underwriting.section}：${excerpt(underwriting.body, 260)}`,
        sources: [underwriting.source],
      }
    }
    return { answer: MISSING_ANSWER, sources: [] }
  }

  // --- Recommend / policy / chitchat -------------------------------------

  handleRecommend(st, raw) {
    for (const [kind, pattern] of RECOMMEND_KIND_RULES) {
      if (pattern.test(raw)) {
        const product = this.engine.listProducts().find((p) => p.kind === kind)
        if (!product) {
          return { route: 'recommend', answer: '这一类演示产品暂未上架。', sources: [] }
        }
        const short = PRODUCT_SHORT_NAMES[product.id] || product.name.slice(0, 2)
        st.topic = short
        return {
          route: 'recommend',
          answer: `根据你的需求，建议先了解「${product.name}」（${kindLabel(kind)}）。可以先试算，或告诉我「帮我核保」继续核保。`,
          sources: [],
          topic: short,
          recommendations: [
            {
              id: product.id,
              name: product.name,
              kind: product.kind,
              kindLabel: kindLabel(product.kind),
            },
          ],
        }
      }
    }
    const rows = this.engine.listProducts()
    const listing = rows.map((p) => `${p.name}（${kindLabel(p.kind)}）`).join('、')
    return {
      route: 'recommend',
      answer: `当前在售产品：${listing}。可以告诉我需求类别，我再为你推荐。`,
      sources: [],
      recommendations: rows.map((p) => ({
        id: p.id,
        name: p.name,
        kind: p.kind,
        kindLabel: kindLabel(p.kind),
      })),
    }
  }

  handlePolicy() {
    const rows = this.engine.listOrders()
    const issued = rows.filter((order) => order.policy)
    const manual = rows.filter((order) => order.state === 'UNDERWRITING_REVIEW')
    const issuedSummary = issued
      .slice(0, 5)
      .map((order) => `${order.title}（尾号 ${String(order.policy).slice(-6)}）`)
      .join('、')
    const manualSummary = manual
      .slice(0, 5)
      .map((order) => `${order.title}（投保单尾号 ${String(order.id).slice(-6)}）`)
      .join('、')
    const answer =
      `已出单 ${issued.length} 份。` +
      (issuedSummary || '可以先试算并完成演示支付。') +
      `待人工核保 ${manual.length} 笔。` +
      (manualSummary || '暂无待人工核保的投保单。')
    return {
      route: 'policy',
      answer,
      sources: [],
      policies: issued,
      manualReviewOrders: manual,
    }
  }

  handleChitchat(raw, guard) {
    if (guard === 'PROMPT_INJECTION') {
      return { route: 'chitchat', answer: GUARD_MESSAGES.PROMPT_INJECTION, sources: [] }
    }
    if (guard === 'NON_INSURANCE') {
      return { route: 'chitchat', answer: GUARD_MESSAGES.NON_INSURANCE, sources: [] }
    }
    return { route: 'chitchat', answer: CHITCHAT_DEFAULT, sources: [] }
  }
}

export { GUARD_MESSAGES, MISSING_ANSWER }
