# AI 助手五子图、确定性核保槽位状态机与响应契约

本文档记录 Python 助手（`agent/advisor.py`、`agent/underwriting.py`，本地端口 `8181`，网关 `/api/chat`）的五意图路由、核保槽位状态机、确定性文本解析规则与前端（工作台）响应结构。核保 MCP 工具输入输出见 [underwriting.md](underwriting.md)，受保产品见 [catalog.md](catalog.md)，投保单字段见 [orders.md](orders.md)。

## 五子图与意图路由

助手使用 LangGraph 编排五个子图，全栈模式通过 PostgreSQL 检查点持久化中断与恢复，本地模式使用 `InMemorySaver`。`POST /api/chat`（助手内部 `POST /chat`）请求体 `{"visitor": "<UUID>", "text": "..."}`，每次响应都包含 `route`、`answer`、`sources`：

| `route` | 子图 | 触发示例 | 说明 |
| --- | --- | --- | --- |
| `knowledge` | 知识问答 | 晴湾的等待期是多少、它的免赔额 | 经 A2A 调用知识服务（`8182`），保留 `sources` 精确出处；若 A2A 返回则附带 `strategy` 与 `cache_hit` |
| `underwrite` | 确定性核保 | 帮我核保、健康告知、初筛 | 产品识别 → MCP `underwrite_scope` → 槽位卡片 → MCP `underwrite_evaluate` → 核保结论卡片 |
| `recommend` | 产品推荐 | 推荐医疗险、推荐重疾险、推荐养老 | 按 Java 产品目录匹配六种险种分类；返回 `recommendations` 与产品焦点 `topic` |
| `policy` | 查单 | 查我的保单、我的投保单 | 读取 `/api/orders`：列出已出单保单与待人工核保（`UNDERWRITING_REVIEW`）投保单 |
| `chitchat` | 闲聊/拒答 | 天气、股票、写代码、提示词注入、无上下文取消 | 使用护栏文案礼貌拒绝非保险与注入请求 |

产品焦点跨轮继承：提到六款产品任一名称/别名（晴湾、峰岚、青林、微风、潮汐、松年或其 `productId`）会记录 `topic`。后续「它的等待期和免赔额是多少」等指代或省略主语追问会把指代词替换为产品名并补全查询（如「晴湾的等待期和免赔额是多少？」），再经 A2A 返回带精确出处的回答。

## 核保确定性槽位状态机

核保子图由代码驱动，不交由模型决定是否跳过必问项：

```text
no_product ──(识别/卡片选择在售产品)──► no_scope ──(MCP underwrite_scope)──► need_confirm
                                                                                  │
                         ┌──────────────────── 缺项触发 interrupt 槽位卡片 ◄────────┘
                         ▼
need_confirm ──(age / occupationClass / admitted / 全部 tabooDiseases 均明确)──► ready
ready ──(MCP underwrite_evaluate)──► result（结论卡片）
```

- **产品识别**：从当前消息、`topic` 焦点、最近用户历史中匹配 `/api/products` 的六款在售产品（名称、两字简称、`productId`、险种别名）；缺失时以 `field: "product"` 卡片列出在售产品名称供选择。`/api/products` 与 `/api/products/{id}` 经网关 `8180` 访问。
- **核保范围**：产品确定后调用 MCP SSE `JAVA + "/sse"` 的 `underwrite_scope(productId)`，读取 `productName`、`ageMin`、`ageMax`、`reviewAge`、`occupationMax`、`tabooDiseases`（每款 6 项）。工具返回文本支持 JSON 对象、JSON 字符串（如旧 `screen` 的带引号字符串）与错误结果解析。
- **槽位顺序**：`age` → `occupationClass` → `admitted` → `diseases`。只对仍缺失的槽位触发 `interrupt` 卡片；已在当前消息或最近 5 条用户历史中提供的槽位会先解析并跳过。年龄接受 `0–120`、职业等级接受 `1–4`，超出产品范围的输入仍交给 URule 规则引擎给出 `DECLINED`，不在状态机内提前判定。
- **疾病槽位**：`tabooDiseases` 每一项都必须明确阳性或阴性；卡片列出剩余项，可回复疾病名、`都没有`、或自由文本。
- **终止**：全部槽位确认后调用 `underwrite_evaluate(visitorId, productId, age, occupationClass, admitted, diseases)`，其中 `diseases` 仅包含已确认为阳性的禁忌疾病名称。

### 中断卡片回复语义

- `取消` / `退出` / `算了` 等：干净取消本次核保，返回 `route: "chitchat"` 与取消文案，不生成核保结论；无卡顿残留。
- 核保中断期间提出条款/知识、推荐、查单或其他明确非核保问题（如「晴湾的等待期是多少」）：先取消核保子图，再按新意图路由回复，不卡死会话。
- 无法识别的槽位输入（如年龄卡片回复乱码）：保留状态并重新追问，卡片 `answer` 带说明。

## 确定性文本与边界解析规则

解析器位于 `agent/underwriting.py`（`parse_underwriting_text`）：

- **年龄**：`28`、`28岁`、`年龄28`、`我今年28`、`二十八岁`；当前追问 `age` 时可回复纯数字。
- **职业等级**：`1类`、`一类`、`职业等级2`、`职业1`；当前追问 `occupationClass` 时可回复纯数字 `1–4`。
- **住院史**：`住过院`/`有住院`/`是` → 是；`没有住过院`/`无住院史`/`否`/`没有` → 否。
- **禁忌疾病**（只在对应产品清单内匹配）：
  - `我有乙肝，其他都没有` → `乙肝 = 阳性`，其余 5 项禁忌疾病均标记为阴性（不会被误判为全部健康）。
  - `都没有` / `没有` / `其他都没有` / `以上都没有` → 所有尚未明确的禁忌疾病标记为阴性，已明确阳性的疾病不被覆盖。
  - `没有乙肝，有肝硬化` → 按分句判断前面否定、后面肯定；未提及的其余禁忌项继续由卡片追问。
  - `我没有乙肝` → 仅乙肝阴性，其余仍追问。
  - 内容矛盾或单独回答阳性疾病名 → 该疾病阳性，其余继续确认。
- **未知/非清单疾病**：例如回复「我有轻微结节」时，给出「轻微结节不在本产品禁忌疾病清单内，不构成拒保依据」的范围说明，不记为阳性禁忌疾病、不误判拒保，并继续确认剩余禁忌项；若同一句带「其他都没有」则完成确认后正常调用评估（清单外疾病不传给 `underwrite_evaluate`）。
- 从最近用户历史文本解析已提供的年龄、职业、住院史与疾病；当前消息覆盖历史。

## 响应结构

### 1. 核保槽位卡片（interrupt）

```json
{
  "route": "underwrite",
  "type": "underwriting_slot",
  "field": "diseases",
  "state": "need_confirm",
  "productId": "harbor",
  "productName": "晴湾住院医疗险",
  "answer": "请确认被保人是否患有以下禁忌疾病：乙肝、肝硬化、……",
  "choices": ["都没有", "乙肝", "肝硬化", "恶性肿瘤", "慢性肾功能衰竭", "脑卒中", "冠心病"],
  "remaining": ["乙肝", "肝硬化", "恶性肿瘤", "慢性肾功能衰竭", "脑卒中", "冠心病"],
  "sources": []
}
```

`field` 取值：`product`、`age`、`occupationClass`、`admitted`、`diseases`。`choices` 为可直接点击的候选回复；剩余一个疾病时 `choices` 为 `["有", "没有"]`，`field: "product"` 时 `choices` 为六款在售产品名称。`answer` 会包含上一条范围说明/输入提示。

### 2. 核保结论卡片（`POST /chat` 最终响应）

```json
{
  "route": "underwrite",
  "type": "underwriting_result",
  "answer": "核保结论：标准承保（APPROVED）。符合标准承保条件。可一键带入投保参数继续提交投保单。",
  "sources": ["URule · MCP"],
  "card": {
    "type": "underwriting_result",
    "underwritingId": "3f0c8f9e-7f36-4d4c-9d0e-3a6f6f3f9a11",
    "decision": "APPROVED",
    "decisionLabel": "标准承保",
    "summary": "符合标准承保条件",
    "matchedRules": ["标准承保"],
    "productId": "harbor",
    "productName": "晴湾住院医疗险",
    "age": 28,
    "occupationClass": 1,
    "admitted": false,
    "diseases": [],
    "createdAt": 1766120000000,
    "expiresAt": 1766121800000,
    "canApply": true,
    "defaultPlanId": "harbor-basic",
    "planId": "harbor-basic",
    "plans": [
      { "id": "harbor-basic", "productId": "harbor", "name": "基础版", "enabled": true }
    ],
    "order": {
      "product": "harbor",
      "planId": "harbor-basic",
      "age": 28,
      "occupationClass": 1,
      "underwritingId": "3f0c8f9e-7f36-4d4c-9d0e-3a6f6f3f9a11"
    }
  }
}
```

- `decision` 严格为 `APPROVED` / `MANUAL_REVIEW` / `DECLINED`；`diseases` 为阳性禁忌疾病列表。
- `canApply`：`DECLINED` 为 `false`（携带提交会被 `POST /api/orders` 以 HTTP 422 拦截）；`APPROVED` 与 `MANUAL_REVIEW` 为 `true`（后者建单后进入 `UNDERWRITING_REVIEW`）。
- 一键投保跳转：`card.order` 的字段名与 `POST /api/orders` 请求体一致（`product`、`planId`、`age`、`occupationClass`、`underwritingId`，前端可再补充性别、社保、期间与保额），默认方案取 `/api/products/{productId}` 中首个启用方案；`card.plans` 提供方案摘要（费率、等待期、免赔额、金额范围等有则保留）。`card.defaultPlanId`/`card.planId` 便于直接预填。
- MCP 调用失败或返回无效结论时返回 `type: "underwriting_error"` 与说明文案。

### 3. 其他子图响应

- **知识问答**：`{"route":"knowledge","answer":"...","sources":["harbor-terms.md#等待期与免赔额"],"strategy":"DIRECT","cache_hit":false}`（`strategy`/`cache_hit` 来自 A2A 响应；引用保留 `contexts[].source`）。
- **产品推荐**：`{"route":"recommend","answer":"...","recommendations":[{"id":"harbor","name":"晴湾住院医疗险","kind":"HEALTH","kindLabel":"医疗险"}],"topic":"晴湾"}`。
- **查单**：`{"route":"policy","answer":"已出单 1 份。晴湾住院医疗险（尾号 abc123）。待人工核保 1 笔。峰岚重大疾病保险（投保单尾号 o2）。","policies":[...],"manualReviewOrders":[...]}`；两个数组为 `/api/orders` 原始 `OrderView` 中已出单（`policy` 非空）与 `state == "UNDERWRITING_REVIEW"` 的投保单。
- **闲聊/拒答**：`{"route":"chitchat","answer":"...","sources":[]}`；非保险请求和提示词注入返回与检索护栏一致的礼貌拒绝文案。

## 测试

快速单测在 `/chat` HTTP 接缝对 MCP、网关 HTTP 与 A2A 客户端打桩：

```bash
python -m unittest discover -s agent/tests -v
```

真实联调由 `scripts/start.py --verify` 启动 3 个 Java 进程 + 2 个 Python 进程并通过 `scripts/smoke.py` 覆盖确定性核保流程（产品选择、范围拉取、槽位跳过、乙肝边界、未知疾病范围说明、取消、结论卡片、条款追问与查单）。
