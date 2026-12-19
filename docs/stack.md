# 启动与验证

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

Java 在 8180 提供网页、业务 API 和 MCP，Python 在 8181 运行助手、8182 运行 A2A 知识服务，三个端口仅监听本机。按 Ctrl+C 停止应用。重新构建前先退出旧进程。仅使用本机演示数据。要在运营看板改费率，请在启动前设置环境变量 `ADMIN_TOKEN`，然后在页面输入同一令牌。未设置时，服务端禁止修改。

```bash
# 不启动常驻服务，构建并检查后自动关闭三个应用进程
python scripts/start.py --verify
# 验证已运行的服务
python scripts/smoke.py
# 只检查检索命中
python agent/evaluate.py
```

## 中间件版

要求在同一个终端能运行 Docker Compose v2、Java、Maven 和 Python。Windows 可使用 Docker Desktop，或在同一个 WSL 发行版内安装 Docker 后设置环境变量 `TT_WSL_DISTRO`（例如 `TT_WSL_DISTRO=Ubuntu`），启动脚本会自动叠加 `scripts/compose.wsl.yaml`，让容器内的 XXL-JOB 通过本机回环访问 Windows 执行器。脚本首次下载 [XXL-JOB 2.4.1 初始化 SQL](https://github.com/xuxueli/xxl-job/blob/2.4.1/doc/db/tables_xxl_job.sql)，校验 SHA-256 后，在新数据卷添加示例任务。私有口令随机生成到忽略目录 `.runtime/`，保留数据卷时请保管这些文件。

```bash
python scripts/start.py --middleware --verify
python scripts/start.py --middleware
# 退出应用后，单独停止容器，保留数据卷
python scripts/start.py --down
```

| 服务 | 宿主机端口 | 用途 |
| --- | --- | --- |
| MySQL | 23306 | 产品、投保单、访问事件、日汇总、调度库 |
| PostgreSQL | 15432 | LangGraph 检查点和中断恢复 |
| Redis | 26379 | 下单分布式锁、产品聚合缓存与按检索模式/模型/知识库版本/问题摘要隔离的问答缓存（1 小时过期） |
| RabbitMQ | 15672 | 映射到容器内 AMQP 5672；`tiantian.apply` 异步受理，`tiantian.close.delay` TTL + DLX 触发关单 |
| Nacos | 18848、19848 | Spring Cloud Alibaba 服务注册发现，配置来自本项目 |
| XXL-JOB | 18080、19999 | 调度中心和 Java 执行器；`aggregateVisits` 预统计 PV/UV/DAU，`compensateOrders` 兜底关单与重投 |
| Milvus | 19530 | 全栈版使用内嵌 etcd 和本地存储 |

XXL-JOB 容器通过 `host.docker.internal:19999` 回连执行器。确保本机防火墙允许 Docker 网段访问该端口，避免对公网开放。可在任务参数中传入 ISO 日期重算历史日。管理控制台仅用于隔离的本机开发，使用上游初始化账号，首次启动后请修改密码。不要把未加固的 Nacos 或演示服务部署到公网。

全栈模式下单先以 Redisson 按访客与幂等请求号加锁，再由数据库联合唯一键兜底；`QUEUED` 投保单立即投递到 `tiantian.apply` 异步受理。进入 `PENDING`（含人工复核通过）时投递到 `tiantian.close.delay`，其队列级 `x-message-ttl` 取自 `app.ttl` 秒，到期经 `tiantian.close.exchange` 的 `close` 路由键进入 `tiantian.close` 条件关单，不影响已出单 `ISSUED`。延迟队列不绑定消费者；在已持久化的 RabbitMQ 数据卷上修改 `app.ttl` 会导致队列参数不一致，请清理队列或使用新的 Compose 项目名/数据卷。

## 全栈版

在同一个虚拟环境中安装 `python -m pip install -r agent/requirements-full.txt`。准备以下环境变量，路径和密钥均留在本机。全栈运行会向指定模型接口提交演示问题和条款，使用计费模型可能产生费用。请仅使用有权处理的虚构资料。

| 变量 | 值 |
| --- | --- |
| `BGE_PATH` | 本地 [BGE-M3](https://huggingface.co/BAAI/bge-m3) 目录，包含 sparse_linear.pt、分词器和基础权重 |
| `RERANK_PATH` | 本地 [bge-reranker-large](https://huggingface.co/BAAI/bge-reranker-large) 模型目录 |
| `OPENAI_BASE_URL` | 兼容 OpenAI 的聊天模型地址，含版本路径 |
| `OPENAI_API_KEY` | 对应的服务端密钥 |
| `LLM_MODEL` | 模型服务支持的聊天模型标识，评测还需支持结构化输出 |

```bash
python scripts/start.py --full --verify
python scripts/start.py --full
# 关闭应用后可以单独评估，避免重复加载模型
python scripts/start.py --full --evaluate
python scripts/start.py --down
```

知识目录支持多文档 Markdown、TXT 与 PDF（含 `scripts/make_scan_pdf.py` 生成的纯图片扫描件及其 OCR sidecar）。扫描页文本不足 30 字时触发 RapidOCR，缺失 full 依赖时回退旁路文本；切片按标题层级与表格/列表边界结构化切分，单块最多 560 字、重叠 60 字，并保留文档、产品、章节与表格元数据。更换语料后重启，按语料内容摘要校验 Milvus 集合，摘要或切片数不一致时重建并重写全部切片。更换模型时请使用新的隔离数据库或更新集合版本。检索使用原问题和四路改写，分别送入稠密、稀疏、BM25，按 RRF 融合并去重，交叉编码器重排后取三条证据。

评测集在 [cases.json](../agent/cases.json)，共 50 道原创虚构题（单跳事实、多跳对比、责任免除陷阱、知识库未覆盖拒答、非保险拦截五类），检索命中按预期来源编号前缀判断。`agent/evaluate.py` 支持 `--backend bm25|dense|hybrid` 或 `--configs bm25,dense,hybrid` 选择消融配置，`--ragas` 启用本地 BGE-M3 作为 Embedding 后端的四指标判分（Faithfulness、Answer Relevancy、Context Precision、Context Recall），`--strictness`、`--max-contexts`、`--concurrency`、`--case-ids`、`--report`、`--markdown-report` 控制成本与定向复测；每次质量评测都绕过 FAQ 缓存重新检索与生成，另外单独测量 FAQ 缓存未命中/命中延迟。三组消融可逐配置分进程运行后用 `--merge --reports ...` 合并，`docs/evaluation/ablation.json` 与 [评测报告](evaluation/report.md) 为已固化的 50 题实测结果（含 Bad Case 归因、改进复测与预算记录），可直接供前端与 README 引用。无密钥的本地 BM25 快速回归只需运行 `python agent/evaluate.py`；通过 `scripts/start.py --full --evaluate` 运行时仍会将单配置报告写入 `.runtime/evaluation.json`。

## 支付宝沙箱

默认走本地模拟支付。中间件或全栈版启动前，设置 `ALIPAY_ENABLED=true`，配置沙箱的 `ALIPAY_APP_ID`、`ALIPAY_SELLER_ID`、`ALIPAY_PRIVATE_KEY`、`ALIPAY_PUBLIC_KEY` 和 `ALIPAY_NOTIFY_URL`。私钥为应用私钥，验签使用支付宝公钥。使用独立的沙箱应用和沙箱买家。网关固定为[支付宝沙箱](https://aipay.alipay.com/article/3725)，仅将 HTTPS 回调路径转发到本地 `POST /api/alipay/notify`。

选择待支付申请，进入沙箱页面付款。核验应用、卖家、签名、交易状态、金额、订单和期限后出单。重新加载保单页确认结果。启用沙箱时模拟支付端点返回 403。自动检查仅验证签名链接和模拟端点禁用，买家操作及通知到达需单独验证。逾期到账需人工对账，未实现退款。
