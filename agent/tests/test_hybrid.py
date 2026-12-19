"""Milvus schema/index/digest/upsert behavior tests using fakes (no BGE models)."""

import os
import subprocess
import sys
import unittest
from pathlib import Path

AGENT = Path(__file__).resolve().parents[1]
ROOT = AGENT.parent
if str(AGENT) not in sys.path:
    sys.path.insert(0, str(AGENT))

from chunking import corpus_digest  # noqa: E402

try:
    import pymilvus  # noqa: F401
    from pymilvus import DataType as T, FunctionType

    HAS_PYMILVUS = True
except Exception:
    HAS_PYMILVUS = False


class FakeSchema:
    def __init__(self):
        self.fields = []
        self.functions = []

    def add_field(self, name, dtype, **kwargs):
        self.fields.append((name, dtype, kwargs))

    def add_function(self, function):
        self.functions.append(function)


class FakeIndexParams:
    def __init__(self):
        self.indexes = []

    def add_index(self, field_name, **kwargs):
        self.indexes.append((field_name, kwargs))


class FakeMilvusClient:
    def __init__(self):
        self.collections = {}
        self.upsert_calls = []
        self.queries = []
        self.dropped = []
        self.hybrid_calls = []
        self.dense_calls = []

    def has_collection(self, name):
        return name in self.collections

    def create_schema(self, **kwargs):
        schema = FakeSchema()
        schema.create_kwargs = kwargs
        return schema

    def prepare_index_params(self):
        return FakeIndexParams()

    def create_collection(self, name, schema=None, index_params=None, **kwargs):
        self.collections[name] = {
            "schema": schema,
            "index_params": index_params,
            "create_kwargs": kwargs,
            "rows": {},
            "loaded": False,
        }

    def load_collection(self, name):
        self.collections[name]["loaded"] = True

    def drop_collection(self, name):
        self.collections.pop(name, None)
        self.dropped.append(name)

    def query(self, name, filter="", output_fields=None, limit=None, **kwargs):
        self.queries.append((name, tuple(output_fields or ()), limit))
        rows = list(self.collections[name]["rows"].values())
        if output_fields == ["count(*)"]:
            return [{"count(*)": len(rows)}]
        if output_fields and "corpus_digest" in output_fields:
            return [{"corpus_digest": rows[0]["corpus_digest"]}] if rows else []
        return rows[:limit] if limit else rows

    def upsert(self, name, data):
        self.upsert_calls.append((name, [dict(row) for row in data]))
        rows = self.collections[name]["rows"]
        for row in data:
            rows[row["id"]] = dict(row)
        return {"upsert_count": len(data)}

    def hybrid_search(self, name, requests, ranker, limit, output_fields):
        self.hybrid_calls.append((name, requests, output_fields))
        rows = list(self.collections[name]["rows"].values())
        hits = []
        for row in rows[:limit]:
            entity = {field: row.get(field) for field in output_fields}
            hits.append({"id": row["id"], "entity": entity})
        return [hits]

    def search(self, name, data, anns_field, search_params, limit, output_fields):
        self.dense_calls.append(
            (name, data, anns_field, search_params, limit, output_fields)
        )
        rows = list(self.collections[name]["rows"].values())
        hits = []
        for index, row in enumerate(rows[:limit]):
            entity = {field: row.get(field) for field in output_fields}
            hits.append(
                {
                    "id": row["id"],
                    "distance": 1.0 - index * 0.1,
                    "entity": entity,
                }
            )
        return [hits]


class FakeEncoder:
    def __init__(self):
        self.encode_calls = []
        self.rank_calls = []

    def encode(self, text):
        self.encode_calls.append(text)
        return [0.01] * 1024, {"11": 0.5, "22": 0.25}

    def rank(self, question, docs):
        self.rank_calls.append((question, [dict(doc) for doc in docs]))
        return docs[:3]


def sample_docs(prefix="版本"):
    return [
        {
            "source": f"harbor-terms.md#章节{i}",
            "body": f"{prefix}内容{i}",
            "document": "harbor-terms.md",
            "product": "harbor",
            "section": f"章节{i}",
            "table": "方案表" if i == 0 else "",
            "page": i,
        }
        for i in range(3)
    ]


class FakeInferenceMode:
    def __enter__(self):
        return self

    def __exit__(self, *args):
        return False


class FakeTorch:
    def inference_mode(self):
        return FakeInferenceMode()


class FakeTensor:
    def __init__(self, values):
        self.values = list(values)

    def flatten(self):
        return self

    def tolist(self):
        return list(self.values)


class FakeLogits:
    def __init__(self, scores):
        self.logits = FakeTensor(scores)


class FakeRerankTokenizer:
    def __call__(self, *args, **kwargs):
        return {}


class FakeCrossEncoder:
    def __call__(self, **kwargs):
        return FakeLogits([0.1, 0.9, 0.5])


class LazyRerankerTest(unittest.TestCase):
    def test_encoder_defers_reranker_until_rank_and_caches_it(self):
        from hybrid import Encoder

        loads = []

        def load_reranker(torch_module):
            loads.append(torch_module)
            return FakeRerankTokenizer(), FakeCrossEncoder()

        torch_module = FakeTorch()
        encoder = Encoder(
            bge=(torch_module, object(), object(), object()),
            reranker_loader=load_reranker,
        )
        self.assertEqual(loads, [])
        self.assertFalse(encoder.reranker_loaded)

        docs = [{"body": "a"}, {"body": "b"}, {"body": "c"}]
        ranked = encoder.rank("问题", docs)
        self.assertEqual([doc["body"] for doc in ranked], ["b", "c", "a"])
        self.assertEqual(len(loads), 1)
        self.assertTrue(encoder.reranker_loaded)

        encoder.rank("问题", docs)
        self.assertEqual(len(loads), 1)

    @unittest.skipUnless(HAS_PYMILVUS, "pymilvus not installed (full profile only)")
    def test_dense_search_never_loads_reranker_but_hybrid_search_does(self):
        from hybrid import Encoder, Hybrid

        loads = []

        def load_reranker(torch_module):
            loads.append(torch_module)
            return FakeRerankTokenizer(), FakeCrossEncoder()

        encoder = Encoder(
            bge=(FakeTorch(), object(), object(), object()),
            reranker_loader=load_reranker,
        )
        encoder.encode = lambda text: ([0.01] * 1024, {"11": 0.5})
        client = FakeMilvusClient()
        hybrid = Hybrid(sample_docs(), "deadbeef", encoder=encoder, client=client)
        self.assertEqual(loads, [])

        hybrid.dense_search(["查询"])
        self.assertEqual(loads, [])
        self.assertFalse(encoder.reranker_loaded)

        hybrid.search(["查询"])
        self.assertEqual(len(loads), 1)
        self.assertTrue(encoder.reranker_loaded)


class HybridLocalImportTest(unittest.TestCase):
    def test_importing_hybrid_does_not_load_heavy_or_milvus_dependencies(self):
        script = (
            "import sys; sys.path.insert(0, 'agent'); import hybrid; "
            "print('torch' in sys.modules, 'transformers' in sys.modules, "
            "'pymilvus' in sys.modules)"
        )
        env = {
            key: value
            for key, value in os.environ.items()
            if key not in {"STACK", "BGE_PATH", "RERANK_PATH"}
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
        self.assertEqual(completed.stdout.strip(), "False False False")


@unittest.skipUnless(HAS_PYMILVUS, "pymilvus not installed (full profile only)")
class HybridMilvusTest(unittest.TestCase):
    def test_builds_three_way_schema_indices_and_writes_all_chunks(self):
        from hybrid import Hybrid

        docs = sample_docs()
        client = FakeMilvusClient()
        encoder = FakeEncoder()
        hybrid = Hybrid(docs, "deadbeef", encoder=encoder, client=client)

        self.assertEqual(hybrid.name, "tti_deadbeef")
        collection = client.collections[hybrid.name]
        self.assertTrue(collection["loaded"])
        schema = collection["schema"]
        self.assertFalse(schema.create_kwargs["auto_id"])
        fields = {name: (dtype, kwargs) for name, dtype, kwargs in schema.fields}
        for name in (
            "id",
            "body",
            "source",
            "document",
            "product",
            "section",
            "table",
            "page",
            "corpus_digest",
            "dense",
            "sparse",
            "keyword",
        ):
            self.assertIn(name, fields)
        self.assertTrue(fields["id"][1]["is_primary"])
        self.assertTrue(fields["body"][1]["enable_analyzer"])
        self.assertEqual(fields["dense"][0], T.FLOAT_VECTOR)
        self.assertEqual(fields["dense"][1]["dim"], 1024)
        self.assertEqual(fields["sparse"][0], T.SPARSE_FLOAT_VECTOR)
        self.assertEqual(fields["keyword"][0], T.SPARSE_FLOAT_VECTOR)
        self.assertEqual(fields["corpus_digest"][1]["max_length"], 64)

        self.assertEqual(len(schema.functions), 1)
        function = schema.functions[0]
        self.assertEqual(function.name, "lexical")
        self.assertEqual(function.type, FunctionType.BM25)
        self.assertEqual(function.input_field_names, ["body"])
        self.assertEqual(function.output_field_names, ["keyword"])

        indexes = {
            field: kwargs
            for field, kwargs in collection["index_params"].indexes
        }
        self.assertEqual(set(indexes), {"dense", "sparse", "keyword"})
        self.assertEqual(indexes["dense"]["metric_type"], "COSINE")
        self.assertEqual(indexes["sparse"]["metric_type"], "IP")
        self.assertEqual(indexes["keyword"]["metric_type"], "BM25")
        self.assertEqual(indexes["dense"]["index_type"], "AUTOINDEX")
        self.assertEqual(indexes["sparse"]["index_type"], "SPARSE_INVERTED_INDEX")
        self.assertEqual(indexes["keyword"]["index_type"], "SPARSE_INVERTED_INDEX")

        self.assertEqual(encoder.encode_calls, [doc["body"] for doc in docs])
        self.assertEqual(len(client.upsert_calls), 1)
        name, rows = client.upsert_calls[0]
        self.assertEqual(name, hybrid.name)
        self.assertEqual(len(rows), 3)
        digest = corpus_digest(docs)
        for index, row in enumerate(rows):
            self.assertEqual(row["id"], index)
            self.assertEqual(row["body"], docs[index]["body"])
            self.assertEqual(row["source"], docs[index]["source"])
            self.assertEqual(row["document"], docs[index]["document"])
            self.assertEqual(row["product"], docs[index]["product"])
            self.assertEqual(row["section"], docs[index]["section"])
            self.assertEqual(row["table"], docs[index]["table"])
            self.assertEqual(row["page"], docs[index]["page"])
            self.assertEqual(row["corpus_digest"], digest)
            self.assertEqual(len(row["dense"]), 1024)
            self.assertEqual(row["sparse"], {"11": 0.5, "22": 0.25})
            self.assertNotIn("keyword", row)

    def test_same_digest_and_count_skips_reembedding(self):
        from hybrid import Hybrid

        docs = sample_docs()
        client = FakeMilvusClient()
        first_encoder = FakeEncoder()
        first = Hybrid(docs, "deadbeef", encoder=first_encoder, client=client)
        self.assertEqual(len(client.upsert_calls), 1)

        second_encoder = FakeEncoder()
        second = Hybrid(docs, "deadbeef", encoder=second_encoder, client=client)
        self.assertEqual(second.name, first.name)
        self.assertEqual(second_encoder.encode_calls, [])
        self.assertEqual(len(client.upsert_calls), 1)
        self.assertEqual(client.dropped, [])
        self.assertTrue(client.collections[second.name]["loaded"])

    def test_changed_chunk_content_with_same_count_and_version_reembeds(self):
        from hybrid import Hybrid

        client = FakeMilvusClient()
        first_docs = sample_docs("旧")
        Hybrid(first_docs, "fixedversion", encoder=FakeEncoder(), client=client)
        self.assertEqual(len(client.upsert_calls), 1)

        changed_docs = sample_docs("新")
        self.assertEqual(len(changed_docs), len(first_docs))
        second_encoder = FakeEncoder()
        hybrid = Hybrid(changed_docs, "fixedversion", encoder=second_encoder, client=client)
        self.assertEqual(client.dropped, [hybrid.name])
        self.assertEqual(len(client.upsert_calls), 2)
        self.assertEqual(second_encoder.encode_calls, [doc["body"] for doc in changed_docs])
        rows = client.upsert_calls[-1][1]
        digest = corpus_digest(changed_docs)
        self.assertTrue(all(row["corpus_digest"] == digest for row in rows))
        self.assertTrue(all(row["body"].startswith("新") for row in rows))
        self.assertEqual(len(client.collections[hybrid.name]["rows"]), 3)

    def test_changed_count_triggers_rebuild(self):
        from hybrid import Hybrid

        client = FakeMilvusClient()
        Hybrid(sample_docs("旧"), "fixedversion", encoder=FakeEncoder(), client=client)
        shorter = sample_docs("新")[:2]
        encoder = FakeEncoder()
        Hybrid(shorter, "fixedversion", encoder=encoder, client=client)
        self.assertEqual(len(client.upsert_calls), 2)
        self.assertEqual(encoder.encode_calls, [doc["body"] for doc in shorter])
        self.assertEqual(len(client.upsert_calls[-1][1]), 2)

    def test_search_returns_metadata_fields_to_ranker(self):
        from hybrid import Hybrid

        docs = sample_docs()
        client = FakeMilvusClient()
        encoder = FakeEncoder()
        hybrid = Hybrid(docs, "deadbeef", encoder=encoder, client=client)
        results = hybrid.search(["查询"])
        self.assertTrue(client.hybrid_calls)
        output_fields = client.hybrid_calls[0][2]
        for field in ("body", "source", "document", "product", "section", "table", "page"):
            self.assertIn(field, output_fields)
        self.assertEqual(len(results), 3)
        self.assertEqual(results[0]["source"], docs[0]["source"])
        self.assertEqual(results[0]["document"], "harbor-terms.md")
        self.assertEqual(results[0]["product"], "harbor")
        self.assertEqual(results[0]["section"], "章节0")
        self.assertEqual(results[0]["table"], "方案表")
        self.assertEqual(results[0]["page"], 0)
        self.assertEqual(len(encoder.rank_calls), 1)

    def test_dense_search_uses_dense_field_only_without_rerank(self):
        from hybrid import Hybrid

        docs = sample_docs()
        client = FakeMilvusClient()
        encoder = FakeEncoder()
        hybrid = Hybrid(docs, "deadbeef", encoder=encoder, client=client)
        encoder.encode_calls.clear()
        encoder.rank_calls.clear()

        results = hybrid.dense_search(["查询一", "查询二"])
        self.assertEqual(len(client.dense_calls), 2)
        for call in client.dense_calls:
            name, data, anns_field, param, limit, output_fields = call
            self.assertEqual(name, hybrid.name)
            self.assertEqual(len(data[0]), 1024)
            self.assertEqual(anns_field, "dense")
            self.assertEqual(param["metric_type"], "COSINE")
            for field in ("body", "source", "document", "section", "page"):
                self.assertIn(field, output_fields)
        self.assertEqual(encoder.encode_calls, ["查询一", "查询二"])
        self.assertEqual(encoder.rank_calls, [])
        self.assertEqual(client.hybrid_calls, [])
        self.assertEqual(len(results), 3)
        self.assertEqual(results[0]["source"], docs[0]["source"])


if __name__ == "__main__":
    unittest.main()
