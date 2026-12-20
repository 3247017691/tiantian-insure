import {
  createSeedCatalog,
  KIND_META,
  factorLabel,
  sortFactors,
} from './catalog-data.js'
import { ApiError } from './errors.js'
import { quote, listProducts, productDetail, findProduct, planDetail } from './pricing.js'
import { evaluateRules, scopeFor } from './underwriting.js'
import { OfflineAdvisor } from './advisor.js'
import { uuid } from '../ui.js'

const STORAGE_KEY = ['tti', 'v2', 'offline'].join('.')
const OFFLINE_ADMIN_TOKEN = ['demo', 'admin'].join('-')
const ORDER_TTL_MS = 900_000
const REVIEW_TTL_MS = 86_400_000
const UNDERWRITING_TTL_MS = 1_800_000
const LOCAL_ACCEPT_DELAY_MS = 650

function todayKey() {
  const now = new Date()
  const y = now.getFullYear()
  const m = String(now.getMonth() + 1).padStart(2, '0')
  const d = String(now.getDate()).padStart(2, '0')
  return `${y}-${m}-${d}`
}

function dayKeyOffset(offsetDays) {
  const day = new Date()
  day.setHours(0, 0, 0, 0)
  day.setDate(day.getDate() + offsetDays)
  const y = day.getFullYear()
  const m = String(day.getMonth() + 1).padStart(2, '0')
  const d = String(day.getDate()).padStart(2, '0')
  return `${y}-${m}-${d}`
}

function seedHistory() {
  // Deterministic demo baseline for the previous six days so the PV/UV/DAU
  // trend view has meaningful shape even before any local visit happens.
  const rows = {}
  const base = [
    [86, 41, 23],
    [112, 54, 31],
    [98, 47, 29],
    [134, 63, 35],
    [121, 58, 33],
    [147, 69, 38],
  ]
  for (let i = 0; i < base.length; i += 1) {
    const key = dayKeyOffset(i - base.length)
    rows[key] = { pv: base[i][0], uv: base[i][1], dau: base[i][2] }
  }
  return rows
}

function freshState() {
  return {
    version: 2,
    catalog: createSeedCatalog(),
    orders: [],
    underwritings: {},
    visits: [],
    history: seedHistory(),
    knownPlans: {},
    chat: {},
    seqa: 0,
  }
}

function loadState() {
  try {
    const raw = localStorage.getItem(STORAGE_KEY)
    if (!raw) return freshState()
    const parsed = JSON.parse(raw)
    if (!parsed || parsed.version !== 2 || !Array.isArray(parsed.catalog)) {
      return freshState()
    }
    const fresh = freshState()
    return {
      ...fresh,
      ...parsed,
      history: parsed.history || fresh.history,
      knownPlans: parsed.knownPlans || {},
      chat: parsed.chat || {},
    }
  } catch {
    return freshState()
  }
}

function clone(value) {
  return JSON.parse(JSON.stringify(value))
}

export class OfflineEngine {
  constructor(visitor) {
    this.visitor = visitor
    this.isOffline = true
    this.state = loadState()
    this.timers = new Map()
    this.tickTimer = null
    this.startTimer()
    this.save()
  }

  startTimer() {
    if (this.tickTimer || typeof setInterval === 'undefined') return
    this.tickTimer = setInterval(() => this.tick(), 350)
  }

  save() {
    try {
      localStorage.setItem(STORAGE_KEY, JSON.stringify(this.state))
    } catch {
      // Storage can be unavailable in private modes; keep in-memory state.
    }
  }

  reset() {
    this.state = freshState()
    this.save()
  }

  mode() {
    return { sandbox: false }
  }

  // --- Catalog / quote ----------------------------------------------------

  listProducts() {
    return listProducts(this.state.catalog)
  }

  getProduct(id) {
    return productDetail(this.state.catalog, id)
  }

  quote(request) {
    return quote(this.state.catalog, request)
  }

  // --- Visit metrics ------------------------------------------------------

  event(event) {
    if (!event || !event.id || !event.page || !/^[a-z]{1,24}$/.test(event.page)) {
      throw new ApiError(400, 'BAD_REQUEST', '访问事件参数不正确')
    }
    const exists = this.state.visits.some((item) => item.id === event.id)
    if (exists) return null
    this.state.visits.push({
      id: String(event.id),
      page: event.page,
      visitor: this.visitor,
      member: event.member === true || event.member === 'true',
      day_key: todayKey(),
      at: Date.now(),
    })
    this.save()
    return null
  }

  metrics() {
    const days = new Map()
    for (const [key, row] of Object.entries(this.state.history || {})) {
      if (key === todayKey()) continue
      days.set(key, { day_key: key, pv: row.pv, uv: row.uv, dau: row.dau })
    }
    const today = todayKey()
    const visits = this.state.visits.filter((item) => item.day_key === today)
    const members = new Set(
      visits.filter((item) => item.member).map((item) => item.visitor)
    )
    days.set(today, {
      day_key: today,
      pv: visits.length,
      uv: new Set(visits.map((item) => item.visitor)).size,
      dau: members.size,
    })
    return [...days.values()].sort((a, b) => b.day_key.localeCompare(a.day_key)).slice(0, 7)
  }

  // --- Underwriting records ----------------------------------------------

  requireUuid(value, emptyMessage, invalidMessage) {
    const raw = value == null ? '' : String(value).trim()
    if (!raw) throw new ApiError(400, 'BAD_REQUEST', emptyMessage)
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(raw)) {
      throw new ApiError(400, 'BAD_REQUEST', invalidMessage)
    }
    return raw.toLowerCase()
  }

  createUnderwritingRecord(input) {
    const visitorId = this.requireUuid(
      input.visitorId,
      '访客标识不能为空',
      '访客标识必须为有效的 UUID'
    )
    const productId = input.productId == null ? '' : String(input.productId).trim()
    if (!productId) throw new ApiError(400, 'BAD_REQUEST', '产品标识不能为空')
    if (!/^[a-z0-9-]{1,40}$/.test(productId)) {
      throw new ApiError(400, 'BAD_REQUEST', '产品标识格式不正确')
    }
    const age = Number(input.age)
    if (!Number.isInteger(age) || age < 0 || age > 120) {
      throw new ApiError(400, 'BAD_REQUEST', '年龄必须在 0-120 之间')
    }
    const occupationClass = Number(input.occupationClass)
    if (!Number.isInteger(occupationClass) || occupationClass < 1 || occupationClass > 4) {
      throw new ApiError(400, 'BAD_REQUEST', '职业等级必须在 1-4 之间')
    }
    const admitted = input.admitted === true || input.admitted === 'true'
    const diseases = []
    for (const raw of input.diseases || []) {
      if (raw == null) continue
      const disease = String(raw).trim()
      if (!disease) continue
      if (disease.length > 40 || disease.includes('|')) {
        throw new ApiError(400, 'BAD_REQUEST', `疾病名称格式不正确: ${raw}`)
      }
      if (!diseases.includes(disease)) diseases.push(disease)
    }
    const product = findProduct(this.state.catalog, productId)
    if (!product || !product.enabled) {
      throw new ApiError(404, 'NOT_FOUND', '产品不存在或已下架')
    }
    const scope = scopeFor(productId)
    if (!scope) throw new ApiError(404, 'NOT_FOUND', '产品核保范围不存在')
    const outcome = evaluateRules(scope, {
      age,
      occupationClass,
      admitted,
      diseases,
    })
    const createdAt = Date.now()
    const record = {
      underwritingId: uuid(),
      visitorId,
      productId,
      age,
      occupationClass,
      admitted,
      diseases,
      decision: outcome.decision,
      matchedRules: outcome.matchedRules,
      summary: outcome.summary,
      createdAt,
      expiresAt: createdAt + UNDERWRITING_TTL_MS,
    }
    this.state.underwritings[record.underwritingId] = record
    this.save()
    return { ...record, diseases: [...record.diseases], matchedRules: [...record.matchedRules] }
  }

  getUnderwritingRecord(id) {
    const record = this.state.underwritings[id]
    return record
      ? { ...record, diseases: [...record.diseases], matchedRules: [...record.matchedRules] }
      : null
  }

  // --- Chat (deterministic offline advisor) -------------------------------

  async chat(text) {
    if (!this.advisor) this.advisor = new OfflineAdvisor(this)
    return this.advisor.chat(text)
  }

  // --- Orders -------------------------------------------------------------

  orderView(order) {
    return {
      id: order.id,
      title: order.title,
      state: order.state,
      premium: order.premium,
      expires: order.expires,
      policy: order.policy || null,
      snapshot: order.snapshot ? clone(order.snapshot) : null,
    }
  }

  tick() {
    const now = Date.now()
    let changed = false
    for (const order of this.state.orders || []) {
      if (
        order.state === 'QUEUED' &&
        now >= order.created + LOCAL_ACCEPT_DELAY_MS &&
        now < order.expires
      ) {
        order.state = 'PENDING'
        changed = true
      }
      if (
        (order.state === 'QUEUED' ||
          order.state === 'PENDING' ||
          order.state === 'UNDERWRITING_REVIEW') &&
        order.expires <= now
      ) {
        order.state = 'CLOSED'
        changed = true
      }
    }
    if (changed) this.save()
  }

  buildSnapshot(quoteResult, underwriting, capturedAt) {
    const category = KIND_META[quoteResult.kind]?.category || null
    return {
      version: 1,
      capturedAt,
      product: {
        id: quoteResult.productId,
        name: quoteResult.name,
        kind: quoteResult.kind,
        category,
      },
      plan: {
        id: quoteResult.planId,
        name: quoteResult.planName,
        strategy: quoteResult.strategy,
        rate: quoteResult.rate,
        waitDays: quoteResult.waitDays,
        deductible: quoteResult.deductible,
      },
      params: { ...quoteResult.params },
      factors: quoteResult.factors.map((factor) => ({ ...factor })),
      totalFactor: quoteResult.totalFactor,
      premium: quoteResult.premium,
      maturity: quoteResult.maturity ?? null,
      coverages: quoteResult.coverages.map((coverage) => ({ ...coverage })),
      benefitSchedule: quoteResult.benefitSchedule.map((row) => ({ ...row })),
      underwriting: underwriting || null,
    }
  }

  normalizeUnderwritingId(raw) {
    if (raw == null) return null
    const trimmed = String(raw).trim()
    if (!trimmed) throw new ApiError(400, 'BAD_REQUEST', '核保结论编号格式不正确')
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(trimmed)) {
      throw new ApiError(400, 'BAD_REQUEST', '核保结论编号格式不正确')
    }
    return trimmed.toLowerCase()
  }

  sameSubmission(existing, params, underwritingId) {
    const stored = existing.snapshot
    const storedParams = stored?.params
    if (!storedParams) return false
    const sameParams =
      storedParams.product === params.product &&
      storedParams.planId === params.planId &&
      storedParams.age === params.age &&
      storedParams.gender === params.gender &&
      storedParams.occupationClass === params.occupationClass &&
      storedParams.socialInsurance === params.socialInsurance &&
      storedParams.coveragePeriod === params.coveragePeriod &&
      storedParams.paymentPeriod === params.paymentPeriod &&
      storedParams.amount === params.amount
    const storedUnderwriting = stored?.underwriting?.underwritingId || null
    return sameParams && storedUnderwriting === (underwritingId || null)
  }

  submitOrder(input, idempotencyKey) {
    const requestKey = idempotencyKey == null ? '' : String(idempotencyKey).trim()
    if (!requestKey) throw new ApiError(400, 'BAD_REQUEST', '缺少幂等请求号')
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(requestKey)) {
      throw new ApiError(400, 'BAD_REQUEST', '幂等请求号必须为有效的 UUID')
    }
    const quoteResult = this.quote(input)
    const hasUnderwriting =
      input && input.underwritingId !== undefined && input.underwritingId !== null
    const requestedUnderwriting = hasUnderwriting
      ? this.normalizeUnderwritingId(input.underwritingId)
      : null
    let initialState = 'QUEUED'
    let underwritingRef = null
    if (requestedUnderwriting) {
      const record = this.state.underwritings[requestedUnderwriting]
      if (!record) {
        throw new ApiError(422, 'UNPROCESSABLE_ENTITY', '核保记录不存在')
      }
      if (
        String(record.visitorId).toLowerCase() !== String(this.visitor).toLowerCase()
      ) {
        throw new ApiError(422, 'UNPROCESSABLE_ENTITY', '核保结论不属于当前访客')
      }
      if (record.expiresAt <= Date.now()) {
        throw new ApiError(422, 'UNPROCESSABLE_ENTITY', '核保结论已过期')
      }
      if (record.productId !== quoteResult.params.product) {
        throw new ApiError(422, 'UNPROCESSABLE_ENTITY', '核保结论产品与投保产品不一致')
      }
      if (record.age !== quoteResult.params.age) {
        throw new ApiError(422, 'UNPROCESSABLE_ENTITY', '核保结论年龄与投保年龄不一致')
      }
      if (record.occupationClass !== quoteResult.params.occupationClass) {
        throw new ApiError(
          422,
          'UNPROCESSABLE_ENTITY',
          '核保结论职业等级与投保职业等级不一致'
        )
      }
      if (record.decision === 'APPROVED') {
        initialState = 'QUEUED'
      } else if (record.decision === 'MANUAL_REVIEW') {
        initialState = 'UNDERWRITING_REVIEW'
      } else if (record.decision === 'DECLINED') {
        throw new ApiError(422, 'UNPROCESSABLE_ENTITY', '核保结论为拒保，无法投保')
      } else {
        throw new ApiError(422, 'UNPROCESSABLE_ENTITY', `核保结论无效: ${record.decision}`)
      }
      underwritingRef = {
        underwritingId: record.underwritingId,
        visitorId: record.visitorId,
        productId: record.productId,
        age: record.age,
        occupationClass: record.occupationClass,
        admitted: record.admitted,
        diseases: [...record.diseases],
        decision: record.decision,
        matchedRules: [...record.matchedRules],
        summary: record.summary,
        createdAt: record.createdAt,
        expiresAt: record.expiresAt,
      }
    }
    const existing = (this.state.orders || []).find(
      (order) => order.visitor === this.visitor && order.requestId === requestKey
    )
    if (existing) {
      if (!this.sameSubmission(existing, quoteResult.params, requestedUnderwriting)) {
        throw new ApiError(409, 'CONFLICT', '请求号已被其他参数使用')
      }
      this.tick()
      return this.orderView(existing)
    }
    const now = Date.now()
    const id = uuid()
    const snapshot = this.buildSnapshot(quoteResult, underwritingRef, now)
    const order = {
      id,
      visitor: this.visitor,
      requestId: requestKey,
      productId: quoteResult.productId,
      title: quoteResult.name,
      age: quoteResult.params.age,
      amount: quoteResult.params.amount,
      premium: quoteResult.premium,
      state: initialState,
      created: now,
      expires: now + (initialState === 'UNDERWRITING_REVIEW' ? REVIEW_TTL_MS : ORDER_TTL_MS),
      policy: null,
      snapshot,
    }
    if (!Array.isArray(this.state.orders)) this.state.orders = []
    this.state.orders.push(order)
    this.save()
    return this.orderView(order)
  }

  listOrders() {
    this.startTimer()
    this.tick()
    return (this.state.orders || [])
      .filter((order) => order.visitor === this.visitor)
      .sort((a, b) => b.created - a.created)
      .map((order) => this.orderView(order))
  }

  simulatePay(orderId) {
    this.startTimer()
    this.tick()
    const order = (this.state.orders || []).find(
      (item) => item.id === orderId && item.visitor === this.visitor
    )
    if (!order) throw new ApiError(404, 'NOT_FOUND', '资源不存在')
    if (order.state === 'ISSUED') return this.orderView(order)
    if (order.state !== 'PENDING') {
      throw new ApiError(
        409,
        'CONFLICT',
        order.state === 'UNDERWRITING_REVIEW'
          ? '待人工核保期间禁止支付'
          : '投保单状态不允许支付'
      )
    }
    if (order.expires <= Date.now()) {
      order.state = 'CLOSED'
      this.save()
      throw new ApiError(409, 'CONFLICT', '投保单已过支付期限')
    }
    order.state = 'ISSUED'
    order.policy = `TT-${order.id}`
    this.save()
    return this.orderView(order)
  }

  sandboxPay() {
    throw new ApiError(403, 'FORBIDDEN', '离线演示不支持支付宝沙箱')
  }

  requireAdmin(token) {
    if (token !== OFFLINE_ADMIN_TOKEN) {
      throw new ApiError(403, 'FORBIDDEN', '管理令牌无效')
    }
  }

  adminListOrders(state, token) {
    this.requireAdmin(token)
    this.startTimer()
    this.tick()
    const states = ['QUEUED', 'PENDING', 'UNDERWRITING_REVIEW', 'ISSUED', 'CLOSED']
    if (state != null && state !== '' && !states.includes(state)) {
      throw new ApiError(400, 'BAD_REQUEST', `投保单状态不正确: ${state}`)
    }
    return (this.state.orders || [])
      .filter((order) => !state || order.state === state)
      .sort((a, b) => b.created - a.created)
      .map((order) => this.orderView(order))
  }

  adminApproveOrder(orderId, token) {
    this.requireAdmin(token)
    this.tick()
    const order = (this.state.orders || []).find((item) => item.id === orderId)
    if (!order) throw new ApiError(404, 'NOT_FOUND', '投保单不存在')
    if (order.state !== 'UNDERWRITING_REVIEW') {
      throw new ApiError(409, 'CONFLICT', '仅待人工核保的投保单可审核通过')
    }
    order.state = 'PENDING'
    order.expires = Date.now() + ORDER_TTL_MS
    this.save()
    return this.orderView(order)
  }

  adminRejectOrder(orderId, token) {
    this.requireAdmin(token)
    this.tick()
    const order = (this.state.orders || []).find((item) => item.id === orderId)
    if (!order) throw new ApiError(404, 'NOT_FOUND', '投保单不存在')
    if (order.state !== 'UNDERWRITING_REVIEW') {
      throw new ApiError(409, 'CONFLICT', '仅待人工核保的投保单可审核拒绝')
    }
    order.state = 'CLOSED'
    this.save()
    return this.orderView(order)
  }

  // --- Admin catalog editing ---------------------------------------------

  requireAdminPlan(planId) {
    for (const product of this.state.catalog) {
      const plan = product.plans.find((item) => item.id === planId)
      if (plan) return { product, plan }
    }
    throw new ApiError(404, 'NOT_FOUND', `保障方案不存在: ${planId}`)
  }

  adminKnownPlans() {
    const result = {}
    for (const product of this.state.catalog) {
      result[product.id] = product.plans
        .slice()
        .sort((a, b) => a.sortOrder - b.sortOrder || a.id.localeCompare(b.id))
        .map((plan) => planDetail(plan))
    }
    return result
  }

  validateRate(rate) {
    const value = Number(rate)
    if (rate == null || !Number.isFinite(value)) {
      throw new ApiError(400, 'BAD_REQUEST', '费率不能为空')
    }
    if (value <= 0 || decimalScale(rate) > 6 || value > 1) {
      throw new ApiError(400, 'BAD_REQUEST', '费率必须大于 0 且不超过 1，最多 6 位小数')
    }
    return Number(value.toFixed(6))
  }

  adminUpdateRate(planId, rate, token) {
    this.requireAdmin(token)
    const { plan } = this.requireAdminPlan(planId)
    const value = this.validateRate(rate)
    plan.rate = value
    this.save()
    return planDetail(plan)
  }

  validateFactor(dimension, value, multiplier) {
    const dimensions = [
      'AGE_BAND',
      'GENDER',
      'OCCUPATION_CLASS',
      'SOCIAL_INSURANCE',
      'COVERAGE_PERIOD',
      'PAYMENT_PERIOD',
    ]
    if (!dimensions.includes(dimension)) {
      throw new ApiError(400, 'BAD_REQUEST', `未知的试算因子维度: ${dimension}`)
    }
    if (value == null || !String(value).trim() || String(value).length > 32) {
      throw new ApiError(400, 'BAD_REQUEST', '试算因子取值不能为空')
    }
    const text = String(value).trim()
    if (dimension === 'AGE_BAND') {
      if (!/^\d{1,3}-\d{1,3}$/.test(text)) {
        throw new ApiError(400, 'BAD_REQUEST', '年龄段格式应为 18-25')
      }
      const [low, high] = text.split('-').map(Number)
      if (low > high || low < 0 || high > 120) {
        throw new ApiError(400, 'BAD_REQUEST', `年龄段范围不合法: ${text}`)
      }
    } else if (dimension === 'GENDER') {
      if (text !== 'MALE' && text !== 'FEMALE') {
        throw new ApiError(400, 'BAD_REQUEST', '性别取值只能是 MALE 或 FEMALE')
      }
    } else if (dimension === 'OCCUPATION_CLASS') {
      if (!/^[1-4]$/.test(text)) {
        throw new ApiError(400, 'BAD_REQUEST', '职业等级取值只能是 1 到 4')
      }
    } else if (dimension === 'SOCIAL_INSURANCE') {
      if (text !== 'YES' && text !== 'NO') {
        throw new ApiError(400, 'BAD_REQUEST', '社保状态取值只能是 YES 或 NO')
      }
    } else if (dimension === 'COVERAGE_PERIOD' || dimension === 'PAYMENT_PERIOD') {
      if (!/^[1-9]\d?$/.test(text) || Number(text) > 60) {
        throw new ApiError(400, 'BAD_REQUEST', '期间取值应为 1 到 60 的整数年')
      }
    }
    const mult = Number(multiplier)
    if (
      multiplier == null ||
      !Number.isFinite(mult) ||
      mult <= 0 ||
      mult > 100 ||
      decimalScale(multiplier) > 6
    ) {
      throw new ApiError(400, 'BAD_REQUEST', '试算因子乘数必须大于 0，最多 6 位小数')
    }
    return { text, multiplier: Number(mult.toFixed(6)) }
  }

  adminUpsertFactor(planId, dimension, value, multiplier, token) {
    this.requireAdmin(token)
    const { plan } = this.requireAdminPlan(planId)
    const valid = this.validateFactor(dimension, value, multiplier)
    const existing = plan.factors.find(
      (factor) => factor.dimension === dimension && String(factor.value) === valid.text
    )
    if (existing) {
      existing.multiplier = valid.multiplier
      existing.label = factorLabel(dimension, valid.text)
    } else {
      plan.factors.push({
        dimension,
        value: valid.text,
        label: factorLabel(dimension, valid.text),
        multiplier: valid.multiplier,
      })
      plan.factors = sortFactors(plan.factors)
    }
    this.save()
    return planDetail(plan)
  }

  adminSetPlanEnabled(planId, enabled, token) {
    this.requireAdmin(token)
    const { plan } = this.requireAdminPlan(planId)
    if (enabled == null) throw new ApiError(400, 'BAD_REQUEST', '启用状态不能为空')
    plan.enabled = Boolean(enabled)
    this.save()
    return planDetail(plan)
  }

  adminUpdatePlan(planId, command, token) {
    this.requireAdmin(token)
    if (!command || typeof command !== 'object') {
      throw new ApiError(400, 'BAD_REQUEST', '方案配置不能为空')
    }
    if (command.id != null && command.id !== planId) {
      throw new ApiError(400, 'BAD_REQUEST', '方案标识与路径不一致')
    }
    const { product, plan } = this.requireAdminPlan(planId)
    const next = { ...plan }
    if (command.productId != null && command.productId !== plan.productId) {
      throw new ApiError(400, 'BAD_REQUEST', '不能修改方案所属产品')
    }
    if (command.name != null) {
      const name = String(command.name).trim()
      if (!name || name.length > 64) {
        throw new ApiError(400, 'BAD_REQUEST', '方案名称不能为空且不超过 64 个字符')
      }
      next.name = name
    }
    if (command.rate != null) next.rate = this.validateRate(command.rate)
    if (command.waitDays != null) {
      const waitDays = Number(command.waitDays)
      if (!Number.isInteger(waitDays) || waitDays < 0) {
        throw new ApiError(400, 'BAD_REQUEST', '等待期不能为负数')
      }
      next.waitDays = waitDays
    }
    if (command.deductible != null) {
      const deductible = Number(command.deductible)
      if (!Number.isFinite(deductible) || deductible < 0 || decimalScale(command.deductible) > 2) {
        throw new ApiError(400, 'BAD_REQUEST', '免赔额不能为负数且最多 2 位小数')
      }
      next.deductible = Number(deductible.toFixed(2))
    }
    if (command.amountMin != null) {
      const value = Number(command.amountMin)
      if (!Number.isInteger(value) || value <= 0) {
        throw new ApiError(400, 'BAD_REQUEST', '投保金额下限必须大于 0')
      }
      next.amountMin = value
    }
    if (command.amountMax != null) {
      const value = Number(command.amountMax)
      if (!Number.isInteger(value) || value < next.amountMin) {
        throw new ApiError(400, 'BAD_REQUEST', '投保金额上限不能小于下限')
      }
      next.amountMax = value
    }
    if (command.amountStep != null) {
      const value = Number(command.amountStep)
      if (!Number.isInteger(value) || value <= 0) {
        throw new ApiError(400, 'BAD_REQUEST', '投保金额步长必须大于 0')
      }
      next.amountStep = value
    }
    if (next.amountMin % next.amountStep !== 0) {
      throw new ApiError(400, 'BAD_REQUEST', '投保金额下限需为步长的整数倍')
    }
    if (command.ageMin != null) {
      const value = Number(command.ageMin)
      if (!Number.isInteger(value) || value < 0) {
        throw new ApiError(400, 'BAD_REQUEST', '投保年龄下限不能为负数')
      }
      next.ageMin = value
    }
    if (command.ageMax != null) {
      const value = Number(command.ageMax)
      if (!Number.isInteger(value) || value < next.ageMin || value > 120) {
        throw new ApiError(400, 'BAD_REQUEST', '投保年龄上限不合法')
      }
      next.ageMax = value
    }
    if (command.occupationMax != null) {
      const value = Number(command.occupationMax)
      if (!Number.isInteger(value) || value < 1 || value > 4) {
        throw new ApiError(400, 'BAD_REQUEST', '职业等级上限需为 1 至 4')
      }
      next.occupationMax = value
    }
    if (command.highRiskOccupation !== undefined || command.highRiskAmountCap !== undefined) {
      const occ = command.highRiskOccupation
      const cap = command.highRiskAmountCap
      if ((occ == null) !== (cap == null)) {
        throw new ApiError(400, 'BAD_REQUEST', '高危职业等级与保额上限需同时配置')
      }
      if (occ != null) {
        const occValue = Number(occ)
        const capValue = Number(cap)
        if (!Number.isInteger(occValue) || occValue < 1 || occValue > 4 || occValue > next.occupationMax) {
          throw new ApiError(400, 'BAD_REQUEST', '高危职业等级需为 1 至 4 且不超过职业等级上限')
        }
        if (!Number.isInteger(capValue) || capValue <= 0 || capValue > next.amountMax) {
          throw new ApiError(400, 'BAD_REQUEST', '高危职业保额上限必须大于 0 且不超过方案保额上限')
        }
        next.highRiskOccupation = occValue
        next.highRiskAmountCap = capValue
      }
    }
    if (command.enabled != null) next.enabled = Boolean(command.enabled)
    if (command.periodOptions != null) {
      if (!Array.isArray(command.periodOptions) || !command.periodOptions.length) {
        throw new ApiError(400, 'BAD_REQUEST', '保障期间与缴费期间组合不能为空')
      }
      const seen = new Set()
      const periods = []
      for (const option of command.periodOptions) {
        const cp = Number(option?.coveragePeriod)
        const pp = Number(option?.paymentPeriod)
        if (!Number.isInteger(cp) || !Number.isInteger(pp) || cp <= 0 || pp <= 0) {
          throw new ApiError(400, 'BAD_REQUEST', '保障期间与缴费期间必须为正整数年')
        }
        if (cp > 60 || pp > 60) {
          throw new ApiError(400, 'BAD_REQUEST', '保障期间与缴费期间不能超过 60 年')
        }
        if (pp > cp) {
          throw new ApiError(400, 'BAD_REQUEST', '缴费期间不能超过保障期间')
        }
        const key = `${cp}:${pp}`
        if (seen.has(key)) {
          throw new ApiError(400, 'BAD_REQUEST', '保障期间与缴费期间组合重复')
        }
        seen.add(key)
        periods.push({ coveragePeriod: cp, paymentPeriod: pp })
      }
      next.periodOptions = periods
    }
    if (command.coverages != null) {
      if (!Array.isArray(command.coverages) || !command.coverages.length) {
        throw new ApiError(400, 'BAD_REQUEST', '保障责任不能为空')
      }
      const seen = new Set()
      const coverages = []
      for (const input of command.coverages) {
        if (!input) throw new ApiError(400, 'BAD_REQUEST', '保障责任不能为空')
        const id = input.id
        if (id == null || !/^[a-z][a-z0-9-]{1,63}$/.test(String(id))) {
          throw new ApiError(400, 'BAD_REQUEST', `保障责任标识不合法: ${id}`)
        }
        if (seen.has(id)) {
          throw new ApiError(400, 'BAD_REQUEST', `保障责任标识重复: ${id}`)
        }
        seen.add(id)
        if (!input.name || !String(input.name).trim() || String(input.name).length > 64) {
          throw new ApiError(400, 'BAD_REQUEST', '保障责任名称不能为空且不超过 64 个字符')
        }
        if (
          !input.description ||
          !String(input.description).trim() ||
          String(input.description).length > 255
        ) {
          throw new ApiError(400, 'BAD_REQUEST', '保障责任描述不能为空且不超过 255 个字符')
        }
        const ratio = Number(input.benefitRatio)
        if (
          !Number.isFinite(ratio) ||
          ratio <= 0 ||
          ratio > 1 ||
          decimalScale(input.benefitRatio) > 4
        ) {
          throw new ApiError(400, 'BAD_REQUEST', '保障责任给付比例需大于 0 且不超过 1，最多 4 位小数')
        }
        coverages.push({
          id,
          name: String(input.name).trim(),
          description: String(input.description).trim(),
          benefitRatio: ratio,
        })
      }
      next.coverages = coverages
    }
    Object.assign(plan, next)
    this.save()
    return planDetail(plan)
  }

  adminCreateDemoReviewOrder(token) {
    this.requireAdmin(token)
    const demoVisitor = uuid()
    const record = this.createUnderwritingRecord({
      visitorId: demoVisitor,
      productId: 'harbor',
      age: 52,
      occupationClass: 1,
      admitted: false,
      diseases: [],
    })
    const quoteResult = this.quote({
      product: 'harbor',
      planId: 'harbor-basic',
      age: 52,
      gender: 'MALE',
      occupationClass: 1,
      socialInsurance: true,
      coveragePeriod: 1,
      paymentPeriod: 1,
      amount: 300000,
    })
    const now = Date.now()
    const underwriting = {
      underwritingId: record.underwritingId,
      visitorId: record.visitorId,
      productId: record.productId,
      age: record.age,
      occupationClass: record.occupationClass,
      admitted: record.admitted,
      diseases: [...record.diseases],
      decision: record.decision,
      matchedRules: [...record.matchedRules],
      summary: record.summary,
      createdAt: record.createdAt,
      expiresAt: record.expiresAt,
    }
    const order = {
      id: uuid(),
      visitor: demoVisitor,
      requestId: uuid(),
      productId: quoteResult.productId,
      title: quoteResult.name,
      age: quoteResult.params.age,
      amount: quoteResult.params.amount,
      premium: quoteResult.premium,
      state: 'UNDERWRITING_REVIEW',
      created: now,
      expires: now + REVIEW_TTL_MS,
      policy: null,
      snapshot: this.buildSnapshot(quoteResult, underwriting, now),
    }
    this.state.orders.push(order)
    this.save()
    return this.orderView(order)
  }

}

function decimalScale(value) {
  if (value == null) return 0
  const text = String(value).trim()
  if (!text) return 0
  if (/e-/i.test(text)) {
    const [mantissa, exponent] = text.toLowerCase().split('e-')
    const frac = mantissa.includes('.') ? mantissa.split('.')[1].length : 0
    return Number(exponent) + frac
  }
  const index = text.indexOf('.')
  return index >= 0 ? text.length - index - 1 : 0
}

export {
  OFFLINE_ADMIN_TOKEN,
  ORDER_TTL_MS,
  REVIEW_TTL_MS,
  UNDERWRITING_TTL_MS,
  LOCAL_ACCEPT_DELAY_MS,
}
