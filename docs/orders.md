# 投保单状态机、锁价快照与人工复核接口

本文档记录投保单提交、核保联动、人工复核、支付确认与不可变锁价快照的对外契约，供前端工作台、冒烟脚本与后续扩展使用。产品目录与试算字段见 [catalog.md](catalog.md)，核保结论与内部查询接口见 [underwriting.md](underwriting.md)。

## 投保单提交

`POST /api/orders`（经网关 `/api/**` 转发到保险服务）。

请求头：

- `X-Visitor`：访客 UUID，必填；同时作为数据隔离边界。
- `Idempotency-Key`：幂等请求号 UUID，必填。
- `Content-Type: application/json`。

请求体与试算请求相同，并可选携带 `underwritingId`：

```json
{
  "product": "harbor",
  "planId": "harbor-basic",
  "age": 28,
  "gender": "MALE",
  "occupationClass": 1,
  "socialInsurance": true,
  "coveragePeriod": 1,
  "paymentPeriod": 1,
  "amount": 300000,
  "underwritingId": "3f0c8f9e-7f36-4d4c-9d0e-3a6f6f3f9a11"
}
```

省略 `planId`、性别、职业等级、社保与期间时沿用试算默认值；`underwritingId` 省略或为 `null` 时走快速建单路径，不调用核保服务。成功返回 HTTP 202 与投保单视图 [OrderView](#orderview-与锁价快照snapshot)。

状态分流：

| 条件 | 初始状态 |
| --- | --- |
| 未传 `underwritingId` | `QUEUED` |
| `underwritingId` 对应 `APPROVED` | `QUEUED` |
| `underwritingId` 对应 `MANUAL_REVIEW` | `UNDERWRITING_REVIEW` |
| `underwritingId` 对应 `DECLINED` | HTTP 422 拦截，不建单 |

传入 `underwritingId` 时，保险服务调用核保规则服务内部接口 `GET /internal/underwriting/{underwritingId}` 并依次强校验：

1. 编号必须为合法 UUID；记录必须存在。
2. 记录的 `visitorId` 必须等于当前 `X-Visitor`。
3. `expiresAt` 必须晚于当前时间（`expiresAt <= now` 视为过期）。
4. 记录的 `productId`、`age`、`occupationClass` 必须与试算预处理后的投保参数完全一致。
5. 根据 `decision` 分流；`DECLINED` 返回 422 且不创建投保单、不占用幂等请求号。

错误响应统一为 `{"code":"...","message":"..."}`：

| HTTP | `code` | 场景 |
| --- | --- | --- |
| 400 | `BAD_REQUEST` | 试算参数非法；`underwritingId` 为空白或非 UUID |
| 404 | `NOT_FOUND` | 产品/方案不存在或已下架（试算阶段） |
| 409 | `CONFLICT` | 同一 `X-Visitor` 复用同一 `Idempotency-Key` 但参数（含 `underwritingId`）不同 |
| 422 | `UNPROCESSABLE_ENTITY` | 核保记录不存在、不属于当前访客、已过期、产品/年龄/职业不一致、结论为 `DECLINED` 或非法结论 |
| 503 | `SERVICE_UNAVAILABLE` | 无法连接核保规则服务或响应不完整 |

幂等语义：相同访客与请求号且相同有效参数（试算参数与 `underwritingId`）重复提交返回原投保单（202）；任一参数不同返回 409。8 路并发同参数只生成一笔投保单。

## 状态机

```text
QUEUED ──异步受理──► PENDING ──支付确认──► ISSUED
   │                    │
   │                    └──支付超时──► CLOSED
   └──受理前超时──► CLOSED

UNDERWRITING_REVIEW ──运营通过──► PENDING（重置支付过期窗口为 now + app.ttl）
                    ├─运营拒绝──► CLOSED
                    └─复核超时──► CLOSED
```

合法跃迁仅限：`QUEUED → PENDING`、`QUEUED → CLOSED`、`UNDERWRITING_REVIEW → PENDING`、`UNDERWRITING_REVIEW → CLOSED`、`PENDING → ISSUED`、`PENDING → CLOSED`；`ISSUED` 与 `CLOSED` 为终态，非法跃迁返回 HTTP 409。处于 `UNDERWRITING_REVIEW` 时：

- 模拟支付 `POST /api/orders/{id}/simulate` 返回 409（沙箱开启时统一返回 403）。
- 沙箱下单 `POST /api/orders/{id}/sandbox` 返回 409。
- 建单时以 `expires = now + app.review-ttl`（默认 86400 秒）作为复核截止时间；本地调度器与 XXL-JOB `compensateOrders` 补偿扫描会按条件更新将已过期的 `UNDERWRITING_REVIEW` 置为 `CLOSED`，已过期或已关闭的投保单审批通过返回 409。
- 运营审批通过会流转为 `PENDING` 并把 `expires` 重置为 `now + app.ttl`；运营拒绝立即关单为 `CLOSED`。

## 支付与沙箱

- `POST /api/orders/{id}/simulate`：本地模拟支付。仅 `PENDING`、未过期且锁定保费一致的投保单可出单；沙箱开启（`app.sandbox=true`）时返回 403。重复调用幂等返回同一保单号。
- `POST /api/orders/{id}/sandbox`：沙箱下单，返回 `{"url":"..."}` 的支付宝 RSA2 签名支付链接。仅 `PENDING` 且剩余期限不少于 1 分钟时可用，否则 409；`UNDERWRITING_REVIEW` 同样返回 409。
- `POST /api/alipay/notify`：支付宝异步通知，校验 RSA2 签名、`app_id`、`seller_id`、`trade_status`、`total_amount` 与投保单号后，最多生成一份保单 `TT-<orderId>`；重复回调幂等返回 `success`。
- 保单即 `ISSUED` 状态的投保单，保留 `policy` 字段与提交时固化的 `snapshot`；一份投保单最多对应一份保单。

## 运营人工复核接口

以下接口均要求请求头 `X-Admin` 等于配置的 `ADMIN_TOKEN`（环境变量 `ADMIN_TOKEN`）；未配置、缺失或错误统一返回 403 `FORBIDDEN`。状态不合法返回 409 `CONFLICT`，投保单不存在返回 404 `NOT_FOUND`，非法 `state` 参数返回 400 `BAD_REQUEST`。

| 方法与路径 | 行为 | 成功响应 |
| --- | --- | --- |
| `GET /api/admin/orders?state=UNDERWRITING_REVIEW` | 列出指定状态的投保单；省略 `state` 列出全部；按创建时间倒序 | 200，`OrderView` 数组 |
| `POST /api/admin/orders/{id}/approve` | 仅未过期的 `UNDERWRITING_REVIEW → PENDING`（已过期或已关闭返回 409），并把 `expires` 重置为当前时间 + `app.ttl`（默认 900 秒） | 200，更新后的 `OrderView` |
| `POST /api/admin/orders/{id}/reject` | 仅 `UNDERWRITING_REVIEW → CLOSED` | 200，更新后的 `OrderView` |

合法 `state` 取值：`QUEUED`、`PENDING`、`UNDERWRITING_REVIEW`、`ISSUED`、`CLOSED`。

## OrderView 与锁价快照 snapshot

`GET /api/orders`（当前访客）、`POST /api/orders`、`POST /api/orders/{id}/simulate` 与运营列表返回统一的 `OrderView`。旧版字段保持不变，并新增 `snapshot`：

```json
{
  "id": "7b4d0d8e-...",
  "title": "晴湾住院医疗险",
  "state": "PENDING",
  "premium": 360.00,
  "expires": 1766120900000,
  "policy": null,
  "snapshot": { "...": "见下" }
}
```

提交投保单瞬间将 `QuoteResponse` 与核保引用序列化写入 `application_order.snapshot_json`，之后不再随目录改价、下架或产品状态变化；待支付投保单与已出单保单的视图、支付确认都只读该快照与锁定保费。

`snapshot` 结构（`version` 当前为 1，`capturedAt` 为毫秒时间戳）：

```json
{
  "version": 1,
  "capturedAt": 1766120000000,
  "product": { "id": "harbor", "name": "晴湾住院医疗险", "kind": "HEALTH", "category": "PROTECTION" },
  "plan": {
    "id": "harbor-basic", "name": "基础版", "strategy": "PROTECTION",
    "rate": 0.0010, "waitDays": 30, "deductible": 1000.00
  },
  "params": {
    "product": "harbor", "planId": "harbor-basic", "age": 28, "gender": "MALE",
    "occupationClass": 1, "socialInsurance": true, "coveragePeriod": 1,
    "paymentPeriod": 1, "amount": 300000
  },
  "factors": [
    {
      "dimension": "AGE_BAND", "dimensionLabel": "年龄段", "value": "26-30",
      "displayValue": "26-30 岁", "multiplier": 1.20
    }
  ],
  "totalFactor": 1.20,
  "premium": 360.00,
  "maturity": null,
  "coverages": [
    {
      "coverageId": "harbor-basic-inpatient", "name": "住院医疗费用报销",
      "description": "住院医疗费用按约定比例报销，年度限额同保额",
      "benefitRatio": 0.80, "benefitAmount": 240000.00,
      "waitDays": 30, "deductible": 1000.00
    }
  ],
  "benefitSchedule": [],
  "underwriting": {
    "underwritingId": "3f0c8f9e-7f36-4d4c-9d0e-3a6f6f3f9a11",
    "visitorId": "0b6f5a3c-1e5e-4a9d-9f5a-8c7b6d5e4f3a",
    "productId": "harbor", "age": 28, "occupationClass": 1,
    "admitted": false, "diseases": [],
    "decision": "APPROVED", "matchedRules": ["标准承保"],
    "summary": "符合标准承保条件",
    "createdAt": 1766120000000, "expiresAt": 1766121800000
  }
}
```

- 未携带 `underwritingId` 时 `snapshot.underwriting` 为 `null`。
- 保障类产品 `benefitSchedule` 为空数组、`maturity` 为 `null`；储蓄年金类产品包含按保单年度生成的 `benefitSchedule` 行（`year`、`premiumPaid`、`accumulatedValue`、`maturityBenefit`）与 `maturity`。
- `coverages` 为分项保障责任摘要，包含 `benefitAmount`、方案 `waitDays` 与 `deductible`。

## 配置与数据

- 核保规则服务地址：本地 `app.rule.base-url=http://127.0.0.1:8184`、`app.rule.load-balanced=false`；全栈 profile 使用 `app.rule.base-url=http://tiantian-rule`、`app.rule.load-balanced=true`，通过 `spring-cloud-starter-loadbalancer` + Nacos 解析实例。
- 支付期限 TTL：`app.ttl`（秒，默认 900）；人工复核期限 TTL：`app.review-ttl`（秒，默认 86400），携带 `MANUAL_REVIEW` 结论建单时 `expires = now + app.review-ttl`；人工复核通过时以审批时刻重新计算 `expires = now + app.ttl`。全栈模式将 `app.ttl` 换算为毫秒作为 `tiantian.close.delay` 队列级 `x-message-ttl`，到期经死信交换机 `tiantian.close.exchange`（路由键 `close`）进入 `tiantian.close` 条件关单，仅关闭仍为 `PENDING` 且已到期的单据；`UNDERWRITING_REVIEW` 超时由补偿扫描条件关单。
- 并发锁与兜底：全栈模式 `LockProvider` 使用 Redisson（`app.lock.wait-ms` 默认 5000、`app.lock.lease-ms` 默认 15000），键为 `tti:lock:order:{visitor}:{idempotencyKey}`；本地模式使用 JVM 分段锁与 `${app.poll:1500}` 毫秒内存轮询。XXL-JOB `compensateOrders` 每 30 秒兜底关闭超时 `QUEUED`/`PENDING`/`UNDERWRITING_REVIEW` 并重新投递 `QUEUED`；`aggregateVisits` 仍按分钟预统计日汇总（本地由 `${app.metrics.poll:5000}` 毫秒轮询替代）。
- 表 `application_order` 新增 `snapshot_json TEXT`，`state` 列扩展为 `VARCHAR(24)` 以容纳 `UNDERWRITING_REVIEW`。已有全栈 MySQL 数据卷升级时需手动执行：`ALTER TABLE application_order MODIFY state VARCHAR(24) NOT NULL, ADD COLUMN snapshot_json TEXT`。
