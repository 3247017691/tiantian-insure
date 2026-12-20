# 启动与验证

本项目有本地无 Docker、中间件（六容器 + 本地 BM25）与全栈（七容器 + Milvus）三种运行方式。所有组件默认只监听本机回环地址，仅使用虚构演示数据。

## 本地版

使用 JDK 17、Maven 3.9、Python 3.12 或 3.13。首次安装与构建需要联网。从仓库根目录运行以下命令。

```bash
python -m venv .venv
# Linux 或 macOS
source .venv/bin/activate
# Windows PowerShell 改用 .\.venv\Scripts\Activate.ps1
python -m pip install -r agent/requirements.txt
python scripts/start.py
```

`scripts/start.py` 会构建 `common / gateway / insurance / rule` 四个 Maven 模块，并启动两个 Java 进程、两个 Python 进程和统一网关，共五个本地进程：

| 进程 | 端口 | 职责 |
| --- | --- | --- |
| 统一网关（`gateway`） | 8180 | 托管 `site/` 工作台静态资源，转发 `/api/**`、`/api/chat` 与 `/sse` `/mcp/**` |
| AI 助手（`advisor`） | 8181 | LangGraph 五意图子图、核保槽位状态机、调用 MCP/A2A/Http API |
| A2A 知识服务（`knowledge_service`） | 8182 | 本地 BM25 条款检索与进程内问答缓存 |
| 核心保险服务（`insurance`） | 8183 | 产品目录与四步试算、投保单状态机、锁价快照、运营接口、埋点与日汇总 |
| 核保规则服务（`rule`） | 8184 | URule 规则资产、核保结论持久化、Spring AI MCP Server（SSE） |

本地版使用 H2 内存库、JVM 锁、内存调度器与进程内缓存，不依赖 Docker、模型密钥或外部服务。按 Ctrl+C 停止应用。重新构建前先退出旧进程。

运营接口（改费率/因子/方案/上下架、人工复核审批）要求启动前设置环境变量 `ADMIN_TOKEN`，并在运营看板输入同一令牌；未设置、缺失或错误统一返回 403。延迟关单在本地由内存补偿调度器按 `app.ttl` 秒（环境变量 `APP_TTL`，默认 900）执行；人工复核期限由 `app.review-ttl` 秒（环境变量 `REVIEW_TTL`，默认 86400）控制，复核超时由同一补偿扫描条件关单。进行快速端到端验证时建议设 `APP_TTL=5`。

```bash
# 不启动常驻服务：构建并启动本地栈、运行 V2 全链路冒烟后自动停止
ADMIN_TOKEN=local-admin-token APP_TTL=5 python scripts/start.py --verify
# 已构建 jar 时跳过重复构建（CI 与本地复验常用）
ADMIN_TOKEN=local-admin-token APP_TTL=5 python scripts/start.py --skip-build --verify
# 验证已运行的本地服务
ADMIN_TOKEN=local-admin-token python scripts/smoke.py
# 本地 50 题 BM25 回归
python agent/evaluate.py
# 本机三组性能基准（自动启动本地栈并写入 site/data/benchmarks.json 与 docs/benchmarks.md）
python scripts/benchmarks.py
python scripts/benchmarks.py --skip-build --no-start
```

`scripts/smoke.py` 覆盖：网关静态资源与 `/sse` 路由、六产品/十二方案详情与因子、多方案试算与非法参数 400、运营改价后聚合/列表缓存失效（需 `ADMIN_TOKEN`）、事件幂等与 PV/UV/DAU、幂等下单与 409 冲突、异步受理、拒保结论 422 拦截、人工复核审批放行→支付→出单、人工复核期间禁止支付、运营改价/下架后的不可变锁价快照、延迟关单（`PENDING→CLOSED` 且已出单保持 `ISSUED`）、确定性槽位边界问法「我有乙肝，其他都没有」、知识问答策略路由与缓存命中标记。未设置 `ADMIN_TOKEN` 时会打印跳过说明。

## 中间件版

要求在同一个终端能运行 Docker Compose v2、Java、Maven 和 Python。Windows 可使用 Docker Desktop，或在同一个 WSL 发行版内安装 Docker 后设置环境变量 `TT_WSL_DISTRO`（例如 `TT_WSL_DISTRO=Ubuntu`），启动脚本会自动叠加 `scripts/compose.wsl.yaml`，让容器内的 XXL-JOB 通过本机回环访问 Windows 执行器。脚本首次下载 [XXL-JOB 2.4.1 初始化 SQL](https://github.com/xuxueli/xxl-job/blob/2.4.1/doc/db/tables_xxl_job.sql)，通过固定 HTTPS 主机/路径允许列表并校验 SHA-256 后，在新数据卷添加示例任务。私有口令随机生成到忽略目录 `.runtime/`，保留数据卷时请保管这些文件。

```bash
python scripts/start.py --middleware --verify
python scripts/start.py --middleware
# 退出应用后，单独停止容器，保留数据卷
python scripts/start.py --down
```

| 服务 | 宿主机端口 | 用途 |
| --- | --- | --- |
| MySQL | 23306 | 产品、投保单、访问事件、日汇总与 XXL-JOB 调度库 |
| PostgreSQL | 15432 | LangGraph 检查点和中断恢复 |
| Redis | 26379 | 下单 Redisson 分布式锁、产品聚合缓存与按检索模式/模型/知识库版本/问题摘要隔离的问答缓存（1 小时过期） |
| RabbitMQ | 15672（AMQP）· 15674（HTTP Management） | `tiantian.apply` 异步受理；`tiantian.close.delay` 队列级 TTL + DLX 触发 `tiantian.close` 条件关单；Management API 供冒烟检查队列/交换机/绑定参数 |
| Nacos | 18848、19848 | Spring Cloud Alibaba 服务注册发现，配置来自本项目 |
| XXL-JOB | 18080、19999 | 调度中心与 Java 执行器；`aggregateVisits` 预统计 PV/UV/DAU，`compensateOrders` 兜底关单与重投队列 |
| Milvus | 19530（仅全栈版） | 全栈版使用内嵌 etcd 和本地存储，建立稠密、稀疏与 BM25 三路索引 |

XXL-JOB 容器通过 `host.docker.internal:19999` 回连执行器。确保本机防火墙允许 Docker 网段访问该端口，避免对公网开放。可在任务参数中传入 ISO 日期重算历史日。管理控制台仅用于隔离的本机开发，使用上游初始化账号，首次启动后请修改密码。RabbitMQ Management API（15674）使用 `tiantian` 与 `.runtime/STACK_PASSWORD` 中的随机口令访问，仅绑定 127.0.0.1。不要把未加固的 Nacos 或演示服务部署到公网。

中间件版使用 Java 全栈 profile：下单先以 Redisson 按访客与幂等请求号加锁，再由数据库联合唯一键兜底；`QUEUED` 投保单立即投递到 `tiantian.apply` 异步受理。进入 `PENDING`（含人工复核通过）时投递到 `tiantian.close.delay`，其队列级 `x-message-ttl` 取自 `app.ttl` 秒，到期经 `tiantian.close.exchange` 的 `close` 路由键进入 `tiantian.close` 条件关单，不影响已出单 `ISSUED`。延迟队列不绑定消费者；在已持久化的 RabbitMQ 数据卷上修改 `app.ttl` 会导致队列参数不一致，请清理队列或使用新的 Compose 项目名/数据卷（例如 `COMPOSE_PROJECT_NAME=tti_v2_final`）。Python 侧仍保持 `STACK=local` 的本地 BM25 检索与内存检查点。

## 全栈版

在同一个虚拟环境中安装 `python -m pip install -r agent/requirements-full.txt`。准备以下环境变量，路径和密钥均留在本机。全栈运行会向指定模型接口提交演示问题和条款，使用计费模型可能产生费用，建议配合本地预算代理并设置上限。请仅使用有权处理的虚构资料。

| 变量 | 值 |
| --- | --- |
| `BGE_PATH` | 本地 [BGE-M3](https://huggingface.co/BAAI/bge-m3) 目录，包含 sparse_linear.pt、分词器和基础权重 |
| `RERANK_PATH` | 本地 [bge-reranker-large](https://huggingface.co/BAAI/bge-reranker-large) 模型目录 |
| `OPENAI_BASE_URL` | 兼容 OpenAI 的聊天模型地址，含版本路径 |
| `OPENAI_API_KEY` | 对应的服务端密钥 |
| `LLM_MODEL` | 模型服务支持的聊天模型标识，评测还需支持结构化输出 |
| `ADMIN_TOKEN` | 可选；运营改价、人工复核与冒烟中相关验证所需的管理令牌 |
| `APP_TTL` | 可选；支付期限秒数（默认 900）；端到端验证延迟关单建议设为 `5` |
| `REVIEW_TTL` | 可选；人工复核期限秒数（默认 86400）；复核超时由补偿扫描条件关单 |
| `COMPOSE_PROJECT_NAME` | 可选；建议使用新项目名（如 `tti_v2_final`）避免旧 schema 数据卷 |
| `TT_WSL_DISTRO` | 可选；Windows 下指定已安装 Docker 的 WSL 发行版（如 `Ubuntu`） |

```bash
# 首次构建后可用 --skip-build 缩短重复启动时间
python scripts/start.py --full --verify
python scripts/start.py --full
# 关闭应用后可以单独评估，避免重复加载模型
python scripts/start.py --full --evaluate
# 复用已启动的全栈服务运行基准（清理 Redis FAQ 缓存后测量并写报告）
python scripts/benchmarks.py --full --skip-build --no-start
python scripts/start.py --down
```

全栈模式下三个 Java 服务注册到 Nacos，网关通过 `lb://tiantian-insurance` 与 `lb://tiantian-rule` 负载均衡；Python 助手的检查点写入 PostgreSQL，知识缓存写入 Redis，检索与生成使用本地 BGE-M3、交叉编码器重排、Milvus 三路检索和聊天模型。`--full --verify` 的冒烟除业务链路外还会核验：Nacos 三服务健康实例、PostgreSQL 会话检查点、Redis 问答缓存与产品聚合缓存键、RabbitMQ 三队列（含延迟队列 TTL/DLX 参数）与三交换机/绑定、XXL-JOB 管理端可达及两个任务已启用、Milvus 集合切片数与 `dense`（COSINE）/`sparse`（IP）/`keyword`（BM25）三路索引。`--middleware` 模式复用同一冒烟并跳过未启动的 Milvus 检查。

复核超时：Java 服务对处于 `UNDERWRITING_REVIEW` 的投保单按建单时写入的 `expires = now + app.review-ttl`（环境变量 `REVIEW_TTL`，默认 86400 秒）计时；本地调度器与全栈 XXL-JOB `compensateOrders` 补偿扫描会条件关单已过期的复核投保单，审批通过/拒绝则分别流转到 `PENDING`（重置 `app.ttl` 支付窗口）或 `CLOSED`。

知识目录支持多文档 Markdown、TXT 与 PDF（含 `scripts/make_scan_pdf.py` 生成的纯图片扫描件及其 OCR sidecar）。扫描页文本不足 30 字时触发 RapidOCR，缺失 full 依赖时回退旁路文本；切片按标题层级与表格/列表边界结构化切分，单块最多 560 字、重叠 60 字，并保留文档、产品、章节与表格元数据。更换语料后重启，按语料内容摘要校验 Milvus 集合，摘要或切片数不一致时重建并重写全部切片。更换模型时请使用新的隔离数据库或更新集合版本。检索使用原问题和四路改写，分别送入稠密、稀疏、BM25，按 RRF 融合并去重，交叉编码器重排后取三条证据。

评测集在 [cases.json](../agent/cases.json)，共 50 道原创虚构题（单跳事实、多跳对比、责任免除陷阱、知识库未覆盖拒答、非保险拦截五类），检索命中按预期来源编号前缀判断。`agent/evaluate.py` 支持 `--backend bm25|dense|hybrid` 或 `--configs bm25,dense,hybrid` 选择消融配置，`--ragas` 启用本地 BGE-M3 作为 Embedding 后端的四指标判分（Faithfulness、Answer Relevancy、Context Precision、Context Recall），`--strictness`、`--max-contexts`、`--concurrency`、`--case-ids`、`--report`、`--markdown-report` 控制成本与定向复测；每次质量评测都绕过 FAQ 缓存重新检索与生成，另外单独测量 FAQ 缓存未命中/命中延迟。三组消融可逐配置分进程运行后用 `--merge --reports ...` 合并，`docs/evaluation/ablation.json` 与 [评测报告](evaluation/report.md) 为已固化的 50 题实测结果（含 Bad Case 归因、改进复测与预算记录），可直接供前端与 README 引用。无密钥的本地 BM25 快速回归只需运行 `python agent/evaluate.py`；通过 `scripts/start.py --full --evaluate` 运行时仍会将单配置报告写入 `.runtime/evaluation.json`。

性能基准脚本 `scripts/benchmarks.py` 默认在本地 H2 + 本地调度器 + 进程内缓存上测量三组对比并将结果写入 `site/data/benchmarks.json` 与 [benchmarks.md](benchmarks.md)；`--middleware` 在六容器中间件栈（MySQL + RabbitMQ + Redis + Nacos + XXL-JOB + 本地 BM25）上测量投保单 RabbitMQ 异步受理、MySQL 聚合（使用历史基准日期并在结束后清理）与 Redis FAQ 缓存，`--full` 使用七容器全栈与模型；`--merge-inputs` 可把本地与中间件/全栈 JSON 报告合并为多环境报告。可用 `--aggregate-only`、`--http-only`、`--no-start` 分项或复用已启动服务；中间件基准结束后用 `python scripts/start.py --middleware --down` 停止并移除容器。

## 支付宝沙箱

默认走本地模拟支付。中间件或全栈版启动前，设置 `ALIPAY_ENABLED=true`，配置沙箱的 `ALIPAY_APP_ID`、`ALIPAY_SELLER_ID`、`ALIPAY_PRIVATE_KEY`、`ALIPAY_PUBLIC_KEY` 和 `ALIPAY_NOTIFY_URL`。私钥为应用私钥，验签使用支付宝公钥。使用独立的沙箱应用和沙箱买家。网关固定为[支付宝沙箱](https://aipay.alipay.com/article/3725)，仅将 HTTPS 回调路径转发到本地 `POST /api/alipay/notify`。

选择待支付投保单，进入沙箱页面付款。核验应用、卖家、签名、交易状态、金额、投保单和期限后出单。重新加载保单页确认结果。启用沙箱时模拟支付端点返回 403。自动检查仅验证签名链接和模拟端点禁用，买家操作及通知到达需单独验证。逾期到账需人工对账，未实现退款。
