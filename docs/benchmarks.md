# 本机性能基准实测（多环境对比）

> 本报告由 `scripts/benchmarks.py` 自动生成并合并多个运行模式；所有数字均来自本机单机实测，非生产压测，仅用于可复现的工程对比。

## 测试条件与环境

- 生成时间：`2026-12-20T11:23:53+00:00`
- 运行模式：多环境对比（本地 H2 内存库 + 本地调度器 + 进程内缓存 + 中间件 MySQL + RabbitMQ + Redis + Nacos + XXL-JOB + 本地 BM25）

### local · 本地 H2 内存库 + 本地调度器 + 进程内缓存

- 生成时间：`2026-12-20T11:21:31+00:00`
- 实测日期：2026-12-20（本机单机）
- 运行模式：local / 本地 H2 内存库 + 本地调度器 + 进程内缓存
- 操作系统：Windows-11-10.0.26300-SP0（AMD64）
- 运行时：Python 3.13.9，Java 21.0.12.1，CPU 16 逻辑核，内存约 15.7 GB
- 投保单受理后端：H2 in-memory + LocalOrderDispatcher (JVM 调度器)
- FAQ 缓存后端：MemoryCache (知识服务进程内)
- 条件说明：本机单机实测，非生产压测；数据仅用于可复现对比。
- 投保单基准：30 次迭代，预热 3 次，轮询间隔 2 ms
- 聚合基准：50000 条合成访问明细 / 7 天，15 次迭代，预热 3 次，引擎 H2 2.3.232 (2024-08-11)
- 聚合数据集摘要：visitors=2000、members=1000、day pv/uv/dau=7142/2000/800、week pv/uv/dau=50000/2000/800
- FAQ 基准：5 道题，命中重复 5 次

### middleware · 中间件 MySQL + RabbitMQ + Redis + Nacos + XXL-JOB + 本地 BM25

- 生成时间：`2026-12-20T11:23:53+00:00`
- 实测日期：2026-12-20（本机单机）
- 运行模式：middleware / 中间件 MySQL + RabbitMQ + Redis + Nacos + XXL-JOB + 本地 BM25
- 操作系统：Windows-11-10.0.26300-SP0（AMD64）
- 运行时：Python 3.13.9，Java 21.0.12.1，CPU 16 逻辑核，内存约 15.7 GB
- 投保单受理后端：MySQL 8.4.8 + RabbitMQ (tiantian.apply)
- FAQ 缓存后端：Redis (tti:faq:*)
- 条件说明：本机单机实测，非生产压测；数据仅用于可复现对比。
- 投保单基准：30 次迭代，预热 3 次，轮询间隔 2 ms
- 聚合基准：50000 条合成访问明细 / 7 天，15 次迭代，预热 3 次，引擎 MySQL 8.4.8
- 聚合数据集摘要：visitors=2000、members=1000、day pv/uv/dau=7142/2000/800、week pv/uv/dau=50000/2000/800
- FAQ 基准：5 道题，命中重复 5 次，测量前清理 Redis 键 0 个

## 测量口径

### 1. 同步入库 vs 异步受理

经网关 `POST /api/orders` 提交虚构投保单：「同步入库」为 `POST /api/orders` 同步完成幂等锁、四步试算、锁价快照写库并返回 `QUEUED` 的耗时；「异步受理」为从提交开始轮询 `GET /api/orders` 到状态变为 `PENDING` 的总耗时。「异步受理增量」为提交响应返回到 `PENDING` 的差值。本地模式由 `LocalOrderDispatcher` JVM 调度器完成异步受理。轮询本身会引入少量观测开销。

### 2. 明细实时聚合 vs 日汇总表预统计

使用与应用相同的 `schema.sql` 在 H2 2.3.232 (2024-08-11) 中写入 50000 条确定性合成访问事件（均匀分布在 7 个历史日期），先按日聚合写入 `daily`，再分别测量单日与近 7 日的 `visit` 明细聚合 SQL 和 `daily` 预统计查询 SQL。每次计时新建并关闭 PreparedStatement，同时将 H2 `QUERY_CACHE_SIZE` 设为 0，避免重复相同 SQL 命中结果缓存造成虚高；重复执行取分布，预热后计时。

### 3. FAQ 缓存未命中 vs 命中

经网关 `POST /api/chat` 对每道问题发起首次请求，断言响应 `route=knowledge`、带 `strategy` 且 `cache_hit=false`；随后重复同一问题并断言 `cache_hit=true` 且回答与出处一致。首次与命中均记录端到端 HTTP 延迟；本地模式使用知识服务进程内 `MemoryCache` 并依赖全新启动的测试栈保证冷缓存，中间件/全栈模式测量前清理 Redis `tti:faq:*` 键。

### 运行模式：middleware / 中间件 MySQL + RabbitMQ + Redis + Nacos + XXL-JOB + 本地 BM25

### 1. 同步入库 vs 异步受理

经网关 `POST /api/orders` 提交虚构投保单：「同步入库」为 `POST /api/orders` 同步完成幂等锁、四步试算、锁价快照写库并返回 `QUEUED` 的耗时；「异步受理」为从提交开始轮询 `GET /api/orders` 到状态变为 `PENDING` 的总耗时。「异步受理增量」为提交响应返回到 `PENDING` 的差值。中间件/全栈模式由 RabbitMQ `tiantian.apply` 队列消费完成。轮询本身会引入少量观测开销。

### 2. 明细实时聚合 vs 日汇总表预统计

使用与应用相同的 `schema.sql` 在 MySQL 8.4.8 中写入 50000 条确定性合成访问事件（均匀分布在 7 个历史日期），先按日聚合写入 `daily`，再分别测量单日与近 7 日的 `visit` 明细聚合 SQL 和 `daily` 预统计查询 SQL。每次计时新建并关闭 PreparedStatement，避免连接/语句缓存造成虚高；重复执行取分布，预热后计时。

### 3. FAQ 缓存未命中 vs 命中

经网关 `POST /api/chat` 对每道问题发起首次请求，断言响应 `route=knowledge`、带 `strategy` 且 `cache_hit=false`；随后重复同一问题并断言 `cache_hit=true` 且回答与出处一致。首次与命中均记录端到端 HTTP 延迟；本地模式使用知识服务进程内 `MemoryCache` 并依赖全新启动的测试栈保证冷缓存，中间件/全栈模式测量前清理 Redis `tti:faq:*` 键。

## 基准结果

| 模式 | 分组 | 基准项 | 场景 | 指标 | 数值 | 单位 | 说明 |
| --- | --- | --- | --- | --- | ---: | --- | --- |
| local | 投保受理（同步入库 vs 异步受理） | 同步入库（POST /api/orders 同步写库返回） | 本地模式 · n=30 · 本地 H2 + JVM 调度器 · 本机回环 | P50 | 9.511 | ms | 同步入库 = POST /api/orders 完成幂等锁、试算与锁价快照写库并同步返回；含 HTTP 回环 |
| local | 投保受理（同步入库 vs 异步受理） | 同步入库（POST /api/orders 同步写库返回） | 本地模式 · n=30 · 本地 H2 + JVM 调度器 · 本机回环 | P95 | 14.098 | ms | 同步入库 = POST /api/orders 完成幂等锁、试算与锁价快照写库并同步返回；含 HTTP 回环 |
| local | 投保受理（同步入库 vs 异步受理） | 异步受理（提交→PENDING，含队列/调度器消费） | 本地模式 · n=30 · 本地 H2 + JVM 调度器 · 本机回环 | P50 | 20.108 | ms | 提交→PENDING 全流程；经 LocalOrderDispatcher JVM 调度器 |
| local | 投保受理（同步入库 vs 异步受理） | 异步受理（提交→PENDING，含队列/调度器消费） | 本地模式 · n=30 · 本地 H2 + JVM 调度器 · 本机回环 | P95 | 23.795 | ms | 提交→PENDING 全流程；经 LocalOrderDispatcher JVM 调度器 |
| local | 投保受理（同步入库 vs 异步受理） | 异步受理增量（提交响应→PENDING） | 本地模式 · n=30 · 本地 H2 + JVM 调度器 · 本机回环 | P50 | 9.622 | ms | 提交响应到 PENDING 的差值，轮询间隔 2 ms，含轮询开销 |
| local | 投保受理（同步入库 vs 异步受理） | 异步受理增量（提交响应→PENDING） | 本地模式 · n=30 · 本地 H2 + JVM 调度器 · 本机回环 | P95 | 14.073 | ms | 提交响应到 PENDING 的差值，轮询间隔 2 ms，含轮询开销 |
| local | 聚合查询（明细实时聚合 vs 日汇总表预统计） | 明细实时聚合（visit 单日 PV/UV/DAU） | 本地模式 · n=15 · 50000 条明细 / 7 天 · H2 2.3.232 (2024-08-11) | P50 | 10.517 | ms | 扫描 visit 明细表 COUNT(*) 与 COUNT(DISTINCT visitor/member_id) |
| local | 聚合查询（明细实时聚合 vs 日汇总表预统计） | 明细实时聚合（visit 单日 PV/UV/DAU） | 本地模式 · n=15 · 50000 条明细 / 7 天 · H2 2.3.232 (2024-08-11) | P95 | 20.148 | ms | 扫描 visit 明细表 COUNT(*) 与 COUNT(DISTINCT visitor/member_id) |
| local | 聚合查询（明细实时聚合 vs 日汇总表预统计） | 日汇总表查询（daily 单日） | 本地模式 · n=15 · 50000 条明细 / 7 天 · H2 2.3.232 (2024-08-11) | P50 | 0.254 | ms | 预统计日汇总表单日点查 |
| local | 聚合查询（明细实时聚合 vs 日汇总表预统计） | 日汇总表查询（daily 单日） | 本地模式 · n=15 · 50000 条明细 / 7 天 · H2 2.3.232 (2024-08-11) | P95 | 0.848 | ms | 预统计日汇总表单日点查 |
| local | 聚合查询（明细实时聚合 vs 日汇总表预统计） | 明细实时聚合（visit 近 7 日分组） | 本地模式 · n=15 · 50000 条明细 / 7 天 · H2 2.3.232 (2024-08-11) | P50 | 31.591 | ms | visit 明细近 7 日 GROUP BY 实时聚合 |
| local | 聚合查询（明细实时聚合 vs 日汇总表预统计） | 明细实时聚合（visit 近 7 日分组） | 本地模式 · n=15 · 50000 条明细 / 7 天 · H2 2.3.232 (2024-08-11) | P95 | 44.764 | ms | visit 明细近 7 日 GROUP BY 实时聚合 |
| local | 聚合查询（明细实时聚合 vs 日汇总表预统计） | 日汇总表查询（daily 近 7 日看板） | 本地模式 · n=15 · 50000 条明细 / 7 天 · H2 2.3.232 (2024-08-11) | P50 | 0.169 | ms | 与 GET /api/metrics 相同的日汇总看板查询 |
| local | 聚合查询（明细实时聚合 vs 日汇总表预统计） | 日汇总表查询（daily 近 7 日看板） | 本地模式 · n=15 · 50000 条明细 / 7 天 · H2 2.3.232 (2024-08-11) | P95 | 0.425 | ms | 与 GET /api/metrics 相同的日汇总看板查询 |
| local | FAQ 缓存（未命中 vs 命中） | FAQ 缓存未命中（/api/chat 端到端） | 本地模式 · n=5 题 × 命中 5 次 · MemoryCache · 经网关 /api/chat | P50 | 32.066 | ms | 首次请求断言 cache_hit=false，经网关/助手/A2A 检索生成 |
| local | FAQ 缓存（未命中 vs 命中） | FAQ 缓存未命中（/api/chat 端到端） | 本地模式 · n=5 题 × 命中 5 次 · MemoryCache · 经网关 /api/chat | P95 | 214.591 | ms | 首次请求断言 cache_hit=false，经网关/助手/A2A 检索生成 |
| local | FAQ 缓存（未命中 vs 命中） | FAQ 缓存命中（/api/chat 端到端） | 本地模式 · n=5 题 × 命中 5 次 · MemoryCache · 经网关 /api/chat | P50 | 28.041 | ms | 重复请求断言 cache_hit=true 且回答与出处一致 |
| local | FAQ 缓存（未命中 vs 命中） | FAQ 缓存命中（/api/chat 端到端） | 本地模式 · n=5 题 × 命中 5 次 · MemoryCache · 经网关 /api/chat | P95 | 36.068 | ms | 重复请求断言 cache_hit=true 且回答与出处一致 |
| local | FAQ 缓存（未命中 vs 命中） | 平均提速（未命中均值 / 命中均值） | 本地模式 · n=5 题 × 命中 5 次 · MemoryCache · 经网关 /api/chat | 平均 | 2.62 | x | 同一问题首次未命中与重复命中的平均延迟比 |
| middleware | 投保受理（同步入库 vs 异步受理） | 同步入库（POST /api/orders 同步写库返回） | 中间件模式 · n=30 · MySQL + RabbitMQ 异步受理 · 本机回环 | P50 | 26.008 | ms | 同步入库 = POST /api/orders 完成幂等锁、试算与锁价快照写库并同步返回；含 HTTP 回环 |
| middleware | 投保受理（同步入库 vs 异步受理） | 同步入库（POST /api/orders 同步写库返回） | 中间件模式 · n=30 · MySQL + RabbitMQ 异步受理 · 本机回环 | P95 | 32.497 | ms | 同步入库 = POST /api/orders 完成幂等锁、试算与锁价快照写库并同步返回；含 HTTP 回环 |
| middleware | 投保受理（同步入库 vs 异步受理） | 异步受理（提交→PENDING，含队列/调度器消费） | 中间件模式 · n=30 · MySQL + RabbitMQ 异步受理 · 本机回环 | P50 | 37.58 | ms | 提交→PENDING 全流程；经 RabbitMQ tiantian.apply 队列消费 |
| middleware | 投保受理（同步入库 vs 异步受理） | 异步受理（提交→PENDING，含队列/调度器消费） | 中间件模式 · n=30 · MySQL + RabbitMQ 异步受理 · 本机回环 | P95 | 49.134 | ms | 提交→PENDING 全流程；经 RabbitMQ tiantian.apply 队列消费 |
| middleware | 投保受理（同步入库 vs 异步受理） | 异步受理增量（提交响应→PENDING） | 中间件模式 · n=30 · MySQL + RabbitMQ 异步受理 · 本机回环 | P50 | 12.417 | ms | 提交响应到 PENDING 的差值，轮询间隔 2 ms，含轮询开销 |
| middleware | 投保受理（同步入库 vs 异步受理） | 异步受理增量（提交响应→PENDING） | 中间件模式 · n=30 · MySQL + RabbitMQ 异步受理 · 本机回环 | P95 | 16.797 | ms | 提交响应到 PENDING 的差值，轮询间隔 2 ms，含轮询开销 |
| middleware | 聚合查询（明细实时聚合 vs 日汇总表预统计） | 明细实时聚合（visit 单日 PV/UV/DAU） | 中间件模式 · n=15 · 50000 条明细 / 7 天 · MySQL 8.4.8 | P50 | 20.333 | ms | 扫描 visit 明细表 COUNT(*) 与 COUNT(DISTINCT visitor/member_id) |
| middleware | 聚合查询（明细实时聚合 vs 日汇总表预统计） | 明细实时聚合（visit 单日 PV/UV/DAU） | 中间件模式 · n=15 · 50000 条明细 / 7 天 · MySQL 8.4.8 | P95 | 21.695 | ms | 扫描 visit 明细表 COUNT(*) 与 COUNT(DISTINCT visitor/member_id) |
| middleware | 聚合查询（明细实时聚合 vs 日汇总表预统计） | 日汇总表查询（daily 单日） | 中间件模式 · n=15 · 50000 条明细 / 7 天 · MySQL 8.4.8 | P50 | 0.563 | ms | 预统计日汇总表单日点查 |
| middleware | 聚合查询（明细实时聚合 vs 日汇总表预统计） | 日汇总表查询（daily 单日） | 中间件模式 · n=15 · 50000 条明细 / 7 天 · MySQL 8.4.8 | P95 | 0.841 | ms | 预统计日汇总表单日点查 |
| middleware | 聚合查询（明细实时聚合 vs 日汇总表预统计） | 明细实时聚合（visit 近 7 日分组） | 中间件模式 · n=15 · 50000 条明细 / 7 天 · MySQL 8.4.8 | P50 | 95.343 | ms | visit 明细近 7 日 GROUP BY 实时聚合 |
| middleware | 聚合查询（明细实时聚合 vs 日汇总表预统计） | 明细实时聚合（visit 近 7 日分组） | 中间件模式 · n=15 · 50000 条明细 / 7 天 · MySQL 8.4.8 | P95 | 98.353 | ms | visit 明细近 7 日 GROUP BY 实时聚合 |
| middleware | 聚合查询（明细实时聚合 vs 日汇总表预统计） | 日汇总表查询（daily 近 7 日看板） | 中间件模式 · n=15 · 50000 条明细 / 7 天 · MySQL 8.4.8 | P50 | 0.593 | ms | 与 GET /api/metrics 相同的日汇总看板查询 |
| middleware | 聚合查询（明细实时聚合 vs 日汇总表预统计） | 日汇总表查询（daily 近 7 日看板） | 中间件模式 · n=15 · 50000 条明细 / 7 天 · MySQL 8.4.8 | P95 | 0.87 | ms | 与 GET /api/metrics 相同的日汇总看板查询 |
| middleware | FAQ 缓存（未命中 vs 命中） | FAQ 缓存未命中（/api/chat 端到端） | 中间件模式 · n=5 题 × 命中 5 次 · Redis · 经网关 /api/chat | P50 | 54.813 | ms | 首次请求断言 cache_hit=false，经网关/助手/A2A 检索生成 |
| middleware | FAQ 缓存（未命中 vs 命中） | FAQ 缓存未命中（/api/chat 端到端） | 中间件模式 · n=5 题 × 命中 5 次 · Redis · 经网关 /api/chat | P95 | 209.201 | ms | 首次请求断言 cache_hit=false，经网关/助手/A2A 检索生成 |
| middleware | FAQ 缓存（未命中 vs 命中） | FAQ 缓存命中（/api/chat 端到端） | 中间件模式 · n=5 题 × 命中 5 次 · Redis · 经网关 /api/chat | P50 | 52.031 | ms | 重复请求断言 cache_hit=true 且回答与出处一致 |
| middleware | FAQ 缓存（未命中 vs 命中） | FAQ 缓存命中（/api/chat 端到端） | 中间件模式 · n=5 题 × 命中 5 次 · Redis · 经网关 /api/chat | P95 | 68.631 | ms | 重复请求断言 cache_hit=true 且回答与出处一致 |
| middleware | FAQ 缓存（未命中 vs 命中） | 平均提速（未命中均值 / 命中均值） | 中间件模式 · n=5 题 × 命中 5 次 · Redis · 经网关 /api/chat | 平均 | 1.67 | x | 同一问题首次未命中与重复命中的平均延迟比 |

### local · 投保单受理明细统计（ms）

| 指标 | 样本数 | 平均 | P50 | P95 | 最小 | 最大 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 同步入库 | 30 | 9.382 | 9.511 | 14.098 | 5.503 | 14.57 |
| 异步受理总耗时 | 30 | 19.611 | 20.108 | 23.795 | 12.461 | 24.331 |
| 异步受理增量 | 30 | 10.23 | 9.622 | 14.073 | 6.767 | 14.556 |

### local · 聚合查询明细统计（ms）

| 指标 | 样本数 | 平均 | P50 | P95 | 最小 | 最大 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 明细实时聚合（单日） | 15 | 11.461 | 10.517 | 20.148 | 5.642 | 24.184 |
| 日汇总表查询（单日） | 15 | 0.343 | 0.254 | 0.848 | 0.093 | 0.887 |
| 明细实时聚合（近 7 日） | 15 | 33.736 | 31.591 | 44.764 | 28.113 | 51.134 |
| 日汇总表查询（近 7 日） | 15 | 0.235 | 0.169 | 0.425 | 0.121 | 0.494 |

### local · FAQ 缓存明细统计（ms）

| 指标 | 样本数 | 平均 | P50 | P95 | 最小 | 最大 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 缓存未命中 | 5 | 76.881 | 32.066 | 214.591 | 25.196 | 259.251 |
| 缓存命中 | 25 | 29.346 | 28.041 | 36.068 | 21.775 | 36.339 |

平均提速：**2.62×**（未命中平均 / 命中平均）。

| 问题 | 策略 | 未命中(ms) | 命中平均(ms) |
| --- | --- | ---: | ---: |
| 晴湾住院医疗险基础版的等待期是多少天？ | DIRECT | 259.251 | 33.416 |
| 峰岚重大疾病保险的等待期是多少天？ | DIRECT | 31.942 | 23.881 |
| 微风意外伤害保险基础版的免赔额是多少元？ | DIRECT | 25.196 | 27.605 |
| 对比晴湾住院医疗险和峰岚重大疾病保险的等待期，哪个更长？ | DECOMPOSE | 32.066 | 28.981 |
| 保险理赔的一般流程是什么？ | STEP_BACK | 35.952 | 32.849 |

### middleware · 投保单受理明细统计（ms）

| 指标 | 样本数 | 平均 | P50 | P95 | 最小 | 最大 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 同步入库 | 30 | 25.827 | 26.008 | 32.497 | 18.621 | 41.532 |
| 异步受理总耗时 | 30 | 38.669 | 37.58 | 49.134 | 30.866 | 51.941 |
| 异步受理增量 | 30 | 12.841 | 12.417 | 16.797 | 9.045 | 18.049 |

### middleware · 聚合查询明细统计（ms）

| 指标 | 样本数 | 平均 | P50 | P95 | 最小 | 最大 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 明细实时聚合（单日） | 15 | 20.253 | 20.333 | 21.695 | 18.218 | 22.863 |
| 日汇总表查询（单日） | 15 | 0.586 | 0.563 | 0.841 | 0.377 | 1.067 |
| 明细实时聚合（近 7 日） | 15 | 95.777 | 95.343 | 98.353 | 92.93 | 98.901 |
| 日汇总表查询（近 7 日） | 15 | 0.629 | 0.593 | 0.87 | 0.451 | 0.941 |

### middleware · FAQ 缓存明细统计（ms）

| 指标 | 样本数 | 平均 | P50 | P95 | 最小 | 最大 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 缓存未命中 | 5 | 90.86 | 54.813 | 209.201 | 42.791 | 247.458 |
| 缓存命中 | 25 | 54.274 | 52.031 | 68.631 | 39.721 | 69.732 |

平均提速：**1.67×**（未命中平均 / 命中平均）。

| 问题 | 策略 | 未命中(ms) | 命中平均(ms) |
| --- | --- | ---: | ---: |
| 晴湾住院医疗险基础版的等待期是多少天？ | DIRECT | 247.458 | 54.786 |
| 峰岚重大疾病保险的等待期是多少天？ | DIRECT | 42.791 | 53.419 |
| 微风意外伤害保险基础版的免赔额是多少元？ | DIRECT | 53.068 | 52.261 |
| 对比晴湾住院医疗险和峰岚重大疾病保险的等待期，哪个更长？ | DECOMPOSE | 54.813 | 64.24 |
| 保险理赔的一般流程是什么？ | STEP_BACK | 56.169 | 46.661 |

## 复现方式

```bash
# 本地无 Docker（自动构建/启动本地栈，测量后停止；已构建可加 --skip-build）
python scripts/benchmarks.py
# 复用已启动的本地栈
python scripts/benchmarks.py --no-start
# 中间件模式（WSL Docker + 6 容器 + 本地 BM25；先启动或由脚本自动启动本地 profile 全栈服务）
python scripts/benchmarks.py --middleware --skip-build --no-start
python scripts/start.py --middleware --down
# 全栈模式（7 容器 + Milvus/BGE/模型，需已启动或提供模型环境变量）
python scripts/benchmarks.py --full --skip-build --no-start
# 合并本地与中间件/全栈报告（写入 site/data/benchmarks.json 与 docs/benchmarks.md）
python scripts/benchmarks.py --merge-inputs .runtime/bench-local.json,.runtime/bench-middleware.json
# 仅运行某一个分量（用于快速检查）
python scripts/benchmarks.py --aggregate-only --dataset 600 --aggregate-iterations 3
python scripts/benchmarks.py --http-only --no-start --url http://127.0.0.1:8180/
```

## 边界说明

- 以上均为本机单机、回环 HTTP 与合成明细数据测量，不是生产压测，也不能推导线上 SLA 或真实容量。
- 延迟受本机 CPU、内存、JDK/Python 版本、容器是否在 WSL 中运行以及后台负载影响；重复运行会得到相近但不完全一致的分布。
- 「同步入库」为同步 POST /api/orders 请求耗时；「异步受理」为提交→PENDING（本地为 LocalOrderDispatcher，中间件/全栈为 RabbitMQ `tiantian.apply`）。
- `site/data/benchmarks.json` 与本报告由同一次运行或 `--merge-inputs` 合并生成，字段 `environment`/`runs`/`conditions`/`details` 保留运行模式与完整样本，便于复核。
