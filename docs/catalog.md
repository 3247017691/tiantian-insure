# 产品目录与四步试算参数

本文档记录 `CatalogSeeder` 内置的六款原创虚构产品、保障方案、保障责任、试算因子与计算口径。后续条款语料、前端工作台与冒烟脚本以本表中的 `productId`、`planId`、费率和系数为准。所有产品与数值均为演示用途，不构成真实保险承诺。

## 险种分类与策略

| 险种分类 `kind` | 中文 | 计费大类 `category` | 试算策略 |
| --- | --- | --- | --- |
| `HEALTH` | 医疗险 | `PROTECTION` | `ProtectionPricingStrategy` |
| `CRITICAL_ILLNESS` | 重疾险 | `PROTECTION` | `ProtectionPricingStrategy` |
| `LIFE` | 定期寿险 | `PROTECTION` | `ProtectionPricingStrategy` |
| `ACCIDENT` | 意外险 | `PROTECTION` | `ProtectionPricingStrategy` |
| `ANNUITY` | 储蓄年金 | `SAVINGS` | `SavingsPricingStrategy` |
| `PENSION` | 养老年金 | `SAVINGS` | `SavingsPricingStrategy` |

产品表 `underwriting_pack` 等于产品标识，供后续核保规则资产按产品加载；核保规则资产、各产品核保范围与核保工具契约见 [underwriting.md](underwriting.md)。

## 产品与方案

`rate` 在保障类中表示基础年费率（每 1 元保额），在理财储蓄类中表示年累积利率。`highRisk` 为“职业等级下限 / 该等级及以上的保额上限”。`periods` 为合法的“保障期间 / 缴费期间”组合（年）。

| 产品 | 名称 | 险种分类 | 方案 | 方案名 | rate | 等待期(天) | 免赔额 | 投保金额范围/步长 | 年龄 | 职业等级上限 | highRisk | periods |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| `harbor` | 晴湾住院医疗险 | `HEALTH` | `harbor-basic` | 基础版 | 0.0010 | 30 | 1000.00 | 1000–500000 / 1000 | 18–60 | 3 | 3 / 200000 | 1/1 |
| `harbor` | 晴湾住院医疗险 | `HEALTH` | `harbor-plus` | 尊享版 | 0.0014 | 30 | 0.00 | 1000–1000000 / 1000 | 18–60 | 4 | 4 / 300000 | 1/1 |
| `peak` | 峰岚重大疾病保险 | `CRITICAL_ILLNESS` | `peak-basic` | 基础版 | 0.0020 | 90 | 0.00 | 10000–500000 / 10000 | 18–55 | 3 | 3 / 200000 | 10/10, 20/10, 20/20, 30/10, 30/20, 30/30 |
| `peak` | 峰岚重大疾病保险 | `CRITICAL_ILLNESS` | `peak-plus` | 尊享版 | 0.0024 | 90 | 0.00 | 20000–800000 / 10000 | 18–55 | 4 | 4 / 300000 | 同上六种 |
| `grove` | 青林定期寿险 | `LIFE` | `grove-basic` | 基础版 | 0.0008 | 90 | 0.00 | 50000–1000000 / 50000 | 18–60 | 3 | 3 / 300000 | 同上六种 |
| `grove` | 青林定期寿险 | `LIFE` | `grove-plus` | 尊享版 | 0.0010 | 90 | 0.00 | 100000–2000000 / 50000 | 18–60 | 4 | 4 / 500000 | 同上六种 |
| `breeze` | 微风意外伤害保险 | `ACCIDENT` | `breeze-basic` | 基础版 | 0.0006 | 7 | 100.00 | 10000–500000 / 10000 | 18–60 | 3 | 3 / 200000 | 1/1 |
| `breeze` | 微风意外伤害保险 | `ACCIDENT` | `breeze-plus` | 尊享版 | 0.0008 | 0 | 0.00 | 50000–1000000 / 50000 | 18–60 | 4 | 4 / 300000 | 1/1 |
| `tide` | 潮汐五年储蓄险 | `ANNUITY` | `tide-standard` | 标准版 | 0.018 | 0 | 0.00 | 5000–100000 / 1000 | 18–60 | 4 | 4 / 50000 | 5/5 |
| `tide` | 潮汐五年储蓄险 | `ANNUITY` | `tide-plus` | 尊享版 | 0.022 | 0 | 0.00 | 10000–200000 / 1000 | 18–60 | 4 | 4 / 100000 | 5/5 |
| `pine` | 松年养老年金保险 | `PENSION` | `pine-basic` | 基础版 | 0.020 | 90 | 0.00 | 5000–100000 / 1000 | 18–55 | 3 | 3 / 50000 | 10/10 |
| `pine` | 松年养老年金保险 | `PENSION` | `pine-plus` | 尊享版 | 0.024 | 90 | 0.00 | 10000–200000 / 1000 | 18–55 | 4 | 4 / 100000 | 20/10, 20/20 |

### 保障责任

每项责任包含 `benefitRatio`（给付比例）。保障类按“保额 × 比例”给出分项保额；理财储蓄类按“满期给付 × 比例”给出示例给付额。

| 方案 | 责任 id | 名称 | 给付比例 |
| --- | --- | --- | --- |
| `harbor-basic` | `harbor-basic-inpatient` | 住院医疗费用报销 | 0.80 |
| `harbor-basic` | `harbor-basic-outpatient` | 门诊手术费用报销 | 0.60 |
| `harbor-plus` | `harbor-plus-inpatient` | 住院医疗费用报销 | 0.90 |
| `harbor-plus` | `harbor-plus-outpatient` | 门诊手术费用报销 | 0.70 |
| `harbor-plus` | `harbor-plus-drugs` | 特定药品费用报销 | 0.80 |
| `peak-basic` | `peak-basic-ci` | 重大疾病一次性给付 | 1.00 |
| `peak-basic` | `peak-basic-mild` | 轻症疾病一次性给付 | 0.30 |
| `peak-plus` | `peak-plus-ci` | 重大疾病一次性给付 | 1.00 |
| `peak-plus` | `peak-plus-moderate` | 中症疾病一次性给付 | 0.60 |
| `peak-plus` | `peak-plus-mild` | 轻症疾病一次性给付 | 0.30 |
| `grove-basic` | `grove-basic-death` | 身故保险金 | 1.00 |
| `grove-basic` | `grove-basic-disability` | 全残保险金 | 1.00 |
| `grove-plus` | `grove-plus-death` | 身故保险金 | 1.00 |
| `grove-plus` | `grove-plus-disability` | 全残保险金 | 1.00 |
| `grove-plus` | `grove-plus-aviation` | 航空意外身故额外给付 | 0.50 |
| `breeze-basic` | `breeze-basic-death` | 意外身故保险金 | 1.00 |
| `breeze-basic` | `breeze-basic-disability` | 意外伤残保险金 | 1.00 |
| `breeze-plus` | `breeze-plus-death` | 意外身故保险金 | 1.00 |
| `breeze-plus` | `breeze-plus-disability` | 意外伤残保险金 | 1.00 |
| `breeze-plus` | `breeze-plus-medical` | 意外医疗费用报销 | 0.30 |
| `tide-standard` | `tide-standard-maturity` | 满期生存金 | 1.00 |
| `tide-standard` | `tide-standard-death` | 身故保障 | 1.00 |
| `tide-plus` | `tide-plus-maturity` | 满期生存金 | 1.00 |
| `tide-plus` | `tide-plus-death` | 身故保险金 | 1.00 |
| `tide-plus` | `tide-plus-accident` | 意外身故额外给付 | 0.50 |
| `pine-basic` | `pine-basic-pension` | 养老年金给付 | 1.00 |
| `pine-basic` | `pine-basic-death` | 身故保障 | 1.00 |
| `pine-plus` | `pine-plus-pension` | 养老年金给付 | 1.00 |
| `pine-plus` | `pine-plus-death` | 身故保障 | 1.00 |
| `pine-plus` | `pine-plus-bonus` | 满期祝寿金 | 0.20 |

## 试算因子表

每个方案在数据库 `plan_factor` 中保存自己的一份完整因子表：同一产品下两个方案共用下表系数；其中 `COVERAGE_PERIOD` 与 `PAYMENT_PERIOD` 会按该方案合法的期间组合过滤（例如 `pine-basic` 只有 10 年保障/10 年缴费，`pine-plus` 只有 20 年保障及 10/20 年缴费）。维度字典：`AGE_BAND` 年龄段、`GENDER` 性别、`OCCUPATION_CLASS` 职业等级、`SOCIAL_INSURANCE` 社保状态、`COVERAGE_PERIOD` 保障期间、`PAYMENT_PERIOD` 缴费期间。

| 产品 | 维度 | 取值与乘数 |
| --- | --- | --- |
| `harbor` | `AGE_BAND` | 18-25:0.80; 26-30:1.20; 31-35:1.80; 36-40:2.40; 41-45:3.00; 46-50:3.80; 51-55:4.80; 56-60:6.00 |
| `harbor` | `GENDER` | MALE:1.00; FEMALE:0.95 |
| `harbor` | `OCCUPATION_CLASS` | 1:1.00; 2:1.10; 3:1.30; 4:1.60 |
| `harbor` | `SOCIAL_INSURANCE` | YES:1.00; NO:1.25 |
| `harbor` | `COVERAGE_PERIOD` | 1:1.00 |
| `harbor` | `PAYMENT_PERIOD` | 1:1.00 |
| `peak` | `AGE_BAND` | 18-25:0.55; 26-30:0.90; 31-35:1.20; 36-40:1.60; 41-45:2.10; 46-50:2.80; 51-55:3.70 |
| `peak` | `GENDER` | MALE:1.00; FEMALE:0.92 |
| `peak` | `OCCUPATION_CLASS` | 1:1.00; 2:1.15; 3:1.35; 4:1.65 |
| `peak` | `SOCIAL_INSURANCE` | YES:1.00; NO:1.15 |
| `peak` | `COVERAGE_PERIOD` | 10:1.00; 20:1.55; 30:2.10 |
| `peak` | `PAYMENT_PERIOD` | 10:1.00; 20:0.85; 30:0.75 |
| `grove` | `AGE_BAND` | 18-25:0.60; 26-30:0.80; 31-35:1.00; 36-40:1.30; 41-45:1.80; 46-50:2.50; 51-55:3.50; 56-60:4.60 |
| `grove` | `GENDER` | MALE:1.00; FEMALE:0.78 |
| `grove` | `OCCUPATION_CLASS` | 1:1.00; 2:1.10; 3:1.30; 4:1.60 |
| `grove` | `SOCIAL_INSURANCE` | YES:1.00; NO:1.05 |
| `grove` | `COVERAGE_PERIOD` | 10:1.00; 20:1.65; 30:2.40 |
| `grove` | `PAYMENT_PERIOD` | 10:1.00; 20:0.85; 30:0.75 |
| `breeze` | `AGE_BAND` | 18-25:0.80; 26-30:0.90; 31-35:1.00; 36-40:1.10; 41-45:1.20; 46-50:1.35; 51-55:1.50; 56-60:1.70 |
| `breeze` | `GENDER` | MALE:1.00; FEMALE:0.90 |
| `breeze` | `OCCUPATION_CLASS` | 1:1.00; 2:1.20; 3:1.50; 4:2.00 |
| `breeze` | `SOCIAL_INSURANCE` | YES:1.00; NO:1.05 |
| `breeze` | `COVERAGE_PERIOD` | 1:1.00 |
| `breeze` | `PAYMENT_PERIOD` | 1:1.00 |
| `tide` | `AGE_BAND` | 18-35:1.00; 36-45:1.02; 46-55:1.05; 56-60:1.08 |
| `tide` | `GENDER` | MALE:1.00; FEMALE:0.99 |
| `tide` | `OCCUPATION_CLASS` | 1:1.00; 2:1.01; 3:1.02; 4:1.05 |
| `tide` | `SOCIAL_INSURANCE` | YES:1.00; NO:1.01 |
| `tide` | `COVERAGE_PERIOD` | 5:1.00 |
| `tide` | `PAYMENT_PERIOD` | 5:1.00 |
| `pine` | `AGE_BAND` | 18-35:1.00; 36-45:1.03; 46-55:1.06 |
| `pine` | `GENDER` | MALE:1.00; FEMALE:0.98 |
| `pine` | `OCCUPATION_CLASS` | 1:1.00; 2:1.01; 3:1.02; 4:1.05 |
| `pine` | `SOCIAL_INSURANCE` | YES:1.00; NO:1.01 |
| `pine` | `COVERAGE_PERIOD` | 10:1.00; 20:1.00 |
| `pine` | `PAYMENT_PERIOD` | 10:1.00; 20:0.90 |

## 四步试算与计算口径

试算请求 `POST /api/quote` 字段：`product`、`planId`、`age`、`gender`（`MALE`/`FEMALE`）、`occupationClass`（1–4）、`socialInsurance`（布尔）、`coveragePeriod`、`paymentPeriod`、`amount`。为兼容旧版，`planId` 省略时选该产品排序第一的启用方案；`gender` 省略为 `MALE`、`occupationClass` 省略为 `1`、`socialInsurance` 省略为 `true`；两个期间都省略时选方案第一个合法期间组合；仅提供一个期间返回 400。

1. **策略路由**：按产品 `kind` 查策略注册表路由到 `PROTECTION` 或 `SAVINGS` 处理器，新增险种分类只需注册新的策略实现。
2. **参数预处理**：依次校验产品启用、方案存在且属于该产品且启用、年龄边界、金额范围与步长（`amount % amountStep == 0`）、性别与职业等级 1–4、职业等级上限、高危职业保额上限、期间组合合法；非法返回 HTTP 400，响应体 `{"code":"BAD_REQUEST","message":"..."}`。
3. **系数预处理**：分别命中 `AGE_BAND`（区间包含年龄）、`GENDER`、`OCCUPATION_CLASS`、`SOCIAL_INSURANCE`、`COVERAGE_PERIOD`、`PAYMENT_PERIOD`，累乘后保留 6 位小数（`HALF_UP`）得到 `totalFactor`，并返回六个 `factors` 明细（`dimension`、`dimensionLabel`、`value`、`displayValue`、`multiplier`）。
4. **保费/给付计算**（金额统一保留 2 位小数 `HALF_UP`）：
   - 保障类：`premium = round2(amount × rate × totalFactor)`；`maturity` 为 `null`；`benefitSchedule` 为空数组；每条责任 `benefitAmount = round2(amount × benefitRatio)`，并附带方案的 `waitDays` 与 `deductible`。
   - 理财储蓄类：`annualPremium = round2(amount × totalFactor)`；第 `y` 年现金价值 `value_y = round2((value_{y-1} + annualPremium) × (1 + rate))`（`value_0 = 0`，`y = 1..coveragePeriod`）；返回 `premium = annualPremium`、`maturity = value_N` 与 `benefitSchedule` 年度表，每行字段为 `year`、`premiumPaid`（当年交费）、`accumulatedValue`（复利累计现金价值）、`maturityBenefit`（仅最后一年等于 `value_N`，其余年份为 `0.00`）。

试算响应 `QuoteResponse` 同时保留旧版 `name`（产品名）、`premium`、`maturity` 字段，并包含 `productId`、`planId`、`planName`、`kind`、`strategy`、`rate`、`waitDays`、`deductible`、`totalFactor`、`params`、`factors`、`coverages`、`benefitSchedule`。

### 已知算例（测试与冒烟期望值）

| 方案与输入 | totalFactor | premium | maturity / 首末给付 |
| --- | --- | --- | --- |
| `harbor-basic` 31 岁男 1 类有社保 1/1 30 万 | 1.8 | 540.00 | — |
| `harbor-basic` 30 岁默认因子 1/1 30 万 | 1.2 | 360.00 | — |
| `harbor-basic` 28 岁女 2 类无社保 1/1 30 万 | 1.5675 | 470.25 | 责任 240000.00 / 180000.00 |
| `peak-basic` 40 岁男 2 类有社保 20/20 30 万 | 2.4242 | 1454.52 | 责任 300000.00 / 90000.00 |
| `grove-basic` 35 岁男 1 类有社保 30/30 50 万 | 1.8 | 720.00 | — |
| `breeze-basic` 28 岁男 2 类有社保 1/1 20 万 | 1.08 | 129.60 | — |
| `tide-standard` 26 岁默认因子 5/5 1 万 | 1.0 | 10000.00 | 52765.68；年度 10180.00 / 20543.24 / 31093.02 / 41832.69 / 52765.68 |
| `tide-standard` 40 岁女 3 类无社保 5/5 2 万 | 1.040296 | 20805.92 | 109783.85；首年 21180.43 |
| `pine-basic` 50 岁男 2 类有社保 10/10 1 万 | 1.0706 | 10706.00 | 119572.26；首年 10920.12 |
| `pine-plus` 30 岁男 1 类有社保 20/20 1 万 | 0.9 | 9000.00 | 233064.19；首年 9216.00 |

## 对外接口

公共接口（经网关 `/api/**` 转发到保险服务）：

- `GET /api/products`：启用产品列表 `{id,name,kind,category,rate,enabled,planCount}`，其中 `rate` 取排序第一的启用方案费率以兼容旧前端。
- `GET /api/products/{id}`：产品聚合详情，包含 `underwritingPack` 与全部启用 `plans`；每个方案包含费率、等待期、免赔额、金额/年龄/职业限制、`periodOptions`、`coverages` 与完整 `factors` 选项（含维度、取值、中文标签和乘数）。不存在或已下架返回 404。
- `POST /api/quote`：四步试算。参数非法返回 400 且 `message` 说明原因；产品不存在返回 404。

运营接口（请求头 `X-Admin` 必须等于配置的 `ADMIN_TOKEN`；未配置、缺失或错误统一返回 403；配置非法返回 400 并附 `message`）：

- `POST /api/admin/plans`：新增方案（请求体 `PlanConfigDto`：`id`、`productId`、`name`、`enabled`、`rate`、`waitDays`、`deductible`、`amountMin`、`amountMax`、`amountStep`、`ageMin`、`ageMax`、`occupationMax`、`highRiskOccupation`、`highRiskAmountCap`、`periodOptions`、`coverages`）。
- `PUT /api/admin/plans/{planId}`：新增或修改方案；更新时未提供的字段沿用现有配置，提供了 `periodOptions`/`coverages` 则整体替换。
- `PUT /api/admin/plans/{planId}/rate`：修改费率，请求体 `{"rate": 0.0020}`。
- `PUT|POST /api/admin/plans/{planId}/factors`：新增或修改因子，请求体 `{"dimension":"AGE_BAND","value":"26-30","multiplier":1.2}`。
- `PUT|POST /api/admin/plans/{planId}/factors/{dimension}/{value}`：按路径指定维度与取值更新因子乘数，请求体 `{"multiplier":1.2}`。
- `PUT /api/admin/plans/{planId}/enabled`：上下架方案，请求体 `{"enabled": false}`。
- `PUT /api/products`：旧版兼容接口；更新产品名称、险种分类、启用状态，并把 `rate` 写入该产品排序第一的方案（按 `sort_order`、`id` 排序，不区分启用状态；新产品会生成 `{id}-default` 默认方案与完整因子表）。`rate` 与方案费率使用同一校验：必须大于 0 且不超过 1，最多 6 位小数，超出返回 400。

运营接口校验的非法配置包括：方案/责任标识格式、负费率或零费率、负免赔额、金额上下限或步长、年龄上下限、职业等级范围为 1–4、高危职业阈值与上限、期间组合（正整数、缴费不超保障、不重复）、责任给付比例（0–1）、未知因子维度、非法因子取值（性别、年龄段、职业等级、社保、期间）及非正因子乘数。

## 产品聚合缓存与联动失效

- 本地模式使用进程内 `InMemoryCatalogCache`；全栈模式使用 `RedisCatalogCache`，通过 `spring.data.redis.*`（端口 26379、密码 `${STACK_PASSWORD}`）连接 Redis。
- 缓存键：产品列表 `tti:catalog:products`，产品聚合详情 `tti:catalog:product:{productId}`。
- 每次运营写操作在数据库事务提交之后显式淘汰对应产品聚合缓存与列表缓存（`evictProduct(productId)` + `evictList()`），使下一次详情查询与试算立即返回最新方案、费率或系数；事务失败时不会提前清缓存。
