# 实测记录

这里的结果来自独立开源实现，所有样本均为虚构。未进行生产压测、真实投保或真实扣款。表中数字均可通过「复现方式」一节的命令复核，或追溯至仓库内固化产物（[benchmarks.md](benchmarks.md)、[site/data/benchmarks.json](../site/data/benchmarks.json)、[评测报告](evaluation/report.md)、[ablation.json](evaluation/ablation.json)、[evaluation.json](../site/data/evaluation.json)）。

| 检查 | 结果 |
| --- | --- |
| Java 构建与单元测试 | 本机执行 `mvn -B -f platform/pom.xml clean test`（及 `clean package`）通过：共 76 项 JUnit 测试，0 失败 0 错误。分模块为 `common` 7 项（`LocalOrderDispatcherTest` 1、`LocalLockProviderTest` 2、共享服务客户端/负载均衡解析 4）、`gateway` 9 项（`GatewayRoutingTest` 8、`FullProfileRoutesTest` 1）、`insurance` 50 项（`FlowTest` 3、`CatalogPricingHttpTest` 7、`OrderUnderwritingHttpTest` 9、`OrderLifecycleHttpTest` 2、`OrderReviewTimeoutHttpTest` 3、`OrderLockFallbackTest` 1、`OrderSyncAcceptTest` 1、`AdminCatalogHttpTest` 6、`CatalogCacheHttpTest` 1、`MetricsHttpTest` 1、`OrderDispatchSignalTest` 3、`RabbitTopologyTest` 5、`RedissonLockProviderTest` 5、`SandboxTest` 3）、`rule` 10 项（`UnderwritingMcpSseTest` 8、`RuleMcpSseTest` 1、`RulePlaceholderResolutionTest` 1）。覆盖四步试算、参数/因子校验、改价与缓存联动失效、幂等与 8 路并发重复提交、锁等待超时回退数据库唯一键兜底、同步受理基线与异步受理、核保结论联动（422 拒保、人工复核审批、短复核期限超时自动关单与过期审批 409）、不可变锁价快照、延迟关单消息与 Rabbit 拓扑、Redisson 锁、仅暴露两个标准化工具的 MCP SSE 以及支付宝沙箱 RSA2 签名与回调 |
| Python 单元测试 | `python -m unittest discover -s agent/tests -q` 共 99 项通过（0 失败 0 错误），覆盖确定性核保槽位状态机与边界问法、五意图子图、检索策略路由与缓存隔离、结构化切分与扫描件 OCR 回退、50 题数据集契约、评测聚合/合并/报告、性能基准 CLI（含 H2 聚合实测、替身网关与多模式元数据）、离线 JS 引擎与服务端目录/核保范围/算例三态边界一致性、前端/CI 交付契约及仓库卫生扫描 |
| 本地无 Docker 联调 | 执行 `ADMIN_TOKEN=<本地令牌> APP_TTL=5 python scripts/start.py --skip-build --verify` 通过：网关静态工作台与 `/sse` 规则路由、六产品十二方案与多方案试算、非法参数 400、运营改价后聚合缓存与列表缓存联动失效、运营改价/下架后不可变锁价快照隔离、事件幂等与 PV/UV/DAU、幂等下单与 409、异步受理、拒保结论 422 拦截、人工复核审批放行后支付出单、知识问答 `DIRECT`/`DECOMPOSE` 策略路由与缓存命中标记、非保险/提示词注入拦截、确定性槽位卡片与「我有乙肝，其他都没有」边界问法、延迟关单（`PENDING` 到期转 `CLOSED` 且已出单保持 `ISSUED`） |
| 性能基准 | `scripts/benchmarks.py` 在 2026-12-20 本机单机（Windows 11、16 逻辑核、约 15.7 GB 内存、Python 3.13.9、Java 21.0.12.1）实测，并把本地模式与中间件模式结果合并写入 [benchmarks.md](benchmarks.md) 与 [site/data/benchmarks.json](../site/data/benchmarks.json)。**本地模式**（H2 内存库 + `LocalOrderDispatcher` + 进程内 `MemoryCache`）：同步受理直落 PENDING 基线（`APP_SYNC_ACCEPT=true`）P50 `10.925 ms` / P95 `13.397 ms`；异步默认路径同步写库返回 QUEUED P50 `9.067 ms` / P95 `11.45 ms`，异步受理（提交→PENDING）P50 `19.41 ms` / P95 `22.884 ms`（增量 P50 `10.132 ms` / P95 `12.042 ms`）；明细实时聚合单日 P50 `10.655 ms` / P95 `14.873 ms` 对比日汇总表单日查询 P50 `0.224 ms` / P95 `0.325 ms`，近 7 日明细聚合 P50 `43.193 ms` / P95 `90.514 ms` 对比日汇总看板查询 P50 `0.215 ms` / P95 `0.403 ms`；FAQ 缓存未命中 P50 `33.335 ms` / P95 `191.855 ms`，命中 P50 `27.452 ms` / P95 `42.535 ms`，端到端平均提速 `2.41×`。**中间件模式**（WSL Ubuntu Docker Compose 全新项目名，MySQL 8.4.8 + RabbitMQ 4 + Redis 8.10.2 + PostgreSQL/Nacos/XXL-JOB 六容器 + 本地 BM25）：同步受理直落 PENDING 基线 P50 `27.53 ms` / P95 `36.276 ms`；同步入库（返回 QUEUED）P50 `22.155 ms` / P95 `26.287 ms`，RabbitMQ 异步受理（提交→PENDING）P50 `32.468 ms` / P95 `38.624 ms`（增量 P50 `10.575 ms` / P95 `12.682 ms`）；明细实时聚合单日 P50 `20.413 ms` / P95 `21.783 ms` 对比日汇总表单日查询 P50 `0.645 ms` / P95 `0.895 ms`，近 7 日明细聚合 P50 `98.098 ms` / P95 `104.552 ms` 对比日汇总看板查询 P50 `0.695 ms` / P95 `0.845 ms`；Redis FAQ 缓存未命中 P50 `41.08 ms` / P95 `184.472 ms`，命中 P50 `42.765 ms` / P95 `55.39 ms`，端到端平均提速 `1.75×`。投保单均 30 次迭代（预热 3、轮询 2 ms），聚合 50000 条合成明细 / 7 天 × 15 次迭代，FAQ 5 题 × 命中重复 5 次；中间件基准结束后已用 `scripts/start.py --middleware --down` 停止并移除容器。均为本机回环与合成数据，不代表生产 SLA |
| 50 题评测与 RAGAS 消融 | 使用 `deepseek-flash`（裁判与生成）、本地 BGE-M3（Embedding 与稠密/稀疏向量）、`bge-reranker-large` 与 Milvus 三路混合检索，对 50 道原创虚构题（单跳 16、多跳 12、免责陷阱 8、未覆盖拒答 8、非保险拦截 6；语料 80 切片）执行三组消融，固化于 [评测报告](evaluation/report.md) 与 [ablation.json](evaluation/ablation.json)。`BM25`：Hit@1 `0.639`、Hit@3 `0.944`、Faithfulness `0.772`、Answer Relevancy `0.895`、Context Precision `0.704`、Context Recall `0.940`；`Dense-Only`：`0.528` / `0.917` / `0.802` / `0.922` / `0.694` / `0.940`；`Hybrid + Rerank`：`0.694` / `0.944` / `0.764` / `0.945` / `0.743` / `0.972`。三组拒答准确率与非保险拦截率均为 `1.000`。报告记录 4 个 Bad Case 的归因、改进措施与定向复测结果（M01、M08、S16 已改善验证通过，M11 仍待优化），预算代理账本累计 `5.66 元`（上限 `9.5 元`）。无密钥本地 BM25 回归 `python agent/evaluate.py` 输出 `n=50 hit1=0.639 hit3=0.944`。该数据集为原创虚构小样本，不能直接推导线上效果 |
| 七中间件全栈联调 | 在 WSL Ubuntu 的 Docker Compose v2 上使用全新项目名 `tti_v2_final`、`APP_TTL=5`、`ADMIN_TOKEN` 与 `STACK=full`（本地 BGE-M3、`bge-reranker-large`、`deepseek-flash` 经本地预算代理）执行 `scripts/start.py --full --skip-build --verify`，退出码 0。七个容器全部拉起：MySQL 8.4.8、PostgreSQL 17.9、Redis 8.10.2、RabbitMQ 4（management）、Nacos 2.4.3、XXL-JOB 2.4.1、Milvus 2.6.5，另有 3 个 Java 服务与 2 个 Python 服务。业务链路全部通过：网关静态/API/`/sse` 路由、多方案试算与 400 校验、运营改价后聚合/列表缓存失效、不可变锁价快照与下架隔离、幂等下单与 409、RabbitMQ `tiantian.apply` 异步受理、拒保 422、人工复核审批放行后支付出单、`DIRECT`/`DECOMPOSE` 策略与缓存标记、槽位边界「我有乙肝，其他都没有」拒保、延迟关单（`PENDING` 到期转 `CLOSED` 且已出单保持 `ISSUED`）、事件幂等与日汇总指标。中间件状态核验输出原文为：Nacos 三服务实例健康（`tiantian-gateway` 8180、`tiantian-insurance` 8183、`tiantian-rule` 8184），PostgreSQL 找到 63 个会话检查点，Redis 问答缓存 3 条（`tti:faq:hybrid-deepseek-flash:*`）与产品聚合缓存键存在，RabbitMQ 三队列（`tiantian.apply`、`tiantian.close`、`tiantian.close.delay`）、三交换机与绑定正常且延迟队列 TTL 为 5000 ms（等于 `APP_TTL × 1000`），XXL-JOB 任务 `aggregateVisits`、`compensateOrders` 已启用且日志出现两个任务被执行器注册并触发（全栈模式下 `daily` 表仅由 XXL-JOB 刷新，冒烟等到日汇总 PV/UV/DAU 增长后通过），Milvus 集合 `tti_6833d1ee4db92412` 含 80 个切片与 `dense`（COSINE）/`sparse`（IP）/`keyword`（BM25）三路索引。验证结束后已用 `scripts/start.py --down` 停止并移除容器 |
| 无头浏览器界面巡检 | `node scripts/ui-check.cjs`（静态服务器 + GitHub Pages 离线引擎）与 `node scripts/ui-check.cjs --live --url http://127.0.0.1:8180/`（真实网关本地栈）均通过桌面 1440×960 与移动 390×844 视口检查：六产品切换、多方案试算与四步拆解、储蓄给付计划、AI 顾问五意图与证据抽屉、确定性核保槽位/结果卡片与一键带入、投保支付与锁价快照、运营改价/改因子/上下架/人工复核/指标、报告面板 50 题 RAGAS 消融与基准表（`#report-benchmarks-table` 含同步入库/实时聚合/未命中及 P50/P95 行）；移动端无横向溢出、无未捕获页面/控制台错误，截图写入忽略目录 `.runtime/ui-check/` |
| 静态语法与仓库卫生 | `find site -name '*.js' -print0 \| xargs -0 -n1 node --check` 与 `node --check scripts/ui-check.cjs` 全部通过；对全部已跟踪及未忽略新文件执行个人绝对路径、课程仓库痕迹、API Key/私钥模式扫描（同时作为 `agent/tests/test_delivery_contract.py` 用例运行；`.mimosa/` 与 `.scratch/` 已列入 `.gitignore`）结果 0 命中 |
| 支付宝沙箱 | `SandboxTest`（3 项 JUnit）使用临时生成的两组 3072 位 RSA 密钥（`SecureRandom`，不写入文件、不请求外部网关）验证了：沙箱模式下模拟支付返回 403；SDK 生成 `openapi-sandbox.dl.alipaydev.com` 支付链接并可使用独立商户公钥验签 RSA2 签名、金额与投保单号一致；回调接口拒绝篡改签名及错误 `app_id`/`seller_id`/`trade_status`/`total_amount`/`out_trade_no`；合法回调幂等出单一次；人工复核投保单在审批前禁止沙箱支付、审批通过后可单次出单。因未提供真实沙箱应用凭证和公网 HTTPS 回调转发，真实沙箱买家登录付款及公网异步通知到达尚未实测 |

## 复现方式

```bash
# 1. Java 全模块构建与测试（76 项）
mvn -B -f platform/pom.xml clean test

# 2. JS 静态语法、Python 单元测试（99 项）、本地 50 题 BM25 回归
find site -name '*.js' -print0 | xargs -0 -n1 node --check
node --check scripts/ui-check.cjs
python -m unittest discover -s agent/tests -q
python agent/evaluate.py

# 3. 本地无 Docker 启动并运行 V2 全链路冒烟
ADMIN_TOKEN=local-admin-token APP_TTL=5 python scripts/start.py --skip-build --verify

# 4. 本机三组性能基准（本地 + 中间件，合并写入报告；中间件需 WSL Docker 并结束后 --down）
python scripts/benchmarks.py --skip-build --output-json .runtime/bench-local.json --output-md .runtime/bench-local.md
TT_WSL_DISTRO=Ubuntu COMPOSE_PROJECT_NAME=tti_v2_bench python scripts/benchmarks.py --middleware --skip-build --output-json .runtime/bench-middleware.json --output-md .runtime/bench-middleware.md
TT_WSL_DISTRO=Ubuntu COMPOSE_PROJECT_NAME=tti_v2_bench python scripts/start.py --middleware --down
python scripts/benchmarks.py --merge-inputs .runtime/bench-local.json,.runtime/bench-middleware.json

# 5. 无头浏览器离线巡检；本地栈运行时执行实时巡检
node scripts/ui-check.cjs
ADMIN_TOKEN=local-admin-token UI_ADMIN_TOKEN=local-admin-token \
  APP_RATE_LIMIT_REQUESTS=2000 node scripts/ui-check.cjs --live --url http://127.0.0.1:8180/

# 6. 七中间件全栈启动并运行全链路冒烟（含 Nacos/PostgreSQL/Redis/RabbitMQ/XXL-JOB/Milvus 核验）
python scripts/start.py --full --verify
python scripts/start.py --down
```

## 复现边界

- **本地无 Docker 模式**：H2 内存库、JVM 锁、内存调度器、进程内缓存与本地 BM25，不需要模型权重、聊天模型密钥或 Docker。
- **中间件 / 全栈模式**：中间件模式拉起 MySQL 8.4.8、PostgreSQL 17.9、Redis 8.10.2、RabbitMQ 4、Nacos 2.4.3、XXL-JOB 2.4.1 六个容器，业务侧使用 Redis 分布式锁/缓存与 PostgreSQL 检查点，检索仍为本地 BM25；全栈模式额外拉起 Milvus 2.6.5，并由本地 BGE-M3、`bge-reranker-large` 与受预算代理保护的聊天模型完成三路混合检索和生成。运行前需按 [docs/stack.md](stack.md) 准备模型目录与兼容 OpenAI 的环境变量；本机实测使用 2026-12-19/20 的本机单机环境，延迟与容器资源相关。
- **Windows + WSL Docker**：可设置 `TT_WSL_DISTRO`（如 `Ubuntu`）叠加 `scripts/compose.wsl.yaml`，使容器内 XXL-JOB 经本机回环访问 Windows 执行器；更换 `APP_TTL` 时应使用新的 `COMPOSE_PROJECT_NAME` 避免复用旧 TTL 的 RabbitMQ 数据卷。所有容器与中间件仅监听 `127.0.0.1`。
- **模型与预算**：RAGAS 评测与全栈问答只向受本地预算代理保护的聊天模型提交原创虚构条款与问题，代理累计用量上限 9.5 元；模型权重和密钥不进入仓库。
- **支付宝沙箱**：自动测试仅覆盖本地 RSA2 签名/验签与回调幂等逻辑；使用真实沙箱买家付款与异步回调时，需自行提供沙箱应用凭证及公网 HTTPS 回调转发。
- **演示数据与范围**：演示访客使用随机 UUID 隔离数据，持有该标识即可读取对应的虚构申请；真实用户认证、核保合规审查、真实保全、理赔打款和财务对账不在本教学系统范围内。
