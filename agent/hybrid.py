"""BGE-M3 双向量与 Milvus 原生 BM25，融合后用交叉编码器重排。"""

import os
from pathlib import Path
from collections import defaultdict

import torch
from transformers import AutoModel, AutoTokenizer, AutoModelForSequenceClassification


class Encoder:
    def __init__(self):
        path = Path(os.environ["BGE_PATH"])
        self.tok = AutoTokenizer.from_pretrained(path, local_files_only=True)
        self.model = AutoModel.from_pretrained(path, local_files_only=True).eval()
        self.sparse = torch.nn.Linear(self.model.config.hidden_size, 1)
        self.sparse.load_state_dict(
            torch.load(path / "sparse_linear.pt", map_location="cpu", weights_only=True)
        )
        reranker = os.environ["RERANK_PATH"]
        self.rt = AutoTokenizer.from_pretrained(reranker, local_files_only=True)
        self.cross = AutoModelForSequenceClassification.from_pretrained(
            reranker, local_files_only=True
        ).eval()

    @torch.inference_mode()
    def encode(self, text):
        x = self.tok(text, max_length=768, truncation=True, return_tensors="pt")
        hidden = self.model(**x).last_hidden_state
        dense = torch.nn.functional.normalize(hidden[:, 0], dim=-1)[0].tolist()
        weights = torch.relu(self.sparse(hidden)).flatten().tolist()
        sparse = defaultdict(float)
        for token, weight in zip(x.input_ids[0].tolist(), weights):
            if weight > 0 and token not in self.tok.all_special_ids:
                sparse[token] = max(sparse[token], weight)
        return dense, dict(sparse)

    @torch.inference_mode()
    def rank(self, question, docs):
        if not docs:
            return []
        x = self.rt(
            [question] * len(docs),
            [d["body"] for d in docs],
            padding=True,
            truncation=True,
            max_length=512,
            return_tensors="pt",
        )
        scores = self.cross(**x).logits.flatten().tolist()
        return [d for _, d in sorted(zip(scores, docs), key=lambda p: -p[0])][:3]


class Hybrid:
    def __init__(self, docs, version):
        from pymilvus import MilvusClient, DataType as T, Function, FunctionType

        self.encoder = Encoder()
        self.db = MilvusClient(uri=os.getenv("MILVUS_URI", "http://127.0.0.1:19530"))
        self.name = "tti_" + version
        if not self.db.has_collection(self.name):
            schema = self.db.create_schema(auto_id=False)
            schema.add_field("id", T.INT64, is_primary=True)
            schema.add_field(
                "body",
                T.VARCHAR,
                max_length=4096,
                enable_analyzer=True,
                analyzer_params={"tokenizer": "jieba"},
            )
            schema.add_field("source", T.VARCHAR, max_length=1024)
            schema.add_field("dense", T.FLOAT_VECTOR, dim=1024)
            schema.add_field("sparse", T.SPARSE_FLOAT_VECTOR)
            schema.add_field("keyword", T.SPARSE_FLOAT_VECTOR)
            schema.add_function(
                Function(
                    name="lexical",
                    input_field_names=["body"],
                    output_field_names=["keyword"],
                    function_type=FunctionType.BM25,
                )
            )
            idx = self.db.prepare_index_params()
            idx.add_index("dense", index_type="AUTOINDEX", metric_type="COSINE")
            for field, metric in [("sparse", "IP"), ("keyword", "BM25")]:
                idx.add_index(
                    field, index_type="SPARSE_INVERTED_INDEX", metric_type=metric
                )
            self.db.create_collection(
                self.name, schema=schema, index_params=idx, consistency_level="Strong"
            )
        self.db.load_collection(self.name)
        if self.db.query(self.name, filter="", output_fields=["count(*)"])[0][
            "count(*)"
        ] != len(docs):
            for i, doc in enumerate(docs):
                dense, sparse = self.encoder.encode(doc["body"])
                self.db.upsert(self.name, [dict(doc, id=i, dense=dense, sparse=sparse)])

    def search(self, queries):
        from pymilvus import AnnSearchRequest, RRFRanker

        candidates = {}
        for q in queries:
            dense, sparse = self.encoder.encode(q)
            reqs = [
                AnnSearchRequest(
                    data=[v], anns_field=f, param={"metric_type": m}, limit=8
                )
                for f, v, m in [
                    ("dense", dense, "COSINE"),
                    ("sparse", sparse, "IP"),
                    ("keyword", q, "BM25"),
                ]
                if v
            ]
            hits = self.db.hybrid_search(
                self.name, reqs, RRFRanker(), limit=6, output_fields=["body", "source"]
            )[0]
            for h in hits:
                candidates[h["id"]] = dict(h["entity"])
        return self.encoder.rank(queries[0], list(candidates.values()))
