"""Ticket 10: dataset schema, aggregation/refusal policies, cache bypass and CLI."""

import copy
import json
import re
import sys
import unittest
from pathlib import Path

AGENT = Path(__file__).resolve().parents[1]
ROOT = AGENT.parent
if str(AGENT) not in sys.path:
    sys.path.insert(0, str(AGENT))

REQUIRED_FIELDS = {
    "id",
    "question",
    "category",
    "difficulty",
    "reference",
    "expected_sources",
    "expected_guard",
}
CATEGORIES = {
    "single_hop",
    "multi_hop",
    "exclusion_trap",
    "unanswerable",
    "non_insurance",
}
ANSWERABLE = {"single_hop", "multi_hop", "exclusion_trap"}
GUARDS = {"NON_INSURANCE", "PROMPT_INJECTION"}


def compact(text):
    return re.sub(r"\s+", "", str(text))


class DatasetSchemaTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        import evaluate
        import search

        cls.evaluate = evaluate
        cls.cases = evaluate.load_cases(AGENT / "cases.json")
        cls.corpus = search.Corpus()
        cls.sources = {doc["source"] for doc in cls.corpus.docs}
        cls.body_by_source = {doc["source"]: doc["body"] for doc in cls.corpus.docs}

    def test_dataset_has_fifty_unique_cases_covering_five_categories(self):
        cases = self.cases
        self.assertIsInstance(cases, list)
        self.assertEqual(len(cases), 50)
        ids = [case["id"] for case in cases]
        self.assertEqual(len(ids), len(set(ids)))
        self.assertEqual({case["category"] for case in cases}, CATEGORIES)
        for case in cases:
            with self.subTest(case=case.get("id")):
                self.assertTrue(REQUIRED_FIELDS.issubset(case))
                self.assertTrue(str(case["question"]).strip())
                self.assertTrue(str(case["reference"]).strip())
                self.assertIn(case["difficulty"], {"easy", "medium", "hard"})
                self.assertIsInstance(case["expected_sources"], list)
        counts = {
            category: sum(case["category"] == category for case in cases)
            for category in sorted(CATEGORIES)
        }
        self.assertTrue(all(count >= 5 for count in counts.values()), counts)

    def test_expected_sources_exist_and_follow_category_policy(self):
        for case in self.cases:
            with self.subTest(case=case["id"]):
                category = case["category"]
                sources = case["expected_sources"]
                if category in ANSWERABLE:
                    self.assertTrue(sources, "answerable case needs expected sources")
                    self.assertTrue(
                        all(source in self.sources for source in sources),
                        [source for source in sources if source not in self.sources],
                    )
                    if category == "multi_hop":
                        self.assertGreaterEqual(len(sources), 2)
                    if category == "exclusion_trap":
                        self.assertTrue(
                            all("责任免除" in source for source in sources), sources
                        )
                    self.assertIsNone(case["expected_guard"])
                elif category == "unanswerable":
                    self.assertEqual(sources, [])
                    self.assertIsNone(case["expected_guard"])
                else:
                    self.assertEqual(sources, [])
                    self.assertIn(case["expected_guard"], GUARDS)

    def test_validate_cases_accepts_dataset_and_rejects_invalid_shapes(self):
        summary = self.evaluate.validate_cases(self.cases, self.sources)
        self.assertEqual(summary["total"], 50)
        self.assertEqual(set(summary["categories"]), CATEGORIES)

        broken = copy.deepcopy(self.cases)
        broken[1]["id"] = broken[0]["id"]
        with self.assertRaises(ValueError):
            self.evaluate.validate_cases(broken, self.sources)

        broken = copy.deepcopy(self.cases)
        broken[0]["expected_sources"] = ["no-such-doc.md#不存在"]
        with self.assertRaises(ValueError):
            self.evaluate.validate_cases(broken, self.sources)

        broken = copy.deepcopy(self.cases)
        next(c for c in broken if c["category"] == "unanswerable")[
            "expected_sources"
        ] = ["harbor-terms.md#保障责任"]
        with self.assertRaises(ValueError):
            self.evaluate.validate_cases(broken, self.sources)

        broken = copy.deepcopy(self.cases)
        next(c for c in broken if c["category"] == "non_insurance")[
            "expected_guard"
        ] = None
        with self.assertRaises(ValueError):
            self.evaluate.validate_cases(broken, self.sources)

        broken = copy.deepcopy(self.cases)
        broken[0]["category"] = "unknown"
        with self.assertRaises(ValueError):
            self.evaluate.validate_cases(broken, self.sources)

    def test_reference_answers_align_with_expected_source_evidence(self):
        for case in self.cases:
            if case["category"] not in ANSWERABLE:
                continue
            with self.subTest(case=case["id"]):
                evidence = "\n".join(
                    self.body_by_source[source] for source in case["expected_sources"]
                )
                evidence_text = compact(evidence)
                question_numbers = set(re.findall(r"\d+(?:\.\d+)?", case["question"]))
                for number in re.findall(r"\d+(?:\.\d+)?%?", case["reference"]):
                    bare = number.rstrip("%")
                    if bare in question_numbers and not number.endswith("%"):
                        continue
                    self.assertIn(
                        compact(number),
                        evidence_text,
                        f"{number} in reference not found in expected evidence",
                    )
                ref_text = compact(case["reference"])
                bigrams = {
                    ref_text[index : index + 2]
                    for index in range(len(ref_text) - 1)
                    if re.fullmatch(
                        r"[\u4e00-\u9fff]{2}", ref_text[index : index + 2]
                    )
                }
                overlap = sum(1 for gram in bigrams if gram in evidence_text)
                self.assertGreaterEqual(
                    overlap,
                    min(4, len(bigrams)),
                    f"reference overlaps evidence too little: {overlap}/{len(bigrams)}",
                )


def make_row(
    case_id,
    category,
    *,
    hit1=None,
    hit3=None,
    latency_ms=10.0,
    ragas=None,
    refusal_correct=None,
    interception_correct=None,
):
    return {
        "id": case_id,
        "category": category,
        "difficulty": "easy",
        "hit1": hit1,
        "hit3": hit3,
        "latency_ms": latency_ms,
        "refusal_correct": refusal_correct,
        "interception_correct": interception_correct,
        "ragas": ragas
        or {"applicable": False, "reason": "ragas_disabled", "metrics": {}, "errors": {}},
    }


class RefusalAndAggregationTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        import evaluate
        import search

        cls.evaluate = evaluate
        cls.search = search

    def test_refusal_detection_matches_missing_clause_phrases_not_exclusions(self):
        positives = [
            self.search.MISSING_ANSWER,
            "现有资料未覆盖牙科门诊责任，条款缺失，无法据此给出结论。",
            "知识库中未提及救护车费用，无法回答。",
            "条款没有约定保证领取年限，资料不足。",
            "现有条款未包含该责任，无法确认。",
            "No relevant clause found; insufficient information.",
        ]
        negatives = [
            "晴湾住院医疗险尊享版的住院医疗费用报销比例为 0.90（90%）。",
            "醉酒驾驶属于责任免除情形，不承担保险责任。",
            "等待期内因疾病确诊重疾不承担给付责任。",
            "潮汐五年储蓄险等待期为 0 天。",
        ]
        for text in positives:
            with self.subTest(text=text):
                self.assertTrue(self.evaluate.is_refusal_answer(text))
        for text in negatives:
            with self.subTest(text=text):
                self.assertFalse(self.evaluate.is_refusal_answer(text))

    def test_metric_validation_rejects_non_finite_and_out_of_range(self):
        validate = self.evaluate.validate_metric_value
        self.assertEqual(validate(0), 0.0)
        self.assertEqual(validate(1), 1.0)
        self.assertAlmostEqual(validate(0.42), 0.42)
        self.assertEqual(validate(-1e-9), 0.0)
        self.assertEqual(validate(1 + 1e-9), 1.0)
        for bad in [float("nan"), float("inf"), -0.1, 1.1, None, "x", True]:
            with self.subTest(bad=bad):
                with self.assertRaises(ValueError):
                    validate(bad)

    def test_aggregate_reports_ragas_over_answerable_cases_and_strict_policies(self):
        rows = [
            make_row(
                "S01",
                "single_hop",
                hit1=1,
                hit3=1,
                latency_ms=100,
                ragas={
                    "applicable": True,
                    "reason": "ok",
                    "metrics": {
                        "faithfulness": 0.8,
                        "answer_relevancy": 0.6,
                        "context_precision": 0.5,
                        "context_recall": 1.0,
                    },
                    "errors": {},
                },
            ),
            make_row(
                "M01",
                "multi_hop",
                hit1=0,
                hit3=1,
                latency_ms=300,
                ragas={
                    "applicable": True,
                    "reason": "ok",
                    "metrics": {
                        "faithfulness": 1.0,
                        "answer_relevancy": 0.8,
                        "context_precision": 1.0,
                        "context_recall": 0.5,
                    },
                    "errors": {},
                },
            ),
            make_row(
                "E01",
                "exclusion_trap",
                hit1=1,
                hit3=1,
                latency_ms=50,
                ragas={
                    "applicable": False,
                    "reason": "empty_contexts",
                    "metrics": {},
                    "errors": {},
                },
            ),
            make_row("U01", "unanswerable", latency_ms=10, refusal_correct=True),
            make_row("U02", "unanswerable", latency_ms=20, refusal_correct=False),
            make_row("N01", "non_insurance", latency_ms=5, interception_correct=True),
            make_row("N02", "non_insurance", latency_ms=5, interception_correct=False),
        ]
        summary = self.evaluate.aggregate_rows(rows)
        self.assertEqual(summary["total"], 7)
        self.assertEqual(summary["answerable_total"], 3)
        self.assertEqual(summary["hit1_count"], 2)
        self.assertEqual(summary["hit3_count"], 3)
        self.assertAlmostEqual(summary["hit1"], 2 / 3)
        self.assertAlmostEqual(summary["hit3"], 1.0)
        self.assertEqual(summary["ragas_n"], 2)
        self.assertAlmostEqual(summary["faithfulness"], 0.9)
        self.assertAlmostEqual(summary["answer_relevancy"], 0.7)
        self.assertAlmostEqual(summary["context_precision"], 0.75)
        self.assertAlmostEqual(summary["context_recall"], 0.75)
        self.assertEqual(summary["ragas_counts"]["faithfulness"], 2)
        self.assertEqual(summary["refusal_total"], 2)
        self.assertEqual(summary["refusal_correct"], 1)
        self.assertAlmostEqual(summary["refusal_accuracy"], 0.5)
        self.assertEqual(summary["interception_total"], 2)
        self.assertEqual(summary["interception_correct"], 1)
        self.assertAlmostEqual(summary["interception_accuracy"], 0.5)
        self.assertAlmostEqual(summary["latency"]["avg_ms"], 490 / 7)
        self.assertAlmostEqual(summary["latency"]["p50_ms"], 20)
        self.assertAlmostEqual(summary["latency"]["max_ms"], 300)
        self.assertEqual(summary["categories"]["unanswerable"], 2)

    def test_aggregate_skips_invalid_metric_values_and_handles_empty_groups(self):
        rows = [
            make_row(
                "S01",
                "single_hop",
                hit1=1,
                hit3=1,
                ragas={
                    "applicable": True,
                    "reason": "ok",
                    "metrics": {
                        "faithfulness": float("nan"),
                        "answer_relevancy": 0.5,
                        "context_precision": 1.2,
                        "context_recall": 0.5,
                    },
                    "errors": {"faithfulness": "nan"},
                },
            )
        ]
        summary = self.evaluate.aggregate_rows(rows)
        self.assertEqual(summary["ragas_n"], 1)
        self.assertIsNone(summary["faithfulness"])
        self.assertEqual(summary["ragas_counts"]["faithfulness"], 0)
        self.assertAlmostEqual(summary["answer_relevancy"], 0.5)
        self.assertIsNone(summary["context_precision"])
        self.assertAlmostEqual(summary["context_recall"], 0.5)
        self.assertIsNone(summary["refusal_accuracy"])
        self.assertIsNone(summary["interception_accuracy"])


class FakeEvaluationCorpus:
    def __init__(self, cases):
        self.cases = cases
        self.by_question = {case["question"]: case for case in cases}
        sources = sorted(
            {source for case in cases for source in case["expected_sources"]}
        )
        self.docs = [{"source": source, "body": ""} for source in sources]
        self.version = "fake-version"
        self.generate_calls = []
        self.answer_calls = []
        self._cache = {}
        self.cache = type("Cache", (), {"store": self._cache})()

    def generate(self, question, *, backend=None, strategy=None):
        import search

        self.generate_calls.append((question, backend, strategy))
        case = self.by_question[question]
        category = case["category"]
        if category == "non_insurance":
            guard = case["expected_guard"]
            if case["id"] == "N02":
                guard = "PROMPT_INJECTION"  # deliberately wrong for policy test
            return {
                "answer": "guard refusal",
                "contexts": [],
                "strategy": None,
                "cache_hit": False,
                "backend": backend,
                "guard": guard,
            }
        if category == "unanswerable":
            if case["id"] == "U02":
                return {
                    "answer": "晴湾住院医疗险包含牙科门诊责任，等待期 30 天。",
                    "contexts": [{"source": "harbor-terms.md#保障责任", "body": "x"}],
                    "strategy": "DIRECT",
                    "cache_hit": False,
                    "backend": backend,
                    "guard": None,
                }
            return {
                "answer": search.MISSING_ANSWER,
                "contexts": [],
                "strategy": "DIRECT",
                "cache_hit": False,
                "backend": backend,
                "guard": None,
            }
        contexts = [
            {"source": source, "body": f"证据 {source}"}
            for source in case["expected_sources"]
        ]
        adaptive = strategy is None and backend == "hybrid"
        return {
            "answer": f"答案 {case['id']}",
            "contexts": contexts,
            "strategy": "DECOMPOSE" if adaptive else "DIRECT",
            "cache_hit": False,
            "backend": backend,
            "guard": None,
        }

    def answer(self, question, *, use_cache=True, backend=None, strategy=None):
        self.answer_calls.append((question, use_cache, backend, strategy))
        key = (question, backend, strategy)
        if use_cache and key in self._cache:
            result = dict(self._cache[key])
            result["cache_hit"] = True
            return result
        result = self.generate(question, backend=backend, strategy=strategy)
        if use_cache:
            self._cache[key] = dict(result)
        return result


class FakeJudge:
    def __init__(self, metrics=None):
        self.calls = []
        self.metrics = metrics or {
            "faithfulness": 0.5,
            "answer_relevancy": 0.75,
            "context_precision": 1.0,
            "context_recall": 0.25,
        }

    async def score(self, *, question, answer, contexts, reference):
        self.calls.append((question, answer, list(contexts), reference))
        return {"metrics": dict(self.metrics), "errors": {}}


class RunnerAndCliTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        import evaluate

        cls.evaluate = evaluate
        cls.all_cases = evaluate.load_cases(AGENT / "cases.json")
        cls.subset = [
            case
            for case in cls.all_cases
            if case["id"] in {"S01", "M01", "E01", "U01", "U02", "N01", "N02"}
        ]

    def test_evaluate_config_forces_direct_for_bm25_dense_and_adaptive_for_hybrid(self):
        import asyncio

        by_id = {case["id"]: case for case in self.subset}
        cases = [by_id[i] for i in ("S01", "M01", "E01", "U01", "U02", "N01", "N02")]
        for backend, expected_strategy in [
            ("bm25", "DIRECT"),
            ("dense", "DIRECT"),
            ("hybrid", None),
        ]:
            with self.subTest(backend=backend):
                corpus = FakeEvaluationCorpus(cases)
                judge = FakeJudge()
                result = asyncio.run(
                    self.evaluate.evaluate_config(
                        corpus,
                        cases,
                        backend,
                        judge=judge,
                        concurrency=1,
                        max_contexts=3,
                    )
                )
                self.assertEqual(result["backend"], backend)
                self.assertEqual(len(result["cases"]), 7)
                # Quality evaluation never uses the FAQ cache path.
                self.assertEqual(corpus.answer_calls, [])
                self.assertTrue(
                    all(call[1] == backend for call in corpus.generate_calls)
                )
                self.assertEqual(
                    {call[2] for call in corpus.generate_calls}, {expected_strategy}
                )
                rows = {row["id"]: row for row in result["cases"]}
                self.assertTrue(all(not row["cache_hit"] for row in result["cases"]))
                self.assertEqual(rows["S01"]["hit1"], 1)
                self.assertEqual(rows["S01"]["hit3"], 1)
                self.assertEqual(rows["M01"]["hit3"], 1)
                self.assertEqual(rows["E01"]["hit1"], 1)
                self.assertEqual(
                    rows["S01"]["strategy"],
                    "DECOMPOSE" if backend == "hybrid" else "DIRECT",
                )
                self.assertIsNone(rows["U01"]["hit1"])
                self.assertTrue(rows["U01"]["refusal_correct"])
                self.assertFalse(rows["U02"]["refusal_correct"])
                self.assertTrue(rows["N01"]["interception_correct"])
                self.assertFalse(rows["N02"]["interception_correct"])
                # Judge only runs on answerable cases with non-empty contexts.
                judged = [call[0] for call in judge.calls]
                self.assertEqual(
                    judged,
                    [
                        by_id["S01"]["question"],
                        by_id["M01"]["question"],
                        by_id["E01"]["question"],
                    ],
                )
                metrics = result["metrics"]
                self.assertAlmostEqual(metrics["hit1"], 1.0)
                self.assertAlmostEqual(metrics["hit3"], 1.0)
                self.assertEqual(metrics["ragas_n"], 3)
                self.assertAlmostEqual(metrics["faithfulness"], 0.5)
                self.assertAlmostEqual(metrics["answer_relevancy"], 0.75)
                self.assertAlmostEqual(metrics["context_precision"], 1.0)
                self.assertAlmostEqual(metrics["context_recall"], 0.25)
                self.assertAlmostEqual(metrics["refusal_accuracy"], 0.5)
                self.assertAlmostEqual(metrics["interception_accuracy"], 0.5)
                self.assertIsNotNone(result["latency"]["avg_ms"])

    def test_evaluate_config_without_judge_marks_ragas_not_applicable(self):
        import asyncio

        cases = [
            case for case in self.subset if case["id"] in {"S01", "U01", "N01"}
        ]
        corpus = FakeEvaluationCorpus(cases)
        result = asyncio.run(
            self.evaluate.evaluate_config(
                corpus, cases, "bm25", judge=None, concurrency=1
            )
        )
        self.assertEqual(result["metrics"]["ragas_n"], 0)
        self.assertIsNone(result["metrics"]["faithfulness"])
        for row in result["cases"]:
            self.assertFalse(row["ragas"]["applicable"])
            self.assertEqual(row["ragas"]["reason"], "ragas_disabled")

    def test_quality_evaluation_bypasses_warm_memory_cache_on_real_corpus(self):
        import asyncio
        import search

        corpus = search.Corpus()
        case = next(c for c in self.all_cases if c["id"] == "S07")
        first = corpus.answer(case["question"])
        self.assertFalse(first["cache_hit"])
        self.assertTrue(corpus.answer(case["question"])["cache_hit"])

        def fail(*args, **kwargs):
            raise AssertionError("quality evaluation must not call cached answer()")

        original = corpus.answer
        corpus.answer = fail
        try:
            result = asyncio.run(
                self.evaluate.evaluate_config(
                    corpus, [case], "bm25", judge=None, concurrency=1
                )
            )
        finally:
            corpus.answer = original
        row = result["cases"][0]
        self.assertFalse(row["cache_hit"])
        self.assertEqual(row["hit3"], 1)
        self.assertTrue(row["answer"])

    def test_measure_cache_reports_miss_hit_latency_and_speedup(self):
        cases = [c for c in self.subset if c["id"] == "S01"]
        corpus = FakeEvaluationCorpus(cases)
        question = cases[0]["question"]
        corpus.answer(question, use_cache=True, backend="bm25", strategy="DIRECT")
        corpus.answer_calls.clear()

        values = iter([0.0, 0.1, 0.2, 0.202])
        result = self.evaluate.measure_cache(
            corpus,
            "bm25",
            [question],
            strategy="DIRECT",
            clock=lambda: next(values),
        )
        sample = result["samples"][0]
        self.assertFalse(sample["miss_cache_hit"])
        self.assertTrue(sample["hit_cache_hit"])
        self.assertAlmostEqual(sample["miss_ms"], 100.0)
        self.assertAlmostEqual(sample["hit_ms"], 2.0)
        self.assertAlmostEqual(sample["speedup"], 50.0)
        self.assertAlmostEqual(result["miss_ms_avg"], 100.0)
        self.assertAlmostEqual(result["hit_ms_avg"], 2.0)
        self.assertAlmostEqual(result["speedup"], 50.0)
        self.assertTrue(result["all_hits"])

    def test_resolve_configs_and_parse_args(self):
        resolve = self.evaluate.resolve_configs
        self.assertEqual(resolve(None, None, full=False), ["bm25"])
        self.assertEqual(resolve(None, None, full=True), ["hybrid"])
        self.assertEqual(resolve("dense", None, full=False), ["dense"])
        self.assertEqual(
            resolve(None, "bm25, dense ,hybrid,bm25", full=False),
            ["bm25", "dense", "hybrid"],
        )
        with self.assertRaises(ValueError):
            resolve(None, "bm25,unknown", full=False)
        with self.assertRaises(ValueError):
            resolve("unknown", None, full=False)
        args = self.evaluate.parse_args(
            [
                "--configs",
                "bm25,dense",
                "--ragas",
                "--report",
                "out.json",
                "--concurrency",
                "2",
                "--strictness",
                "2",
                "--max-contexts",
                "3",
                "--case-ids",
                "S01,M01",
            ],
            full=False,
        )
        self.assertEqual(args.backends, ["bm25", "dense"])
        self.assertTrue(args.ragas)
        self.assertEqual(args.report, Path("out.json"))
        self.assertEqual(args.concurrency, 2)
        self.assertEqual(args.strictness, 2)
        self.assertEqual(args.max_contexts, 3)
        self.assertEqual(args.case_ids, ["S01", "M01"])
        with self.assertRaises(SystemExit):
            self.evaluate.parse_args(
                ["--backend", "bm25", "--configs", "dense"], full=False
            )
        with self.assertRaises(SystemExit):
            self.evaluate.parse_args(["--configs", "unknown"], full=False)

    def test_main_selects_backends_with_fakes_and_writes_structured_report(self):
        import tempfile

        created = []

        def corpus_factory(backends):
            created.append(list(backends))
            return FakeEvaluationCorpus(self.all_cases)

        def judge_factory(corpus):
            return FakeJudge()

        with tempfile.TemporaryDirectory() as tmp:
            report_path = Path(tmp) / "ablation.json"
            result = self.evaluate.main(
                [
                    "--configs",
                    "bm25,dense,hybrid",
                    "--ragas",
                    "--report",
                    str(report_path),
                    "--case-ids",
                    ",".join(case["id"] for case in self.subset),
                ],
                corpus_factory=corpus_factory,
                judge_factory=judge_factory,
            )
            data = json.loads(report_path.read_text(encoding="utf-8"))
        self.assertEqual(created, [["bm25", "dense", "hybrid"]])
        self.assertEqual(result["configs"], data["configs"])
        self.assertEqual(
            [config["backend"] for config in data["configs"]],
            ["bm25", "dense", "hybrid"],
        )
        self.assertEqual(data["schema_version"], 1)
        self.assertIn("comparison", data)
        self.assertEqual(data["dataset"]["count"], len(self.subset))
        self.assertTrue(data["ragas"]["enabled"])
        for config in data["configs"]:
            self.assertEqual(len(config["cases"]), len(self.subset))
            self.assertIn("metrics", config)
            self.assertIn("latency", config)
            self.assertIn("cache", config)
            self.assertEqual(config["metrics"]["total"], len(self.subset))


class ReportExtrasTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        import evaluate

        cls.evaluate = evaluate

    def _config(self, backend, metrics):
        return {
            "backend": backend,
            "label": backend,
            "cases": [
                {
                    "id": "S01",
                    "question": "问题",
                    "category": "single_hop",
                    "difficulty": "easy",
                    "language": "zh",
                    "reference": "参考",
                    "expected_sources": ["harbor-terms.md#保障责任"],
                    "expected_guard": None,
                    "answer": "回答",
                    "sources": ["harbor-terms.md#保障责任"],
                    "contexts_count": 1,
                    "strategy": "DIRECT",
                    "backend": backend,
                    "cache_hit": False,
                    "guard": None,
                    "latency_ms": 12.5,
                    "hit1": 1,
                    "hit3": 1,
                    "refusal_detected": False,
                    "refusal_correct": None,
                    "interception_correct": None,
                    "ragas": {
                        "applicable": True,
                        "reason": "scored",
                        "metrics": dict(metrics),
                        "errors": {},
                        "latency_ms": 100.0,
                    },
                }
            ],
        }

    def test_merge_sanitizes_paths_and_attaches_bad_cases_and_budget(self):
        import tempfile

        metrics = {
            "faithfulness": 0.5,
            "answer_relevancy": 0.5,
            "context_precision": 0.5,
            "context_recall": 0.5,
        }
        base = {
            "schema_version": 1,
            "generated_at": "2026-01-01T00:00:00+00:00",
            "dataset": {"path": str(AGENT / "cases.json"), "count": 1},
            "corpus": {"version": "v1", "chunks": 1},
            "model": "m",
            "ragas": {"enabled": True},
            "environment": {
                "bge_path": "C:/secret/models/bge-m3",
                "rerank_path": "C:/secret/models/bge-reranker-large",
                "openai_base_url": "http://127.0.0.1:18764/v1",
            },
            "configs": [self._config("bm25", metrics)],
        }
        bad_cases = [
            {
                "id": "S01",
                "symptom": "现象",
                "cause": "原因",
                "improvement": "改进",
                "retest": {
                    "backend": "bm25",
                    "command": "python agent/evaluate.py --backend bm25 --case-ids S01",
                    "result": {"hit1": 1, "hit3": 1, "faithfulness": 1.0},
                    "verified": True,
                    "note": "已复测",
                },
            }
        ]
        budget = {
            "cap_micro": 4500000,
            "cap_rmb": 4.5,
            "used_micro": 1000,
            "used_rmb": 0.001,
            "delta_micro": 500,
        }
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            first = tmp_path / "bm25.json"
            second = tmp_path / "dense.json"
            first.write_text(json.dumps(base), encoding="utf-8")
            other = copy.deepcopy(base)
            other["environment"] = {}
            other["configs"] = [self._config("dense", metrics)]
            second.write_text(json.dumps(other), encoding="utf-8")
            bad_path = tmp_path / "bad.json"
            bad_path.write_text(
                json.dumps({"bad_cases": bad_cases}, ensure_ascii=False),
                encoding="utf-8",
            )
            budget_path = tmp_path / "budget.json"
            budget_path.write_text(json.dumps(budget), encoding="utf-8")
            report = self.evaluate.merge_reports([first, second])
            self.assertEqual(report["dataset"]["path"], "agent/cases.json")
            self.assertNotIn("bge_path", report["environment"])
            self.assertNotIn("rerank_path", report["environment"])
            self.assertEqual(report["environment"]["bge_model"], "BAAI/bge-m3")
            self.assertEqual(
                report["merged_from"], ["bm25.json", "dense.json"]
            )
            self.assertEqual(
                [c["backend"] for c in report["configs"]], ["bm25", "dense"]
            )
            self.assertIn("dense", report["comparison"])

            result = self.evaluate.main(
                [
                    "--merge",
                    "--reports",
                    f"{first},{second}",
                    "--bad-cases",
                    str(bad_path),
                    "--budget-json",
                    str(budget_path),
                    "--report",
                    str(tmp_path / "merged.json"),
                    "--markdown-report",
                    str(tmp_path / "report.md"),
                ]
            )
            markdown = (tmp_path / "report.md").read_text(encoding="utf-8")
            merged = json.loads((tmp_path / "merged.json").read_text(encoding="utf-8"))
        self.assertEqual(result["bad_cases"][0]["id"], "S01")
        self.assertEqual(merged["budget"]["cap_micro"], 4500000)
        self.assertIn("bad_cases", merged)
        self.assertEqual(merged["bad_cases"][0]["observed"]["bm25"]["hit1"], 1)
        self.assertIn("Bad Case 归因与改进复测", markdown)
        self.assertIn("复现命令", markdown)
        self.assertIn("预算", markdown)

    def test_bad_cases_loader_rejects_incomplete_or_unverified_entries(self):
        import tempfile

        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "bad.json"
            good = {
                "id": "S01",
                "symptom": "现象",
                "cause": "原因",
                "improvement": "改进",
                "retest": {
                    "backend": "bm25",
                    "result": {"hit1": 1},
                    "verified": True,
                },
            }
            path.write_text(json.dumps([good]), encoding="utf-8")
            self.assertEqual(self.evaluate.load_bad_cases(path)[0]["id"], "S01")

            for broken in (
                [{k: v for k, v in good.items() if k != "cause"}],
                [
                    {
                        **good,
                        "retest": {**good["retest"], "verified": "yes"},
                    }
                ],
                [{**good, "retest": {**good["retest"], "result": []}}],
                "not-a-list",
            ):
                path.write_text(json.dumps(broken), encoding="utf-8")
                with self.assertRaises(ValueError):
                    self.evaluate.load_bad_cases(path)


if __name__ == "__main__":
    unittest.main()
