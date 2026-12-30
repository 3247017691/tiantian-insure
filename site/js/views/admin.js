import {
  h,
  mount as mountDom,
  clear,
  money,
  plainNumber,
  formatTime,
  badge,
  toast,
  errorText,
  statusTone,
  stateLabel,
} from '../ui.js'
import { OFFLINE_ADMIN_TOKEN } from '../engine/offline.js'
import { snapshotSummary } from './snapshot.js'
import { FACTOR_DIMENSIONS } from '../engine/catalog-data.js'

const clone = (value) => JSON.parse(JSON.stringify(value))

function sortPlans(plans) {
  return [...plans].sort((a, b) => {
    const orderDiff = (a.sortOrder ?? 0) - (b.sortOrder ?? 0)
    if (orderDiff !== 0) return orderDiff
    return String(a.id).localeCompare(String(b.id))
  })
}

export function mount(root, app) {
  let disposed = false
  let products = []
  let queueRows = []
  let queueLoaded = false
  let metricsRows = []
  let busyAction = false
  let metricsTimer = null
  let activeTab = 'catalog'

  if (!app.session.adminKnownPlans || typeof app.session.adminKnownPlans !== 'object') {
    app.session.adminKnownPlans = {}
  }
  if (!app.adminSelection) {
    app.adminSelection = { productId: 'harbor', planId: 'harbor-basic' }
  }

  const tokenInput = h('input', {
    id: 'admin-token',
    type: 'password',
    attrs: { autocomplete: 'off', placeholder: '输入 ADMIN_TOKEN 管理令牌' },
    value: app.session.adminToken || '',
  })
  const refreshAdminBtn = h('button', {
    type: 'button',
    class: 'ghost',
    id: 'admin-refresh',
    text: '刷新队列与指标',
  })
  const tokenHint = h('div', { class: 'field-hint', id: 'admin-token-hint' })
  const messageBox = h('div', {
    class: 'admin-message info',
    id: 'admin-message',
    attrs: { role: 'status', 'aria-live': 'polite' },
  })
  const productSelect = h('select', { id: 'admin-product' })
  const planSelect = h('select', { id: 'admin-plan' })
  const editorBox = h('div', { id: 'admin-plan-editor' })
  const queueBox = h('div', { class: 'queue-list', id: 'admin-queue' })
  const metricsBox = h('div', { id: 'admin-metrics' })
  const demoReviewBtn = h('button', {
    type: 'button',
    class: 'ghost',
    id: 'admin-demo-review',
    text: '生成演示待审单',
  })
  const reviewCountBadge = h('span', {
    class: 'badge badge-review',
    id: 'admin-review-count',
    text: '0',
    hidden: true,
  })

  const tabDefinitions = [
    { key: 'catalog', label: '产品与方案' },
    { key: 'review', label: '人工复核', extra: reviewCountBadge },
    { key: 'metrics', label: '访问趋势' },
  ]
  const tabBar = h('div', {
    class: 'subtabs',
    id: 'admin-tabs',
    attrs: { role: 'tablist', 'aria-label': '运营模块' },
  })
  const tabButtons = {}
  for (const def of tabDefinitions) {
    const btn = h(
      'button',
      {
        type: 'button',
        class: `subtab${def.key === activeTab ? ' active' : ''}`,
        dataset: { adminTab: def.key },
        attrs: {
          role: 'tab',
          'aria-selected': def.key === activeTab ? 'true' : 'false',
        },
        on: { click: () => setTab(def.key) },
      },
      def.label,
      def.extra || null
    )
    tabButtons[def.key] = btn
    tabBar.append(btn)
  }

  const catalogPanel = h(
    'div',
    { class: 'panel', id: 'admin-panel-catalog', attrs: { role: 'tabpanel' } },
    h(
      'div',
      { class: 'section-head' },
      h(
        'div',
        {},
        h('h2', { class: 'section-title', text: '产品与方案配置' }),
        h('p', {
          class: 'section-sub',
          text: '调整方案费率、试算系数、投保参数或上下架状态。',
        })
      )
    ),
    h(
      'div',
      { class: 'form-grid', style: 'margin-bottom:16px' },
      h(
        'label',
        { class: 'field-block' },
        h('span', { class: 'field-label', text: '产品' }),
        productSelect
      ),
      h(
        'label',
        { class: 'field-block' },
        h('span', { class: 'field-label', text: '保障方案' }),
        planSelect
      )
    ),
    editorBox
  )

  const reviewPanel = h(
    'div',
    { class: 'panel', id: 'admin-panel-review', attrs: { role: 'tabpanel' }, hidden: true },
    h(
      'div',
      { class: 'section-head' },
      h(
        'div',
        {},
        h('h2', { class: 'section-title', text: '人工复核队列' }),
        h('p', {
          class: 'section-sub',
          text: '处理待人工核保投保单：通过后开放支付，拒绝后自动关闭。',
        })
      ),
      h('div', { class: 'section-actions' }, app.live ? null : demoReviewBtn)
    ),
    queueBox
  )

  const metricsPanel = h(
    'div',
    { class: 'panel', id: 'admin-panel-metrics', attrs: { role: 'tabpanel' }, hidden: true },
    h(
      'div',
      { class: 'section-head' },
      h(
        'div',
        {},
        h('h2', { class: 'section-title', text: '访问趋势' }),
        h('p', {
          class: 'section-sub',
          text: '每日 PV / UV / DAU 汇总与明细。',
        })
      )
    ),
    metricsBox
  )

  function setTab(nextKey) {
    activeTab = ['catalog', 'review', 'metrics'].includes(nextKey) ? nextKey : 'catalog'
    for (const [key, btn] of Object.entries(tabButtons)) {
      const selected = key === activeTab
      btn.classList.toggle('active', selected)
      btn.setAttribute('aria-selected', selected ? 'true' : 'false')
    }
    catalogPanel.hidden = activeTab !== 'catalog'
    reviewPanel.hidden = activeTab !== 'review'
    metricsPanel.hidden = activeTab !== 'metrics'
  }

  mountDom(
    root,
    h(
      'div',
      { class: 'panel token-panel' },
      h(
        'div',
        { class: 'section-head', style: 'margin-bottom:8px' },
        h(
          'div',
          {},
          h('h2', { class: 'section-title', text: '运营管理' }),
          h('p', {
            class: 'section-sub',
            text: '配置产品费率、处理人工复核与查看访问趋势。',
          })
        )
      ),
      h(
        'div',
        { class: 'token-row' },
        h(
          'label',
          { class: 'field-block' },
          h('span', { class: 'field-label', text: '管理令牌' }),
          tokenInput
        ),
        refreshAdminBtn
      ),
      tokenHint,
      messageBox
    ),
    tabBar,
    catalogPanel,
    reviewPanel,
    metricsPanel
  )

  function setMessage(text, tone = 'info') {
    messageBox.textContent = text || ''
    messageBox.className = `admin-message ${tone}`
  }

  function knownMap() {
    return app.session.adminKnownPlans || (app.session.adminKnownPlans = {})
  }

  function rememberPlan(plan) {
    if (!plan || !plan.id || !plan.productId) return
    const map = knownMap()
    if (!map[plan.productId]) map[plan.productId] = {}
    map[plan.productId][plan.id] = clone(plan)
    app.persistSession()
  }

  function productPlans(productId = app.adminSelection.productId) {
    return sortPlans(Object.values(knownMap()[productId] || {}))
  }

  function currentPlan() {
    return (
      productPlans(app.adminSelection.productId).find(
        (plan) => plan.id === app.adminSelection.planId
      ) || null
    )
  }

  async function ensureProductPlans(productId) {
    if (typeof app.client.adminKnownPlans === 'function') {
      const all = await app.client.adminKnownPlans()
      for (const [pid, plans] of Object.entries(all || {})) {
        const map = knownMap()
        if (!map[pid]) map[pid] = {}
        for (const plan of plans || []) map[pid][plan.id] = clone(plan)
      }
      app.persistSession()
      return
    }
    try {
      const detail = await app.client.getProduct(productId)
      for (const plan of detail.plans || []) rememberPlan(plan)
    } catch {
      // Product may have no enabled plans; existing known plans stay selectable.
    }
  }

  function renderProductOptions() {
    clear(productSelect)
    for (const product of products) {
      productSelect.append(
        h('option', {
          value: product.id,
          text: `${product.name}（${product.id}）`,
        })
      )
    }
    productSelect.value = app.adminSelection.productId
  }

  function renderPlanOptions() {
    const plans = productPlans()
    if (!plans.some((plan) => plan.id === app.adminSelection.planId)) {
      app.adminSelection.planId = plans[0]?.id || null
    }
    clear(planSelect)
    for (const plan of plans) {
      planSelect.append(
        h('option', {
          value: plan.id,
          text: `${plan.name}（${plan.id}）${plan.enabled ? '' : ' · 已下架'}`,
        })
      )
    }
    if (app.adminSelection.planId) planSelect.value = app.adminSelection.planId
    planSelect.disabled = !plans.length
  }

  function renderTokenHint() {
    clear(tokenHint)
    if (app.live) {
      tokenHint.textContent = '请输入服务启动时配置的 ADMIN_TOKEN。'
    } else {
      tokenHint.append(
        document.createTextNode('演示令牌：'),
        h('code', { id: 'admin-token-hint-code', text: OFFLINE_ADMIN_TOKEN })
      )
    }
  }

  function renderEditor() {
    clear(editorBox)
    const plan = currentPlan()
    if (!plan) {
      editorBox.append(
        h('div', { class: 'info-box', text: '请选择产品或保障方案。' })
      )
      return
    }
    const summary = h(
      'div',
      { class: 'admin-plan-summary' },
      h(
        'div',
        { class: 'badge-row' },
        h('h4', { text: plan.name }),
        h('code', { text: plan.id }),
        badge(plan.enabled ? '在售' : '已下架', plan.enabled ? 'success' : 'muted'),
        badge(`产品 ${plan.productId}`, 'neutral')
      ),
      h(
        'div',
        { class: 'kv-grid' },
        h('div', {}, h('span', { text: '基础费率 / 年利率' }), h('span', { text: String(plan.rate) })),
        h('div', {}, h('span', { text: '等待期' }), h('span', { text: `${plan.waitDays} 天` })),
        h('div', {}, h('span', { text: '免赔额' }), h('span', { text: `¥ ${money(plan.deductible)}` })),
        h(
          'div',
          {},
          h('span', { text: '投保金额 / 步长' }),
          h('span', {
            text: `${money(plan.amountMin, 0)}–${money(plan.amountMax, 0)} / ${money(plan.amountStep, 0)}`,
          })
        ),
        h(
          'div',
          {},
          h('span', { text: '年龄 / 职业上限' }),
          h('span', { text: `${plan.ageMin}–${plan.ageMax} 岁 / ${plan.occupationMax} 类` })
        ),
        h(
          'div',
          {},
          h('span', { text: '高危职业上限' }),
          h('span', {
            text:
              plan.highRiskOccupation != null
                ? `${plan.highRiskOccupation} 类及以上 ${money(plan.highRiskAmountCap, 0)} 元`
                : '无',
          })
        ),
        h(
          'div',
          {},
          h('span', { text: '期间组合' }),
          h('span', {
            text: plan.periodOptions
              .map((option) => `保${option.coveragePeriod}/缴${option.paymentPeriod}`)
              .join('、'),
          })
        ),
        h(
          'div',
          {},
          h('span', { text: '责任 / 因子' }),
          h('span', { text: `${plan.coverages.length} 项 / ${plan.factors.length} 个` })
        )
      )
    )

    // Rate form
    const rateInput = h('input', {
      id: 'admin-rate',
      type: 'number',
      attrs: { step: '0.000001', min: '0.000001', max: '1', 'aria-label': '基础费率' },
    })
    rateInput.value = String(plan.rate)
    const rateForm = h(
      'form',
      { id: 'admin-rate-form', class: 'input-row', novalidate: true },
      rateInput,
      h('button', { type: 'submit', class: 'primary', id: 'admin-rate-save', text: '保存费率' })
    )
    rateForm.addEventListener('submit', async (event) => {
      event.preventDefault()
      if (busyAction) return
      const raw = rateInput.value
      const value = raw === '' ? null : Number(raw)
      await runAction(
        () => app.client.adminUpdateRate(plan.id, value, app.session.adminToken || ''),
        (updated) => {
          rememberPlan(updated)
          setMessage(
            `费率已保存为 ${updated.rate}；产品聚合缓存已失效，后续试算立即生效，旧单快照保持不变。`,
            'success'
          )
          renderPlanOptions()
          renderEditor()
        }
      )
    })

    // Factor form
    const dimSelect = h('select', { id: 'admin-factor-dim' })
    for (const dimension of FACTOR_DIMENSIONS) {
      dimSelect.append(
        h('option', {
          value: dimension.key,
          text: `${dimension.label}（${dimension.key}）`,
        })
      )
    }
    const valueSelect = h('select', { id: 'admin-factor-value' })
    const multInput = h('input', {
      id: 'admin-factor-mult',
      type: 'number',
      attrs: { step: '0.000001', min: '0.000001', 'aria-label': '因子乘数' },
    })
    function factorsForDim(dimension) {
      return (plan.factors || [])
        .filter((factor) => factor.dimension === dimension)
        .sort((a, b) => String(a.value).localeCompare(String(b.value)))
    }
    function fillFactorValues(preferValue = null) {
      const factors = factorsForDim(dimSelect.value)
      clear(valueSelect)
      for (const factor of factors) {
        valueSelect.append(
          h('option', {
            value: String(factor.value),
            text: `${factor.label || factor.value}（${factor.value}）`,
          })
        )
      }
      const chosen =
        factors.find((factor) => String(factor.value) === String(preferValue)) ||
        factors[0]
      if (chosen) {
        valueSelect.value = String(chosen.value)
        multInput.value = plainNumber(chosen.multiplier, 6)
      } else {
        multInput.value = ''
      }
    }
    dimSelect.addEventListener('change', () => fillFactorValues())
    valueSelect.addEventListener('change', () => {
      const chosen = factorsForDim(dimSelect.value).find(
        (factor) => String(factor.value) === valueSelect.value
      )
      if (chosen) multInput.value = plainNumber(chosen.multiplier, 6)
    })
    fillFactorValues()
    const factorForm = h(
      'form',
      { id: 'admin-factor-form', class: 'form-grid-3', novalidate: true },
      h(
        'label',
        { class: 'field-block' },
        h('span', { class: 'field-label', text: '因子维度' }),
        dimSelect
      ),
      h(
        'label',
        { class: 'field-block' },
        h('span', { class: 'field-label', text: '因子取值' }),
        valueSelect
      ),
      h(
        'label',
        { class: 'field-block' },
        h('span', { class: 'field-label', text: '乘数' }),
        multInput
      ),
      h(
        'div',
        { class: 'form-actions', style: 'grid-column: 1 / -1; margin-top: 0' },
        h('button', {
          type: 'submit',
          class: 'primary',
          id: 'admin-factor-save',
          text: '保存因子',
        })
      )
    )
    factorForm.addEventListener('submit', async (event) => {
      event.preventDefault()
      if (busyAction) return
      const raw = multInput.value
      const multiplier = raw === '' ? null : Number(raw)
      const dimension = dimSelect.value
      const value = valueSelect.value
      await runAction(
        () =>
          app.client.adminUpsertFactor(
            plan.id,
            dimension,
            value,
            multiplier,
            app.session.adminToken || ''
          ),
        (updated) => {
          rememberPlan(updated)
          setMessage(
            `试算因子 ${dimension}=${value} 已更新为 ×${plainNumber(multiplier, 6)}；产品聚合缓存已失效，后续试算立即生效，旧单快照保持不变。`,
            'success'
          )
          renderPlanOptions()
          renderEditor()
        }
      )
    })

    // Plan parameter edit form
    const planFields = [
      ['admin-plan-name', '方案名称', 'text', plan.name, 1],
      ['admin-plan-wait', '等待期（天）', 'number', plan.waitDays, 1],
      ['admin-plan-deductible', '免赔额（元）', 'number', plan.deductible, 1],
      ['admin-plan-amount-min', '金额下限', 'number', plan.amountMin, 1],
      ['admin-plan-amount-max', '金额上限', 'number', plan.amountMax, 1],
      ['admin-plan-amount-step', '金额步长', 'number', plan.amountStep, 1],
      ['admin-plan-age-min', '年龄下限', 'number', plan.ageMin, 1],
      ['admin-plan-age-max', '年龄上限', 'number', plan.ageMax, 1],
      ['admin-plan-occupation-max', '职业等级上限', 'number', plan.occupationMax, 1],
      [
        'admin-plan-high-risk-occ',
        '高危职业下限（可空）',
        'number',
        plan.highRiskOccupation ?? '',
        1,
      ],
      [
        'admin-plan-high-risk-cap',
        '高危保额上限（可空）',
        'number',
        plan.highRiskAmountCap ?? '',
        1,
      ],
    ]
    const planInputs = {}
    const planForm = h('form', {
      id: 'admin-plan-form',
      class: 'form-grid-3',
      novalidate: true,
    })
    for (const [id, labelText, type, value, span] of planFields) {
      const input = h('input', {
        id,
        type,
        attrs: type === 'number' ? { step: 'any' } : {},
      })
      input.value = String(value)
      planInputs[id] = input
      planForm.append(
        h(
          'label',
          {
            class: 'field-block',
            style: span ? `grid-column: span ${span}` : '',
          },
          h('span', { class: 'field-label', text: labelText }),
          input
        )
      )
    }
    planForm.addEventListener('submit', async (event) => {
      event.preventDefault()
      if (busyAction) return
      const body = {
        name: planInputs['admin-plan-name'].value.trim(),
        waitDays: Number(planInputs['admin-plan-wait'].value),
        deductible: Number(planInputs['admin-plan-deductible'].value),
        amountMin: Number(planInputs['admin-plan-amount-min'].value),
        amountMax: Number(planInputs['admin-plan-amount-max'].value),
        amountStep: Number(planInputs['admin-plan-amount-step'].value),
        ageMin: Number(planInputs['admin-plan-age-min'].value),
        ageMax: Number(planInputs['admin-plan-age-max'].value),
        occupationMax: Number(planInputs['admin-plan-occupation-max'].value),
      }
      const hrOcc = planInputs['admin-plan-high-risk-occ'].value
      const hrCap = planInputs['admin-plan-high-risk-cap'].value
      if (hrOcc !== '' && hrCap !== '') {
        body.highRiskOccupation = Number(hrOcc)
        body.highRiskAmountCap = Number(hrCap)
      }
      await runAction(
        () => app.client.adminUpdatePlan(plan.id, body, app.session.adminToken || ''),
        (updated) => {
          rememberPlan(updated)
          setMessage(
            '方案参数已保存；产品聚合缓存已失效，后续试算立即生效，旧单快照保持不变。',
            'success'
          )
          renderPlanOptions()
          renderEditor()
        }
      )
    })

    const toggleBtn = h('button', {
      type: 'button',
      class: plan.enabled ? 'warn-btn' : 'primary',
      id: 'admin-toggle-enabled',
      text: plan.enabled ? '下架方案' : '启用方案',
    })
    toggleBtn.addEventListener('click', async () => {
      if (busyAction) return
      const next = !plan.enabled
      await runAction(
        () => app.client.adminSetPlanEnabled(plan.id, next, app.session.adminToken || ''),
        (updated) => {
          rememberPlan(updated)
          setMessage(
            updated.enabled
              ? `方案 ${updated.id} 已启用；后续试算与产品详情立即生效。`
              : `方案 ${updated.id} 已下架；后续试算将不可选该方案，已提交投保单的锁价快照不受影响。`,
            'success'
          )
          renderPlanOptions()
          renderEditor()
        }
      )
    })

    editorBox.append(
      summary,
      h(
        'div',
        { class: 'admin-form-section' },
        h('h4', { text: '基础费率 / 年利率' }),
        rateForm
      ),
      h(
        'div',
        { class: 'admin-form-section' },
        h('h4', { text: '试算系数' }),
        factorForm
      ),
      h(
        'div',
        { class: 'admin-form-section' },
        h('h4', { text: '方案参数与上下架' }),
        planForm,
        h(
          'div',
          { class: 'form-actions' },
          h('button', {
            type: 'submit',
            class: 'primary',
            id: 'admin-plan-save',
            text: '保存方案参数',
          }),
          toggleBtn
        )
      )
    )
    const planSaveBtn = editorBox.querySelector('#admin-plan-save')
    if (planSaveBtn) {
      planSaveBtn.addEventListener('click', (event) => {
        event.preventDefault()
        planForm.requestSubmit()
      })
    }
  }

  async function runAction(action, onSuccess) {
    if (busyAction) return
    busyAction = true
    try {
      const result = await action()
      if (onSuccess) onSuccess(result)
      return result
    } catch (err) {
      const message = errorText(err)
      setMessage(message, 'error')
      toast(message, 'error')
      return null
    } finally {
      busyAction = false
    }
  }

  function renderQueuePlaceholder(text) {
    clear(queueBox)
    queueBox.append(h('div', { class: 'info-box', text }))
  }

  function renderQueue() {
    clear(queueBox)
    reviewCountBadge.textContent = String(queueRows.length)
    reviewCountBadge.hidden = queueRows.length === 0
    if (!app.session.adminToken) {
      queueBox.append(
        h('div', {
          class: 'info-box',
          text: '输入管理令牌并点击「刷新队列与指标」加载待人工核保队列。',
        })
      )
      return
    }
    if (!queueRows.length) {
      queueBox.append(
        h(
          'div',
          { class: 'empty-state' },
          h('b', { text: '当前没有待人工核保的投保单' }),
          h('span', {
            text: '触发人工复核结论的投保单将在此处等待审核。',
          })
        )
      )
      return
    }
    for (const order of queueRows) {
      const snapshot = order.snapshot || {}
      const uw = snapshot.underwriting
      const approveBtn = h('button', {
        type: 'button',
        class: 'primary',
        dataset: { testid: 'approve-order', orderId: order.id },
        text: '审核通过',
      })
      const rejectBtn = h('button', {
        type: 'button',
        class: 'danger-btn',
        dataset: { testid: 'reject-order', orderId: order.id },
        text: '审核拒绝',
      })
      approveBtn.addEventListener('click', async () => {
        if (busyAction) return
        approveBtn.disabled = true
        rejectBtn.disabled = true
        await runAction(
          () =>
            app.client.adminApproveOrder(order.id, app.session.adminToken || ''),
          (updated) => {
            setMessage(
              `已审核通过：投保单 ${updated.id.slice(-6)} 已流转为 PENDING，并重置支付过期窗口 ${formatTime(updated.expires)}。`,
              'success'
            )
            toast(`人工复核通过，投保单已转为 ${stateLabel('PENDING')}`, 'success')
            refreshQueue()
          }
        )
      })
      rejectBtn.addEventListener('click', async () => {
        if (busyAction) return
        approveBtn.disabled = true
        rejectBtn.disabled = true
        await runAction(
          () => app.client.adminRejectOrder(order.id, app.session.adminToken || ''),
          (updated) => {
            setMessage(
              `已审核拒绝：投保单 ${updated.id.slice(-6)} 已关单为 CLOSED。`,
              'success'
            )
            toast('人工复核拒绝，投保单已关单', 'success')
            refreshQueue()
          }
        )
      })
      const row = h(
        'div',
        { class: 'review-row', dataset: { orderId: order.id } },
        h(
          'div',
          { class: 'review-row-head' },
          h(
            'div',
            { class: 'badge-row' },
            h('b', { text: order.title }),
            badge(stateLabel(order.state), statusTone(order.state)),
            h('span', { class: 'order-price', text: `¥ ${money(order.premium)}` })
          ),
          h('span', { class: 'field-hint', text: formatTime(snapshot.capturedAt || order.expires) })
        ),
        h('p', {
          class: 'break',
          text: `投保单号 ${order.id} · 快照摘要：${snapshotSummary(snapshot)}`,
        }),
        h('p', {
          class: 'break',
          text: uw
            ? `核保结论：${uw.decision} · ${uw.summary || ''} · 命中规则 ${(uw.matchedRules || []).join('、') || '—'}`
            : '核保结论：无引用',
        }),
        h('p', {
          class: 'break',
          text: `参数：${snapshot.params?.age ?? '—'} 岁 · ${snapshot.params?.occupationClass ?? '—'} 类职业 · ${snapshot.params?.socialInsurance ? '有社保' : '无社保'} · 保 ${snapshot.params?.coveragePeriod ?? '—'} 年 / 缴 ${snapshot.params?.paymentPeriod ?? '—'} 年 · ${money(snapshot.params?.amount)} 元`,
        }),
        h('div', { class: 'review-row-actions' }, approveBtn, rejectBtn)
      )
      queueBox.append(row)
    }
  }

  async function refreshQueue() {
    if (disposed) return
    const token = app.session.adminToken || ''
    if (!token) {
      queueRows = []
      queueLoaded = false
      renderQueue()
      return
    }
    try {
      const rows = await app.client.adminListOrders('UNDERWRITING_REVIEW', token)
      if (disposed) return
      queueRows = Array.isArray(rows) ? rows : []
      queueLoaded = true
      renderQueue()
    } catch (err) {
      if (disposed) return
      queueRows = []
      clear(queueBox)
      queueBox.append(
        h('div', { class: 'error-box', text: `读取人工复核队列失败：${errorText(err)}` })
      )
      setMessage(errorText(err), 'error')
    }
  }

  function trendChart(rows) {
    const ordered = [...rows].sort((a, b) => String(a.day_key).localeCompare(String(b.day_key)))
    const max = Math.max(
      1,
      ...ordered.flatMap((row) => [Number(row.pv) || 0, Number(row.uv) || 0, Number(row.dau) || 0])
    )
    const chart = h('div', {
      class: 'trend-chart',
      dataset: { testid: 'trend-chart' },
      attrs: { role: 'img', 'aria-label': 'PV UV DAU 日趋势图' },
    })
    for (const row of ordered) {
      const bar = (value, cls, label) => {
        const height = Math.max(3, Math.round((Number(value) / max) * 100))
        return h('div', {
          class: `trend-bar ${cls}`,
          style: `height:${height}%`,
          attrs: { title: `${row.day_key} ${label} = ${value}` },
        })
      }
      chart.append(
        h(
          'div',
          { class: 'trend-day', dataset: { day: row.day_key } },
          h(
            'div',
            { class: 'trend-bars' },
            bar(row.pv, '', 'PV'),
            bar(row.uv, 'uv', 'UV'),
            bar(row.dau, 'dau', 'DAU')
          ),
          h('small', { text: String(row.day_key).slice(5) })
        )
      )
    }
    return chart
  }

  function renderMetrics() {
    clear(metricsBox)
    if (!metricsRows.length) {
      metricsBox.append(
        h('div', {
          class: 'info-box',
          text: '暂无日汇总数据；访问事件会按分钟预统计，稍后点击「刷新队列与指标」查看。',
        })
      )
      return
    }
    const latest = [...metricsRows].sort((a, b) =>
      String(b.day_key).localeCompare(String(a.day_key))
    )[0]
    const summary = h(
      'div',
      { class: 'metrics-summary', id: 'admin-metrics-summary' },
      h(
        'div',
        { class: 'metric-big' },
        h('span', { text: `最新一日 ${latest.day_key}` }),
        h('strong', { text: String(latest.pv ?? 0) }),
        h('small', { text: 'PV 浏览量' })
      ),
      h(
        'div',
        { class: 'metric-big' },
        h('span', { text: 'UV 访客数' }),
        h('strong', { text: String(latest.uv ?? 0) }),
        h('small', { text: '独立访客' })
      ),
      h(
        'div',
        { class: 'metric-big' },
        h('span', { text: 'DAU 活跃会员' }),
        h('strong', { text: String(latest.dau ?? 0) }),
        h('small', { text: '活跃会员数' })
      )
    )
    const tableRows = [...metricsRows]
      .sort((a, b) => String(b.day_key).localeCompare(String(a.day_key)))
      .map(
        (row) =>
          h(
            'tr',
            { dataset: { day: row.day_key } },
            h('td', { text: row.day_key }),
            h('td', { class: 'num', text: String(row.pv ?? 0) }),
            h('td', { class: 'num', text: String(row.uv ?? 0) }),
            h('td', { class: 'num', text: String(row.dau ?? 0) })
          )
      )
    metricsBox.append(
      summary,
      h(
        'div',
        { class: 'trend-wrap' },
        h(
          'div',
          { class: 'trend-legend' },
          h('span', {}, h('i', { class: 'legend-dot' }), 'PV 浏览量'),
          h('span', {}, h('i', { class: 'legend-dot uv' }), 'UV 访客数'),
          h('span', {}, h('i', { class: 'legend-dot dau' }), 'DAU 活跃会员')
        ),
        trendChart(metricsRows),
        h(
          'div',
          { class: 'table-wrap', tabindex: '0', role: 'region', 'aria-label': '日汇总指标明细表' },
          h(
            'table',
            { class: 'data-table', id: 'admin-metrics-table' },
            h(
              'thead',
              {},
              h(
                'tr',
                {},
                h('th', { text: '日期' }),
                h('th', { class: 'num', text: 'PV 浏览量' }),
                h('th', { class: 'num', text: 'UV 访客数' }),
                h('th', { class: 'num', text: 'DAU 活跃会员' })
              )
            ),
            h('tbody', {}, ...tableRows)
          )
        )
      )
    )
  }

  async function loadMetrics() {
    if (disposed) return
    try {
      const rows = await app.client.metrics()
      if (disposed) return
      metricsRows = Array.isArray(rows) ? rows : []
      renderMetrics()
    } catch (err) {
      if (disposed) return
      clear(metricsBox)
      metricsBox.append(
        h('div', { class: 'error-box', text: `读取指标失败：${errorText(err)}` })
      )
    }
  }

  async function refreshAdminData() {
    const token = app.session.adminToken || ''
    if (!token) {
      setMessage('请输入 ADMIN_TOKEN 管理令牌。', 'error')
      renderQueue()
      await loadMetrics()
      return
    }
    await Promise.all([refreshQueue(), loadMetrics()])
    if (!disposed) {
      if (messageBox.className.includes('error')) {
        // Keep API error visible for 403/400 responses.
      } else {
        setMessage('已刷新人工复核队列与 PV/UV/DAU 日趋势。', 'info')
      }
    }
  }

  tokenInput.addEventListener('input', () => {
    app.session.adminToken = tokenInput.value
    app.persistSession()
  })
  tokenInput.addEventListener('keydown', (event) => {
    if (event.key === 'Enter') {
      event.preventDefault()
      refreshAdminData()
    }
  })
  refreshAdminBtn.addEventListener('click', () => refreshAdminData())

  productSelect.addEventListener('change', async () => {
    app.adminSelection.productId = productSelect.value
    try {
      await ensureProductPlans(app.adminSelection.productId)
    } catch (err) {
      setMessage(errorText(err), 'error')
    }
    app.adminSelection.planId = productPlans(app.adminSelection.productId)[0]?.id || null
    renderPlanOptions()
    renderEditor()
  })

  planSelect.addEventListener('change', () => {
    app.adminSelection.planId = planSelect.value
    renderEditor()
  })

  demoReviewBtn.addEventListener('click', async () => {
    if (typeof app.client.adminCreateDemoReviewOrder !== 'function') return
    if (busyAction) return
    busyAction = true
    try {
      const created = await app.client.adminCreateDemoReviewOrder(
        app.session.adminToken || ''
      )
      setMessage(
        `已生成演示待审投保单 ${created.id.slice(-6)}（${created.title} · ${created.state}）。`,
        'success'
      )
      await refreshQueue()
    } catch (err) {
      setMessage(errorText(err), 'error')
      toast(errorText(err), 'error')
    } finally {
      busyAction = false
    }
  })

  async function init() {
    renderTokenHint()
    renderQueuePlaceholder('正在加载产品目录…')
    try {
      products = await app.client.listProducts()
      if (!products.some((product) => product.id === app.adminSelection.productId)) {
        app.adminSelection.productId = products[0]?.id || 'harbor'
      }
      renderProductOptions()
      await ensureProductPlans(app.adminSelection.productId)
      renderPlanOptions()
      renderEditor()
      if (app.session.adminToken) refreshQueue()
      else renderQueue()
      await loadMetrics()
    } catch (err) {
      setMessage(errorText(err), 'error')
      renderQueuePlaceholder(`加载失败：${errorText(err)}`)
    }
    if (!disposed) {
      metricsTimer = setInterval(() => loadMetrics(), 4000)
    }
  }

  init()

  return {
    unmount() {
      disposed = true
      if (metricsTimer) clearInterval(metricsTimer)
    },
  }
}
