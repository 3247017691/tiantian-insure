"""Local BM25 initialization/retrieval and cases.json source-hit regression."""

import json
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

    def test_cases_hit_expected_new_source_ids(self):
        import search

        corpus = search.Corpus()
        cases = json.loads(
            (AGENT / "cases.json").read_text(encoding="utf-8")
        )
        sources_by_doc = {}
        for doc in corpus.docs:
            sources_by_doc.setdefault(doc["document"], set()).add(doc["source"])
        alloweds = {
            source
            for sources in sources_by_doc.values()
            for source in sources
        }
        misses = []
        hit1 = hit3 = 0
        for question, expected, reference in cases:
            self.assertTrue(reference)
            # Expectation must be a real source ID prefix from the corpus.
            self.assertTrue(
                any(source.startswith(expected) for source in alloweds),
                f"expected prefix not in corpus: {expected}",
            )
            result = corpus.generate(question)
            sources = [context["source"] for context in result["contexts"]]
            first = int(any(s.startswith(expected) for s in sources[:1]))
            top3 = int(any(s.startswith(expected) for s in sources))
            hit1 += first
            hit3 += top3
            if not first or not top3:
                misses.append((question, expected, sources, first, top3))
        self.assertEqual(misses, [], misses)
        self.assertEqual(hit1, len(cases))
        self.assertEqual(hit3, len(cases))


if __name__ == "__main__":
    unittest.main()
