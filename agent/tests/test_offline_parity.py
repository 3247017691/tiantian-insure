"""Offline JS engine parity with server catalog, scopes and worked examples.

Fast guard against drift between ``site/js/engine/catalog-data.js`` /
``underwriting.js`` / ``pricing.js`` and the server-side truth
(``docs/catalog.md``, ``CatalogSeedData.java`` via catalog tests, and
``platform/rule/src/main/resources/rules/underwriting-scopes.json``).
"""

import json
import subprocess
import unittest
from decimal import Decimal
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
CATALOG = ROOT / "docs" / "catalog.md"
SCOPES_JSON = (
    ROOT
    / "platform"
    / "rule"
    / "src"
    / "main"
    / "resources"
    / "rules"
    / "underwriting-scopes.json"
)

QUOTES = [
    {
        "name": "harbor-31",
        "input": {
            "product": "harbor", "planId": "harbor-basic", "age": 31,
            "gender": "MALE", "occupationClass": 1, "socialInsurance": True,
            "coveragePeriod": 1, "paymentPeriod": 1, "amount": 300000,
        },
        "totalFactor": "1.8", "premium": "540.00", "maturity": None,
    },
    {
        "name": "harbor-30-default",
        "input": {"product": "harbor", "age": 30, "amount": 300000},
        "totalFactor": "1.2", "premium": "360.00", "maturity": None,
    },
    {
        "name": "harbor-28-female-2-no-social",
        "input": {
            "product": "harbor", "planId": "harbor-basic", "age": 28,
            "gender": "FEMALE", "occupationClass": 2, "socialInsurance": False,
            "coveragePeriod": 1, "paymentPeriod": 1, "amount": 300000,
        },
        "totalFactor": "1.5675", "premium": "470.25", "maturity": None,
        "coverageAmounts": ["240000.00", "180000.00"],
    },
    {
        "name": "peak-40-20-20",
        "input": {
            "product": "peak", "planId": "peak-basic", "age": 40,
            "gender": "MALE", "occupationClass": 2, "socialInsurance": True,
            "coveragePeriod": 20, "paymentPeriod": 20, "amount": 300000,
        },
        "totalFactor": "2.4242", "premium": "1454.52", "maturity": None,
        "coverageAmounts": ["300000.00", "90000.00"],
    },
    {
        "name": "grove-35-30-30",
        "input": {
            "product": "grove", "planId": "grove-basic", "age": 35,
            "gender": "MALE", "occupationClass": 1, "socialInsurance": True,
            "coveragePeriod": 30, "paymentPeriod": 30, "amount": 500000,
        },
        "totalFactor": "1.8", "premium": "720.00", "maturity": None,
    },
    {
        "name": "breeze-28",
        "input": {
            "product": "breeze", "planId": "breeze-basic", "age": 28,
            "gender": "MALE", "occupationClass": 2, "socialInsurance": True,
            "coveragePeriod": 1, "paymentPeriod": 1, "amount": 200000,
        },
        "totalFactor": "1.08", "premium": "129.60", "maturity": None,
    },
    {
        "name": "tide-26-default",
        "input": {"product": "tide", "age": 26, "amount": 10000},
        "totalFactor": "1.0", "premium": "10000.00", "maturity": "52765.68",
        "schedule": ["10180.00", "20543.24", "31093.02", "41832.69", "52765.68"],
    },
    {
        "name": "tide-40-female-3-no-social",
        "input": {
            "product": "tide", "planId": "tide-standard", "age": 40,
            "gender": "FEMALE", "occupationClass": 3, "socialInsurance": False,
            "coveragePeriod": 5, "paymentPeriod": 5, "amount": 20000,
        },
        "totalFactor": "1.040296", "premium": "20805.92", "maturity": "109783.85",
        "firstAccumulated": "21180.43",
    },
    {
        "name": "pine-50",
        "input": {
            "product": "pine", "planId": "pine-basic", "age": 50,
            "gender": "MALE", "occupationClass": 2, "socialInsurance": True,
            "coveragePeriod": 10, "paymentPeriod": 10, "amount": 10000,
        },
        "totalFactor": "1.0706", "premium": "10706.00", "maturity": "119572.26",
        "firstAccumulated": "10920.12",
    },
    {
        "name": "pine-plus-30",
        "input": {
            "product": "pine", "planId": "pine-plus", "age": 30,
            "gender": "MALE", "occupationClass": 1, "socialInsurance": True,
            "coveragePeriod": 20, "paymentPeriod": 20, "amount": 10000,
        },
        "totalFactor": "0.9", "premium": "9000.00", "maturity": "233064.19",
        "firstAccumulated": "9216.00",
    },
]

NODE_SCRIPT = r"""
import {
  createSeedCatalog,
  PRODUCT_ORDER,
  UNDERWRITING_SCOPES,
} from './site/js/engine/catalog-data.js'
import { quote } from './site/js/engine/pricing.js'
import { evaluateRules, scopeFor } from './site/js/engine/underwriting.js'

const input = JSON.parse(process.env.PARITY_INPUT || '{}')
const catalog = createSeedCatalog()
const quotes = {}
for (const item of input.quotes || []) {
  const result = quote(catalog, item.input)
  quotes[item.name] = {
    productId: result.productId,
    planId: result.planId,
    strategy: result.strategy,
    totalFactor: result.totalFactor,
    premium: result.premium,
    maturity: result.maturity,
    coverageAmounts: (result.coverages || []).map((c) => c.benefitAmount),
    schedule: (result.benefitSchedule || []).map((row) => row.accumulatedValue),
    firstAccumulated: result.benefitSchedule?.[0]?.accumulatedValue ?? null,
  }
}
const boundaries = []
for (const productId of PRODUCT_ORDER) {
  const scope = scopeFor(productId)
  const cases = []
  const add = (label, age, occupationClass, admitted, diseases) => {
    const input = { age, occupationClass, admitted, diseases }
    const outcome = evaluateRules(scope, input)
    cases.push({ label, ...input, ...outcome })
  }
  const baseOcc = 1
  add('ageMin', scope.ageMin, baseOcc, false, [])
  add('ageMin-1', scope.ageMin - 1, baseOcc, false, [])
  add('ageMax', scope.ageMax, baseOcc, false, [])
  add('ageMax+1', scope.ageMax + 1, baseOcc, false, [])
  add('reviewAge-1', scope.reviewAge - 1, baseOcc, false, [])
  add('reviewAge', scope.reviewAge, baseOcc, false, [])
  add('occMax', scope.ageMin, scope.occupationMax, false, [])
  if (scope.occupationMax < 4) {
    add('occMax+1', scope.ageMin, scope.occupationMax + 1, false, [])
  }
  add('admitted', scope.ageMin, baseOcc, true, [])
  scope.tabooDiseases.forEach((disease, index) => {
    add(`taboo-${index}`, scope.ageMin, baseOcc, false, [disease])
  })
  add('unrelated-disease', scope.ageMin, baseOcc, false, ['高血压'])
  add(
    'priority-disease',
    scope.ageMin - 1,
    4,
    true,
    [scope.tabooDiseases[0]]
  )
  boundaries.push({
    productId,
    statuses: Object.keys(UNDERWRITING_SCOPES),
    scope,
    cases,
  })
}
process.stdout.write(JSON.stringify({
  catalog: catalog.map((product) => ({
    id: product.id,
    name: product.name,
    kind: product.kind,
    category: product.category,
    underwritingPack: product.underwritingPack,
    plans: product.plans,
  })),
  quotes,
  boundaries,
}))
"""


def dump_offline_engine():
    payload = json.dumps({"quotes": QUOTES}, ensure_ascii=False)
    completed = subprocess.run(
        [
            "node",
            "--experimental-default-type=module",
            "--input-type=module",
            "-e",
            NODE_SCRIPT,
        ],
        cwd=ROOT,
        env={**__import__("os").environ, "PARITY_INPUT": payload},
        capture_output=True,
        text=True,
        encoding="utf-8",
        timeout=30,
    )
    if completed.returncode != 0:
        raise AssertionError(
            "Node 离线引擎导出失败:\n" + (completed.stderr or completed.stdout)
        )
    return json.loads(completed.stdout)


def markdown_tables(text):
    tables, current = [], []
    for line in text.replace("\r\n", "\n").splitlines():
        if line.strip().startswith("|"):
            current.append(line.strip())
        elif current:
            tables.append(current)
            current = []
    if current:
        tables.append(current)
    return tables


def cells(row):
    return [cell.strip() for cell in row.strip().strip("|").split("|")]


def unquote(value):
    return value.strip().strip("`")


def parse_catalog():
    text = CATALOG.read_text(encoding="utf-8")
    kinds, plans, coverages, factors = {}, {}, {}, {}
    for table in markdown_tables(text):
        header = cells(table[0])
        if header and header[0] == "险种分类 `kind`":
            for row in table[2:]:
                c = cells(row)
                kinds[unquote(c[0])] = {"label": c[1], "category": unquote(c[2])}
        elif "产品" in header and "方案" in header and "等待期(天)" in header:
            for row in table[2:]:
                c = cells(row)
                plan_id = unquote(c[3])
                amount_range, amount_step = c[8].split("/", 1)
                amount_min, amount_max = amount_range.strip().split("–")
                age_min, age_max = c[9].split("–")
                high_occ, high_cap = c[11].split("/", 1)
                period_cell = c[12]
                if period_cell == "同上六种":
                    periods = ["10/10", "20/10", "20/20", "30/10", "30/20", "30/30"]
                else:
                    periods = [p.strip() for p in period_cell.split(",")]
                plans[plan_id] = {
                    "product": unquote(c[0]),
                    "productName": c[1],
                    "kind": unquote(c[2]),
                    "planId": plan_id,
                    "planName": c[4],
                    "rate": c[5],
                    "waitDays": int(c[6]),
                    "deductible": c[7],
                    "amountMin": int(amount_min),
                    "amountMax": int(amount_max),
                    "amountStep": int(amount_step),
                    "ageMin": int(age_min),
                    "ageMax": int(age_max),
                    "occupationMax": int(c[10]),
                    "highRiskOccupation": int(high_occ.strip()),
                    "highRiskAmountCap": int(high_cap.strip()),
                    "periods": periods,
                }
        elif "责任 id" in header:
            for row in table[2:]:
                c = cells(row)
                coverages[(unquote(c[0]), unquote(c[1]))] = {
                    "name": c[2],
                    "benefitRatio": c[3],
                }
        elif "维度" in header and "取值与乘数" in header:
            for row in table[2:]:
                c = cells(row)
                pairs = {}
                for item in c[2].split(";"):
                    item = item.strip()
                    if not item:
                        continue
                    key, value = item.split(":", 1)
                    pairs[key.strip()] = value.strip()
                factors.setdefault(unquote(c[0]), {})[unquote(c[1])] = pairs
    return kinds, plans, coverages, factors


def expected_underwriting(scope, age, occupation_class, admitted, diseases):
    text = "|" + "|".join(diseases) + "|" if diseases else ""
    for disease in scope["tabooDiseases"]:
        if f"|{disease}|" in text:
            return "DECLINED", f"禁忌疾病-{disease}"
    if age < scope["ageMin"] or age > scope["ageMax"]:
        return "DECLINED", "年龄超出承保范围"
    if occupation_class > scope["occupationMax"]:
        return "DECLINED", "职业等级超出承保范围"
    if admitted:
        return "MANUAL_REVIEW", "既往住院史需人工复核"
    if age >= scope["reviewAge"]:
        return "MANUAL_REVIEW", "高龄需人工复核"
    return "APPROVED", "标准承保"


class OfflineEngineParityTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.dump = dump_offline_engine()
        cls.kinds, cls.plans, cls.coverages, cls.factors = parse_catalog()
        cls.scopes = json.loads(SCOPES_JSON.read_text(encoding="utf-8"))

    def test_offline_catalog_matches_catalog_doc_and_server_seed_truth(self):
        offline_products = {p["id"]: p for p in self.dump["catalog"]}
        self.assertEqual(set(offline_products), {p["product"] for p in self.plans.values()})
        offline_plans = {
            plan["id"]: (product, plan)
            for product in self.dump["catalog"]
            for plan in product["plans"]
        }
        self.assertEqual(set(offline_plans), set(self.plans))
        for product_id, product in offline_products.items():
            expected_kind = next(
                p["kind"] for p in self.plans.values() if p["product"] == product_id
            )
            self.assertEqual(product["name"], next(
                p["productName"] for p in self.plans.values() if p["product"] == product_id
            ))
            self.assertEqual(product["kind"], expected_kind)
            self.assertEqual(product["category"], self.kinds[expected_kind]["category"])
            self.assertEqual(product["underwritingPack"], product_id)

        for plan_id, doc_plan in self.plans.items():
            product, plan = offline_plans[plan_id]
            self.assertEqual(plan["productId"], doc_plan["product"], plan_id)
            self.assertEqual(plan["name"], doc_plan["planName"], plan_id)
            self.assertEqual(Decimal(str(plan["rate"])), Decimal(doc_plan["rate"]), plan_id)
            self.assertEqual(plan["waitDays"], doc_plan["waitDays"], plan_id)
            self.assertEqual(
                Decimal(str(plan["deductible"])), Decimal(doc_plan["deductible"]), plan_id
            )
            for field in (
                "amountMin", "amountMax", "amountStep", "ageMin", "ageMax",
                "occupationMax", "highRiskOccupation", "highRiskAmountCap",
            ):
                self.assertEqual(plan[field], doc_plan[field], f"{plan_id} {field}")
            self.assertEqual(
                {f"{p['coveragePeriod']}/{p['paymentPeriod']}" for p in plan["periodOptions"]},
                set(doc_plan["periods"]),
                plan_id,
            )
            expected_coverages = {
                cov_id: (cov["name"], Decimal(cov["benefitRatio"]))
                for (pid, cov_id), cov in self.coverages.items()
                if pid == plan_id
            }
            actual_coverages = {
                cov["id"]: (cov["name"], Decimal(str(cov["benefitRatio"])))
                for cov in plan["coverages"]
            }
            self.assertEqual(actual_coverages, expected_coverages, plan_id)

            coverage_values = {
                str(p["coveragePeriod"]) for p in plan["periodOptions"]
            }
            payment_values = {
                str(p["paymentPeriod"]) for p in plan["periodOptions"]
            }
            expected_factors = {}
            for dimension, pairs in self.factors[doc_plan["product"]].items():
                if dimension == "COVERAGE_PERIOD":
                    expected_factors[dimension] = {
                        k: Decimal(v) for k, v in pairs.items() if k in coverage_values
                    }
                elif dimension == "PAYMENT_PERIOD":
                    expected_factors[dimension] = {
                        k: Decimal(v) for k, v in pairs.items() if k in payment_values
                    }
                else:
                    expected_factors[dimension] = {
                        k: Decimal(v) for k, v in pairs.items()
                    }
            actual_factors = {}
            for factor in plan["factors"]:
                actual_factors.setdefault(factor["dimension"], {})[
                    str(factor["value"])
                ] = Decimal(str(factor["multiplier"]))
            self.assertEqual(actual_factors, expected_factors, plan_id)

    def test_offline_underwriting_scopes_match_json_and_three_state_boundaries(self):
        expected_scopes = {scope["productId"]: scope for scope in self.scopes}
        boundaries = {item["productId"]: item for item in self.dump["boundaries"]}
        self.assertEqual(set(boundaries), set(expected_scopes))
        for product_id, expected in expected_scopes.items():
            item = boundaries[product_id]
            self.assertEqual(item["scope"], expected, product_id)
            self.assertEqual(set(item["statuses"]), set(expected_scopes), product_id)
            self.assertEqual(item["scope"]["tabooDiseases"], expected["tabooDiseases"])
            for case in item["cases"]:
                decision, rule = expected_underwriting(
                    expected,
                    case["age"],
                    case["occupationClass"],
                    case["admitted"],
                    case["diseases"],
                )
                self.assertEqual(case["decision"], decision, f"{product_id} {case}")
                self.assertEqual(case["matchedRules"], [rule], f"{product_id} {case}")
                self.assertTrue(case["summary"], f"{product_id} {case}")

    def test_offline_pricing_worked_examples_match_catalog_doc(self):
        for example in QUOTES:
            with self.subTest(example=example["name"]):
                result = self.dump["quotes"][example["name"]]
                self.assertEqual(
                    Decimal(str(result["totalFactor"])), Decimal(example["totalFactor"])
                )
                self.assertEqual(
                    Decimal(str(result["premium"])), Decimal(example["premium"])
                )
                if example["maturity"] is None:
                    self.assertIsNone(result["maturity"])
                else:
                    self.assertEqual(
                        Decimal(str(result["maturity"])), Decimal(example["maturity"])
                    )
                if "coverageAmounts" in example:
                    self.assertEqual(
                        [Decimal(str(v)) for v in result["coverageAmounts"]],
                        [Decimal(v) for v in example["coverageAmounts"]],
                    )
                if "schedule" in example:
                    self.assertEqual(
                        [Decimal(str(v)) for v in result["schedule"]],
                        [Decimal(v) for v in example["schedule"]],
                    )
                if "firstAccumulated" in example:
                    self.assertEqual(
                        Decimal(str(result["firstAccumulated"])),
                        Decimal(example["firstAccumulated"]),
                    )

    def test_start_script_imports_urllib_request(self):
        source = (ROOT / "scripts" / "start.py").read_text(encoding="utf8")
        self.assertIn("import urllib.request", source)
        self.assertIn("urllib.request.build_opener", source)

    def test_offline_high_risk_inheritance_validation(self):
        script = f"""
globalThis.localStorage = {{ getItem: () => null, setItem: () => {{}}, removeItem: () => {{}} }};
import {{ OfflineEngine, OFFLINE_ADMIN_TOKEN }} from {json.dumps((ROOT / 'site' / 'js' / 'engine' / 'offline.js').as_uri())};
const engine = new OfflineEngine('00000000-0000-4000-8000-000000000001');
if (engine.timer) clearInterval(engine.timer);
const before = engine.state.catalog.flatMap((p) => p.plans).find((p) => p.highRiskOccupation != null);
const checks = [];
function expectBad(name, fn) {{
  try {{
    fn();
    checks.push({{ name, ok: false, reason: 'expected error' }});
  }} catch (err) {{
    checks.push({{ name, ok: err.status === 400, status: err.status, message: err.message }});
  }}
}}
expectBad('lower_occupation_max', () => engine.adminUpdatePlan(before.id, {{ occupationMax: before.highRiskOccupation - 1 }}, OFFLINE_ADMIN_TOKEN));
expectBad('lower_amount_max', () => engine.adminUpdatePlan(before.id, {{ amountMax: before.highRiskAmountCap - before.amountStep }}, OFFLINE_ADMIN_TOKEN));
expectBad('clear_only_occupation', () => engine.adminUpdatePlan(before.id, {{ highRiskOccupation: null }}, OFFLINE_ADMIN_TOKEN));
expectBad('clear_only_amount_cap', () => engine.adminUpdatePlan(before.id, {{ highRiskAmountCap: null }}, OFFLINE_ADMIN_TOKEN));
console.log(JSON.stringify(checks));
process.exit(0);
"""
        proc = subprocess.run(
            ["node", "--input-type=module", "-e", script],
            cwd=ROOT,
            capture_output=True,
            text=True,
            encoding="utf8",
        )
        self.assertEqual(proc.returncode, 0, proc.stderr)
        checks = json.loads(proc.stdout)
        self.assertTrue(checks)
        for item in checks:
            self.assertTrue(item["ok"], item)


if __name__ == "__main__":
    unittest.main()
