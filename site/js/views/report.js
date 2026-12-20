import {
  h,
  mount as mountDom,
  clear,
  badge,
  money,
  plainNumber,
  formatTime,
} from '../ui.js'

const METRICS = [
  { key: 'faithfulness', label: 'Faithfulness', cn: '忠实度' },
  { key: 'answer_relevancy', label: 'Answer Relevancy', cn: '答案相关性' },
  { key: 'context_precision', label: 'Context Precision', cn: '上下文精确率' },
  { key: 'context_recall', label: 'Context Recall', cn: '上下文召回率' },
]

const CONFIG_CLASS = {
  bm25: 'config-bm25',
  dense: 'config-dense',
  hybrid: 'config-hybrid',
}

const CONFIG_DOT_COLOR = {
  bm25: '#4e8f8a',
  dense: '#4a78b5',
  hybrid: '#d48b3a',
}

const CATEGORY_LABELS = {
  single_hop: '单跳事实',
  multi_hop: '多跳对比',
  exclusion_trap: '免责陷阱',
  unanswerable: '无法回答拒答',
  non_insurance: '非保险拦截',
}

const fmt3 = (value) =>
  value == null || !Number.isFinite(Number(value)) ? '—' : Number(value).toFixed(3)

const fmt1 = (value) =>
  value == null || !Number.isFinite(Number(value))
    ? '—'
    : Number(value).toLocaleString('zh-CN', {
        minimumFractionDigits: 1,
        maximumFractionDigits: 1,
      })

const fmtInt = (value) =>
  value == null || !Number.isFinite(Number(value))
    ? '—'
    : Number(value).toLocaleString('zh-CN')

function configLabel(config) {
  return config.label || config.backend || '配置'
}

async function fetchJson(relative) {
  try {
    const response = await fetch(new URL(relative, document.baseURI))
    if (!response.ok) return null
    return await response.json()
  } catch {
    return null
  }
}

function cellBar(value, className) {
  const percent = Math.max(0, Math.min(1, Number(value) || 0)) * 100
  return h(
    'div',
    { class: 'cell-bar-wrap' },
    h('span', { class: 'cell-bar-value', text: fmt3(value) }),
    h(
      'span',
      { class: 'cell-bar-track' },
      h('span', {
        class: `cell-bar-fill ${className}`,
        style: `width:${percent.toFixed(1)}%`,
      })
    )
  )
}

function renderMetricChart(configs, metricKeys, chartId) {
  const groups = metricKeys.map((metric) => {
    const group = h(
      'div',
      {
        class: 'metric-group',
        dataset: { metric: metric.key },
      },
      h(
        'div',
        { class: 'metric-group-title', text: `${metric.label}${metric.cn ? ` · ${metric.cn}` : ''}` }
      ),
      h(
        'div',
        { class: 'metric-bars' },
        ...configs.map((config) => {
          const value = Number(config.metrics?.[metric.key] || 0)
          const height = Math.max(2, Math.min(88, value * 88))
          const cls = CONFIG_CLASS[config.backend] || 'config-hybrid'
          return h(
            'div',
            {
              class: 'metric-bar-col',
              dataset: { config: config.backend, metric: metric.key, value: String(value) },
              attrs: {
                title: `${configLabel(config)} · ${metric.label} = ${fmt3(value)}`,
              },
            },
            h('span', { class: 'metric-bar-val', text: fmt3(value) }),
            h('span', {
              class: `metric-bar ${cls}`,
              style: `height:${height}%`,
            })
          )
        })
      )
    )
    return group
  })
  const legend = h(
    'div',
    { class: 'chart-legend' },
    ...configs.map((config) =>
      h(
        'span',
        {},
        h('i', {
          class: 'legend-dot',
          style: `background:${CONFIG_DOT_COLOR[config.backend] || '#4e8f8a'}`,
        }),
        configLabel(config)
      )
    )
  )
  return h(
    'div',
    { class: 'chart-card' },
    legend,
    h(
      'div',
      {
        class: 'metric-groups',
        id: chartId,
        dataset: {
          testid: chartId === 'report-metrics-chart' ? 'metrics-chart' : 'hit-chart',
        },
      },
      ...groups
    )
  )
}

function renderMetaTiles(data) {
  const dataset = data.dataset || {}
  const corpus = data.corpus || {}
  const budget = data.budget || {}
  const categories = dataset.categories || {}
  const categoryText = Object.entries(categories)
    .map(([key, count]) => `${CATEGORY_LABELS[key] || key} ${count}`)
    .join(' · ')
  const difficulty = dataset.difficulty || {}
  const difficultyText = Object.entries(difficulty)
    .map(([key, count]) => `${key} ${count}`)
    .join(' / ')
  const tiles = [
    ['评测集', `${dataset.count ?? '—'} 题`, categoryText || difficultyText || '50 题分级评测集'],
    ['语料规模', `${corpus.chunks ?? '—'} 切片`, `版本 ${corpus.version || '—'}`],
    ['生成 / 裁判模型', String(data.model || '—'), data.environment?.llm_model || '—'],
    ['RAGAS 配置', data.ragas?.enabled ? 'enabled' : 'disabled', `strictness=${data.ragas?.strictness ?? '—'} · max_contexts=${data.ragas?.max_contexts ?? '—'}`],
    ['本地向量 / 重排', data.environment?.bge_model || '—', data.environment?.rerank_model || '—'],
    [
      '预算使用',
      budget.used_rmb != null ? `¥ ${budget.used_rmb} / ${budget.cap_rmb}` : '—',
      budget.note || `cap_micro=${budget.cap_micro ?? '—'}`,
    ],
  ]
  return h(
    'div',
    { class: 'report-meta', id: 'report-meta' },
    ...tiles.map(([label, value, sub]) =>
      h(
        'div',
        { class: 'metric-tile' },
        h('span', { text: label }),
        h('strong', { text: value }),
        h('small', { text: sub })
      )
    )
  )
}

function renderOverallTable(configs) {
  const header = h(
    'thead',
    {},
    h(
      'tr',
      {},
      h('th', { text: '配置' }),
      h('th', { text: '检索策略' }),
      h('th', { class: 'num', text: 'Hit@1' }),
      h('th', { class: 'num', text: 'Hit@3' }),
      ...METRICS.map((metric) => h('th', { class: 'num', text: metric.label })),
      h('th', { class: 'num', text: '拒答准确率' }),
      h('th', { class: 'num', text: '非保险拦截' }),
      h('th', { class: 'num', text: 'RAGAS 有效' })
    )
  )
  const rows = configs.map((config) => {
    const m = config.metrics || {}
    return h(
      'tr',
      { dataset: { config: config.backend } },
      h('td', {}, h('b', { text: configLabel(config) })),
      h('td', { text: config.strategy_policy || config.force_strategy || '—' }),
      h('td', { class: 'num' }, cellBar(m.hit1, 'config-bm25')),
      h('td', { class: 'num' }, cellBar(m.hit3, 'config-dense')),
      ...METRICS.map((metric) => h('td', { class: 'num', text: fmt3(m[metric.key]) })),
      h('td', { class: 'num', text: fmt3(m.refusal_accuracy) }),
      h('td', { class: 'num', text: fmt3(m.interception_accuracy) }),
      h('td', { class: 'num', text: `${m.ragas_n ?? '—'} / ${m.answerable_total ?? '—'}` })
    )
  })
  return h(
    'div',
    { class: 'table-wrap' },
    h(
      'table',
      { class: 'data-table report-table', id: 'report-metrics-table' },
      header,
      h('tbody', {}, ...rows)
    )
  )
}

function renderHitTable(configs) {
  const rows = configs.map((config) => {
    const m = config.metrics || {}
    return h(
      'tr',
      { dataset: { config: config.backend } },
      h('td', {}, h('b', { text: configLabel(config) })),
      h('td', { class: 'num' }, cellBar(m.hit1, CONFIG_CLASS[config.backend] || 'config-bm25')),
      h('td', { class: 'num' }, cellBar(m.hit3, CONFIG_CLASS[config.backend] || 'config-bm25')),
      h('td', { class: 'num', text: fmt3(m.refusal_accuracy) }),
      h('td', { class: 'num', text: fmt3(m.interception_accuracy) }),
      h('td', { class: 'num', text: `${m.refusal_correct ?? '—'}/${m.refusal_total ?? '—'} · ${m.interception_correct ?? '—'}/${m.interception_total ?? '—'}` })
    )
  })
  return h(
    'div',
    { class: 'table-wrap' },
    h(
      'table',
      { class: 'data-table', id: 'report-hit-table' },
      h(
        'thead',
        {},
        h(
          'tr',
          {},
          h('th', { text: '配置' }),
          h('th', { class: 'num', text: 'Hit@1' }),
          h('th', { class: 'num', text: 'Hit@3' }),
          h('th', { class: 'num', text: '拒答准确率' }),
          h('th', { class: 'num', text: '非保险拦截' }),
          h('th', { class: 'num', text: '拒答 / 拦截题数' })
        )
      ),
      h('tbody', {}, ...rows)
    )
  )
}

function renderLatencyTable(configs) {
  const rows = configs.map((config) => {
    const latency = config.latency || config.metrics?.latency || {}
    const cache = config.cache || {}
    return h(
      'tr',
      { dataset: { config: config.backend } },
      h('td', {}, h('b', { text: configLabel(config) })),
      h('td', { class: 'num', text: `${fmt1(latency.avg_ms)} ms` }),
      h('td', { class: 'num', text: `${fmt1(latency.p50_ms)} ms` }),
      h('td', { class: 'num', text: `${fmt1(latency.p95_ms)} ms` }),
      h('td', { class: 'num', text: `${fmt1(cache.miss_ms_avg)} ms` }),
      h('td', { class: 'num', text: `${fmt1(cache.hit_ms_avg)} ms` }),
      h('td', { class: 'num' }, h('b', { text: `${fmt1(cache.speedup)}×` })),
      h('td', { text: cache.cache_backend || '—' })
    )
  })
  return h(
    'div',
    { class: 'table-wrap' },
    h(
      'table',
      { class: 'data-table', id: 'report-latency-table' },
      h(
        'thead',
        {},
        h(
          'tr',
          {},
          h('th', { text: '配置' }),
          h('th', { class: 'num', text: '平均延迟' }),
          h('th', { class: 'num', text: 'P50' }),
          h('th', { class: 'num', text: 'P95' }),
          h('th', { class: 'num', text: '缓存未命中' }),
          h('th', { class: 'num', text: '缓存命中' }),
          h('th', { class: 'num', text: '缓存提速' }),
          h('th', { text: '缓存后端' })
        )
      ),
      h('tbody', {}, ...rows)
    )
  )
}

function renderCategoryTable(configs) {
  const rows = []
  for (const config of configs) {
    const byCategory = config.metrics?.by_category || {}
    for (const [key, value] of Object.entries(byCategory)) {
      rows.push(
        h(
          'tr',
          {},
          h('td', { text: configLabel(config) }),
          h('td', { text: `${CATEGORY_LABELS[key] || key}（${key}）` }),
          h('td', { class: 'num', text: String(value.count ?? '—') }),
          h('td', { class: 'num', text: fmt3(value.hit1) }),
          h('td', { class: 'num', text: fmt3(value.hit3) }),
          h('td', { class: 'num', text: String(value.ragas_n ?? '—') }),
          h('td', { class: 'num', text: fmt3(value.refusal_accuracy ?? value.interception_accuracy) })
        )
      )
    }
  }
  return h(
    'div',
    { class: 'table-wrap' },
    h(
      'table',
      { class: 'data-table', id: 'report-category-table' },
      h(
        'thead',
        {},
        h(
          'tr',
          {},
          h('th', { text: '配置' }),
          h('th', { text: '题型' }),
          h('th', { class: 'num', text: '题数' }),
          h('th', { class: 'num', text: 'Hit@1' }),
          h('th', { class: 'num', text: 'Hit@3' }),
          h('th', { class: 'num', text: 'RAGAS 有效' }),
          h('th', { class: 'num', text: '拒答 / 拦截' })
        )
      ),
      h('tbody', {}, ...rows)
    )
  )
}

function renderCasesTable(configs) {
  const first = configs[0]?.cases || []
  const byConfig = Object.fromEntries(
    configs.map((config) => [
      config.backend,
      new Map((config.cases || []).map((item) => [item.id, item])),
    ])
  )
  const rows = first.map((item) => {
    const cells = [h('td', { text: item.id }), h('td', { text: item.category }), h('td', { text: item.difficulty })]
    cells.push(h('td', { class: 'wrap', text: item.question }))
    for (const config of configs) {
      const found = byConfig[config.backend]?.get(item.id)
      cells.push(
        h('td', { class: 'num', text: found ? fmt1(found.latency_ms) : '—' }),
        h('td', { class: 'num', text: found ? String(found.hit3 ?? '—') : '—' })
      )
    }
    return h('tr', {}, ...cells)
  })
  const headerCells = [
    h('th', { text: 'ID' }),
    h('th', { text: '分类' }),
    h('th', { text: '难度' }),
    h('th', { class: 'wrap', text: '问题' }),
  ]
  for (const config of configs) {
    headerCells.push(
      h('th', { class: 'num', text: `${configLabel(config)} 延迟(ms)` }),
      h('th', { class: 'num', text: `${configLabel(config)} Hit@3` })
    )
  }
  return h(
    'div',
    { class: 'table-wrap' },
    h(
      'table',
      { class: 'data-table', id: 'report-cases-table' },
      h('thead', {}, h('tr', {}, ...headerCells)),
      h('tbody', {}, ...rows)
    )
  )
}

function renderBadCases(badCases) {
  const list = Array.isArray(badCases) ? badCases : []
  const grid = h('div', { class: 'bad-case-grid', id: 'report-bad-cases' })
  for (const item of list) {
    const retest = item.retest || {}
    const verified = retest.verified === true
    const observed = item.observed || {}
    const observedKeys = Object.keys(observed)
    const observedRows = observedKeys.map((key) => {
      const metrics = observed[key] || {}
      return h(
        'tr',
        {},
        h('td', { text: key }),
        h('td', { class: 'num', text: fmt3(metrics.hit1) }),
        h('td', { class: 'num', text: fmt3(metrics.hit3) }),
        h('td', { class: 'num', text: fmt3(metrics.faithfulness) }),
        h('td', { class: 'num', text: fmt3(metrics.answer_relevancy) }),
        h('td', { class: 'num', text: fmt3(metrics.context_precision) }),
        h('td', { class: 'num', text: fmt3(metrics.context_recall) }),
        h('td', { class: 'num', text: fmt1(metrics.latency_ms) })
      )
    })
    const retestResult = retest.result || {}
    const card = h(
      'article',
      { class: 'bad-case', dataset: { caseId: item.id || '' } },
      h(
        'div',
        { class: 'bad-case-head' },
        h(
          'div',
          { class: 'badge-row' },
          badge(item.id || '—', 'info'),
          item.category ? badge(item.category, 'neutral') : null,
          item.difficulty ? badge(item.difficulty, 'neutral') : null
        ),
        badge(verified ? '改进验证通过' : '仍需优化', verified ? 'success' : 'warning')
      ),
      h('h4', { class: 'break', text: item.question || '' }),
      h(
        'dl',
        {},
        h('div', {}, h('dt', { text: '现象' }), h('dd', { text: item.symptom || '—' })),
        h('div', {}, h('dt', { text: '错误原因' }), h('dd', { text: item.cause || '—' })),
        h('div', {}, h('dt', { text: '改进措施' }), h('dd', { text: item.improvement || '—' }))
      )
    )
    if (observedRows.length) {
      card.append(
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
                h('th', { text: '配置' }),
                h('th', { class: 'num', text: 'Hit@1' }),
                h('th', { class: 'num', text: 'Hit@3' }),
                h('th', { class: 'num', text: 'Faith.' }),
                h('th', { class: 'num', text: 'Relev.' }),
                h('th', { class: 'num', text: 'Prec.' }),
                h('th', { class: 'num', text: 'Recall' }),
                h('th', { class: 'num', text: '耗时(ms)' })
              )
            ),
            h('tbody', {}, ...observedRows)
          )
        )
      )
    }
    card.append(
      h(
        'div',
        { class: 'info-box' },
        h('b', { text: `定向复测（${retest.backend || '—'} · ${retest.strategy || '—'}）：` }),
        h('span', {
          text: `Hit@1=${fmt3(retestResult.hit1)} · Hit@3=${fmt3(retestResult.hit3)} · Faithfulness=${fmt3(
            retestResult.faithfulness
          )} · Answer Relevancy=${fmt3(retestResult.answer_relevancy)} · Context Precision=${fmt3(
            retestResult.context_precision
          )} · Context Recall=${fmt3(retestResult.context_recall)}`,
        }),
        retest.note ? h('div', { class: 'field-hint', style: 'margin-top:4px', text: retest.note }) : null
      )
    )
    grid.append(card)
  }
  if (!list.length) {
    grid.append(h('div', { class: 'info-box', text: '暂无 Bad Case 记录。' }))
  }
  return grid
}

function renderBenchmarks(container, payload) {
  clear(container)
  if (!payload) {
    container.append(
      h('div', {
        class: 'info-box',
        text: '性能基准数据尚未接入（未找到可读取的 site/data/benchmarks.json）；当前视图仅展示 RAG 消融与 Bad Case 复盘结果。',
      })
    )
    return
  }
  let items = []
  if (Array.isArray(payload)) items = payload
  else if (Array.isArray(payload.benchmarks)) items = payload.benchmarks
  else if (Array.isArray(payload.results)) items = payload.results
  else if (payload && typeof payload === 'object') {
    const arrayKey = Object.keys(payload).find(
      (key) => Array.isArray(payload[key]) && payload[key].length
    )
    if (arrayKey) items = payload[arrayKey]
  }
  if (!items.length) {
    const baseNote =
      'site/data/benchmarks.json 中 benchmarks 为空；运行 scripts/benchmarks.py 写入同步 vs 异步、实时聚合 vs 预统计、FAQ 缓存对比数据后将自动展示。'
    const combined = payload.note ? `尚未接入性能基准数据：${payload.note}` : baseNote
    container.append(h('div', { class: 'info-box', text: combined }))
    return
  }
  const keys = []
  for (const item of items) {
    if (!item || typeof item !== 'object') continue
    for (const key of Object.keys(item)) {
      if (!keys.includes(key)) keys.push(key)
    }
  }
  const labelMap = {
    mode: '模式',
    name: '基准项',
    group: '分组',
    metric: '指标',
    value: '数值',
    unit: '单位',
    note: '说明',
    description: '说明',
    case: '场景',
  }
  const tableRows = items.map((item) =>
    h(
      'tr',
      {},
      ...keys.map((key) => {
        let value = item?.[key]
        if (value == null) value = '—'
        else if (typeof value === 'object') value = JSON.stringify(value)
        else if (typeof value === 'number') value = plainNumber(value, 4)
        return h('td', { class: key === 'note' || key === 'description' ? 'wrap' : '', text: String(value) })
      })
    )
  )
  const metaParts = []
  if (payload.generated_at) metaParts.push(`生成时间 ${payload.generated_at}`)
  if (payload.schema_version != null) metaParts.push(`schema v${payload.schema_version}`)
  if (payload.note) metaParts.push(payload.note)
  container.append(
    h(
      'div',
      { class: 'benchmark-list' },
      metaParts.length ? h('div', { class: 'benchmark-note', text: metaParts.join(' · ') }) : null,
      h(
        'div',
        { class: 'table-wrap' },
        h(
          'table',
          { class: 'data-table', id: 'report-benchmarks-table' },
          h(
            'thead',
            {},
            h('tr', {}, ...keys.map((key) => h('th', { text: labelMap[key] || key })))
          ),
          h('tbody', {}, ...tableRows)
        )
      )
    )
  )
}

function renderReport(root, data, benchmarks) {
  const configs = Array.isArray(data.configs) ? data.configs : []
  const dataset = data.dataset || {}
  const badCases = data.bad_cases || []
  const benchmarksBox = h('div', { id: 'report-benchmarks' })
  renderBenchmarks(benchmarksBox, benchmarks)

  const content = h(
    'div',
    { class: 'view report-content', id: 'report-content' },
    h(
      'div',
      { class: 'panel' },
      h(
        'div',
        { class: 'report-hero' },
        h(
          'div',
          {},
          h(
            'div',
            { class: 'badge-row' },
            badge(`RAGAS 消融 · ${dataset.count ?? 50} 题`, 'info'),
            badge(`schema v${data.schema_version ?? 1}`, 'neutral'),
            badge(data.ragas?.enabled ? 'RAGAS 已启用' : '离线评测', 'success'),
            badge(`model ${data.model || '—'}`, 'neutral')
          ),
          h('h1', { style: 'font-size:clamp(24px,2.6vw,32px);margin:10px 0 8px', text: 'RAG 消融与基准报告' }),
          h('p', {
            class: 'section-sub',
            text: `50 题分级评测集 · BM25 / Dense-Only / Hybrid + Rerank 三组消融 · 四指标对比、命中率、拒答拦截、缓存提速与 Bad Case 复盘`,
          }),
          h('div', {
            class: 'field-hint',
            id: 'report-status',
            style: 'margin-top:8px',
            text: `已加载 data/evaluation.json · 生成时间 ${data.generated_at || '—'} · 语料版本 ${data.corpus?.version || '—'}（${data.corpus?.chunks ?? '—'} 切片）`,
          })
        ),
        h(
          'div',
          { class: 'badge-row' },
          badge(`Bad Case ${badCases.length}`, 'warning'),
          badge(`缓存后端 ${data.environment?.cache_backend || '—'}`, 'neutral'),
          badge(`预算 ${data.budget?.used_rmb ?? '—'} / ${data.budget?.cap_rmb ?? '—'} 元`, 'neutral')
        )
      ),
      renderMetaTiles(data)
    ),
    h(
      'div',
      { class: 'panel' },
      h(
        'div',
        { class: 'section-head' },
        h(
          'div',
          {},
          h('h2', { class: 'section-title', text: 'RAGAS 四指标消融对比' }),
          h('p', {
            class: 'section-sub',
            text: `Faithfulness / Answer Relevancy / Context Precision / Context Recall 在可回答题（${configs[0]?.metrics?.answerable_total ?? 36} 题，有效上下文）上计算；${data.ragas?.policy || ''}`,
          })
        )
      ),
      renderMetricChart(configs, METRICS, 'report-metrics-chart'),
      h('div', { style: 'margin-top:14px' }, renderOverallTable(configs))
    ),
    h(
      'div',
      { class: 'panel' },
      h(
        'div',
        { class: 'section-head' },
        h(
          'div',
          {},
          h('h2', { class: 'section-title', text: 'Hit@1 / Hit@3、拒答拦截、延迟与 FAQ 缓存' }),
          h('p', {
            class: 'section-sub',
            text: '检索命中与拒答/拦截独立统计；延迟为端到端耗时，缓存提速为同一题目未命中 vs 命中延迟比。',
          })
        )
      ),
      renderMetricChart(
        configs.map((config) => ({
          ...config,
          metrics: {
            hit1: config.metrics?.hit1,
            hit3: config.metrics?.hit3,
          },
        })),
        [
          { key: 'hit1', label: 'Hit@1', cn: '首条命中率' },
          { key: 'hit3', label: 'Hit@3', cn: '前三条命中率' },
        ],
        'report-hit-chart'
      ),
      h(
        'div',
        { class: 'report-tables', style: 'margin-top:16px' },
        h(
          'div',
          {},
          h('h3', { text: '命中率与拒答 / 非保险拦截' }),
          renderHitTable(configs)
        ),
        h(
          'div',
          {},
          h('h3', { text: '延迟与 FAQ 缓存提速' }),
          renderLatencyTable(configs)
        )
      )
    ),
    h(
      'div',
      { class: 'panel' },
      h(
        'div',
        { class: 'section-head' },
        h(
          'div',
          {},
          h('h2', { class: 'section-title', text: '分题型表现与逐题明细' }),
          h('p', {
            class: 'section-sub',
            text: '按单跳、多跳、免责陷阱、无法回答拒答与非保险拦截拆分；逐题表保留 50 题延迟与 Hit@3。',
          })
        )
      ),
      h(
        'details',
        { class: 'snapshot-details', open: false },
        h('summary', { text: '分题型表现（by_category）' }),
        h('div', { class: 'snapshot-body' }, renderCategoryTable(configs))
      ),
      h(
        'details',
        { class: 'snapshot-details', open: false, style: 'margin-top:10px' },
        h('summary', { text: `逐题耗时与命中（${configs[0]?.cases?.length ?? dataset.count ?? 0} 题）` }),
        h('div', { class: 'snapshot-body' }, renderCasesTable(configs))
      )
    ),
    h(
      'div',
      { class: 'panel' },
      h(
        'div',
        { class: 'section-head' },
        h(
          'div',
          {},
          h('h2', { class: 'section-title', text: 'Bad Case 归因与改进复测' }),
          h('p', {
            class: 'section-sub',
            text: `来自真实评测的 ${badCases.length} 个典型 Bad Case：现象、错误原因、改进措施、三配置观测对比与定向复测结果。`,
          })
        )
      ),
      renderBadCases(badCases)
    ),
    h(
      'div',
      { class: 'panel' },
      h(
        'div',
        { class: 'section-head' },
        h(
          'div',
          {},
          h('h2', { class: 'section-title', text: '性能基准对比（本机单机实测）' }),
          h('p', {
            class: 'section-sub',
            text: '读取 site/data/benchmarks.json（由 scripts/benchmarks.py 生成）；缺失或为空时优雅降级，不影响评测报告展示。',
          })
        )
      ),
      benchmarksBox
    )
  )
  mountDom(root, content)
}

export function mount(root, app) {
  let disposed = false
  mountDom(
    root,
    h(
      'div',
      { class: 'panel', id: 'report-loading' },
      h('h2', { class: 'section-title', text: 'RAG 消融与基准报告' }),
      h('p', { class: 'section-sub', text: '正在加载 data/evaluation.json 与 data/benchmarks.json…' })
    )
  )
  Promise.all([
    fetchJson('data/evaluation.json'),
    fetchJson('data/benchmarks.json'),
  ])
    .then(([evaluation, benchmarks]) => {
      if (disposed) return
      if (!evaluation) {
        mountDom(
          root,
          h(
            'div',
            { class: 'panel' },
            h('h2', { class: 'section-title', text: '评测数据加载失败' }),
            h('p', {
              class: 'section-sub',
              text: '无法读取 data/evaluation.json；请确认通过静态服务器或网关根路径访问工作台。',
            }),
            h(
              'div',
              { class: 'form-actions' },
              h('button', {
                type: 'button',
                class: 'primary',
                text: '重新加载',
                on: { click: () => app.navigate('report') },
              })
            )
          )
        )
        return
      }
      renderReport(root, evaluation, benchmarks)
    })
    .catch((err) => {
      if (disposed) return
      mountDom(
        root,
        h(
          'div',
          { class: 'panel' },
          h('h2', { class: 'section-title', text: '评测数据加载失败' }),
          h('p', { class: 'section-sub', text: err.message || String(err) })
        )
      )
    })
  return {
    unmount() {
      disposed = true
    },
  }
}
