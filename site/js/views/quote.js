import {
  h,
  mount as mountDom,
  clear,
  money,
  plainNumber,
  percent,
  uuid,
  toast,
  errorText,
  badge,
  decisionMeta,
} from '../ui.js'
import {
  KIND_META,
  PRODUCT_SHORT_NAMES,
} from '../engine/catalog-data.js'

const KIND_LABELS = Object.fromEntries(
  Object.entries(KIND_META).map(([key, meta]) => [key, meta.label])
)
const DEFAULT_AMOUNTS = {
  harbor: 300000,
  peak: 300000,
  grove: 500000,
  breeze: 200000,
  tide: 10000,
  pine: 10000,
}

function clone(value) {
  return JSON.parse(JSON.stringify(value))
}

export function defaultQuoteState() {
  return {
    productId: 'harbor',
    planId: 'harbor-basic',
    form: {
      age: 28,
      gender: 'MALE',
      occupationClass: 1,
      socialInsurance: true,
      coveragePeriod: 1,
      paymentPeriod: 1,
      amount: 300000,
    },
    underwriting: null,
  }
}

function ensureState(app) {
  if (!app.session.quote) app.session.quote = defaultQuoteState()
  const state = app.session.quote
  if (!state.form) state.form = defaultQuoteState().form
  return state
}

function defaultAmountFor(plan) {
  const preferred = DEFAULT_AMOUNTS[plan.productId]
  if (
    preferred &&
    preferred >= plan.amountMin &&
    preferred <= plan.amountMax &&
    preferred % plan.amountStep === 0
  ) {
    return preferred
  }
  const fallback = plan.amountMin
  return (
    Math.floor((plan.amountMax - plan.amountMin) / 2 / plan.amountStep) *
      plan.amountStep +
    plan.amountMin
  )
}

function clamp(value, min, max) {
  const num = Number(value)
  if (Number.isNaN(num)) return min
  return Math.min(max, Math.max(min, Math.round(num)))
}

function applyDefaults(state, plan) {
  const first = plan.periodOptions[0] || { coveragePeriod: 1, paymentPeriod: 1 }
  state.planId = plan.id
  state.form = {
    age: clamp(28, plan.ageMin, plan.ageMax),
    gender: 'MALE',
    occupationClass: 1,
    socialInsurance: true,
    coveragePeriod: first.coveragePeriod,
    paymentPeriod: first.paymentPeriod,
    amount: defaultAmountFor(plan),
  }
}

function sanitizeForm(state, plan) {
  const form = state.form
  form.age = clamp(form.age, plan.ageMin, plan.ageMax)
  if (!['MALE', 'FEMALE'].includes(form.gender)) form.gender = 'MALE'
  if (![1, 2, 3, 4].includes(Number(form.occupationClass))) {
    form.occupationClass = 1
  }
  form.occupationClass = Math.min(Number(form.occupationClass), plan.occupationMax)
  form.socialInsurance =
    form.socialInsurance === true || form.socialInsurance === 'true'
  const amount = Number(form.amount)
  if (
    !Number.isFinite(amount) ||
    amount < plan.amountMin ||
    amount > plan.amountMax ||
    amount % plan.amountStep !== 0
  ) {
    form.amount = defaultAmountFor(plan)
  }
  const legalPeriod = plan.periodOptions.some(
    (option) =>
      option.coveragePeriod === Number(form.coveragePeriod) &&
      option.paymentPeriod === Number(form.paymentPeriod)
  )
  if (!legalPeriod) {
    const first = plan.periodOptions[0] || { coveragePeriod: 1, paymentPeriod: 1 }
    form.coveragePeriod = first.coveragePeriod
    form.paymentPeriod = first.paymentPeriod
  }
}

function factorDisplay(multiplier) {
  return plainNumber(multiplier, 6)
}

function planSummaryText(plan) {
  return `${plan.name} · 费率 ${plan.rate} · 等待期 ${plan.waitDays} 天 · 免赔额 ${money(plan.deductible)} 元`
}

function renderPlanCard(plan, isSavings, selected, onSelect) {
  const card = h('div', {
    class: `plan-card${selected ? ' selected' : ''}`,
    dataset: { plan: plan.id },
    attrs: { role: 'button', tabindex: '0', 'aria-pressed': selected ? 'true' : 'false' },
    on: {
      click: onSelect,
      keydown: (event) => {
        if (event.key === 'Enter' || event.key === ' ') {
          event.preventDefault()
          onSelect()
        }
      },
    },
  })
  card.append(
    h(
      'div',
      { class: 'plan-card-head' },
      h('b', { text: plan.name }),
      h(
        'span',
        { class: 'badge-row' },
        selected ? badge('当前选择', 'success') : null,
        badge(plan.id, 'neutral')
      )
    ),
    h(
      'div',
      { class: 'kv-grid' },
      h('div', {}, h('span', { text: isSavings ? '年利率' : '基础费率' }), h('span', { text: String(plan.rate) })),
      h('div', {}, h('span', { text: '等待期' }), h('span', { text: `${plan.waitDays} 天` })),
      h('div', {}, h('span', { text: '免赔额' }), h('span', { text: `¥ ${money(plan.deductible)}` })),
      h(
        'div',
        {},
        h('span', { text: '投保金额' }),
        h('span', { text: `${money(plan.amountMin, 0)}–${money(plan.amountMax, 0)}` })
      ),
      h('div', {}, h('span', { text: '金额步长' }), h('span', { text: `${money(plan.amountStep, 0)} 元` })),
      h('div', {}, h('span', { text: '投保年龄' }), h('span', { text: `${plan.ageMin}–${plan.ageMax} 岁` })),
      h(
        'div',
        {},
        h('span', { text: '职业等级' }),
        h('span', { text: `≤ ${plan.occupationMax} 类` })
      ),
      h(
        'div',
        {},
        h('span', { text: '高危上限' }),
        h(
          'span',
          {
            text:
              plan.highRiskOccupation != null
                ? `${plan.highRiskOccupation} 类及以上 ${money(plan.highRiskAmountCap, 0)} 元`
                : '无',
          }
        )
      )
    ),
    h(
      'div',
      { class: 'field-hint' },
      `期间组合：${plan.periodOptions
        .map((option) => `保 ${option.coveragePeriod} 年 / 缴 ${option.paymentPeriod} 年`)
        .join('、')}`
    ),
    h(
      'ul',
      { class: 'coverage-list' },
      ...plan.coverages.map((coverage) =>
        h(
          'li',
          {},
          h('span', { text: coverage.name }),
          h('span', { text: `${percent(coverage.benefitRatio, 0)} · ${coverage.description}` })
        )
      )
    )
  )
  return card
}

export function mount(root, app) {
  const state = ensureState(app)
  let disposed = false
  let products = []
  let product = null
  let plans = []
  let selectedPlan = null
  let quoteResult = null
  let quoteError = ''
  let loading = false
  let revision = 0
  let submitting = false

  const productSwitch = h('div', { class: 'product-switch panel', id: 'q-products' })
  const hero = h('div', { class: 'panel hero', id: 'q-hero' })
  const compare = h('div', { class: 'plan-grid', id: 'q-compare' })
  const fields = h('div', { class: 'form-grid', id: 'q-fields' })
  const errorBox = h('div', { class: 'error-box', id: 'q-error', hidden: true })
  const underwritingSlot = h('div', { id: 'q-underwriting-slot' })
  const priceLabel = h('div', { class: 'price-label', id: 'q-price-label', text: '预计年交保费' })
  const premiumValue = h('span', { id: 'q-premium', text: '…' })
  const maturityValue = h('strong', { id: 'q-maturity', text: '—' })
  const factorValue = h('strong', { id: 'q-total-factor', text: '—' })
  const summaryLines = h('div', { class: 'summary-lines', id: 'q-summary-lines' })
  const submitBtn = h('button', {
    type: 'button',
    class: 'primary',
    id: 'q-submit',
    disabled: true,
    text: '提交投保单',
  })
  const steps = h('div', { class: 'steps-wrap', id: 'q-steps' })
  const resultPanel = h('div', { class: 'panel result-panel', id: 'q-result' })

  const formPanel = h(
    'form',
    { class: 'panel', id: 'q-form', novalidate: true },
    h(
      'div',
      { class: 'section-head' },
      h(
        'div',
        {},
        h('h2', { class: 'section-title', text: '试算因子' }),
        h('p', {
          class: 'section-sub',
          text: '填写投保年龄、性别、职业等级、社保状态、保障/缴费期间与保额，实时查看四步试算拆解。',
        })
      )
    ),
    fields,
    errorBox
  )

  const summaryPanel = h(
    'div',
    { class: 'panel quote-summary', id: 'q-summary' },
    underwritingSlot,
    h('div', { class: 'price-block' }, priceLabel, h('div', { class: 'price-value' }, premiumValue, h('small', { text: '元 / 年' }))),
    h(
      'div',
      { class: 'summary-metrics' },
      h('div', { class: 'metric-tile' }, h('span', { text: '满期给付' }), maturityValue),
      h('div', { class: 'metric-tile' }, h('span', { text: '总因子' }), factorValue)
    ),
    summaryLines,
    submitBtn,
    h('div', {
      class: 'field-hint',
      text: '提交投保单时固化锁价快照，并自动携带幂等请求号防止重复下单。',
    })
  )

  const stepsPanel = h(
    'div',
    { class: 'panel' },
    h(
      'div',
      { class: 'section-head' },
      h(
        'div',
        {},
        h('h2', { class: 'section-title', text: '四步试算拆解' }),
        h('p', { class: 'section-sub', text: '策略路由 → 参数预处理 → 系数预处理 → 保费 / 给付计算' })
      )
    ),
    steps
  )

  mountDom(
    root,
    productSwitch,
    h(
      'div',
      { class: 'quote-grid' },
      h(
        'div',
        { class: 'quote-main' },
        hero,
        h(
          'div',
          { class: 'panel' },
          h(
            'div',
            { class: 'section-head' },
            h(
              'div',
              {},
              h('h2', { class: 'section-title', text: '多方案对比' }),
              h('p', {
                class: 'section-sub',
                text: '点击保障方案切换档位；费率、等待期、免赔额、责任与因子表均来自服务端目录。',
              })
            )
          ),
          compare
        ),
        formPanel
      ),
      h('aside', { class: 'quote-side' }, summaryPanel, stepsPanel)
    ),
    resultPanel
  )

  // --- Data loading -------------------------------------------------------

  async function loadProducts() {
    loading = true
    try {
      products = await app.client.listProducts()
      if (!products.length) throw new Error('暂无上架产品。')
      if (!products.some((item) => item.id === state.productId)) {
        state.productId = products[0].id
        state.planId = null
      }
      renderProductSwitch()
      await loadProduct(state.productId, { resetForm: false, initial: true })
    } catch (err) {
      showFatal(err)
    } finally {
      loading = false
    }
  }

  async function loadProduct(productId, options = {}) {
    if (disposed) return
    const previousPlanId = state.planId
    state.productId = productId
    product = await app.client.getProduct(productId)
    plans = product.plans || []
    if (!plans.length) throw new Error('该产品暂无可售保障方案')
    if (options.resetForm) {
      state.planId = null
    } else if (!plans.some((plan) => plan.id === state.planId)) {
      state.planId = plans[0].id
    }
    selectedPlan = plans.find((plan) => plan.id === state.planId) || plans[0]
    state.planId = selectedPlan.id
    if (options.resetForm || !state.form) {
      applyDefaults(state, selectedPlan)
    } else if (!previousPlanId || !plans.some((plan) => plan.id === previousPlanId)) {
      sanitizeForm(state, selectedPlan)
    } else {
      sanitizeForm(state, selectedPlan)
    }
    app.persistSession()
    renderProductSwitch()
    renderHero()
    renderPlans()
    renderForm()
    renderUnderwritingBanner()
    await refreshQuote()
  }

  async function selectProduct(productId) {
    if (productId === state.productId) return
    state.productId = productId
    state.planId = null
    state.underwriting = null
    app.persistSession()
    try {
      await loadProduct(productId, { resetForm: true })
    } catch (err) {
      showFatal(err)
    }
  }

  async function selectPlan(planId) {
    if (!plans.some((plan) => plan.id === planId)) return
    state.planId = planId
    selectedPlan = plans.find((plan) => plan.id === planId)
    sanitizeForm(state, selectedPlan)
    app.persistSession()
    renderPlans()
    renderForm()
    await refreshQuote()
  }

  // --- Rendering ----------------------------------------------------------

  function renderProductSwitch() {
    clear(productSwitch)
    for (const item of products) {
      const meta = KIND_META[item.kind]
      const button = h(
        'button',
        {
          type: 'button',
          class: `product-tab${item.id === state.productId ? ' selected' : ''}`,
          dataset: { product: item.id },
          attrs: { 'aria-pressed': item.id === state.productId ? 'true' : 'false' },
          on: { click: () => selectProduct(item.id) },
        },
        h('small', { text: `${meta ? meta.label : item.kind} · ${item.kind}` }),
        h('b', { text: item.name })
      )
      productSwitch.append(button)
    }
  }

  function renderHero() {
    if (!product) return
    const meta = KIND_META[product.kind] || {}
    clear(hero)
    const img = h('img', { src: './bay.svg', alt: '' })
    const content = h(
      'div',
      { class: 'hero-content' },
      h(
        'div',
        { class: 'badge-row' },
        badge(meta.label || product.kind, 'info'),
        badge(product.category || meta.category || '', 'neutral'),
        badge(`核保规则包 ${product.underwritingPack || product.id}`, 'neutral')
      ),
      h('h1', { text: product.name }),
      h('p', { text: meta.intro || '原创虚构演示保险产品。' }),
      h('p', {
        class: 'field-hint',
        text: `产品标识 ${product.id} · 当前提供 ${plans.length} 个启用保障方案`,
      })
    )
    hero.append(img, content)
  }

  function renderPlans() {
    clear(compare)
    const isSavings = product?.category === 'SAVINGS'
    for (const plan of plans) {
      compare.append(
        renderPlanCard(plan, isSavings, plan.id === state.planId, () => selectPlan(plan.id))
      )
    }
  }

  function coverageOptionsFor(plan, coveragePeriod) {
    const options = [
      ...new Set(
        plan.periodOptions
          .filter((option) => option.coveragePeriod === Number(coveragePeriod))
          .map((option) => option.paymentPeriod)
      ),
    ].sort((a, b) => a - b)
    return options
  }

  function coverageValues(plan) {
    return [...new Set(plan.periodOptions.map((option) => option.coveragePeriod))].sort(
      (a, b) => a - b
    )
  }

  function renderForm() {
    if (!selectedPlan || !product) return
    clear(fields)
    const plan = selectedPlan
    const form = state.form
    const isSavings = product.category === 'SAVINGS'
    const amountLabel = isSavings ? '年缴金额（元）' : '保障额度（元）'
    const amountHintParts = [
      `范围 ${money(plan.amountMin, 0)}–${money(plan.amountMax, 0)} 元，步长 ${money(plan.amountStep, 0)} 元`,
    ]
    if (plan.highRiskOccupation != null) {
      amountHintParts.push(
        `${plan.highRiskOccupation} 类及以上职业保额上限 ${money(plan.highRiskAmountCap, 0)} 元`
      )
    }

    const ageInput = h('input', {
      id: 'q-age',
      type: 'number',
      attrs: { min: plan.ageMin, max: plan.ageMax, step: '1', inputmode: 'numeric' },
    })
    ageInput.value = form.age
    ageInput.addEventListener('input', () => {
      form.age = ageInput.value === '' ? '' : Number(ageInput.value)
      app.persistSession()
      refreshQuote()
    })

    const genderSelect = h('select', { id: 'q-gender' })
    genderSelect.append(
      h('option', { value: 'MALE', text: '男（MALE）' }),
      h('option', { value: 'FEMALE', text: '女（FEMALE）' })
    )
    genderSelect.value = form.gender
    genderSelect.addEventListener('change', () => {
      form.gender = genderSelect.value
      app.persistSession()
      refreshQuote()
    })

    const occSelect = h('select', { id: 'q-occupation' })
    for (const value of [1, 2, 3, 4]) {
      occSelect.append(h('option', { value: String(value), text: `${value} 类职业` }))
    }
    occSelect.value = String(form.occupationClass)
    occSelect.addEventListener('change', () => {
      form.occupationClass = Number(occSelect.value)
      app.persistSession()
      refreshQuote()
    })

    const socialSelect = h('select', { id: 'q-social' })
    socialSelect.append(
      h('option', { value: 'true', text: '有社保' }),
      h('option', { value: 'false', text: '无社保' })
    )
    socialSelect.value = String(Boolean(form.socialInsurance))
    socialSelect.addEventListener('change', () => {
      form.socialInsurance = socialSelect.value === 'true'
      app.persistSession()
      refreshQuote()
    })

    const coverageSelect = h('select', { id: 'q-coverage' })
    for (const value of coverageValues(plan)) {
      coverageSelect.append(h('option', { value: String(value), text: `保障 ${value} 年` }))
    }
    coverageSelect.value = String(form.coveragePeriod)

    const paymentSelect = h('select', { id: 'q-payment' })
    function fillPaymentOptions() {
      clear(paymentSelect)
      const options = coverageOptionsFor(plan, form.coveragePeriod)
      for (const value of options) {
        paymentSelect.append(h('option', { value: String(value), text: `缴费 ${value} 年` }))
      }
      if (!options.includes(Number(form.paymentPeriod))) {
        form.paymentPeriod = options[0]
      }
      paymentSelect.value = String(form.paymentPeriod)
    }
    fillPaymentOptions()
    coverageSelect.addEventListener('change', () => {
      form.coveragePeriod = Number(coverageSelect.value)
      fillPaymentOptions()
      app.persistSession()
      refreshQuote()
    })
    paymentSelect.addEventListener('change', () => {
      form.paymentPeriod = Number(paymentSelect.value)
      app.persistSession()
      refreshQuote()
    })

    const amountInput = h('input', {
      id: 'q-amount',
      type: 'number',
      attrs: {
        min: plan.amountMin,
        max: plan.amountMax,
        step: plan.amountStep,
        inputmode: 'numeric',
      },
    })
    amountInput.value = form.amount
    amountInput.addEventListener('input', () => {
      form.amount = amountInput.value === '' ? '' : Number(amountInput.value)
      app.persistSession()
      refreshQuote()
    })

    fields.append(
      h(
        'label',
        { class: 'field-block' },
        h('span', { class: 'field-label', text: '投保年龄（周岁）' }),
        ageInput,
        h('span', {
          class: 'field-hint',
          text: `本方案允许 ${plan.ageMin}–${plan.ageMax} 岁`,
        })
      ),
      h(
        'label',
        { class: 'field-block' },
        h('span', { class: 'field-label', text: '性别' }),
        genderSelect,
        h('span', { class: 'field-hint', text: '因子维度 GENDER' })
      ),
      h(
        'label',
        { class: 'field-block' },
        h('span', { class: 'field-label', text: '职业等级' }),
        occSelect,
        h('span', {
          class: 'field-hint',
          text: `本方案职业等级上限 ${plan.occupationMax} 类${plan.highRiskOccupation != null ? `，${plan.highRiskOccupation} 类及以上受保额上限约束` : ''}`,
        })
      ),
      h(
        'label',
        { class: 'field-block' },
        h('span', { class: 'field-label', text: '社保状态' }),
        socialSelect,
        h('span', { class: 'field-hint', text: '因子维度 SOCIAL_INSURANCE' })
      ),
      h(
        'label',
        { class: 'field-block' },
        h('span', { class: 'field-label', text: '保障期间（年）' }),
        coverageSelect,
        h('span', { class: 'field-hint', text: '因子维度 COVERAGE_PERIOD' })
      ),
      h(
        'label',
        { class: 'field-block' },
        h('span', { class: 'field-label', text: '缴费期间（年）' }),
        paymentSelect,
        h('span', { class: 'field-hint', text: '因子维度 PAYMENT_PERIOD' })
      ),
      h(
        'label',
        { class: 'field-block', attrs: { style: 'grid-column: 1 / -1' } },
        h('span', { class: 'field-label', text: amountLabel }),
        amountInput,
        h('span', { class: 'field-hint', text: amountHintParts.join('；') })
      )
    )
  }

  function renderUnderwritingBanner() {
    clear(underwritingSlot)
    const underwriting = state.underwriting
    if (!underwriting) return
    const decision = underwriting.decision || 'APPROVED'
    const meta = decisionMeta(decision)
    const toneClass =
      meta.tone === 'danger' ? ' danger' : meta.tone === 'warning' ? ' warn' : ''
    const banner = h(
      'div',
      { class: `underwriting-banner${toneClass}`, id: 'q-underwriting' },
      h(
        'div',
        { class: 'underwriting-banner-head' },
        h(
          'b',
          { text: `已带入核保结论 · ${underwriting.decisionLabel || meta.label || decision}` }
        ),
        h('button', {
          type: 'button',
          class: 'ghost',
          id: 'q-clear-underwriting',
          text: '清除',
          on: {
            click: () => {
              state.underwriting = null
              app.persistSession()
              renderUnderwritingBanner()
            },
          },
        })
      ),
      h('div', { class: 'mono', text: underwriting.underwritingId }),
      underwriting.summary ? h('div', { text: underwriting.summary }) : null,
      h('div', {
        class: 'field-hint',
        text:
          decision === 'MANUAL_REVIEW'
            ? '提交后将进入 UNDERWRITING_REVIEW，需运营人工审核通过后才能支付。'
            : decision === 'DECLINED'
              ? '拒保结论提交时会被 HTTP 422 拦截，不会创建投保单。'
              : '提交投保单时会自动校验产品、年龄、职业等级与有效期一致性。',
      })
    )
    underwritingSlot.append(banner)
  }

  function buildRequest() {
    const form = state.form
    return {
      product: state.productId,
      planId: state.planId,
      age: form.age === '' ? null : Number(form.age),
      gender: form.gender,
      occupationClass: Number(form.occupationClass),
      socialInsurance: Boolean(form.socialInsurance),
      coveragePeriod: Number(form.coveragePeriod),
      paymentPeriod: Number(form.paymentPeriod),
      amount: form.amount === '' ? null : Number(form.amount),
    }
  }

  async function refreshQuote() {
    if (!selectedPlan || !product) return
    const current = ++revision
    quoteError = ''
    loading = true
    updateSummary() // shows loading/disabled while the request is in flight
    try {
      const result = await app.client.quote(buildRequest())
      if (disposed || current !== revision) return
      quoteResult = result
      quoteError = ''
    } catch (err) {
      if (disposed || current !== revision) return
      quoteResult = null
      quoteError = errorText(err)
    } finally {
      if (current === revision) {
        loading = false
        if (!disposed) renderQuote()
      }
    }
  }

  function renderQuote() {
    updateSummary()
    if (errorBox) {
      errorBox.textContent = quoteError
      errorBox.hidden = !quoteError
    }
    renderSteps()
    renderResult()
  }

  function updateSummary() {
    if (!selectedPlan || !product) return
    const isSavings = product.category === 'SAVINGS'
    priceLabel.textContent = isSavings ? '年缴保费' : '预计年交保费'
    if (!quoteResult) {
      premiumValue.textContent = loading ? '…' : '—'
      maturityValue.textContent = '—'
      factorValue.textContent = '—'
      submitBtn.disabled = true
      clear(summaryLines)
      summaryLines.append(
        h('div', {}, h('span', { text: '当前方案：' }), h('b', { text: planSummaryText(selectedPlan) }))
      )
      return
    }
    premiumValue.textContent = money(quoteResult.premium)
    maturityValue.textContent = isSavings && quoteResult.maturity != null ? `¥ ${money(quoteResult.maturity)}` : '—'
    factorValue.textContent = factorDisplay(quoteResult.totalFactor)
    submitBtn.disabled = loading || !quoteResult || submitting
    submitBtn.textContent = submitting ? '提交中…' : '提交投保单'
    clear(summaryLines)
    summaryLines.append(
      h('div', {}, h('span', { text: '保障方案：' }), h('b', { text: `${quoteResult.planName}（${quoteResult.planId}）` })),
      h(
        'div',
        {},
        h('span', { text: '投保参数：' }),
        h(
          'b',
          {
            text: `${quoteResult.params.age} 岁 · ${quoteResult.params.gender === 'FEMALE' ? '女' : '男'} · ${quoteResult.params.occupationClass} 类 · ${
              quoteResult.params.socialInsurance ? '有社保' : '无社保'
            } · 保 ${quoteResult.params.coveragePeriod} 年 / 缴 ${quoteResult.params.paymentPeriod} 年 · ${money(quoteResult.params.amount, 0)} 元`,
          }
        )
      ),
      h(
        'div',
        {},
        h('span', { text: '责任摘要：' }),
        h('b', { text: quoteResult.coverages.map((coverage) => coverage.name).join('、') })
      )
    )
  }

  function renderSteps() {
    clear(steps)
    if (!quoteResult || !selectedPlan) {
      steps.append(
        h('div', {
          class: 'info-box',
          text: quoteError ? '试算参数校验未通过，请修正后重试。' : '计算中…',
        })
      )
      return
    }
    const meta = KIND_META[quoteResult.kind] || {}
    const params = quoteResult.params
    const plan = selectedPlan
    const strategyName =
      quoteResult.strategy === 'SAVINGS'
        ? 'SavingsPricingStrategy'
        : 'ProtectionPricingStrategy'
    const checks = [
      `方案 ${plan.id}（${plan.name}）启用状态合法`,
      `年龄 ${params.age} 岁在 ${plan.ageMin}–${plan.ageMax} 岁范围内`,
      `金额 ${money(params.amount, 0)} 元在 ${money(plan.amountMin, 0)}–${money(plan.amountMax, 0)} 元范围内，且为 ${money(plan.amountStep, 0)} 元整数倍`,
      `职业等级 ${params.occupationClass} 类不超过方案上限 ${plan.occupationMax} 类${
        plan.highRiskOccupation != null
          ? `；${plan.highRiskOccupation} 类及以上保额上限 ${money(plan.highRiskAmountCap, 0)} 元校验通过`
          : ''
      }`,
      `社保状态：${params.socialInsurance ? '有社保' : '无社保'}；性别：${params.gender}`,
      `保障期间 ${params.coveragePeriod} 年 / 缴费期间 ${params.paymentPeriod} 年为合法期间组合`,
    ]

    const step1 = h(
      'div',
      { class: 'step-card', dataset: { step: 'strategy' } },
      h('div', { class: 'step-title' }, h('span', { class: 'step-index', text: '1' }), '策略路由'),
      h(
        'div',
        { class: 'badge-row' },
        badge(strategyName, 'success'),
        badge(quoteResult.strategy, 'info'),
        badge(meta.label || quoteResult.kind, 'neutral'),
        badge(quoteResult.kind, 'neutral')
      ),
      h('p', {
        class: 'field-hint',
        text:
          quoteResult.strategy === 'SAVINGS'
            ? '理财储蓄类处理器：按保单年度循环计算交费、复利累计现金价值与满期给付。'
            : '保障类处理器：年交保费 = 保额 × 方案基础费率 × 累乘总因子。',
      })
    )

    const step2 = h(
      'div',
      { class: 'step-card', dataset: { step: 'params' } },
      h('div', { class: 'step-title' }, h('span', { class: 'step-index', text: '2' }), '参数预处理'),
      h(
        'ul',
        { class: 'check-list' },
        ...checks.map((item) =>
          h('li', {}, h('span', { class: 'tick', text: '✓' }), h('span', { text: item }))
        )
      )
    )

    const factorRows = quoteResult.factors.map(
      (factor) =>
        h(
          'tr',
          {},
          h('td', { text: factor.dimensionLabel }),
          h('td', { text: factor.displayValue }),
          h('td', { class: 'num', text: factorDisplay(factor.multiplier) })
        )
    )
    const step3 = h(
      'div',
      { class: 'step-card', dataset: { step: 'factors' } },
      h('div', { class: 'step-title' }, h('span', { class: 'step-index', text: '3' }), '系数预处理'),
      h(
        'div',
        { class: 'table-wrap' },
        h(
          'table',
          { class: 'data-table', id: 'q-factors' },
          h(
            'thead',
            {},
            h('tr', {}, h('th', { text: '因子维度' }), h('th', { text: '命中取值' }), h('th', { class: 'num', text: '乘数' }))
          ),
          h('tbody', {}, ...factorRows)
        )
      ),
      h('p', {
        class: 'field-hint',
        text: `六维因子累乘并保留 6 位小数（HALF_UP）→ 总因子 ${factorDisplay(quoteResult.totalFactor)}`,
      })
    )

    steps.append(step1, step2, step3)
  }

  function renderResult() {
    clear(resultPanel)
    if (!quoteResult) {
      resultPanel.append(
        h('div', {
          class: 'info-box',
          id: 'q-result-placeholder',
          text: '第 4 步 · 保费 / 给付计算：请先在左侧填写合法参数。',
        })
      )
      return
    }
    const result = quoteResult
    const isSavings = result.strategy === 'SAVINGS'
    const formula = isSavings
      ? `年缴保费 = 年缴金额 ${money(result.params.amount, 0)} × 总因子 ${factorDisplay(result.totalFactor)} = ${money(result.premium)} 元；按演示年利率 ${plainNumber(result.rate * 100, 4)}% 逐年复利累积 ${result.params.coveragePeriod} 年 → 满期给付 ${money(result.maturity)} 元。`
      : `年交保费 = 保额 ${money(result.params.amount, 0)} × 基础费率 ${result.rate} × 总因子 ${factorDisplay(result.totalFactor)} = ${money(result.premium)} 元。`

    const coverageTable = h(
      'div',
      { class: 'table-wrap' },
      h(
        'table',
        { class: 'data-table' },
        h(
          'thead',
          {},
          h(
            'tr',
            {},
            h('th', { text: '保障责任' }),
            h('th', { class: 'wrap', text: '说明' }),
            h('th', { class: 'num', text: '给付比例' }),
            h('th', { class: 'num', text: '分项保额 / 示例给付' }),
            h('th', { class: 'num', text: '等待期' }),
            h('th', { class: 'num', text: '免赔额' })
          )
        ),
        h(
          'tbody',
          {},
          ...result.coverages.map((coverage) =>
            h(
              'tr',
              {},
              h('td', { text: coverage.name }),
              h('td', { class: 'wrap', text: coverage.description }),
              h('td', { class: 'num', text: percent(coverage.benefitRatio, 0) }),
              h('td', { class: 'num', text: `¥ ${money(coverage.benefitAmount)}` }),
              h('td', { class: 'num', text: `${coverage.waitDays} 天` }),
              h('td', { class: 'num', text: `¥ ${money(coverage.deductible)}` })
            )
          )
        )
      )
    )

    const blocks = [
      h(
        'div',
        { class: 'section-head' },
        h(
          'div',
          {},
          h('h2', { class: 'section-title', text: '第 4 步 · 保费 / 给付计算' }),
          h('p', { class: 'section-sub', text: formula })
        ),
        h(
          'div',
          { class: 'badge-row' },
          badge(result.planName, 'neutral'),
          badge(isSavings ? '理财储蓄类' : '保障类', 'info')
        )
      )
    ]

    if (isSavings) {
      const scheduleRows = result.benefitSchedule.map(
        (row) =>
          h(
            'tr',
            {},
            h('td', { text: `第 ${row.year} 年` }),
            h('td', { class: 'num', text: `¥ ${money(row.premiumPaid)}` }),
            h('td', { class: 'num', text: `¥ ${money(row.accumulatedValue)}` }),
            h('td', { class: 'num', text: `¥ ${money(row.maturityBenefit)}` })
          )
      )
      blocks.push(
        h(
          'div',
          { class: 'result-block' },
          h('h4', { text: '年度给付计划（Benefit Schedule）' }),
          h(
            'div',
            { class: 'table-wrap' },
            h(
              'table',
              { class: 'data-table', id: 'q-schedule' },
              h(
                'thead',
                {},
                h(
                  'tr',
                  {},
                  h('th', { text: '保单年度' }),
                  h('th', { class: 'num', text: '当年交费' }),
                  h('th', { class: 'num', text: '累计现金价值' }),
                  h('th', { class: 'num', text: '满期给付' })
                )
              ),
              h('tbody', {}, ...scheduleRows)
            )
          )
        )
      )
    }

    blocks.push(
      h(
        'div',
        { class: 'result-block' },
        h('h4', { text: isSavings ? '保障责任与示例给付' : '分项保障责任摘要' }),
        coverageTable
      )
    )

    resultPanel.append(...blocks)
  }

  function showFatal(err) {
    quoteError = errorText(err)
    quoteResult = null
    errorBox.textContent = quoteError
    errorBox.hidden = false
    updateSummary()
    submitBtn.disabled = true
  }

  // --- Actions ------------------------------------------------------------

  submitBtn.addEventListener('click', async () => {
    if (submitting || !quoteResult) return
    submitting = true
    updateSummary()
    const body = {
      ...buildRequest(),
    }
    if (state.underwriting?.underwritingId) {
      body.underwritingId = state.underwriting.underwritingId
    }
    try {
      const order = await app.submitOrder(body)
      state.underwriting = null
      app.persistSession()
      toast(`投保单已提交：${order.title}（${order.state}）`, 'success')
      await app.navigate('orders', { highlightOrderId: order.id, noEvent: false })
    } catch (err) {
      quoteError = errorText(err)
      errorBox.textContent = quoteError
      errorBox.hidden = false
      toast(quoteError, 'error')
    } finally {
      submitting = false
      if (!disposed) updateSummary()
    }
  })

  loadProducts()

  return {
    unmount() {
      disposed = true
      revision += 1
    },
  }
}
