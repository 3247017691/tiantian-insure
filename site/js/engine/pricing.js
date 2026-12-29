import {
  KIND_META,
  FACTOR_DIMENSIONS,
  factorLabel,
  sortFactors,
} from './catalog-data.js'
import {
  addDec,
  mulDec,
  parseDec,
  roundDec,
  toNumber,
} from './decimal.js'
import { ApiError } from './errors.js'

const PROTECTION_KINDS = new Set(['HEALTH', 'CRITICAL_ILLNESS', 'LIFE', 'ACCIDENT'])
const SAVINGS_KINDS = new Set(['ANNUITY', 'PENSION'])
const GENDERS = new Set(['MALE', 'FEMALE'])

const bad = (message) => new ApiError(400, 'BAD_REQUEST', message)

export function findProduct(catalog, productId) {
  return catalog.find((product) => product.id === productId) || null
}

export function findPlan(catalog, planId) {
  for (const product of catalog) {
    const plan = product.plans.find((item) => item.id === planId)
    if (plan) return { product, plan }
  }
  return null
}

export function listProducts(catalog) {
  return catalog
    .filter((product) => product.enabled)
    .sort((a, b) => a.sortOrder - b.sortOrder || a.id.localeCompare(b.id))
    .map((product) => {
      const plans = product.plans
        .filter((plan) => plan.enabled)
        .sort((a, b) => a.sortOrder - b.sortOrder || a.id.localeCompare(b.id))
      return {
        id: product.id,
        name: product.name,
        kind: product.kind,
        category: product.category || KIND_META[product.kind]?.category || null,
        rate: plans.length ? plans[0].rate : null,
        enabled: product.enabled,
        planCount: plans.length,
      }
    })
}

export function productDetail(catalog, productId) {
  const product = findProduct(catalog, productId)
  if (!product || !product.enabled) {
    throw new ApiError(404, 'NOT_FOUND', '产品不存在或已下架')
  }
  const plans = product.plans
    .filter((plan) => plan.enabled)
    .sort((a, b) => a.sortOrder - b.sortOrder || a.id.localeCompare(b.id))
    .map(planDetail)
  return {
    id: product.id,
    name: product.name,
    kind: product.kind,
    category: product.category || KIND_META[product.kind]?.category || null,
    underwritingPack: product.underwritingPack || product.id,
    enabled: product.enabled,
    plans,
  }
}

export function highRiskLimitViolation(plan, occupationClass, amount) {
  if (
    plan?.highRiskOccupation == null ||
    plan?.highRiskAmountCap == null ||
    occupationClass < plan.highRiskOccupation ||
    amount <= plan.highRiskAmountCap
  ) {
    return null
  }
  return `高危职业（职业等级 ${plan.highRiskOccupation} 级及以上）保额上限为 ${plan.highRiskAmountCap} 元`
}

export function validateHighRiskConfig(occupation, amountCap, occupationMax, amountMax) {
  if ((occupation == null) !== (amountCap == null)) {
    throw bad('高危职业等级与保额上限需同时配置')
  }
  if (occupation == null) return null
  const occValue = Number(occupation)
  if (!Number.isInteger(occValue) || occValue < 1 || occValue > 4 || occValue > occupationMax) {
    throw bad('高危职业等级需为 1 至 4 且不超过职业等级上限')
  }
  const capValue = Number(amountCap)
  if (!Number.isInteger(capValue) || capValue <= 0 || capValue > amountMax) {
    throw bad('高危职业保额上限必须大于 0 且不超过方案保额上限')
  }
  return { highRiskOccupation: occValue, highRiskAmountCap: capValue }
}

export function planDetail(plan) {
  const periods = [...(plan.periodOptions || [])].sort(
    (a, b) =>
      a.coveragePeriod - b.coveragePeriod || a.paymentPeriod - b.paymentPeriod
  )
  const coverages = [...(plan.coverages || [])].map((coverage) => ({
    id: coverage.id,
    name: coverage.name,
    description: coverage.description,
    benefitRatio: coverage.benefitRatio,
  }))
  const factors = sortFactors(
    (plan.factors || []).map((factor) => ({
      dimension: factor.dimension,
      value: String(factor.value),
      label: factor.label || factorLabel(factor.dimension, String(factor.value)),
      multiplier: factor.multiplier,
    }))
  )
  return {
    id: plan.id,
    productId: plan.productId,
    name: plan.name,
    enabled: plan.enabled,
    rate: plan.rate,
    waitDays: plan.waitDays,
    deductible: plan.deductible,
    amountMin: plan.amountMin,
    amountMax: plan.amountMax,
    amountStep: plan.amountStep,
    ageMin: plan.ageMin,
    ageMax: plan.ageMax,
    occupationMax: plan.occupationMax,
    highRiskOccupation: plan.highRiskOccupation ?? null,
    highRiskAmountCap: plan.highRiskAmountCap ?? null,
    periodOptions: periods.map((p) => ({
      coveragePeriod: p.coveragePeriod,
      paymentPeriod: p.paymentPeriod,
    })),
    coverages,
    factors,
  }
}

function ageInBand(age, band) {
  const parts = String(band).split('-')
  if (parts.length !== 2) return false
  const low = Number(parts[0])
  const high = Number(parts[1])
  if (!Number.isInteger(low) || !Number.isInteger(high)) return false
  return age >= low && age <= high
}

function normalizeQuoteInput(input) {
  if (!input || typeof input !== 'object') throw bad('试算请求不能为空')
  return input
}

function resolvePlan(product, input) {
  if (input.planId != null && String(input.planId).trim() !== '') {
    const found = input.planId
    const plan = product.plans.find((item) => item.id === found)
    if (!plan) throw bad(`保障方案不存在: ${found}`)
    if (plan.productId !== product.id) {
      throw bad(`保障方案不属于当前产品: ${found}`)
    }
    if (!plan.enabled) throw bad(`保障方案已停用: ${found}`)
    return plan
  }
  const plan = product.plans
    .filter((item) => item.enabled)
    .sort((a, b) => a.sortOrder - b.sortOrder || a.id.localeCompare(b.id))[0]
  if (!plan) throw bad('产品暂无可售保障方案')
  return plan
}

function preprocessParams(plan, input) {
  if (input.age == null || input.age === '') throw bad('请填写投保年龄')
  const age = Number(input.age)
  if (!Number.isInteger(age)) throw bad('请填写投保年龄')
  if (age < plan.ageMin || age > plan.ageMax) {
    throw bad(`投保年龄需在 ${plan.ageMin} 至 ${plan.ageMax} 岁之间`)
  }

  if (input.amount == null || input.amount === '') throw bad('请填写保额或年缴金额')
  const amount = Number(input.amount)
  if (!Number.isInteger(amount)) throw bad('请填写保额或年缴金额')
  if (amount < plan.amountMin || amount > plan.amountMax) {
    throw bad(
      `保额/年缴金额需在 ${plan.amountMin} 至 ${plan.amountMax} 元之间`
    )
  }
  if (amount % plan.amountStep !== 0) {
    throw bad(`保额/年缴金额需为 ${plan.amountStep} 元的整数倍`)
  }

  const gender =
    input.gender == null || String(input.gender).trim() === ''
      ? 'MALE'
      : String(input.gender).trim().toUpperCase()
  if (!GENDERS.has(gender)) throw bad('性别取值应为 MALE 或 FEMALE')

  const occupationClass =
    input.occupationClass == null || input.occupationClass === ''
      ? 1
      : Number(input.occupationClass)
  if (!Number.isInteger(occupationClass) || occupationClass < 1 || occupationClass > 4) {
    throw bad('职业等级需为 1 至 4')
  }
  if (occupationClass > plan.occupationMax) {
    throw bad(
      `职业等级 ${occupationClass} 超出该保障方案上限 ${plan.occupationMax}`
    )
  }
  const highRiskViolation = highRiskLimitViolation(plan, occupationClass, amount)
  if (highRiskViolation) throw bad(highRiskViolation)

  const socialInsurance =
    input.socialInsurance == null
      ? true
      : input.socialInsurance === true || input.socialInsurance === 'true'

  const periods = [...(plan.periodOptions || [])].sort(
    (a, b) =>
      a.coveragePeriod - b.coveragePeriod || a.paymentPeriod - b.paymentPeriod
  )
  if (!periods.length) throw bad('保障方案未配置保障期与缴费期组合')

  let coveragePeriod
  let paymentPeriod
  if (input.coveragePeriod == null && input.paymentPeriod == null) {
    coveragePeriod = periods[0].coveragePeriod
    paymentPeriod = periods[0].paymentPeriod
  } else if (input.coveragePeriod == null || input.paymentPeriod == null) {
    throw bad('请同时指定保障期间与缴费期间')
  } else {
    coveragePeriod = Number(input.coveragePeriod)
    paymentPeriod = Number(input.paymentPeriod)
    const legal = periods.some(
      (period) =>
        period.coveragePeriod === coveragePeriod &&
        period.paymentPeriod === paymentPeriod
    )
    if (!legal) {
      throw bad(
        `保障期间与缴费期间组合不受支持: 保障 ${coveragePeriod} 年 / 缴费 ${paymentPeriod} 年`
      )
    }
  }

  return {
    product: plan.productId,
    planId: plan.id,
    age,
    gender,
    occupationClass,
    socialInsurance,
    coveragePeriod,
    paymentPeriod,
    amount,
  }
}

function lookupFactorValue(dimension, params) {
  switch (dimension) {
    case 'AGE_BAND':
      return String(params.age)
    case 'GENDER':
      return params.gender
    case 'OCCUPATION_CLASS':
      return String(params.occupationClass)
    case 'SOCIAL_INSURANCE':
      return params.socialInsurance ? 'YES' : 'NO'
    case 'COVERAGE_PERIOD':
      return String(params.coveragePeriod)
    case 'PAYMENT_PERIOD':
      return String(params.paymentPeriod)
    default:
      return ''
  }
}

function preprocessFactors(plan, params) {
  const table = sortFactors(plan.factors || [])
  if (!table.length) throw bad('保障方案未配置试算因子')
  const details = []
  let total = { n: 1n, s: 0 }
  for (const dimension of FACTOR_DIMENSIONS) {
    const lookup = lookupFactorValue(dimension.key, params)
    const matched = table.find((factor) => {
      if (factor.dimension !== dimension.key) return false
      if (dimension.key === 'AGE_BAND') {
        return ageInBand(params.age, factor.value)
      }
      return String(factor.value) === lookup
    })
    if (!matched) {
      throw bad(`缺少试算因子: ${dimension.label} ${lookup}`)
    }
    const multiplierDec = parseDec(matched.multiplier)
    details.push({
      dimension: dimension.key,
      dimensionLabel: dimension.label,
      value: String(matched.value),
      displayValue:
        matched.label ||
        factorLabel(dimension.key, String(matched.value)),
      multiplier: Number(matched.multiplier),
    })
    total = mulDec(total.n === 1n && total.s === 0 ? { n: 1n, s: 0 } : total, multiplierDec)
  }
  const totalFactorDec = roundDec(total, 6)
  return { details, totalFactorDec, totalFactor: toNumber(totalFactorDec, 6) }
}

function protectionQuote(product, plan, params, factors) {
  const amount = parseDec(params.amount)
  const premiumDec = roundDec(
    mulDec(amount, parseDec(plan.rate), factors.totalFactorDec),
    2
  )
  const coverages = [...(plan.coverages || [])]
    .sort((a, b) => (a.sortOrder ?? 0) - (b.sortOrder ?? 0))
    .map((coverage) => ({
      coverageId: coverage.id,
      name: coverage.name,
      description: coverage.description,
      benefitRatio: coverage.benefitRatio,
      benefitAmount: toNumber(mulDec(amount, parseDec(coverage.benefitRatio)), 2),
      waitDays: plan.waitDays,
      deductible: plan.deductible,
    }))
  return {
    productId: product.id,
    name: product.name,
    planId: plan.id,
    planName: plan.name,
    kind: product.kind,
    strategy: 'PROTECTION',
    premium: toNumber(premiumDec, 2),
    maturity: null,
    rate: plan.rate,
    waitDays: plan.waitDays,
    deductible: plan.deductible,
    totalFactor: factors.totalFactor,
    params,
    factors: factors.details,
    coverages,
    benefitSchedule: [],
  }
}

function savingsQuote(product, plan, params, factors) {
  const amount = parseDec(params.amount)
  const annualPremiumDec = roundDec(mulDec(amount, factors.totalFactorDec), 2)
  const annualPremium = toNumber(annualPremiumDec, 2)
  const growth = addDec(parseDec(1), parseDec(plan.rate))
  let value = { n: 0n, s: 0 }
  const schedule = []
  for (let year = 1; year <= params.coveragePeriod; year += 1) {
    value = roundDec(mulDec(addDec(value, annualPremiumDec), growth), 2)
    const accumulated = toNumber(value, 2)
    schedule.push({
      year,
      premiumPaid: annualPremium,
      accumulatedValue: accumulated,
      maturityBenefit: year === params.coveragePeriod ? accumulated : 0,
    })
  }
  const maturityDec = value
  const maturity = toNumber(maturityDec, 2)
  const coverages = [...(plan.coverages || [])]
    .sort((a, b) => (a.sortOrder ?? 0) - (b.sortOrder ?? 0))
    .map((coverage) => ({
      coverageId: coverage.id,
      name: coverage.name,
      description: coverage.description,
      benefitRatio: coverage.benefitRatio,
      benefitAmount: toNumber(mulDec(maturityDec, parseDec(coverage.benefitRatio)), 2),
      waitDays: plan.waitDays,
      deductible: plan.deductible,
    }))
  return {
    productId: product.id,
    name: product.name,
    planId: plan.id,
    planName: plan.name,
    kind: product.kind,
    strategy: 'SAVINGS',
    premium: annualPremium,
    maturity,
    rate: plan.rate,
    waitDays: plan.waitDays,
    deductible: plan.deductible,
    totalFactor: factors.totalFactor,
    params,
    factors: factors.details,
    coverages,
    benefitSchedule: schedule,
  }
}

/**
 * Four-step quote pipeline: strategy routing -> parameter preprocessing ->
 * factor preprocessing -> premium / benefit schedule calculation.
 */
export function quote(catalog, rawInput) {
  const input = normalizeQuoteInput(rawInput)
  if (!input.product || String(input.product).trim() === '') {
    throw bad('请选择产品')
  }
  const product = findProduct(catalog, String(input.product).trim())
  if (!product || !product.enabled) {
    throw new ApiError(404, 'NOT_FOUND', '产品不存在或已下架')
  }
  let strategy
  if (PROTECTION_KINDS.has(product.kind)) strategy = 'PROTECTION'
  else if (SAVINGS_KINDS.has(product.kind)) strategy = 'SAVINGS'
  else throw bad(`暂不支持的险种分类: ${product.kind}`)

  const plan = resolvePlan(product, input)
  const params = preprocessParams(plan, input)
  const factors = preprocessFactors(plan, params)
  return strategy === 'SAVINGS'
    ? savingsQuote(product, plan, params, factors)
    : protectionQuote(product, plan, params, factors)
}

export const __test = { preprocessFactors, preprocessParams }
