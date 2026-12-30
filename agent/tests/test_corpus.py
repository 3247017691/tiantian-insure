"""Multi-document corpus and docs/catalog.md consistency tests (local deps only)."""

import json
import re
import sys
import unittest
from pathlib import Path

AGENT = Path(__file__).resolve().parents[1]
ROOT = AGENT.parent
if str(AGENT) not in sys.path:
    sys.path.insert(0, str(AGENT))

from chunking import load_corpus  # noqa: E402

KNOWLEDGE = AGENT / "knowledge"
CATALOG = ROOT / "docs" / "catalog.md"
JAVA_SEED = (
    ROOT
    / "platform"
    / "insurance"
    / "src"
    / "main"
    / "java"
    / "cn"
    / "tiantian"
    / "insurance"
    / "CatalogSeedData.java"
)
UNDERWRITING_SCOPES = (
    ROOT
    / "platform"
    / "rule"
    / "src"
    / "main"
    / "resources"
    / "rules"
    / "underwriting-scopes.json"
)

PRODUCTS = {
    "harbor": ("晴湾住院医疗险", "harbor-terms.md"),
    "peak": ("峰岚重大疾病保险", "peak-terms.md"),
    "grove": ("青林定期寿险", "grove-terms.md"),
    "breeze": ("微风意外伤害保险", "breeze-terms.md"),
    "tide": ("潮汐五年储蓄险", "tide-terms.md"),
    "pine": ("松年养老年金保险", "pine-terms.md"),
}

REQUIRED_DOCS = {
    *[doc for _, doc in PRODUCTS.values()],
    "underwriting-manual.md",
    "claims-guide.md",
    "rider-scan.pdf",
}


def markdown_tables(text):
    tables = []
    current = []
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
    tables = markdown_tables(text)
    plans = {}
    coverages = {}
    factors = {}
    for table in tables:
        header = cells(table[0])
        if "产品" in header and "方案" in header and "等待期(天)" in header:
            for row in table[2:]:
                c = cells(row)
                product, name, kind, plan_id, plan_name = c[:5]
                product = unquote(product)
                kind = unquote(kind)
                plan_id = unquote(plan_id)
                rate, wait_days, deductible = c[5:8]
                amount_range, amount_step = c[8].split("/", 1)
                amount_min, amount_max = amount_range.strip().split("–")
                age_min, age_max = c[9].split("–")
                occ_max = c[10]
                high_occ, high_cap = c[11].split("/", 1)
                period_cell = c[12]
                if period_cell == "同上六种":
                    periods = [
                        "10/10",
                        "20/10",
                        "20/20",
                        "30/10",
                        "30/20",
                        "30/30",
                    ]
                else:
                    periods = [p.strip() for p in period_cell.split(",")]
                plans[(product, plan_id)] = {
                    "product": product,
                    "product_name": name,
                    "kind": kind,
                    "plan_id": plan_id,
                    "plan_name": plan_name,
                    "rate": rate,
                    "wait_days": int(wait_days),
                    "deductible": deductible,
                    "amount_min": int(amount_min),
                    "amount_max": int(amount_max),
                    "amount_step": int(amount_step),
                    "age_min": int(age_min),
                    "age_max": int(age_max),
                    "occ_max": int(occ_max),
                    "high_risk_occ": int(high_occ.strip()),
                    "high_risk_cap": int(high_cap.strip()),
                    "periods": periods,
                }
        elif "责任 id" in header:
            for row in table[2:]:
                c = cells(row)
                coverages[(unquote(c[0]), unquote(c[1]))] = {
                    "plan_id": unquote(c[0]),
                    "coverage_id": unquote(c[1]),
                    "name": c[2],
                    "benefit_ratio": c[3],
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
    return plans, coverages, factors


def parse_doc_plan_rows(text):
    rows = {}
    for table in markdown_tables(text):
        header = cells(table[0])
        if "方案" in header and "方案名" in header and "等待期(天)" in header:
            for row in table[2:]:
                c = cells(row)
                rows[unquote(c[0])] = c
    return rows


def parse_named_table(text, heading, header_marker):
    """Return data rows of the first table after a heading."""
    lines = text.replace("\r\n", "\n").splitlines()
    for index, line in enumerate(lines):
        if line.strip() == heading:
            table = []
            for following in lines[index + 1 :]:
                if following.startswith("#") and table:
                    break
                if following.strip().startswith("|"):
                    table.append(following.strip())
                elif table and following.strip():
                    break
            if table:
                header = cells(table[0])
                assert header_marker in header, (heading, header)
                return [cells(row) for row in table[2:]]
    return []


def product_sections(text, heading):
    lines = text.replace("\r\n", "\n").splitlines()
    found = False
    result = []
    for line in lines:
        if line.strip() == heading:
            found = True
            continue
        if found and line.startswith("#"):
            break
        if found:
            result.append(line)
    return "\n".join(result)


class CorpusDocumentTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.plans, cls.coverages, cls.factors = parse_catalog()
        cls.chunks = load_corpus(KNOWLEDGE)
        cls.docs = sorted(file.name for file in KNOWLEDGE.iterdir())
        cls.by_doc = {}
        for chunk in cls.chunks:
            cls.by_doc.setdefault(chunk["document"], []).append(chunk)

    def test_required_documents_and_chunk_count(self):
        for doc in REQUIRED_DOCS:
            self.assertIn(doc, self.docs)
            self.assertTrue(self.by_doc.get(doc), doc)
        self.assertFalse((KNOWLEDGE / "guide.md").exists(), "old single guide should be retired")
        self.assertGreaterEqual(len(self.chunks), 60)
        self.assertLessEqual(len(self.chunks), 100)
        sources = [c["source"] for c in self.chunks]
        self.assertEqual(len(sources), len(set(sources)))
        for chunk in self.chunks:
            for key in ("source", "body", "document", "product", "section", "table", "page"):
                self.assertIn(key, chunk)
            self.assertTrue(chunk["body"].strip())
            self.assertIn("#", chunk["source"])
        self.assertGreaterEqual(len(self.plans), 12)
        self.assertGreaterEqual(len(self.coverages), 25)
        self.assertIn("harbor", self.factors)
        self.assertIn("pine", self.factors)

    def test_product_plan_parameters_match_catalog(self):
        for (product, plan_id), expected in self.plans.items():
            doc_name = PRODUCTS[product][1]
            text = (KNOWLEDGE / doc_name).read_text(encoding="utf-8")
            rows = parse_doc_plan_rows(text)
            self.assertIn(plan_id, rows, f"{plan_id} missing from {doc_name}")
            row = rows[plan_id]
            self.assertEqual(unquote(row[0]), plan_id)
            self.assertEqual(row[1], expected["plan_name"])
            self.assertEqual(row[2], expected["rate"])
            self.assertEqual(row[3], str(expected["wait_days"]))
            self.assertEqual(row[4], expected["deductible"])
            self.assertEqual(row[5], f"{expected['amount_min']}–{expected['amount_max']}")
            self.assertEqual(row[6], str(expected["amount_step"]))
            self.assertEqual(row[7], f"{expected['age_min']}–{expected['age_max']}")
            self.assertEqual(row[8], str(expected["occ_max"]))
            self.assertEqual(
                row[9], f"{expected['high_risk_occ']} / {expected['high_risk_cap']}"
            )
            self.assertEqual(
                {p.strip() for p in row[10].split(",")},
                set(expected["periods"]),
            )

    def test_product_coverage_ratios_match_catalog(self):
        for (plan_id, coverage_id), expected in self.coverages.items():
            product = plan_id.split("-", 1)[0]
            doc_name = PRODUCTS[product][1]
            text = (KNOWLEDGE / doc_name).read_text(encoding="utf-8")
            found = None
            for table in markdown_tables(text):
                header = cells(table[0])
                if "责任 id" in header:
                    for row in table[2:]:
                        c = cells(row)
                        if unquote(c[0]) == plan_id and unquote(c[1]) == coverage_id:
                            found = c
            self.assertIsNotNone(found, f"{coverage_id} missing from {doc_name}")
            self.assertEqual(found[2], expected["name"])
            self.assertEqual(found[3], expected["benefit_ratio"])
            self.assertTrue(found[4].strip())

    def test_product_factor_tables_match_catalog(self):
        for product, dimensions in self.factors.items():
            doc_name = PRODUCTS[product][1]
            text = (KNOWLEDGE / doc_name).read_text(encoding="utf-8")
            found = {}
            for table in markdown_tables(text):
                header = cells(table[0])
                if "维度" in header and "取值与乘数" in header:
                    for row in table[2:]:
                        c = cells(row)
                        pairs = {}
                        for item in c[1].split(";"):
                            item = item.strip()
                            if not item:
                                continue
                            key, value = item.split(":", 1)
                            pairs[key.strip()] = value.strip()
                        found[unquote(c[0])] = pairs
            self.assertEqual(found, dimensions, f"factor mismatch for {product}")

    def test_waiting_period_deductible_tables_match_catalog(self):
        for product, (_, doc_name) in PRODUCTS.items():
            text = (KNOWLEDGE / doc_name).read_text(encoding="utf-8")
            rows = parse_named_table(text, "## 等待期与免赔额", "等待期(天)")
            expected = {
                plan_id: plan
                for (prod, plan_id), plan in self.plans.items()
                if prod == product
            }
            self.assertEqual(set(unquote(r[0]) for r in rows), set(expected))
            for row in rows:
                plan = expected[unquote(row[0])]
                self.assertEqual(row[1], str(plan["wait_days"]))
                self.assertEqual(row[2], plan["deductible"])

    def test_exclusion_items_are_intact_in_chunks(self):
        for product, (_, doc_name) in PRODUCTS.items():
            text = (KNOWLEDGE / doc_name).read_text(encoding="utf-8")
            section = product_sections(text, "## 责任免除")
            items = [
                line.strip()
                for line in section.splitlines()
                if re.match(r"^\d+\.\s", line.strip())
            ]
            self.assertGreaterEqual(len(items), 5, doc_name)
            self.assertLessEqual(len(items), 8, doc_name)
            doc_chunks = self.by_doc[doc_name]
            for item in items:
                containing = [c for c in doc_chunks if item in c["body"].splitlines()]
                self.assertEqual(len(containing), 1, f"{doc_name}: {item}")
                self.assertTrue(containing[0]["source"].startswith(f"{doc_name}#责任免除"))

    def test_product_metadata_and_demo_rates(self):
        for product, (name, doc_name) in PRODUCTS.items():
            doc_chunks = self.by_doc[doc_name]
            self.assertTrue(all(c["product"] == product for c in doc_chunks))
            self.assertTrue(any(c["table"] for c in doc_chunks), doc_name)
            text = (KNOWLEDGE / doc_name).read_text(encoding="utf-8")
            self.assertIn(product, text)
            self.assertIn(name, text)
        tide = (KNOWLEDGE / "tide-terms.md").read_text(encoding="utf-8")
        self.assertIn("1.8%", tide)
        self.assertIn("2.2%", tide)
        pine = (KNOWLEDGE / "pine-terms.md").read_text(encoding="utf-8")
        self.assertIn("2.0%", pine)
        self.assertIn("2.4%", pine)
        self.assertIn("52765.68", tide)
        self.assertIn("119572.26", pine)

    def test_underwriting_manual_scope_and_disease_lists(self):
        manual = (KNOWLEDGE / "underwriting-manual.md").read_text(encoding="utf-8")
        scopes = {
            scope["productId"]: scope
            for scope in json.loads(UNDERWRITING_SCOPES.read_text(encoding="utf-8"))
        }
        rows = parse_named_table(
            manual, "## 产品核保范围表", "高龄复核阈值 reviewAge"
        )
        scope_rows = {unquote(r[0]): r for r in rows}
        self.assertEqual(set(scope_rows), set(PRODUCTS))
        for product, (name, doc_name) in PRODUCTS.items():
            expected = scopes[product]
            self.assertEqual(expected["productId"], product)
            row = scope_rows[product]
            self.assertEqual(row[1], name)
            self.assertEqual(row[3], f"{expected['ageMin']}–{expected['ageMax']}")
            self.assertEqual(row[4], str(expected["reviewAge"]))
            self.assertEqual(row[5], str(expected["occupationMax"]))
            doc_text = (KNOWLEDGE / doc_name).read_text(encoding="utf-8")
            self.assertIn(f"reviewAge` 为 {expected['reviewAge']} 岁", doc_text)
            self.assertIn(
                f"occupationMax` 为 {expected['occupationMax']} 类", doc_text
            )
        disease_rows = parse_named_table(manual, "## 产品禁忌疾病清单", "禁忌疾病")
        diseases = {unquote(r[0]): r[2] for r in disease_rows}
        self.assertEqual(set(diseases), set(PRODUCTS))
        for product, (_, doc_name) in PRODUCTS.items():
            expected_items = scopes[product]["tabooDiseases"]
            self.assertGreaterEqual(len(expected_items), 5, product)
            self.assertLessEqual(len(expected_items), 7, product)
            items = [item.strip() for item in diseases[product].split("、") if item.strip()]
            self.assertEqual(items, expected_items, product)
            doc_text = (KNOWLEDGE / doc_name).read_text(encoding="utf-8")
            self.assertIn("、".join(expected_items), doc_text)
        for code in ("APPROVED", "MANUAL_REVIEW", "DECLINED"):
            self.assertIn(code, manual)
        self.assertIn("underwriting", manual.lower())

    def test_java_seed_data_matches_catalog(self):
        source = JAVA_SEED.read_text(encoding="utf-8")
        blocks = dict(
            re.findall(
                r"private static SeedProduct (\w+)\(\) \{(.*?)\n    \}",
                source,
                re.S,
            )
        )
        self.assertEqual(set(blocks), set(PRODUCTS))
        java_products = {}
        java_plans = {}
        java_coverages = {}
        java_factors = {}
        for method, block in blocks.items():
            product_match = re.search(
                r'new SeedProduct\("([^"]+)",\s*"([^"]+)",\s*"([^"]+)",\s*"([^"]+)",',
                block,
            )
            self.assertIsNotNone(product_match, method)
            product_id, name, kind, pack = product_match.groups()
            java_products[product_id] = (name, kind, pack)
            for match in re.finditer(
                r'plan\("([^"]+)",\s*"([^"]+)",\s*"([^"]+)",\s*(\d+),\s*"([^"]+)",\s*'
                r"(\d+),\s*(\d+),\s*(\d+),\s*(\d+),\s*(\d+),\s*(\d+),\s*(\d+),\s*(\d+),",
                block,
            ):
                (
                    plan_id,
                    plan_name,
                    rate,
                    wait_days,
                    deductible,
                    amount_min,
                    amount_max,
                    amount_step,
                    age_min,
                    age_max,
                    occ_max,
                    high_occ,
                    high_cap,
                ) = match.groups()
                java_plans[(product_id, plan_id)] = {
                    "plan_name": plan_name,
                    "rate": rate,
                    "wait_days": int(wait_days),
                    "deductible": deductible,
                    "amount_min": int(amount_min),
                    "amount_max": int(amount_max),
                    "amount_step": int(amount_step),
                    "age_min": int(age_min),
                    "age_max": int(age_max),
                    "occ_max": int(occ_max),
                    "high_risk_occ": int(high_occ),
                    "high_risk_cap": int(high_cap),
                }
            for match in re.finditer(
                r'cov\("([^"]+)",\s*"([^"]+)",\s*"([^"]*)",\s*"([^"]+)",\s*\d+\)',
                block,
            ):
                coverage_id, cov_name, _description, ratio = match.groups()
                java_coverages[coverage_id] = (cov_name, ratio)
            dimensions = {}
            for match in re.finditer(
                r'f\("([^"]+)",\s*"([^"]+)",\s*"([^"]+)"\)', block
            ):
                dimension, value, multiplier = match.groups()
                dimensions.setdefault(dimension, {})[value] = multiplier
            java_factors[product_id] = dimensions

        # Java seed accounts for every catalog plan/coverage/factor exactly.
        self.assertEqual(set(java_plans), set(self.plans))
        for key, expected in self.plans.items():
            actual = java_plans[key]
            for field in (
                "plan_name",
                "rate",
                "wait_days",
                "deductible",
                "amount_min",
                "amount_max",
                "amount_step",
                "age_min",
                "age_max",
                "occ_max",
                "high_risk_occ",
                "high_risk_cap",
            ):
                self.assertEqual(actual[field], expected[field], f"{key} {field}")
            name, kind, pack = java_products[key[0]]
            self.assertEqual(name, expected["product_name"])
            self.assertEqual(kind, expected["kind"])
            self.assertEqual(pack, key[0])
            self.assertIn(key[0], PRODUCTS)
        expected_coverage_ids = {cov_id for _, cov_id in self.coverages}
        self.assertEqual(set(java_coverages), expected_coverage_ids)
        for (_, coverage_id), expected in self.coverages.items():
            cov_name, ratio = java_coverages[coverage_id]
            self.assertEqual(cov_name, expected["name"])
            self.assertEqual(ratio, expected["benefit_ratio"])
        self.assertEqual(java_factors, self.factors)

    def test_claims_guide_contains_process_and_catalog_parameters(self):
        text = (KNOWLEDGE / "claims-guide.md").read_text(encoding="utf-8")
        for keyword in ("理赔流程", "时效", "材料", "1000.00", "80%", "90%", "0.80", "0.90"):
            self.assertIn(keyword, text)
        self.assertIn("演示系统", text)
        self.assertIn("不提供真实理赔", text)


if __name__ == "__main__":
    unittest.main()
