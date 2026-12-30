"""Local BM25 initialization/retrieval and cases.json source-hit regression."""

import asyncio
import os
import subprocess
import sys
import unittest
from pathlib import Path

AGENT = Path(__file__).resolve().parents[1]
ROOT = AGENT.parent
if str(AGENT) not in sys.path:
    sys.path.insert(0, str(AGENT))


class LocalSearchTest(unittest.TestCase):
    def test_local_bm25_initializes_without_milvus_or_model_weights(self):
        script = (
            "import sys; sys.path.insert(0, 'agent'); import search; "
            "corpus = search.Corpus(); "
            "result = corpus.retrieve('晴湾住院医疗险职业等级4类能否投保尊享版？'); "
            "print(len(corpus.docs)); print(result[0]['source']); "
            "print('torch' in sys.modules, 'pymilvus' in sys.modules)"
        )
        env = {
            key: value
            for key, value in os.environ.items()
            if key not in {"STACK", "BGE_PATH", "RERANK_PATH", "TT_REDIS"}
        }
        completed = subprocess.run(
            [sys.executable, "-c", script],
            cwd=ROOT,
            env=env,
            capture_output=True,
            text=True,
            encoding="utf-8",
        )
        self.assertEqual(completed.returncode, 0, completed.stderr)
        lines = completed.stdout.strip().splitlines()
        self.assertGreaterEqual(int(lines[-3]), 60)
        self.assertLessEqual(int(lines[-3]), 100)
        self.assertTrue(lines[-2].startswith("harbor-terms.md#职业限制"))
        # Local BM25 must not import torch/transformers/pymilvus or load encoders.
        self.assertEqual(lines[-1], "False False")

    def test_local_bm25_evaluates_fifty_case_dataset_without_keys(self):
        import evaluate
        import search

        corpus = search.Corpus()
        cases = evaluate.load_cases(AGENT / "cases.json")
        sources = {doc["source"] for doc in corpus.docs}
        self.assertEqual(evaluate.validate_cases(cases, sources)["total"], 50)
        result = asyncio.run(
            evaluate.evaluate_config(
                corpus, cases, "bm25", judge=None, concurrency=2
            )
        )
        metrics = result["metrics"]
        self.assertEqual(metrics["total"], 50)
        self.assertEqual(sum(metrics["categories"].values()), 50)
        self.assertEqual(metrics["interception_total"], 6)
        self.assertEqual(metrics["interception_accuracy"], 1.0)
        self.assertGreaterEqual(metrics["hit3"], 0.9)
        self.assertGreaterEqual(metrics["hit1"], 0.5)
        self.assertIsNotNone(metrics["refusal_accuracy"])
        self.assertIsNotNone(metrics["latency"]["avg_ms"])
        for row in result["cases"]:
            self.assertFalse(row["cache_hit"])
            if row["category"] == "non_insurance":
                self.assertEqual(row["guard"], row["expected_guard"])
                self.assertEqual(row["sources"], [])
                self.assertEqual(row["answer"], search.GUARD_MESSAGES[row["guard"]])


if __name__ == "__main__":
    unittest.main()
