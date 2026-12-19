# 核保规则资产、核保范围与 MCP 工具

本文档记录核保规则服务（`platform/rule`，本地端口 `8184`）的声明式 URule 规则资产、各产品核保范围、核保结论持久化与对外契约。产品基础目录与方案参数见 [catalog.md](catalog.md)。

## 声明式 URule 规则资产

规则资产位于 `platform/rule/src/main/resources/rules/`，由真实 URule 2.1.7 引擎加载、编译为知识包并执行规则会话：

- 共享变量库：`underwriting.vl.xml`（`Applicant` 类别映射为 `java.util.HashMap`，输入 `productId`、`age`、`occupationClass`、`admitted`、`diseasesText`，输出 `decision`、`reason`）。
- 按产品规则集：`underwriting-<productId>.rs.xml`，产品标识与产品目录 `underwritingPack` 一致，覆盖 `harbor`、`peak`、`grove`、`breeze`、`tide`、`pine` 六款产品。
- 旧版演示初筛：`screen.rs.xml`，保留 `screen(age, admitted)` 工具的原有输出（`超出演示年龄范围` / `转人工复核` / `演示初筛通过`），判定同样由 URule 规则执行。
- 核保范围元数据：`underwriting-scopes.json`，供 `underwrite_scope` 返回，并与规则资产阈值保持一致（边界测试逐产品校验）；`UnderwritingScopes` 校验禁忌疾病数量为 5–7 项、无重复项且年龄/职业阈值合法。

规则优先级与决策口径（同一 `activation-group`，盐值高者优先，只触发一条规则）：

| 规则 | 盐值 | 条件 | 结论 |
| --- | --- | --- | --- |
| `禁忌疾病-<疾病名>`（每项一条） | 120 | `diseasesText` 包含 `\|疾病名\|` | `DECLINED` |
| `年龄超出承保范围` | 110 | `age < ageMin` 或 `age > ageMax` | `DECLINED` |
| `职业等级超出承保范围` | 100 | `occupationClass > occupationMax` | `DECLINED` |
| `既往住院史需人工复核` | 90 | `admitted == true` | `MANUAL_REVIEW` |
| `高龄需人工复核` | 80 | `age >= reviewAge` | `MANUAL_REVIEW` |
| `标准承保` | 10 | `decision` 为空（兜底） | `APPROVED` |

- 禁忌疾病输入先去除空白、去重；归一化为 `|疾病1|疾病2|` 后由规则使用 `Contain` 精确匹配，不使用有缺陷的 `InAssertor`。不在该产品清单内的疾病不构成拒保。
- 决策严格限定为 `APPROVED`（标准承保）、`MANUAL_REVIEW`（人工复核）、`DECLINED`（拒保）。
- 服务返回命中规则名称（`matchedRules`）与可读说明（`summary`）；Java 业务代码只负责输入校验、调用引擎与解释结果，不包含年龄/职业/住院/疾病的硬编码判定分支。
- 规则代码通过 `RuleEngine` 缓存已编译知识包，每次评估创建独立 URule 会话。

## 各产品核保范围

`reviewAge` 表示年龄达到该值（含）即触发 `高龄需人工复核`；`occupationMax` 为允许的最高职业等级（1–4）；结论语义见上表。

| 产品 `productId` | 名称 | 年龄范围 | 高龄复核阈值 `reviewAge` | 职业等级上限 | 禁忌疾病清单（6 项） |
| --- | --- | --- | --- | --- | --- |
| `harbor` | 晴湾住院医疗险 | 18–60 | 50 | 3 | 乙肝、肝硬化、恶性肿瘤、慢性肾功能衰竭、脑卒中、冠心病 |
| `peak` | 峰岚重大疾病保险 | 18–55 | 46 | 3 | 恶性肿瘤、严重心肌梗死、脑卒中、终末期肾病、重型再生障碍性贫血、渐冻症 |
| `grove` | 青林定期寿险 | 18–60 | 50 | 3 | 恶性肿瘤、尿毒症、肝硬化、严重心力衰竭、脑卒中、渐冻症 |
| `breeze` | 微风意外伤害保险 | 18–60 | 50 | 3 | 癫痫、严重心脏病、恶性肿瘤、精神分裂症、帕金森病、尿毒症 |
| `tide` | 潮汐五年储蓄险 | 18–60 | 56 | 4 | 恶性肿瘤、严重心力衰竭、肝硬化、尿毒症、脑卒中、重症肌无力 |
| `pine` | 松年养老年金保险 | 18–55 | 46 | 3 | 恶性肿瘤、脑卒中、帕金森病、阿尔茨海默病、严重心力衰竭、尿毒症 |

## MCP SSE 工具

规则服务在 `/sse` 提供 Spring AI MCP Server SSE 协议（消息端点 `/mcp/message`），工具列表包含两个新工具与兼容保留的 `screen`：

- `screen(age, admitted)`：旧版演示初筛，返回字符串（MCP 文本为 JSON 字符串），输出仍为 `超出演示年龄范围` / `转人工复核` / `演示初筛通过`。
- `underwrite_scope(productId)`：成功返回 JSON 对象：

```json
{
  "productId": "harbor",
  "productName": "晴湾住院医疗险",
  "ageMin": 18,
  "ageMax": 60,
  "reviewAge": 50,
  "occupationMax": 3,
  "tabooDiseases": ["乙肝", "肝硬化", "恶性肿瘤", "慢性肾功能衰竭", "脑卒中", "冠心病"]
}
```

- `underwrite_evaluate(visitorId, productId, age, occupationClass, admitted, diseases)`：`visitorId` 必须为 UUID，`age` 为 0–120 整数，`occupationClass` 为 1–4 整数，`admitted` 为布尔值，`diseases` 为可为空/省略的字符串数组（单项不能为空或包含 `|`）。成功返回与内部查询一致的核保记录 JSON 对象：

```json
{
  "underwritingId": "3f0c8f9e-7f36-4d4c-9d0e-3a6f6f3f9a11",
  "visitorId": "0b6f5a3c-1e5e-4a9d-9f5a-8c7b6d5e4f3a",
  "productId": "harbor",
  "age": 35,
  "occupationClass": 1,
  "admitted": false,
  "diseases": [],
  "decision": "APPROVED",
  "matchedRules": ["标准承保"],
  "summary": "符合标准承保条件",
  "createdAt": 1766120000000,
  "expiresAt": 1766121800000
}
```

- 工具错误通过 MCP 错误响应返回明确原因，包括产品不存在或已下架、访客标识非 UUID、年龄/职业等级越界、疾病名称格式不正确、缺少必填字段等。产品存在性与上架状态实时调用保险服务 `GET /api/products/{id}`（本地 `http://127.0.0.1:8183`，全栈 `http://tiantian-insurance` 经 Spring Cloud LoadBalancer/Nacos；可用 `app.insurance.base-url` 与 `app.insurance.load-balanced` 配置），目录返回 404（不存在或已下架）时拒绝核保。

## 核保记录持久化与内部查询契约

每次 `underwrite_evaluate` 都追加一条不可变记录（不提供更新/删除接口），有效期由 `app.underwriting.ttl` 配置（单位秒，默认 `1800`，即 30 分钟）：

- 本地 H2：`spring.datasource.url=jdbc:h2:mem:tiantian_rule;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1`（与保险服务数据库名分离）。
- 全栈 MySQL：`spring.datasource.url=${JDBC_URL:jdbc:mysql://127.0.0.1:23306/tiantian?...}`、`spring.datasource.username=tiantian`、`spring.datasource.password=${STACK_PASSWORD}`，与保险服务同一环境变量模式；启动时通过 `schema.sql` 自动建表。
- 表 `underwriting_record` 字段：`underwriting_id`（主键，UUID）、`visitor_id`、`product_id`、`age`、`occupation_class`、`admitted`、`diseases_json`、`decision`、`matched_rules_json`、`summary`、`created_at`、`expires_at`（后两者为 epoch 毫秒）。

内部查询接口（不经过网关，直接访问规则服务）：

- `GET http://127.0.0.1:8184/internal/underwriting/{underwritingId}`（全栈服务名 `http://tiantian-rule`）
- 命中返回 HTTP 200 与上述完整核保记录 JSON（即使已过期也原样返回 `expiresAt`，由调用方按当前时间判断是否过期）。
- 不存在返回 HTTP 404：`{"code":"NOT_FOUND","message":"核保记录不存在"}`。
- 无额外鉴权，仅限内部网络调用；网关不暴露 `/internal/**`。
