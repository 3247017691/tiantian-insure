# 天天有保 · Tiantian Insure（V2）

一个可从多方案试算、AI 条款问答、确定性核保一路走到投保、人工复核、出单与运营看板的开源保险教学项目。V2 将后端重构为 `common / gateway / insurance / rule` 四个 Maven 模块，AI 侧具备多文档 RAG、自适应检索、确定性核保槽位状态机与 50 题 RAGAS 四指标消融评测，前端为无需打包的 ES Modules 多视图工作台，并同时支持本地无 Docker 与七中间件全栈两种运行方式。

**[打开交互演示](https://3247017691.github.io/tiantian-insure/)**　·　[运行与配置](docs/stack.md)　·　[实测记录](docs/verification.md)　·　[性能基准](docs/benchmarks.md)　·　[RAGAS 评测报告](docs/evaluation/report.md)　·　[业务术语](GLOSSARY.md)

[![天天有保的试算工作台与小保助手](docs/preview.png)](https://3247017691.github.io/tiantian-insure/)

## 三分钟体验

1. 在「产品试算」切换「住院医疗」的**基础版**与**尊享版**，修改年龄/职业/社保等六维因子，查看「策略路由 → 参数预处理 → 系数预处理 → 保费/给付计算」四步拆解与储蓄险年度给付计划。
2. 在「AI 顾问」询问条款（回答附带精确章节出处、检索策略与缓存标记），或让助手核保：输入「帮我核保晴湾，28岁，职业1类，没有住过院，我有乙肝，其他都没有」会得到拒保核保结论并禁止带入投保；高龄/人工复核结论会先进入待人工核保。
3. 在「投保单 / 保单」提交投保单并模拟支付，查看锁价快照与 `TT-<orderId>` 保单号；在「运营看板」输入管理令牌后修改费率、上下架方案或审批人工复核，确认既有单据仍按锁定价格支付。
4. 在「评测报告」查看 50 题三组消融的四指标、Bad Case 复盘，以及本机性能基准对比。

GitHub Pages 使用浏览器本地演示引擎，所有交互与数据均在前端完成；要看真实跨服务调用与中间件，运行下方本地版或全栈版。产品和数据均为虚构，请勿输入个人资料。

## 快速启动

准备 JDK 17、Maven 3.9、Python 3.12 或 3.13 和 [uv](https://github.com/astral-sh/uv)。从仓库根目录运行以下命令，无需模型密钥或 Docker；首次构建需要下载依赖。

```bash
git clone https://github.com/3247017691/tiantian-insure.git
cd tiantian-insure
uv run --python 3.13 --with-requirements agent/requirements.txt python scripts/start.py
```

访问 [http://127.0.0.1:8180](http://127.0.0.1:8180)。启动命令末尾加 `--verify` 会按 V2 全链路运行冒烟检查并退出；本地联调建议同时设置 `ADMIN_TOKEN` 验证运营改价/缓存失效/人工复核，并设置 `APP_TTL=5` 快速验证延迟关单：

```bash
ADMIN_TOKEN=local-admin-token APP_TTL=5 uv run --python 3.13 \
  --with-requirements agent/requirements.txt python scripts/start.py --verify
```

使用 pip、Docker、RabbitMQ/Redis/MySQL 等七中间件、本地 BGE-M3/重排模型、外部聊天模型或支付宝沙箱时，参阅[运行手册](docs/stack.md)。

### 性能基准与评测

```bash
# 本地单机无 Docker 性能基准（自动构建/启动本地栈，测量后停止）；
# 已构建可加 --skip-build，或加 --no-start 复用已启动的本地栈
python scripts/benchmarks.py
# 中间件模式（WSL Docker 六容器 + 本地 BM25）与多环境报告合并
python scripts/benchmarks.py --middleware --skip-build --no-start
python scripts/benchmarks.py --merge-inputs .runtime/bench-local.json,.runtime/bench-middleware.json

# 本地 50 题 BM25 快速回归（无密钥、无 Milvus）
python agent/evaluate.py

# 前端与工作台无头检查（可选设置 PUPPETEER_CORE / CHROME_PATH）
node scripts/ui-check.cjs
```

## 系统如何协作

```mermaid
flowchart LR
  Web[浏览器工作台<br/>零构建 ES Modules] --> Gateway[统一网关 8180<br/>静态资源 + /api + /sse]
  Gateway -->|/api/chat| Advisor[AI 助手 8181<br/>LangGraph 五子图]
  Gateway -->|/api/**| Insurance[核心保险服务 8183<br/>试算/投保/支付/运营/指标]
  Gateway -->|/sse /mcp/**| Rule[核保规则服务 8184<br/>URule + Spring AI MCP]
  Advisor -->|A2A| Knowledge[知识服务 8182<br/>BM25 / Milvus 三路混合]
  Advisor -->|MCP SSE| Rule
  Advisor -->|本人保单与产品| Insurance
  Insurance --> DB[(H2 或 MySQL)]
  Insurance --> Cache[(进程内缓存或 Redis)]
  Insurance --> MQ[(本地调度器或 RabbitMQ TTL/DLX)]
  Insurance --> Jobs[XXL-JOB 兜底与预统计]
  Knowledge --> Vector[(本地 BM25 或 Milvus + BGE-M3/重排)]
  Advisor --> PG[(内存检查点或 PostgreSQL)]
```

## 代码入口与文档

| 能力 | 代码入口 | 说明 |
| --- | --- | --- |
| 公共契约与本地降级 | [common](platform/common) | 领域 DTO、错误码、`LockProvider`、`OrderDispatcher` 与本地内存实现 |
| 统一网关 | [gateway](platform/gateway) · [GatewayRoutes.java](platform/gateway/src/main/java/cn/tiantian/gateway/GatewayRoutes.java) | 静态工作台托管、`/api/chat` 改写与访客注入、`/api/**` 与 `/sse` 路由、限流 |
| 产品目录与四步试算 | [CatalogService.java](platform/insurance/src/main/java/cn/tiantian/insurance/CatalogService.java) · [Pricing.java](platform/insurance/src/main/java/cn/tiantian/insurance/Pricing.java) | 六款产品/十二个方案、四步流水线、`BigDecimal` 保费与给付计划、聚合缓存联动失效 |
| 投保单状态机与锁价快照 | [Orders.java](platform/insurance/src/main/java/cn/tiantian/insurance/Orders.java) · [Sandbox.java](platform/insurance/src/main/java/cn/tiantian/insurance/Sandbox.java) | 分布式锁+联合唯一键防重、核保结论强校验、人工复核、不可变快照、支付宝沙箱 RSA2 |
| 异步受理与延迟关单 | [RabbitConfig.java](platform/insurance/src/main/java/cn/tiantian/insurance/RabbitConfig.java) · [RabbitReceivers.java](platform/insurance/src/main/java/cn/tiantian/insurance/RabbitReceivers.java) · [OrderJobs.java](platform/insurance/src/main/java/cn/tiantian/insurance/OrderJobs.java) | `tiantian.apply` 异步受理、`tiantian.close.delay` TTL+DLX 关单、XXL-JOB 补偿与 PV/UV/DAU 预统计 |
| 声明式核保与 MCP | [rule](platform/rule) · [UnderwritingTools.java](platform/rule/src/main/java/cn/tiantian/rule/UnderwritingTools.java) | 按产品 URule 规则资产、`underwrite_scope` / `underwrite_evaluate` MCP 双工具、核保结论持久化 |
| AI 助手与确定性槽位 | [advisor.py](agent/advisor.py) · [underwriting.py](agent/underwriting.py) | 五意图子图、产品指代、确定性槽位状态机、取消/切换、MCP/HTTP/A2A 调用 |
| 多文档 RAG 与自适应检索 | [search.py](agent/search.py) · [hybrid.py](agent/hybrid.py) · [chunking.py](agent/chunking.py) | 80 切片（含扫描件 OCR）、四种检索策略、护栏、分级缓存、BGE-M3+Milvus 三路+重排 |
| 50 题评测与报告 | [cases.json](agent/cases.json) · [evaluate.py](agent/evaluate.py) · [report.md](docs/evaluation/report.md) | BM25 / Dense-Only / Hybrid+Rerank 消融、RAGAS 四指标、Bad Case 复盘、预算记录 |
| 零构建工作台 | [site](site) · [workbench.md](docs/workbench.md) | 五个视图、双模式 API/离线引擎、桌面与移动响应式布局 |
| 启动/冒烟/基准/无头检查 | [start.py](scripts/start.py) · [smoke.py](scripts/smoke.py) · [benchmarks.py](scripts/benchmarks.py) · [ui-check.cjs](scripts/ui-check.cjs) | 本地与全栈一键启动、V2 全链路冒烟、三组性能基准、Chrome 桌面/移动巡检 |

详细契约与设计见：产品与试算 [catalog.md](docs/catalog.md)、投保与快照 [orders.md](docs/orders.md)、核保规则 [underwriting.md](docs/underwriting.md)、助手响应 [advisor.md](docs/advisor.md)、工作台 [workbench.md](docs/workbench.md)、架构决策 [docs/adr](docs/adr)。

## 本机实测结果摘要

所有数字均来自仓库脚本或提交产物的本机单机实测，完整口径、样本与复现命令见[实测记录](docs/verification.md)与[性能基准报告](docs/benchmarks.md)。

- **Java 单元测试**：`mvn -B -f platform/pom.xml clean test` 共 76 项测试通过（`common` 7、`gateway` 9、`insurance` 50、`rule` 10），覆盖试算、缓存失效、核保联动、人工复核与复核超时、快照、并发防重、并发锁超时兜底、同步受理基线、延迟关单消息、Rabbit 拓扑、Redisson 锁、双工具 MCP 与沙箱 RSA2 验签。
- **50 题评测**：本地 BM25 回归 `Hit@1 = 0.639`、`Hit@3 = 0.944`、拒答/拦截准确率 `1.000`；三组 RAGAS 消融与 Bad Case 见 [评测报告](docs/evaluation/report.md)。
- **本机性能基准**（2026-12-20，Windows 单机，同时记录本地 H2 与中间件 MySQL/RabbitMQ/Redis 两种模式，详见 [benchmarks.md](docs/benchmarks.md)）：
  - **本地模式**：同步受理直落 PENDING 基线（`APP_SYNC_ACCEPT=true`）P50 `10.925 ms` / P95 `13.397 ms`；异步默认路径同步写库返回 QUEUED P50 `9.067 ms` / P95 `11.45 ms`，异步受理（提交→PENDING，LocalOrderDispatcher）P50 `19.41 ms` / P95 `22.884 ms`；明细实时聚合单日 P50 `10.655 ms` / P95 `14.873 ms` 对比日汇总表单日查询 P50 `0.224 ms` / P95 `0.325 ms`，近 7 日明细聚合 P50 `43.193 ms` / P95 `90.514 ms` 对比日汇总看板查询 P50 `0.215 ms` / P95 `0.403 ms`；FAQ 缓存未命中 P50 `33.335 ms` / P95 `191.855 ms`，命中 P50 `27.452 ms` / P95 `42.535 ms`，平均提速 `2.41×`。
  - **中间件模式**（WSL Docker 六容器 + 本地 BM25）：同步受理直落 PENDING 基线 P50 `27.53 ms` / P95 `36.276 ms`；异步默认路径同步写库返回 QUEUED P50 `22.155 ms` / P95 `26.287 ms`，RabbitMQ 异步受理（提交→PENDING）P50 `32.468 ms` / P95 `38.624 ms`；明细实时聚合单日 P50 `20.413 ms` / P95 `21.783 ms` 对比日汇总表单日查询 P50 `0.645 ms` / P95 `0.895 ms`，近 7 日明细聚合 P50 `98.098 ms` / P95 `104.552 ms` 对比日汇总看板查询 P50 `0.695 ms` / P95 `0.845 ms`；Redis FAQ 缓存未命中 P50 `41.08 ms` / P95 `184.472 ms`，命中 P50 `42.765 ms` / P95 `55.39 ms`，平均提速 `1.75×`。
- **端到端与界面**：本地无 Docker 冒烟（含网关静态/路由、多方案、缓存失效、拒保 422、人工复核出单、锁价快照、延迟关单、槽位边界、策略/缓存标记）与无头浏览器桌面 1440px/移动 390px 离线+实时巡检通过；中间件/全栈七容器验证结果见[实测记录](docs/verification.md)。

## 已知边界

- 所有产品、条款、规则、金额与样本均为原创虚构演示数据，不构成真实保险建议或承诺；项目未做生产压测、真实投保或真实扣款。
- 支付宝部分仅完成沙箱 RSA2 签名/回调验签与模拟接口禁用验证；真实沙箱买家登录付款及公网 HTTPS 异步通知需自备沙箱应用凭证与回调通道，尚未实测。
- 全栈模式需要本地模型目录（BGE-M3、bge-reranker-large）、兼容 OpenAI 的聊天模型与 Docker Compose v2；本地版不依赖这些组件。
- 性能基准是本机单机回环与合成明细数据的结果，不代表线上 SLA 或生产容量。

## 设计取舍与许可

- [为什么将公开演示和服务端分离](docs/adr/0001-independent-distribution.md)
- [为什么由投保单状态驱动异步处理](docs/adr/0002-state-transitions.md)
- [为什么采用精简四模块拓扑](docs/adr/0003-lean-module-topology.md)
- [为什么确定性核保槽位由代码驱动](docs/adr/0004-deterministic-underwriting-slots.md)
- [为什么提交锁价快照并联动淘汰聚合缓存](docs/adr/0005-pricing-snapshot-and-cache-invalidation.md)
- [为什么用 TTL/DLX 延迟消息关闭超时投保单](docs/adr/0006-full-stack-delayed-close.md)

本仓库代码、插画与虚构示例采用 [MIT](LICENSE) 许可。第三方库、容器镜像、模型权重和外部服务适用各自许可与条款，仓库不分发模型权重、课程文件或服务凭据。
