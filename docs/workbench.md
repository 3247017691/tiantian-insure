# 零构建多视图专业工作台

`site/` 是 V2 工作台的前端全部源码：**无需 Node 打包或构建步骤**，由原生 ES Modules 直接加载。同一份文件既由统一网关（`platform/gateway` 打包时把仓库根 `site/` 复制到 `static/`）托管在 `/`，也可直接发布到 GitHub Pages；所有资源均使用相对路径，路由采用 `#quote` / `#advisor` / `#orders` / `#admin` / `#report` 哈希，静态托管不需要服务端重写。

## 模块布局

| 路径 | 职责 |
| --- | --- |
| `site/index.html` | 应用壳、五个视图容器、证据抽屉容器与全局状态区 |
| `site/app.js` | ES Module 入口，仅导入 `./js/main.js` |
| `site/style.css` | 统一设计系统、桌面（≥1440px）与移动（~390px）响应式布局 |
| `site/js/main.js` | 应用状态、哈希路由、导航事件上报、`submitOrder` 幂等键与核保带入 |
| `site/js/api.js` | 双模式客户端：`localhost:8180` 走真实网关，其余静态托管走离线引擎 |
| `site/js/ui.js` | DOM 构建与格式化、徽章、Toast、状态标签等公共 UI 工具 |
| `site/js/views/quote.js` | 产品与多方案试算台（六大险种分类、方案对比、完整因子表单、四步拆解、给付计划表） |
| `site/js/views/advisor.js` | AI 顾问与确定性核保面板（五意图标签、证据抽屉、槽位卡片、结论卡片与一键带入投保） |
| `site/js/views/orders.js` | 投保单与保单中心（状态机进度、倒计时、幂等提交、支付、保单号、锁价快照） |
| `site/js/views/admin.js` | 运营看板（ADMIN_TOKEN、改费率/因子/方案/上下架、人工复核队列、PV/UV/DAU 趋势） |
| `site/js/views/report.js` | RAG 四指标消融、Hit@1/Hit@3、拒答/拦截、延迟与缓存、Bad Case 与可选基准视图 |
| `site/js/views/snapshot.js` | 不可变锁价快照渲染（方案、参数、因子、保费、责任、给付计划、核保引用） |
| `site/js/views/evidence.js` | 证据出处抽屉：展示 `source / section / body` |
| `site/js/engine/decimal.js` | 基于 `BigInt` 的十进制乘加与 `HALF_UP` 舍入，对齐 Java `BigDecimal` 口径 |
| `site/js/engine/catalog-data.js` | 六款产品、方案、责任、期间、因子表与核保范围种子数据（与 `docs/catalog.md`、`docs/underwriting.md` 一致） |
| `site/js/engine/pricing.js` | 四步试算流水线与参数/因子校验、错误码与文案 |
| `site/js/engine/underwriting.js` | URule 规则资产等价模拟（禁忌疾病/年龄/职业/住院史/高龄复核）、确定性槽位解析与卡片结构 |
| `site/js/engine/advisor.js` | 离线五意图路由、槽位状态机、预设条款问答、检索策略/缓存命中与推荐/查单/护栏 |
| `site/js/engine/offline.js` | 离线持久化（`localStorage`）、目录可变状态、投保单状态机/锁价快照/幂等、人工复核、访问事件与指标、运营配置写操作 |
| `site/js/engine/knowledge.js` | 读取 `data/knowledge.json`、按 `source` 查询证据正文 |
| `site/data/evaluation.json` | 由 `docs/evaluation/ablation.json` 复制的 50 题 RAGAS 消融数据 |
| `site/data/knowledge.json` | 由 `agent/knowledge/*.md` 与 `rider-scan.ocr.txt` 生成的条款章节正文索引 |
| `site/data/benchmarks.json` | 由 `scripts/benchmarks.py` 生成的本机性能基准数据（同步/异步受理、明细聚合/日汇总、FAQ 缓存未命中/命中）；缺失或 `benchmarks` 为空时报告视图优雅降级 |

## 五个视图

1. **产品试算（`#quote`）**：切换 6 个险种分类/产品、点击对比多个保障方案，填写年龄、性别、职业等级 1–4、社保状态、保障期间/缴费期间与保额；实时展示「策略路由 → 参数预处理 → 系数预处理 → 保费/给付计算」四步拆解、六维因子明细与保障责任摘要；储蓄/养老年金产品展示按保单年度生成的给付计划表；支持从 AI 核保结论一键带入 `underwritingId` 预填并展示核保横幅。
2. **AI 顾问（`#advisor`）**：展示 `knowledge / underwrite / recommend / policy / chitchat` 五意图标签并高亮当前路由；知识回答展示检索策略与缓存命中徽章，点击出处芯片打开证据抽屉查看 `source / section / body`；确定性核保通过可点击的槽位卡片（产品、年龄、职业等级、住院史、禁忌疾病）与取消操作推进，最终渲染核保结论卡片（`underwritingId`、三态结论、命中规则、有效期）并提供「带入投保」。
3. **投保单 / 保单中心（`#orders`）**：展示状态机进度（`QUEUED → PENDING → ISSUED` 与 `UNDERWRITING_REVIEW` 分支）、支付倒计时、`UNDERWRITING_REVIEW` 等待提示与禁用支付；支付确认生成唯一保单号 `TT-<orderId>`；可展开查看不可变锁价快照（方案、参数、因子、锁定保费、责任、给付计划、核保引用）。
4. **运营看板（`#admin`）**：输入 `ADMIN_TOKEN` 后执行运营接口（403/400 错误原样提示）；支持修改方案费率、试算因子乘数、方案参数与上下架（含已下架方案的重新启用）；人工复核队列列出 `UNDERWRITING_REVIEW` 投保单并可审核通过（转 `PENDING` 并重置过期窗口）或拒绝（转 `CLOSED`）；展示 PV/UV/DAU 日汇总摘要、趋势图与表格。
5. **评测报告（`#report`）**：加载 `site/data/evaluation.json`，可视化 BM25 / Dense-Only / Hybrid + Rerank 的 Faithfulness、Answer Relevancy、Context Precision、Context Recall 四指标对比，以及 Hit@1/Hit@3、拒答准确率、非保险拦截、延迟与 FAQ 缓存提速、分题型与 50 题逐题明细、Bad Case 归因与复测结果；同时读取 `site/data/benchmarks.json` 渲染三组本机性能基准表（当前包含 `scripts/benchmarks.py` 生成的真实数据，缺失时仍保留优雅降级说明）。报告视图与口径见 [benchmarks.md](benchmarks.md)。

## 双模式引擎

`site/js/api.js` 通过 `location.hostname ∈ {127.0.0.1, localhost} && location.port === '8180'` 判定实时模式：

- **实时模式（本地联调）**：直接调用网关 `/api/products`、`/api/products/{id}`、`/api/quote`、`/api/orders`（带 `X-Visitor` 与 `Idempotency-Key`）、`/api/orders/{id}/simulate`、`/api/orders/{id}/sandbox`、`/api/chat`、`/api/events`、`/api/metrics`、`/api/mode` 与运营接口（带 `X-Admin`）；非 2xx 响应按服务端 `{code,message}` 展示。
- **离线模式（GitHub Pages 本地演示）**：`site/js/engine/offline.js` 在浏览器内提供与后端对齐的完整能力：
  - 六款产品目录与可变运营配置（修改后立即作用于后续试算，旧单快照不变）；
  - 与 Java 侧一致的输入校验文案、六维因子累乘（6 位小数）与 2 位 `HALF_UP` 金额舍入，给付计划逐年复利；
  - URule 核保规则等价模拟（六产品年龄/职业边界、高龄复核阈值、禁忌疾病清单、既往住院史与规则优先级）；
  - 确定性槽位状态机、边界输入解析（如「我有乙肝，其他都没有」）、未知疾病范围说明、取消/切换意图，以及预设问答、证据引用、检索策略与缓存命中；
  - 投保单状态机（本地定时受理 `QUEUED → PENDING`、到期自动 `CLOSED`、支付 `ISSUED`、人工复核审批与复核超时自动关单），联合幂等防重（同参数重放返回原单、不同参数返回 409）、不可变快照与核保结论校验（包含 422 拦截与 `UNDERWRITING_REVIEW` 禁付）；
  - 访问事件按事件 ID 幂等去重，日指标含近 6 日确定性演示基线与当日真实访问；离线管理令牌提示在运营看板中显示（`demo-admin`）。
  - 离线状态保存在 `localStorage`（会话键 `tti.v2.session`、引擎键 `tti.v2.offline`）；「重置体验」会清空本地演示数据并切换新访客。

## 运行检查

### 静态语法检查

```bash
find site -name '*.js' -print0 | xargs -0 -n1 node --check
node --check scripts/ui-check.cjs
```

### 离线工作台无头测试（静态服务器 + 离线引擎）

`scripts/ui-check.cjs` 默认在随机本地端口启动 `site/` 静态 HTTP 服务，并用 Chrome 无头浏览器在桌面（1440×960）与移动（390×844）视口覆盖：六个产品切换与算例、四步试算与给付计划、五意图与证据抽屉、确定性核保槽位/结果卡片、一键带入与投保支付快照、运营改价/改因子/改方案/上下架/人工复核/指标、报告面板与 Bad Case、移动端无横向溢出与无未捕获页面/控制台报错。截图输出到 `.runtime/ui-check/`（已被 `.gitignore` 忽略）。

```bash
# 如 puppeteer-core 或 Chrome 不在默认位置，可设置环境变量：
# export PUPPETEER_CORE=<本地 puppeteer-core 目录>
# export CHROME_PATH=<本地 Chrome 可执行文件>
node scripts/ui-check.cjs
```

### 实时联调无头测试（真实网关 + 五服务本地栈）

```bash
# 终端 1：启动本地栈（跳过重复构建，配置管理令牌）
export ADMIN_TOKEN=<本地管理令牌>
python scripts/start.py --skip-build

# 终端 2：运行实时模式关键路径（试算、AI 顾问与核保卡片、下单/支付、运营改价、报告、指标）
ADMIN_TOKEN=<本地管理令牌> UI_ADMIN_TOKEN=<本地管理令牌> \
APP_RATE_LIMIT_REQUESTS=2000 \
node scripts/ui-check.cjs --live --url http://127.0.0.1:8180/
```

说明：自动化测试会高频触发表单输入与负向接口（400/403/409 幂等与状态冲突），因此实时检查建议通过 `APP_RATE_LIMIT_REQUESTS` 放宽网关默认 120 次/10 秒限流；浏览器会为这些预期的 4xx 响应记录网络日志，`ui-check.cjs` 在 `--live` 模式下将其与未捕获错误区分统计。测试结束后请正常停止终端 1 的本地栈（Ctrl+C）。

### 后端测试与端到端冒烟

```bash
mvn -B -f platform/pom.xml clean package        # 含 common / gateway / insurance / rule 全部测试与可执行 jar
ADMIN_TOKEN=<本地管理令牌> python scripts/start.py --skip-build --verify
```

网关测试 `GatewayRoutingTest.servesStaticWorkbenchFiles` 会验证打包后的网关静态资源包含入口模块、新增 `js/` 子目录与 `data/` 评测/知识/基准文件。

`node scripts/ui-check.cjs` 的离线与 `--live` 实时模式都会检查报告面板中的 `#report-benchmarks-table`，要求包含 `同步入库`、`实时聚合`、`未命中` 与 `P50`/`P95` 等基准行（本地与中间件模式均展示）。
