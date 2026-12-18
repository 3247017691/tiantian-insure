# 天天有保 · Tiantian Insure

一个可以从试算一路走到查单的开源保险教学项目。Java 管理产品、计费和投保状态，Python 助手通过 MCP 调用核保工具，通过 A2A 查询虚构条款。

**[打开交互演示](https://3247017691.github.io/tiantian-insure/)**　·　[本地与全栈运行](docs/stack.md)　·　[实测记录与限制](docs/verification.md)　·　[业务术语](GLOSSARY.md)

[![天天有保的试算工作台与小保助手](docs/preview.png)](https://3247017691.github.io/tiantian-insure/)

## 三分钟体验

1. 选「住院医疗」，把 28 岁改成 31 岁。30 万保额的示例年交保费会从 360 元变成 540 元，展开「查看试算过程」可见年龄系数。
2. 提交投保单并模拟支付，在助手里选「查保单」。打开「运营看板」修改基础费率，再看已出单的金额是否保留。
3. 让助手核保，选择虚构年龄 56 岁和「否」，会转人工复核。再用 28 岁重试，对比两次结果。

GitHub Pages 使用浏览器本地样例，所有交互均在前端完成。要看真实跨服务调用，运行下面的本地版。产品和数据均为虚构，请勿输入个人资料。

## 快速启动

准备 JDK 17、Maven 3.9、Python 3.12 或 3.13 和 [uv](https://github.com/astral-sh/uv)。从根目录运行以下命令，无需模型密钥或 Docker。首次构建需要下载依赖。

```bash
git clone https://github.com/3247017691/tiantian-insure.git
cd tiantian-insure
uv run --python 3.13 --with-requirements agent/requirements.txt python scripts/start.py
```

访问 [http://127.0.0.1:8180](http://127.0.0.1:8180)。启动命令末尾加 `--verify` 可以运行接口检查并退出。使用 pip、Docker、中间件、外部模型或支付宝沙箱时，参阅[运行手册](docs/stack.md)。

## 系统如何协作

```mermaid
flowchart LR
  Web[本地浏览器] --> Java[Spring Boot]
  Java --> Pricing[试算策略]
  Java --> Orders[投保与出单]
  Orders --> DB[(H2 或 MySQL)]
  Orders --> MQ[RabbitMQ 或本地任务]
  MQ --> Orders
  Java --> Graph[LangGraph]
  Graph -->|A2A| KB[条款检索]
  Graph -->|MCP| Rule[Spring AI 与 URule]
  Graph -->|本人保单与产品| Java
  KB --> Search[本地 BM25 或 Milvus 混合检索]
```

| 能力 | 代码入口 | 关键行为 |
| --- | --- | --- |
| 产品管理与试算 | [Pricing](platform/src/main/java/cn/tiantian/Pricing.java) · [Api](platform/src/main/java/cn/tiantian/Api.java) | MyBatis-Plus 管理产品，按险种路由，校验参数、计算系数，用 BigDecimal 处理保费和五年储蓄示例 |
| 投保与支付 | [Orders](platform/src/main/java/cn/tiantian/Orders.java) · [Sandbox](platform/src/main/java/cn/tiantian/Sandbox.java) | 联合唯一键防重、异步受理、过期关单、支付条件更新、沙箱 RSA2 验签 |
| 业务中间件 | [Infrastructure](platform/src/main/java/cn/tiantian/Infrastructure.java) · [全栈配置](platform/src/main/resources/application-full.properties) | Spring Cloud Alibaba 注册到 Nacos。RabbitMQ 受理申请，XXL-JOB 计算每天的浏览量、访客数和活跃会员数 |
| 五个助手子图 | [advisor.py](agent/advisor.py) · [Screening](platform/src/main/java/cn/tiantian/Screening.java) | 问答、核保、推荐、查单、闲聊。规则路由、指代追问、卡片恢复、Spring AI MCP 调用 URule 断言。全栈版启用 LangChain 模型兜底和 PostgreSQL 检查点 |
| 独立知识服务 | [A2A](agent/knowledge_service.py) · [文档与改写](agent/search.py) · [混合检索](agent/hybrid.py) | 本地 BM25 检索。全栈提供 OCR、Redis、四种改写、BGE-M3、Milvus 稠密与稀疏向量及 BM25 融合、重排 |
| 评测与回归 | [保险样本](agent/cases.json) · [评测脚本](agent/evaluate.py) · [接口检查](scripts/smoke.py) | 预期章节命中、RAGAS 忠实度和上下文召回率、跨进程业务验证 |

**已验证的范围**包括本地三进程联调、独立数据库联调、全套七容器中间件与 DeepSeek + Milvus 混合检索全栈联调、12 题 RAGAS 评测及反例校验，以及支付宝沙箱 RSA2 签名与回调验签单元测试；真实沙箱买家登录付款及公网 HTTPS 异步通知尚未实测。详见[实测记录](docs/verification.md)。

## 设计取舍与许可

- [为什么将公开演示和服务端分离](docs/adr/0001-independent-distribution.md)
- [为什么由投保单状态驱动异步处理](docs/adr/0002-state-transitions.md)

本仓库代码、插画与虚构示例采用 [MIT](LICENSE) 许可。第三方库、容器镜像、模型权重和外部服务适用各自许可与条款，仓库不分发模型权重、课程文件或服务凭据。
