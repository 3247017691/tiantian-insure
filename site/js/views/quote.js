import {
  h,
  mount as mountDom,
  clear,
  money,
  plainNumber,
  percent,
  toast,
  errorText,
  badge,
  decisionMeta,
} from '../ui.js'
import { KIND_META } from '../engine/catalog-data.js'
import { mountAssistant } from './advisor.js'

const PRODUCT_ART = {
  harbor: './bay.svg',
  peak: './peak.svg',
  grove: './grove.svg',
  breeze: './breeze.svg',
  tide: './tide.svg',
  pine: './pine.svg',
}

const PRODUCT_PILL_LABELS = {
  harbor: '医疗 · 晴湾',
  peak: '重疾 · 峰岚',
  grove: '寿险 · 青林',
  breeze: '意外 · 微风',
  tide: '储蓄 · 潮汐',
  pine: '养老 · 松年',
}

const DEFAULT_AMOUNTS = {
  harbor: 300000,
  peak: 300000,
  grove: 500000,
  breeze: 200000,
  tide: 10000,
  pine: 10000,
}

const STEP_LABELS = [
  { num: 1, label: '选择保障方案' },
  { num: 2, label: '试算保费' },
  { num: 3, label: '核保与投保' },
]

export function defaultQuoteState() {
  return {
    step: 1,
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
  if (![1, 2, 3].includes(Number(state.step))) state.step = 1
  else state.step = Number(state.step)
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

function renderPlanOption(plan, isSavings, selected, onSelect) {
  const rateText = isSavings
    ? `年利率 ${plainNumber(plan.rate * 100, 2)}%`
    : `基础费率 ${plan.rate}`
  const factsText = `${rateText} · 等待期 ${plan.waitDays} 天 · 免赔额 ¥ ${money(plan.deductible, 0)} · ${
    isSavings ? '年缴' : '保额'
  } ${money(plan.amountMin, 0)}–${money(plan.amountMax, 0)}\u00a0元`

  const option = h(
    'div',
    {
      class: `plan-option${selected ? ' selected' : ''}`,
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
    },
    h(
      'div',
      { class: 'plan-option-head' },
      h(
        'span',
        { class: 'plan-option-title' },
        h('span', { class: 'plan-radio', attrs: { 'aria-hidden': 'true' } }),
        h('b', { text: plan.name })
      ),
      selected ? badge('当前选择', 'success') : null
    ),
    h('div', { class: 'plan-facts', text: factsText }),
    h(
      'ul',
      { class: 'rows' },
      ...plan.coverages.map((coverage) =>
        h(
          'li',
          {},
          h('span', { text: coverage.name }),
          h('span', { text: percent(coverage.benefitRatio, 0) })
        )
      )
    )
  )
  return option
}

export function mount(root, app) {
  let state = ensureState(app)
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
  let assistantHandle = null

  // --- Root split layout: Left main card + Right persistent XiaoBao -------
  const productPills = h('div', { class: 'product-pills', id: 'q-products' })
  const hero = h('div', { class: 'card-hero', id: 'q-hero' })

  const stepper = h('div', {
    class: 'card-stepper',
    id: 'q-stepper',
    attrs: { role: 'navigation', 'aria-label': '投保步骤' },
  })
  const stepButtons = STEP_LABELS.map((info) => {
    const btn = h(
      'button',
      {
        type: 'button',
        class: 'step-tab',
        dataset: { stepBtn: String(info.num) },
        on: { click: () => setStep(info.num) },
      },
      h('span', { class: 'step-dot', text: String(info.num) }),
      h('span', { text: info.label })
    )
    stepper.append(btn)
    return btn
  })

  // --- Step 1: Select plan ------------------------------------------------
  const compare = h('div', { class: 'plan-list', id: 'q-compare' })
  const step1Info = h('div', { class: 'card-step-footer-info' })
  const next1Btn = h('button', {
    type: 'button',
    class: 'primary',
    id: 'q-next-1',
    text: '下一步：试算保费 →',
    on: { click: () => setStep(2) },
  })
  const step1Pane = h(
    'div',
    { class: 'step-pane', id: 'q-step-1' },
    compare,
    h('div', { class: 'card-step-footer' }, step1Info, next1Btn)
  )

  // --- Step 2: Calculate premium (high-freq visible, rest collapsible) ----
  const primaryFields = h('div', { class: 'form-grid', id: 'q-fields' })
  const moreFields = h('div', { class: 'form-grid-3 inline-more-body', id: 'q-more-fields' })
  const moreSummary = h('span', { id: 'q-more-summary', text: '更多试算因子' })
  const moreDetails = h(
    'details',
    { class: 'inline-more', id: 'q-more-factors' },
    h('summary', {}, moreSummary),
    moreFields
  )
  const errorBox = h('div', { class: 'error-box', id: 'q-error', hidden: true })
  const step2Pane = h(
    'form',
    { class: 'step-pane', id: 'q-step-2', novalidate: true },
    primaryFields,
    moreDetails,
    errorBox
  )
  step2Pane.addEventListener('submit', (event) => {
    event.preventDefault()
    if (!loading && quoteResult) setStep(3)
  })

  // --- Step 3: Underwriting & Confirm -------------------------------------
  const underwritingSlot = h('div', { id: 'q-underwriting-slot' })
  const confirmBox = h('div', { id: 'q-confirm-box' })
  const step3Pane = h(
    'div',
    { class: 'step-pane', id: 'q-step-3' },
    underwritingSlot,
    confirmBox
  )

  // --- Shared V1-style bottom price bar + collapsible breakdown -----------
  const priceLabel = h('span', { class: 'price-label', id: 'q-price-label', text: '预计年交保费' })
  const premiumValue = h('span', { id: 'q-premium', text: '…' })
  const maturityValue = h('strong', { id: 'q-maturity', text: '—' })
  const maturityWrap = h('span', { id: 'q-maturity-wrap', hidden: true }, '满期给付 ¥ ', maturityValue)
  const factorValue = h('strong', { id: 'q-total-factor', text: '—' })

  const prev2Btn = h('button', {
    type: 'button',
    class: 'ghost',
    id: 'q-prev-2',
    text: '← 上一步',
    on: { click: () => setStep(1) },
  })
  const next2Btn = h('button', {
    type: 'button',
    class: 'primary',
    id: 'q-next-2',
    disabled: true,
    text: '下一步：核保与投保 →',
    on: { click: () => setStep(3) },
  })
  const prev3Btn = h('button', {
    type: 'button',
    class: 'ghost',
    id: 'q-prev-3',
    text: '← 修改参数',
    on: { click: () => setStep(2) },
  })
  const submitBtn = h('button', {
    type: 'button',
    class: 'primary',
    id: 'q-submit',
    disabled: true,
    text: '提交投保单',
  })

  const step2Actions = h('div', { class: 'price-actions', id: 'q-actions-2' }, prev2Btn, next2Btn)
  const step3Actions = h('div', { class: 'price-actions', id: 'q-actions-3' }, prev3Btn, submitBtn)

  const steps = h('div', { class: 'steps-wrap', id: 'q-steps' })
  const resultPanel = h('div', { class: 'result-panel', id: 'q-result' })
  const breakdownDetails = h(
    'details',
    { class: 'calc-details', id: 'q-breakdown-details' },
    h('summary', { text: '查看试算过程' }),
    h('div', { class: 'calc-details-body' }, steps, resultPanel)
  )

  const priceFooter = h(
    'div',
    { class: 'card-price-footer', id: 'q-price-footer' },
    h(
      'div',
      { class: 'card-price-bar' },
      h(
        'div',
        { class: 'price-display' },
        priceLabel,
        h('div', { class: 'price-value' }, h('small', { text: '¥' }), premiumValue),
        h('div', { class: 'price-meta' }, maturityWrap, h('span', {}, '系数 ', factorValue))
      ),
      step2Actions,
      step3Actions
    ),
    breakdownDetails
  )

  const mainCard = h(
    'div',
    { class: 'main-card' },
    hero,
    stepper,
    h('div', { class: 'card-body' }, step1Pane, step2Pane, step3Pane, priceFooter)
  )

  const aside = h('aside', { class: 'workbench-aside', id: 'q-aside' })
  const split = h(
    'div',
    { class: 'workbench-split', id: 'q-split' },
    h('div', { class: 'workbench-main' }, productPills, mainCard),
    aside
  )

  mountDom(root, split)

  // Mount persistent XiaoBao assistant on the right column.
  const initialExpanded = Boolean(app.expandAdvisorOnLoad)
  app.expandAdvisorOnLoad = false
  assistantHandle = mountAssistant(aside, app, {
    initialExpanded,
    onToggleExpand: (isExpanded) => {
      split.classList.toggle('assistant-expanded', isExpanded)
    },
  })

  // --- Step control -------------------------------------------------------

  function setStep(nextStep) {
    const target = [1, 2, 3].includes(Number(nextStep)) ? Number(nextStep) : 1
    state.step = target
    app.persistSession()
    syncStepVisibility()
    if (target === 3) renderConfirmBox()
  }

  function syncStepVisibility() {
    const current = state.step
    stepButtons.forEach((btn, idx) => {
      const num = idx + 1
      btn.classList.toggle('active', num === current)
      btn.classList.toggle('done', num < current)
      if (num === current) btn.setAttribute('aria-current', 'step')
      else btn.removeAttribute('aria-current')
    })
    step1Pane.hidden = current !== 1
    step2Pane.hidden = current !== 2
    step3Pane.hidden = current !== 3
    priceFooter.hidden = current === 1
    step2Actions.hidden = current !== 2
    step3Actions.hidden = current !== 3
  }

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
      renderProductPills()
      await loadProduct(state.productId, { resetForm: false })
    } catch (err) {
      showFatal(err)
    } finally {
      loading = false
    }
  }

  async function loadProduct(productId, options = {}) {
    if (disposed) return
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
    } else {
      sanitizeForm(state, selectedPlan)
    }
    app.persistSession()
    renderProductPills()
    renderHero()
    renderPlans()
    renderStep1Footer()
    renderForm()
    renderUnderwritingBanner()
    syncStepVisibility()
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
    renderStep1Footer()
    renderForm()
    await refreshQuote()
  }

  // --- Rendering ----------------------------------------------------------

  function renderProductPills() {
    clear(productPills)
    for (const item of products) {
      const btn = h('button', {
        type: 'button',
        class: `product-pill${item.id === state.productId ? ' selected' : ''}`,
        dataset: { product: item.id },
        attrs: { 'aria-pressed': item.id === state.productId ? 'true' : 'false' },
        text: PRODUCT_PILL_LABELS[item.id] || item.name,
        on: { click: () => selectProduct(item.id) },
      })
      productPills.append(btn)
    }
  }

  function renderHero() {
    if (!product) return
    const meta = KIND_META[product.kind] || {}
    clear(hero)
    hero.append(
      h('img', { src: PRODUCT_ART[product.id] || './bay.svg', alt: '' }),
      h(
        'div',
        { class: 'card-hero-copy' },
        h('span', { class: 'card-hero-eyebrow', text: meta.label || '保障计划' }),
        h('h1', { text: product.name }),
        h('p', { text: meta.intro || '根据年龄、期间与保额灵活定制保障。' })
      )
    )
  }

  function renderPlans() {
    clear(compare)
    const isSavings = product?.category === 'SAVINGS'
    for (const plan of plans) {
      compare.append(
        renderPlanOption(plan, isSavings, plan.id === state.planId, () => selectPlan(plan.id))
      )
    }
  }

  function renderStep1Footer() {
    clear(step1Info)
    if (!product || !selectedPlan) return
    step1Info.append(
      document.createTextNode('已选：'),
      h('b', { text: `${product.name} · ${selectedPlan.name}` })
    )
  }

  function updateMoreSummary() {
    const f = state.form
    const g = f.gender === 'FEMALE' ? '女' : '男'
    const s = f.socialInsurance ? '有社保' : '无社保'
    moreSummary.textContent = `更多试算因子（${g} · ${f.occupationClass} 类职业 · ${s}）`
  }

  function coverageOptionsFor(plan, coveragePeriod) {
    return [
      ...new Set(
        plan.periodOptions
          .filter((option) => option.coveragePeriod === Number(coveragePeriod))
          .map((option) => option.paymentPeriod)
      ),
    ].sort((a, b) => a - b)
  }

  function coverageValues(plan) {
    return [...new Set(plan.periodOptions.map((option) => option.coveragePeriod))].sort(
      (a, b) => a - b
    )
  }

  function renderForm() {
    if (!selectedPlan || !product) return
    clear(primaryFields)
    clear(moreFields)
    const plan = selectedPlan
    const form = state.form
    const isSavings = product.category === 'SAVINGS'
    const amountLabel = isSavings ? '年缴金额' : '保障额度'
    const amountHintParts = [`${money(plan.amountMin, 0)}–${money(plan.amountMax, 0)} 元`]
    if (plan.highRiskOccupation != null) {
      amountHintParts.push(
        `${plan.highRiskOccupation} 类及以上上限 ${money(plan.highRiskAmountCap, 0)} 元`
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

    primaryFields.append(
      h(
        'label',
        { class: 'field-block' },
        h('span', { class: 'field-label', text: '投保年龄' }),
        h('div', { class: 'input-with-unit' }, ageInput, h('span', { class: 'input-unit', text: '岁' })),
        h('span', { class: 'field-hint', text: `支持 ${plan.ageMin}–${plan.ageMax} 岁` })
      ),
      h(
        'label',
        { class: 'field-block' },
        h('span', { class: 'field-label', text: amountLabel }),
        h('div', { class: 'input-with-unit' }, amountInput, h('span', { class: 'input-unit', text: '元' })),
        h('span', { class: 'field-hint', text: amountHintParts.join(' · ') })
      ),
      h(
        'label',
        { class: 'field-block' },
        h('span', { class: 'field-label', text: '保障期间' }),
        coverageSelect
      ),
      h(
        'label',
        { class: 'field-block' },
        h('span', { class: 'field-label', text: '缴费期间' }),
        paymentSelect
      )
    )

    // Secondary factors inside quiet inline disclosure
    const genderSelect = h('select', { id: 'q-gender' })
    genderSelect.append(
      h('option', { value: 'MALE', text: '男' }),
      h('option', { value: 'FEMALE', text: '女' })
    )
    genderSelect.value = form.gender
    genderSelect.addEventListener('change', () => {
      form.gender = genderSelect.value
      updateMoreSummary()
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
      updateMoreSummary()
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
      updateMoreSummary()
      app.persistSession()
      refreshQuote()
    })

    moreFields.append(
      h(
        'label',
        { class: 'field-block' },
        h('span', { class: 'field-label', text: '性别' }),
        genderSelect
      ),
      h(
        'label',
        { class: 'field-block' },
        h('span', { class: 'field-label', text: '职业等级' }),
        occSelect,
        h('span', { class: 'field-hint', text: `最高支持 ${plan.occupationMax} 类` })
      ),
      h(
        'label',
        { class: 'field-block' },
        h('span', { class: 'field-label', text: '社保状态' }),
        socialSelect
      )
    )
    updateMoreSummary()
  }

  function renderUnderwritingBanner() {
    clear(underwritingSlot)
    const underwriting = state.underwriting
    if (!underwriting) {
      underwritingSlot.append(
        h(
          'div',
          { class: 'underwriting-prompt' },
          h('p', { text: '不确定健康状况能否承保？可在右侧小保完成核保后一键带入。' }),
          h('button', {
            type: 'button',
            class: 'ghost',
            id: 'q-go-underwrite',
            text: '在右侧小保核保 →',
            on: { click: () => app.startUnderwriting(product?.name || '') },
          })
        )
      )
      return
    }
    const decision = underwriting.decision || 'APPROVED'
    const meta = decisionMeta(decision)
    underwritingSlot.append(
      h(
        'div',
        { class: `underwriting-banner${meta.bannerClass}`, id: 'q-underwriting' },
        h(
          'div',
          { class: 'underwriting-banner-head' },
          h(
            'div',
            { class: 'badge-row' },
            badge(underwriting.decisionLabel || meta.label || decision, meta.tone),
            h('b', { text: '已带入核保结论' })
          ),
          h('button', {
            type: 'button',
            class: 'topbar-btn',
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
              ? '提交后将进入人工复核，审核通过后开放支付。'
              : decision === 'DECLINED'
                ? '当前核保未通过，暂不可提交投保。'
                : '提交时将自动核验核保结论与投保信息一致性。',
        })
      )
    )
  }

  function renderConfirmBox() {
    clear(confirmBox)
    if (!product || !selectedPlan) return
    const form = state.form
    const isSavings = product.category === 'SAVINGS'
    const pairs = [
      ['产品', product.name],
      ['保障方案', selectedPlan.name],
      [
        '被保人',
        `${form.age} 岁 · ${form.gender === 'FEMALE' ? '女' : '男'} · ${form.occupationClass} 类 · ${
          form.socialInsurance ? '有社保' : '无社保'
        }`,
      ],
      ['保障 / 缴费', `保 ${form.coveragePeriod} 年 / 缴 ${form.paymentPeriod} 年`],
      [isSavings ? '年缴金额' : '保障额度', `¥ ${money(form.amount, 0)}`],
      ['等待期 / 免赔额', `${selectedPlan.waitDays} 天 / ¥ ${money(selectedPlan.deductible, 0)}`],
    ]
    confirmBox.append(
      h(
        'dl',
        { class: 'rows' },
        ...pairs.map(([label, value]) =>
          h('div', {}, h('dt', { text: label }), h('dd', { text: value }))
        )
      )
    )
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
    updateSummary()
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
    errorBox.textContent = quoteError
    errorBox.hidden = !quoteError
    renderSteps()
    renderResult()
    renderConfirmBox()
  }

  function updateSummary() {
    if (!selectedPlan || !product) return
    const isSavings = product.category === 'SAVINGS'
    priceLabel.textContent = isSavings ? '年缴保费' : '预计年交保费'
    if (!quoteResult) {
      premiumValue.textContent = loading ? '…' : '—'
      maturityValue.textContent = '—'
      maturityWrap.hidden = true
      factorValue.textContent = '—'
      next2Btn.disabled = true
      submitBtn.disabled = true
      return
    }
    premiumValue.textContent = money(quoteResult.premium)
    const showMaturity = isSavings && quoteResult.maturity != null
    maturityWrap.hidden = !showMaturity
    maturityValue.textContent = showMaturity ? money(quoteResult.maturity) : '—'
    factorValue.textContent = factorDisplay(quoteResult.totalFactor)
    next2Btn.disabled = loading || !quoteResult
    submitBtn.disabled = loading || !quoteResult || submitting
    submitBtn.textContent = submitting ? '提交中…' : '提交投保单'
  }

  function renderSteps() {
    clear(steps)
    if (!quoteResult || !selectedPlan) {
      steps.append(
        h('div', {
          class: 'info-box',
          text: quoteError ? '请先修正参数后查看试算过程。' : '计算中…',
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
      `方案 ${plan.name}（${plan.id}）在售`,
      `年龄 ${params.age} 岁（范围 ${plan.ageMin}–${plan.ageMax} 岁）`,
      `金额 ${money(params.amount, 0)} 元（步长 ${money(plan.amountStep, 0)} 元）`,
      `职业 ${params.occupationClass} 类（上限 ${plan.occupationMax} 类）`,
      `保障 ${params.coveragePeriod} 年 / 缴费 ${params.paymentPeriod} 年`,
    ]

    steps.append(
      h(
        'div',
        { class: 'step-card', dataset: { step: 'strategy' } },
        h('div', { class: 'step-title' }, h('span', { class: 'step-index', text: '1' }), '策略路由'),
        h(
          'div',
          { class: 'badge-row' },
          badge(strategyName, 'success'),
          badge(quoteResult.strategy, 'info'),
          badge(meta.label || quoteResult.kind, 'neutral')
        )
      ),
      h(
        'div',
        { class: 'step-card', dataset: { step: 'params' } },
        h('div', { class: 'step-title' }, h('span', { class: 'step-index', text: '2' }), '参数校验'),
        h(
          'ul',
          { class: 'check-list' },
          ...checks.map((item) =>
            h('li', {}, h('span', { class: 'tick', text: '✓' }), h('span', { text: item }))
          )
        )
      ),
      h(
        'div',
        { class: 'step-card', dataset: { step: 'factors' } },
        h('div', { class: 'step-title' }, h('span', { class: 'step-index', text: '3' }), '试算因子明细'),
        h(
          'div',
          { class: 'table-wrap', tabindex: '0', role: 'region', 'aria-label': '试算因子明细表' },
          h(
            'table',
            { class: 'data-table', id: 'q-factors' },
            h(
              'thead',
              {},
              h('tr', {}, h('th', { text: '因子' }), h('th', { text: '取值' }), h('th', { class: 'num', text: '乘数' }))
            ),
            h(
              'tbody',
              {},
              ...quoteResult.factors.map((factor) =>
                h(
                  'tr',
                  {},
                  h('td', { text: factor.dimensionLabel }),
                  h('td', { text: factor.displayValue }),
                  h('td', { class: 'num', text: factorDisplay(factor.multiplier) })
                )
              )
            )
          )
        )
      )
    )
  }

  function renderResult() {
    clear(resultPanel)
    if (!quoteResult) {
      resultPanel.append(
        h('div', {
          class: 'info-box',
          id: 'q-result-placeholder',
          text: '请填写有效的参数后查看公式与保障责任明细。',
        })
      )
      return
    }
    const result = quoteResult
    const isSavings = result.strategy === 'SAVINGS'
    const formula = isSavings
      ? `年缴保费 = ${money(result.params.amount, 0)} × ${factorDisplay(result.totalFactor)} = ¥ ${money(result.premium)}；按年利率 ${plainNumber(result.rate * 100, 4)}% 复利累积 ${result.params.coveragePeriod} 年，满期给付 ¥ ${money(result.maturity)}。`
      : `年交保费 = ${money(result.params.amount, 0)} × ${result.rate} × ${factorDisplay(result.totalFactor)} = ¥ ${money(result.premium)}。`

    const blocks = [
      h(
        'div',
        { class: 'result-block' },
        h('h4', { text: '4. 保费与给付计算' }),
        h('p', { class: 'field-hint', text: formula })
      ),
    ]

    if (isSavings) {
      blocks.push(
        h(
          'div',
          { class: 'result-block' },
          h('h4', { text: '年度给付计划' }),
          h(
            'div',
            { class: 'table-wrap', tabindex: '0', role: 'region', 'aria-label': '给付计划表' },
            h(
              'table',
              { class: 'data-table', id: 'q-schedule' },
              h(
                'thead',
                {},
                h(
                  'tr',
                  {},
                  h('th', { text: '年度' }),
                  h('th', { class: 'num', text: '当年交费' }),
                  h('th', { class: 'num', text: '累计现金价值' }),
                  h('th', { class: 'num', text: '满期给付' })
                )
              ),
              h(
                'tbody',
                {},
                ...result.benefitSchedule.map((row) =>
                  h(
                    'tr',
                    {},
                    h('td', { text: `第 ${row.year} 年` }),
                    h('td', { class: 'num', text: `¥ ${money(row.premiumPaid)}` }),
                    h('td', { class: 'num', text: `¥ ${money(row.accumulatedValue)}` }),
                    h('td', { class: 'num', text: `¥ ${money(row.maturityBenefit)}` })
                  )
                )
              )
            )
          )
        )
      )
    }

    blocks.push(
      h(
        'div',
        { class: 'result-block' },
        h('h4', { text: '分项保障责任' }),
        h(
          'div',
          { class: 'table-wrap', tabindex: '0', role: 'region', 'aria-label': '保障责任明细表' },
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
                h('th', { class: 'num', text: '分项保额' }),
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
  }

  // --- Actions ------------------------------------------------------------

  submitBtn.addEventListener('click', async () => {
    if (submitting || !quoteResult) return
    submitting = true
    updateSummary()
    const body = { ...buildRequest() }
    if (state.underwriting?.underwritingId) {
      body.underwritingId = state.underwriting.underwritingId
    }
    try {
      const order = await app.submitOrder(body)
      state.underwriting = null
      state.step = 1
      app.persistSession()
      toast(`投保单已提交：${order.title}`, 'success')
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

  // Allow right-hand XiaoBao assistant to sync the left card in place.
  app.quoteSync = async () => {
    if (disposed) return
    state = ensureState(app)
    const targetProduct = state.productId || 'harbor'
    await loadProduct(targetProduct, { resetForm: false })
  }

  loadProducts()

  return {
    unmount() {
      disposed = true
      revision += 1
      app.quoteSync = null
      if (assistantHandle && typeof assistantHandle.unmount === 'function') {
        assistantHandle.unmount()
      }
      assistantHandle = null
    },
  }
}
