/**
 * Seeded V2 product catalog (same products, plans, coverages, periods and
 * factor tables as docs/catalog.md and CatalogSeedData.java).
 */

export const KIND_META = {
  HEALTH: {
    label: '医疗险',
    category: 'PROTECTION',
    strategy: 'ProtectionPricingStrategy',
    intro: '一年期住院医疗保障，按约定比例报销住院与门诊手术费用。',
  },
  CRITICAL_ILLNESS: {
    label: '重疾险',
    category: 'PROTECTION',
    strategy: 'ProtectionPricingStrategy',
    intro: '确诊约定重大疾病、中症或轻症后按保额比例一次性给付。',
  },
  LIFE: {
    label: '定期寿险',
    category: 'PROTECTION',
    strategy: 'ProtectionPricingStrategy',
    intro: '保障期内身故或全残一次性给付，为家庭预留一份支持。',
  },
  ACCIDENT: {
    label: '意外险',
    category: 'PROTECTION',
    strategy: 'ProtectionPricingStrategy',
    intro: '意外身故、伤残与医疗费用保障，等待期短、费率清晰。',
  },
  ANNUITY: {
    label: '储蓄年金',
    category: 'SAVINGS',
    strategy: 'SavingsPricingStrategy',
    intro: '五年期储蓄年金，按保单年度复利累积现金价值并生成给付计划。',
  },
  PENSION: {
    label: '养老年金',
    category: 'SAVINGS',
    strategy: 'SavingsPricingStrategy',
    intro: '长期养老年金，按保单年度累积现金价值并生成满期给付计划。',
  },
}

export const PRODUCT_ORDER = ['harbor', 'peak', 'grove', 'breeze', 'tide', 'pine']

export const FACTOR_DIMENSIONS = [
  { key: 'AGE_BAND', label: '年龄段' },
  { key: 'GENDER', label: '性别' },
  { key: 'OCCUPATION_CLASS', label: '职业等级' },
  { key: 'SOCIAL_INSURANCE', label: '社保状态' },
  { key: 'COVERAGE_PERIOD', label: '保障期间' },
  { key: 'PAYMENT_PERIOD', label: '缴费期间' },
]

const DIMENSION_ORDER = Object.fromEntries(
  FACTOR_DIMENSIONS.map((item, index) => [item.key, index])
)

export function factorLabel(dimension, value) {
  switch (dimension) {
    case 'AGE_BAND':
      return `${value} 岁`
    case 'GENDER':
      return value === 'MALE' ? '男' : value === 'FEMALE' ? '女' : value
    case 'OCCUPATION_CLASS':
      return `${value} 类`
    case 'SOCIAL_INSURANCE':
      return value === 'YES' ? '有社保' : value === 'NO' ? '无社保' : value
    case 'COVERAGE_PERIOD':
      return `保 ${value} 年`
    case 'PAYMENT_PERIOD':
      return `缴 ${value} 年`
    default:
      return value
  }
}

function compareFactorValues(a, b) {
  if (/^\d+$/.test(a) && /^\d+$/.test(b)) return Number(a) - Number(b)
  const ab = a.split('-')
  const bb = b.split('-')
  if (
    ab.length === 2 &&
    bb.length === 2 &&
    /^\d+$/.test(ab[0]) &&
    /^\d+$/.test(bb[0])
  ) {
    const low = Number(ab[0]) - Number(bb[0])
    if (low !== 0) return low
    return Number(ab[1]) - Number(bb[1])
  }
  if (a === 'GENDER' || b === 'GENDER') {
    return Number(a !== 'MALE') - Number(b !== 'MALE')
  }
  if (a === 'SOCIAL_INSURANCE' || b === 'SOCIAL_INSURANCE') {
    return Number(a !== 'YES') - Number(b !== 'YES')
  }
  return a.localeCompare(b)
}

export function sortFactors(factors) {
  return [...factors].sort((a, b) => {
    const da = DIMENSION_ORDER[a.dimension] ?? 99
    const db = DIMENSION_ORDER[b.dimension] ?? 99
    if (da !== db) return da - db
    return compareFactorValues(String(a.value), String(b.value))
  })
}

const PRODUCT_FACTORS = {
  harbor: [
    ['AGE_BAND', '18-25', 0.8],
    ['AGE_BAND', '26-30', 1.2],
    ['AGE_BAND', '31-35', 1.8],
    ['AGE_BAND', '36-40', 2.4],
    ['AGE_BAND', '41-45', 3.0],
    ['AGE_BAND', '46-50', 3.8],
    ['AGE_BAND', '51-55', 4.8],
    ['AGE_BAND', '56-60', 6.0],
    ['GENDER', 'MALE', 1.0],
    ['GENDER', 'FEMALE', 0.95],
    ['OCCUPATION_CLASS', '1', 1.0],
    ['OCCUPATION_CLASS', '2', 1.1],
    ['OCCUPATION_CLASS', '3', 1.3],
    ['OCCUPATION_CLASS', '4', 1.6],
    ['SOCIAL_INSURANCE', 'YES', 1.0],
    ['SOCIAL_INSURANCE', 'NO', 1.25],
    ['COVERAGE_PERIOD', '1', 1.0],
    ['PAYMENT_PERIOD', '1', 1.0],
  ],
  peak: [
    ['AGE_BAND', '18-25', 0.55],
    ['AGE_BAND', '26-30', 0.9],
    ['AGE_BAND', '31-35', 1.2],
    ['AGE_BAND', '36-40', 1.6],
    ['AGE_BAND', '41-45', 2.1],
    ['AGE_BAND', '46-50', 2.8],
    ['AGE_BAND', '51-55', 3.7],
    ['GENDER', 'MALE', 1.0],
    ['GENDER', 'FEMALE', 0.92],
    ['OCCUPATION_CLASS', '1', 1.0],
    ['OCCUPATION_CLASS', '2', 1.15],
    ['OCCUPATION_CLASS', '3', 1.35],
    ['OCCUPATION_CLASS', '4', 1.65],
    ['SOCIAL_INSURANCE', 'YES', 1.0],
    ['SOCIAL_INSURANCE', 'NO', 1.15],
    ['COVERAGE_PERIOD', '10', 1.0],
    ['COVERAGE_PERIOD', '20', 1.55],
    ['COVERAGE_PERIOD', '30', 2.1],
    ['PAYMENT_PERIOD', '10', 1.0],
    ['PAYMENT_PERIOD', '20', 0.85],
    ['PAYMENT_PERIOD', '30', 0.75],
  ],
  grove: [
    ['AGE_BAND', '18-25', 0.6],
    ['AGE_BAND', '26-30', 0.8],
    ['AGE_BAND', '31-35', 1.0],
    ['AGE_BAND', '36-40', 1.3],
    ['AGE_BAND', '41-45', 1.8],
    ['AGE_BAND', '46-50', 2.5],
    ['AGE_BAND', '51-55', 3.5],
    ['AGE_BAND', '56-60', 4.6],
    ['GENDER', 'MALE', 1.0],
    ['GENDER', 'FEMALE', 0.78],
    ['OCCUPATION_CLASS', '1', 1.0],
    ['OCCUPATION_CLASS', '2', 1.1],
    ['OCCUPATION_CLASS', '3', 1.3],
    ['OCCUPATION_CLASS', '4', 1.6],
    ['SOCIAL_INSURANCE', 'YES', 1.0],
    ['SOCIAL_INSURANCE', 'NO', 1.05],
    ['COVERAGE_PERIOD', '10', 1.0],
    ['COVERAGE_PERIOD', '20', 1.65],
    ['COVERAGE_PERIOD', '30', 2.4],
    ['PAYMENT_PERIOD', '10', 1.0],
    ['PAYMENT_PERIOD', '20', 0.85],
    ['PAYMENT_PERIOD', '30', 0.75],
  ],
  breeze: [
    ['AGE_BAND', '18-25', 0.8],
    ['AGE_BAND', '26-30', 0.9],
    ['AGE_BAND', '31-35', 1.0],
    ['AGE_BAND', '36-40', 1.1],
    ['AGE_BAND', '41-45', 1.2],
    ['AGE_BAND', '46-50', 1.35],
    ['AGE_BAND', '51-55', 1.5],
    ['AGE_BAND', '56-60', 1.7],
    ['GENDER', 'MALE', 1.0],
    ['GENDER', 'FEMALE', 0.9],
    ['OCCUPATION_CLASS', '1', 1.0],
    ['OCCUPATION_CLASS', '2', 1.2],
    ['OCCUPATION_CLASS', '3', 1.5],
    ['OCCUPATION_CLASS', '4', 2.0],
    ['SOCIAL_INSURANCE', 'YES', 1.0],
    ['SOCIAL_INSURANCE', 'NO', 1.05],
    ['COVERAGE_PERIOD', '1', 1.0],
    ['PAYMENT_PERIOD', '1', 1.0],
  ],
  tide: [
    ['AGE_BAND', '18-35', 1.0],
    ['AGE_BAND', '36-45', 1.02],
    ['AGE_BAND', '46-55', 1.05],
    ['AGE_BAND', '56-60', 1.08],
    ['GENDER', 'MALE', 1.0],
    ['GENDER', 'FEMALE', 0.99],
    ['OCCUPATION_CLASS', '1', 1.0],
    ['OCCUPATION_CLASS', '2', 1.01],
    ['OCCUPATION_CLASS', '3', 1.02],
    ['OCCUPATION_CLASS', '4', 1.05],
    ['SOCIAL_INSURANCE', 'YES', 1.0],
    ['SOCIAL_INSURANCE', 'NO', 1.01],
    ['COVERAGE_PERIOD', '5', 1.0],
    ['PAYMENT_PERIOD', '5', 1.0],
  ],
  pine: [
    ['AGE_BAND', '18-35', 1.0],
    ['AGE_BAND', '36-45', 1.03],
    ['AGE_BAND', '46-55', 1.06],
    ['GENDER', 'MALE', 1.0],
    ['GENDER', 'FEMALE', 0.98],
    ['OCCUPATION_CLASS', '1', 1.0],
    ['OCCUPATION_CLASS', '2', 1.01],
    ['OCCUPATION_CLASS', '3', 1.02],
    ['OCCUPATION_CLASS', '4', 1.05],
    ['SOCIAL_INSURANCE', 'YES', 1.0],
    ['SOCIAL_INSURANCE', 'NO', 1.01],
    ['COVERAGE_PERIOD', '10', 1.0],
    ['COVERAGE_PERIOD', '20', 1.0],
    ['PAYMENT_PERIOD', '10', 1.0],
    ['PAYMENT_PERIOD', '20', 0.9],
  ],
}

const ANNUAL = [{ coveragePeriod: 1, paymentPeriod: 1 }]
const FIVE_YEAR = [{ coveragePeriod: 5, paymentPeriod: 5 }]
const STANDARD = [
  { coveragePeriod: 10, paymentPeriod: 10 },
  { coveragePeriod: 20, paymentPeriod: 10 },
  { coveragePeriod: 20, paymentPeriod: 20 },
  { coveragePeriod: 30, paymentPeriod: 10 },
  { coveragePeriod: 30, paymentPeriod: 20 },
  { coveragePeriod: 30, paymentPeriod: 30 },
]

function cov(id, name, description, benefitRatio) {
  return { id, name, description, benefitRatio }
}

function planSpec(
  id,
  name,
  rate,
  waitDays,
  deductible,
  amountMin,
  amountMax,
  amountStep,
  ageMin,
  ageMax,
  occupationMax,
  highRiskOccupation,
  highRiskAmountCap,
  coverages,
  periodOptions,
  sortOrder
) {
  return {
    id,
    productId: id.split('-')[0],
    name,
    enabled: true,
    rate,
    waitDays,
    deductible,
    amountMin,
    amountMax,
    amountStep,
    ageMin,
    ageMax,
    occupationMax,
    highRiskOccupation,
    highRiskAmountCap,
    sortOrder,
    periodOptions,
    coverages,
  }
}

const PRODUCT_SPECS = [
  {
    id: 'harbor',
    name: '晴湾住院医疗险',
    kind: 'HEALTH',
    underwritingPack: 'harbor',
    sortOrder: 1,
    plans: [
      planSpec(
        'harbor-basic',
        '基础版',
        0.001,
        30,
        1000,
        1000,
        500000,
        1000,
        18,
        60,
        3,
        3,
        200000,
        [
          cov('harbor-basic-inpatient', '住院医疗费用报销', '住院医疗费用按约定比例报销，年度限额同保额', 0.8),
          cov('harbor-basic-outpatient', '门诊手术费用报销', '门诊手术费用按约定比例报销', 0.6),
        ],
        ANNUAL,
        1
      ),
      planSpec(
        'harbor-plus',
        '尊享版',
        0.0014,
        30,
        0,
        1000,
        1000000,
        1000,
        18,
        60,
        4,
        4,
        300000,
        [
          cov('harbor-plus-inpatient', '住院医疗费用报销', '住院医疗费用按约定比例报销，年度限额同保额', 0.9),
          cov('harbor-plus-outpatient', '门诊手术费用报销', '门诊手术费用按约定比例报销', 0.7),
          cov('harbor-plus-drugs', '特定药品费用报销', '约定特定药品费用按比例报销', 0.8),
        ],
        ANNUAL,
        2
      ),
    ],
  },
  {
    id: 'peak',
    name: '峰岚重大疾病保险',
    kind: 'CRITICAL_ILLNESS',
    underwritingPack: 'peak',
    sortOrder: 2,
    plans: [
      planSpec(
        'peak-basic',
        '基础版',
        0.002,
        90,
        0,
        10000,
        500000,
        10000,
        18,
        55,
        3,
        3,
        200000,
        [
          cov('peak-basic-ci', '重大疾病一次性给付', '确诊约定重大疾病后一次性给付保额', 1.0),
          cov('peak-basic-mild', '轻症疾病一次性给付', '确诊约定轻症疾病后按保额比例给付', 0.3),
        ],
        STANDARD,
        1
      ),
      planSpec(
        'peak-plus',
        '尊享版',
        0.0024,
        90,
        0,
        20000,
        800000,
        10000,
        18,
        55,
        4,
        4,
        300000,
        [
          cov('peak-plus-ci', '重大疾病一次性给付', '确诊约定重大疾病后一次性给付保额', 1.0),
          cov('peak-plus-moderate', '中症疾病一次性给付', '确诊约定中症疾病后按保额比例给付', 0.6),
          cov('peak-plus-mild', '轻症疾病一次性给付', '确诊约定轻症疾病后按保额比例给付', 0.3),
        ],
        STANDARD,
        2
      ),
    ],
  },
  {
    id: 'grove',
    name: '青林定期寿险',
    kind: 'LIFE',
    underwritingPack: 'grove',
    sortOrder: 3,
    plans: [
      planSpec(
        'grove-basic',
        '基础版',
        0.0008,
        90,
        0,
        50000,
        1000000,
        50000,
        18,
        60,
        3,
        3,
        300000,
        [
          cov('grove-basic-death', '身故保险金', '保险期间内身故一次性给付保额', 1.0),
          cov('grove-basic-disability', '全残保险金', '保险期间内全残一次性给付保额', 1.0),
        ],
        STANDARD,
        1
      ),
      planSpec(
        'grove-plus',
        '尊享版',
        0.001,
        90,
        0,
        100000,
        2000000,
        50000,
        18,
        60,
        4,
        4,
        500000,
        [
          cov('grove-plus-death', '身故保险金', '保险期间内身故一次性给付保额', 1.0),
          cov('grove-plus-disability', '全残保险金', '保险期间内全残一次性给付保额', 1.0),
          cov('grove-plus-aviation', '航空意外身故额外给付', '航空意外身故在身故保险金外额外给付', 0.5),
        ],
        STANDARD,
        2
      ),
    ],
  },
  {
    id: 'breeze',
    name: '微风意外伤害保险',
    kind: 'ACCIDENT',
    underwritingPack: 'breeze',
    sortOrder: 4,
    plans: [
      planSpec(
        'breeze-basic',
        '基础版',
        0.0006,
        7,
        100,
        10000,
        500000,
        10000,
        18,
        60,
        3,
        3,
        200000,
        [
          cov('breeze-basic-death', '意外身故保险金', '意外身故一次性给付保额', 1.0),
          cov('breeze-basic-disability', '意外伤残保险金', '意外伤残按约定比例给付', 1.0),
        ],
        ANNUAL,
        1
      ),
      planSpec(
        'breeze-plus',
        '尊享版',
        0.0008,
        0,
        0,
        50000,
        1000000,
        50000,
        18,
        60,
        4,
        4,
        300000,
        [
          cov('breeze-plus-death', '意外身故保险金', '意外身故一次性给付保额', 1.0),
          cov('breeze-plus-disability', '意外伤残保险金', '意外伤残按约定比例给付', 1.0),
          cov('breeze-plus-medical', '意外医疗费用报销', '意外医疗费用按约定比例报销', 0.3),
        ],
        ANNUAL,
        2
      ),
    ],
  },
  {
    id: 'tide',
    name: '潮汐五年储蓄险',
    kind: 'ANNUITY',
    underwritingPack: 'tide',
    sortOrder: 5,
    plans: [
      planSpec(
        'tide-standard',
        '标准版',
        0.018,
        0,
        0,
        5000,
        100000,
        1000,
        18,
        60,
        4,
        4,
        50000,
        [
          cov('tide-standard-maturity', '满期生存金', '五年期满按累积现金价值给付', 1.0),
          cov('tide-standard-death', '身故保障', '保险期间内身故按累积现金价值给付', 1.0),
        ],
        FIVE_YEAR,
        1
      ),
      planSpec(
        'tide-plus',
        '尊享版',
        0.022,
        0,
        0,
        10000,
        200000,
        1000,
        18,
        60,
        4,
        4,
        100000,
        [
          cov('tide-plus-maturity', '满期生存金', '五年期满按累积现金价值给付', 1.0),
          cov('tide-plus-death', '身故保险金', '保险期间内身故按累积现金价值给付', 1.0),
          cov('tide-plus-accident', '意外身故额外给付', '意外身故按累积现金价值额外给付', 0.5),
        ],
        FIVE_YEAR,
        2
      ),
    ],
  },
  {
    id: 'pine',
    name: '松年养老年金保险',
    kind: 'PENSION',
    underwritingPack: 'pine',
    sortOrder: 6,
    plans: [
      planSpec(
        'pine-basic',
        '基础版',
        0.02,
        90,
        0,
        5000,
        100000,
        1000,
        18,
        55,
        3,
        3,
        50000,
        [
          cov('pine-basic-pension', '养老年金给付', '保险期间届满按累积现金价值给付养老年金', 1.0),
          cov('pine-basic-death', '身故保障', '保险期间内身故按累积现金价值给付', 1.0),
        ],
        [{ coveragePeriod: 10, paymentPeriod: 10 }],
        1
      ),
      planSpec(
        'pine-plus',
        '尊享版',
        0.024,
        90,
        0,
        10000,
        200000,
        1000,
        18,
        55,
        4,
        4,
        100000,
        [
          cov('pine-plus-pension', '养老年金给付', '保险期间届满按累积现金价值给付养老年金', 1.0),
          cov('pine-plus-death', '身故保障', '保险期间内身故按累积现金价值给付', 1.0),
          cov('pine-plus-bonus', '满期祝寿金', '保险期间届满按约定比例额外给付祝寿金', 0.2),
        ],
        [
          { coveragePeriod: 20, paymentPeriod: 10 },
          { coveragePeriod: 20, paymentPeriod: 20 },
        ],
        2
      ),
    ],
  },
]

function buildFactors(productId, periods) {
  const coverageValues = new Set(periods.map((p) => String(p.coveragePeriod)))
  const paymentValues = new Set(periods.map((p) => String(p.paymentPeriod)))
  return sortFactors(
    PRODUCT_FACTORS[productId]
      .filter(([dimension, value]) => {
        if (dimension === 'COVERAGE_PERIOD') return coverageValues.has(value)
        if (dimension === 'PAYMENT_PERIOD') return paymentValues.has(value)
        return true
      })
      .map(([dimension, value, multiplier]) => ({
        dimension,
        value,
        label: factorLabel(dimension, value),
        multiplier,
      }))
  )
}

export function createSeedCatalog() {
  return JSON.parse(
    JSON.stringify(
      PRODUCT_SPECS.map((product) => {
        const category = KIND_META[product.kind].category
        return {
          id: product.id,
          name: product.name,
          kind: product.kind,
          category,
          underwritingPack: product.underwritingPack,
          enabled: true,
          sortOrder: product.sortOrder,
          plans: product.plans.map((plan) => ({
            ...plan,
            productId: product.id,
            factors: buildFactors(product.id, plan.periodOptions),
          })),
        }
      })
    )
  )
}

/** Underwriting scopes mirror underwriting-scopes.json / docs/underwriting.md. */
export const UNDERWRITING_SCOPES = {
  harbor: {
    productId: 'harbor',
    ageMin: 18,
    ageMax: 60,
    reviewAge: 50,
    occupationMax: 3,
    tabooDiseases: ['乙肝', '肝硬化', '恶性肿瘤', '慢性肾功能衰竭', '脑卒中', '冠心病'],
  },
  peak: {
    productId: 'peak',
    ageMin: 18,
    ageMax: 55,
    reviewAge: 46,
    occupationMax: 3,
    tabooDiseases: ['恶性肿瘤', '严重心肌梗死', '脑卒中', '终末期肾病', '重型再生障碍性贫血', '渐冻症'],
  },
  grove: {
    productId: 'grove',
    ageMin: 18,
    ageMax: 60,
    reviewAge: 50,
    occupationMax: 3,
    tabooDiseases: ['恶性肿瘤', '尿毒症', '肝硬化', '严重心力衰竭', '脑卒中', '渐冻症'],
  },
  breeze: {
    productId: 'breeze',
    ageMin: 18,
    ageMax: 60,
    reviewAge: 50,
    occupationMax: 3,
    tabooDiseases: ['癫痫', '严重心脏病', '恶性肿瘤', '精神分裂症', '帕金森病', '尿毒症'],
  },
  tide: {
    productId: 'tide',
    ageMin: 18,
    ageMax: 60,
    reviewAge: 56,
    occupationMax: 4,
    tabooDiseases: ['恶性肿瘤', '严重心力衰竭', '肝硬化', '尿毒症', '脑卒中', '重症肌无力'],
  },
  pine: {
    productId: 'pine',
    ageMin: 18,
    ageMax: 55,
    reviewAge: 46,
    occupationMax: 3,
    tabooDiseases: ['恶性肿瘤', '脑卒中', '帕金森病', '阿尔茨海默病', '严重心力衰竭', '尿毒症'],
  },
}

export const PRODUCT_NAMES = {
  harbor: '晴湾住院医疗险',
  peak: '峰岚重大疾病保险',
  grove: '青林定期寿险',
  breeze: '微风意外伤害保险',
  tide: '潮汐五年储蓄险',
  pine: '松年养老年金保险',
}

export const PRODUCT_SHORT_NAMES = {
  harbor: '晴湾',
  peak: '峰岚',
  grove: '青林',
  breeze: '微风',
  tide: '潮汐',
  pine: '松年',
}

export const DECISION_LABELS = {
  APPROVED: '标准承保',
  MANUAL_REVIEW: '人工复核',
  DECLINED: '拒保',
}

export const DECISION_TONES = {
  APPROVED: 'success',
  MANUAL_REVIEW: 'warning',
  DECLINED: 'danger',
}

export const DECISION_BADGE_TONES = {
  APPROVED: 'success',
  MANUAL_REVIEW: 'review',
  DECLINED: 'danger',
}

export const DECISION_CARD_CLASSES = {
  APPROVED: '',
  MANUAL_REVIEW: ' review',
  DECLINED: ' declined',
}

export const DECISION_BANNER_CLASSES = {
  APPROVED: '',
  MANUAL_REVIEW: ' warn',
  DECLINED: ' danger',
}

export const DECISION_GUIDANCE = {
  APPROVED: '可一键带入投保参数继续提交投保单。',
  MANUAL_REVIEW: '提交投保单后将进入待人工核保，运营审核通过后方可支付。',
  DECLINED: '不可继续提交投保单。',
}

export function decisionMeta(decision) {
  const code = String(decision || '').toUpperCase()
  return {
    decision: code,
    label: DECISION_LABELS[code] || code,
    tone: DECISION_TONES[code] || 'neutral',
    badgeTone: DECISION_BADGE_TONES[code] || 'neutral',
    cardClass: DECISION_CARD_CLASSES[code] || '',
    bannerClass: DECISION_BANNER_CLASSES[code] || '',
    canApply: code === 'APPROVED' || code === 'MANUAL_REVIEW',
    guidance: DECISION_GUIDANCE[code] || DECISION_GUIDANCE.DECLINED,
  }
}
