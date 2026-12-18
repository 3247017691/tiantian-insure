# 实测记录

这里的结果来自独立开源实现，所有样本均为虚构。未进行生产压测、真实投保或真实扣款。

| 检查 | 结果 |
| --- | --- |
| JDK 17，Maven package | 6 个 JUnit 用例通过（`FlowTest` 4 项、`SandboxTest` 2 项），覆盖试算、URule 边界、8 路并发重复提交、错误金额、重复确认、关单，以及沙箱模拟禁用（403）、SDK RSA2 签名与独立验签、篡改/错参回调拒绝和合法回调单次幂等出单 |
| 三进程联调 | H2 本地版执行 `scripts/start.py --verify`，完成投保、支付、访客隔离、查单、A2A、MCP 两次追问、取消与统计 |
| 独立数据库联调 | 用 MySQL 8.4.8、PostgreSQL 17.9、Redis 8.10.2 替换本地存储后再次完成接口检查。核对到 1 份已出单申请、54 个检查点、1 条 FAQ 缓存。相同访问事件发送两遍，PV、UV、DAU 均为 1 |
| Chrome | 1440 px 和 390 px 页面检查，浏览器版与本地联调版均完成试算、模拟付款、查单、核保。浏览器版还验证了修改费率后重算 |
| 模型组件 | 对中文样例运行 BGE-M3，得到 1024 维稠密向量和 9 个稀疏权重。重排模型将相关句排在两条示例的第一位。RapidOCR 识别出自制扫描页的「晴湾住院等待期为三十天」 |
| 本地 BM25 | 7 个虚构章节、12 道手写问题，预期章节 Hit@1、Hit@3 均为 12/12。该小样本只做回归检查，无法推导线上准确率 |
| 全套中间件与全栈联调 | MySQL 8.4.8、PostgreSQL 17.9、Redis 8.10.2、RabbitMQ 4、Nacos 2.4.3、XXL-JOB 2.4.1、Milvus 2.6.5 七个容器全部拉起并通过 `scripts/start.py --full --verify`。核实 Nacos 健康实例（`tiantian-platform` 8180）、RabbitMQ `tiantian.apply` 异步受理出单、XXL-JOB `aggregateVisits` 调度与执行均返回 200 并使 `daily` 表 PV 相对变更前增长、PostgreSQL 持久化 61 个会话检查点、Redis 按检索模式与模型隔离缓存（`tti:faq:hybrid-deepseek-flash:*`）、Milvus 集合 `tti_d27d8083cd03da3b` 写入 7 条片段并建立 `dense`/`sparse`/`keyword` 三类索引；全链路完成大模型兜底路由、四路改写、混合检索重排与基于证据的生成 |
| RAGAS 评测 | 使用 `deepseek-flash`（关闭思考模式）配合本地 BGE-M3、`bge-reranker-large` 与 Milvus 三路混合检索，绕过 FAQ 缓存执行 `agent/evaluate.py --ragas`（12 道虚构保险题）：`Hit@1 = 12/12`、`Hit@3 = 12/12`、`faithfulness = 1.0`、`context_recall = 1.0`。另用错误等待期回答与无关上下文做反例校验，两项指标均判为 `0.0`。该 12 题为虚构小样本回归集，不能代表线上效果 |
| 支付宝沙箱 | `SandboxTest`（2 项 JUnit）使用临时生成的两组 2048 位 RSA 密钥验证了沙箱模式下模拟支付返回 403、SDK 生成 `openapi-sandbox.dl.alipaydev.com` RSA2 签名支付链接并独立验签通过、回调接口拒绝篡改签名及错误 `app_id`/`seller_id`/`trade_status`/`total_amount`/`out_trade_no`、合法回调幂等出单一次；并实测沙箱网关无参访问返回 HTTP 200。因未提供真实沙箱应用凭证和公网 HTTPS 回调转发，沙箱买家登录付款及公网异步通知到达尚未实测 |

## 复现边界

数据库联调在独立容器上使用本地应用模式，另外设置 `SPRING_DATASOURCE_URL`、`SPRING_DATASOURCE_USERNAME`、`SPRING_DATASOURCE_PASSWORD`、`TT_POSTGRES=1`、`PG_DSN`、`TT_REDIS=1` 和 `STACK_PASSWORD`。可以对照全栈配置的地址和端口。此时仍由进程内调度器受理投保和预统计。

在 Windows 上通过 WSL 运行 Docker Compose v2 时，可设置 `TT_WSL_DISTRO=Ubuntu`（配合 `scripts/compose.wsl.yaml` 使 `xxl` 容器经本机回环访问 Windows 执行器）。使用真实支付宝沙箱买家付款与异步回调时，需自行提供沙箱应用凭证及公网 HTTPS 回调转发。

演示访客使用随机 UUID 隔离数据，持有这个标识就能读取对应的虚构申请。真实用户认证、核保合规审查、真实保全和财务对账都不在这个教学系统的适用范围。
