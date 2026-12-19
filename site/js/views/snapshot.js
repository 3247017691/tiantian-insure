import {
  h,
  money,
  percent,
  plainNumber,
  formatTime,
  badge,
  STATE_LABELS,
  statusTone,
} from '../ui.js'
import { DECISION_LABELS, KIND_META } from '../engine/catalog-data.js'

function kv(label, value) {
  return h('div', {}, h('span', { text: label }), h('span', { class: 'break', text: value }))
}

function grid(pairs) {
  return h(
    'div',
    { class: 'kv-grid' },
    ...pairs.filter(Boolean).map(([label, value]) => kv(label, value))
  )
}

function section(title, ...children) {
  return h(
    'div',
    { class: 'snapshot-section' },
    h('h4', { text: title }),
    ...children
  )
}

export function factorLabelOf(factor) {
  return factor
    ? `${factor.dimensionLabel || factor.dimension}（${factor.displayValue || factor.value}）× ${plainNumber(factor.multiplier, 6)}`
    : '—'
}

export function renderSnapshot(snapshot) {
  const body = h('div', { class: 'snapshot-body' })
  if (!snapshot) {
    body.append(h('div', { class: 'field-hint', text: '无锁价快照。' }))
    return body
  }
  const product = snapshot.product || {}
  const plan = snapshot.plan || {}
  const params = snapshot.params || {}
  const kindLabel = KIND_META[product.kind]?.label || product.kind || '—'

  body.append(
    h(
      'div',
      { class: 'snapshot-meta' },
      h('span', { text: `快照版本 v${snapshot.version ?? 1}` }),
      h('span', { text: `固化时间 ${formatTime(snapshot.capturedAt)}` }),
      h('span', { text: '提交时刻锁定，后续改价、改因子或下架均不影响本单据' })
    )
  )

  body.append(
    section(
      '产品与保障方案',
      grid([
        ['产品', `${product.name || '—'}（${product.id || '—'}）`],
        ['险种分类', `${kindLabel} · ${product.kind || '—'} / ${product.category || '—'}`],
        ['方案', `${plan.name || '—'}（${plan.id || '—'}）`],
        ['试算策略', `${plan.strategy || '—'}`],
        ['费率 / 年利率', String(plan.rate ?? '—')],
        ['等待期 / 免赔额', `${plan.waitDays ?? '—'} 天 / ¥ ${money(plan.deductible)}`]
      ])
    )
  )

  body.append(
    section(
      '投保参数',
      grid([
        ['年龄 / 性别', `${params.age ?? '—'} 岁 / ${params.gender === 'FEMALE' ? '女' : '男'}`],
        ['职业等级 / 社保', `${params.occupationClass ?? '—'} 类 / ${params.socialInsurance ? '有社保' : '无社保'}`],
        ['保障期间 / 缴费期间', `${params.coveragePeriod ?? '—'} 年 / ${params.paymentPeriod ?? '—'} 年`],
        ['金额', `¥ ${money(params.amount)}`]
      ])
    )
  )

  const factorRows = (snapshot.factors || []).map(
    (factor) =>
      h(
        'tr',
        {},
        h('td', { text: factor.dimensionLabel || factor.dimension }),
        h('td', { text: factor.displayValue || factor.value }),
        h('td', { class: 'num', text: plainNumber(factor.multiplier, 6) })
      )
  )
  body.append(
    section(
      '因子明细',
      h(
        'div',
        { class: 'table-wrap' },
        h(
          'table',
          { class: 'data-table' },
          h(
            'thead',
            {},
            h('tr', {}, h('th', { text: '维度' }), h('th', { text: '取值' }), h('th', { class: 'num', text: '乘数' }))
          ),
          h('tbody', {}, ...factorRows)
        )
      ),
      h('div', {
        class: 'field-hint',
        text: `总因子 ${plainNumber(snapshot.totalFactor, 6)} · 锁定保费 ¥ ${money(snapshot.premium)}${
          snapshot.maturity != null ? ` · 满期给付 ¥ ${money(snapshot.maturity)}` : ''
        }`,
      })
    )
  )

  const coverageRows = (snapshot.coverages || []).map(
    (coverage) =>
      h(
        'tr',
        {},
        h('td', { text: coverage.name }),
        h('td', { class: 'num', text: percent(coverage.benefitRatio, 0) }),
        h('td', { class: 'num', text: `¥ ${money(coverage.benefitAmount)}` }),
        h('td', { class: 'num', text: `${coverage.waitDays} 天` }),
        h('td', { class: 'num', text: `¥ ${money(coverage.deductible)}` })
      )
  )
  const coveragesSection = section(
    '保障责任摘要',
    h(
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
            h('th', { text: '责任' }),
            h('th', { class: 'num', text: '给付比例' }),
            h('th', { class: 'num', text: '分项保额 / 给付' }),
            h('th', { class: 'num', text: '等待期' }),
            h('th', { class: 'num', text: '免赔额' })
          )
        ),
        h('tbody', {}, ...coverageRows)
      )
    )
  )
  body.append(coveragesSection)

  if (snapshot.benefitSchedule?.length) {
    const scheduleRows = snapshot.benefitSchedule.map(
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
    body.append(
      section(
        '年度给付计划',
        h(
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

  const uw = snapshot.underwriting
  if (uw) {
    const decision = uw.decision || ''
    body.append(
      section(
        '核保结论引用',
        h(
          'div',
          { class: 'badge-row' },
          badge(
            `${DECISION_LABELS[decision] || decision} · ${decision}`,
            decision === 'DECLINED'
              ? 'danger'
              : decision === 'MANUAL_REVIEW'
                ? 'review'
                : 'success'
          ),
          h('span', { class: 'mono break', text: uw.underwritingId || '' })
        ),
        grid([
          ['核保结论', `${DECISION_LABELS[decision] || decision}（${decision}）`],
          ['结论说明', uw.summary || '—'],
          ['命中规则', (uw.matchedRules || []).join('、') || '—'],
          ['阳性禁忌疾病', uw.diseases?.length ? uw.diseases.join('、') : '无'],
          ['年龄 / 职业 / 住院史', `${uw.age} 岁 / ${uw.occupationClass} 类 / ${uw.admitted ? '有住院史' : '无住院史'}`],
          ['有效期至', formatTime(uw.expiresAt)]
        ])
      )
    )
  } else {
    body.append(
      section('核保结论引用', h('div', { class: 'field-hint', text: '未携带核保结论（快速建单路径，无核保引用）。' }))
    )
  }
  return body
}

export function snapshotSummary(snapshot) {
  if (!snapshot) return '无快照'
  const plan = snapshot.plan || {}
  const params = snapshot.params || {}
  const uw = snapshot.underwriting
  return `${plan.name || plan.id || '方案'} · ${params.age ?? '—'} 岁 · ${params.occupationClass ?? '—'} 类 · ¥${money(
    snapshot.premium
  )}${uw ? ` · 核保 ${DECISION_LABELS[uw.decision] || uw.decision}` : ''}`
}
