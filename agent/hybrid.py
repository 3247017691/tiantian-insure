"""BGE-M3 双向量与 Milvus 原生 BM25，融合后用交叉编码器重排。

重依赖（torch/transformers/pymilvus）均在真正使用对应组件时才导入，
因此本地 BM25 模式与单元测试无需加载 4.5 GB 的 BGE-M3 / 重排模型。
Milvus 集合按语料内容摘要校验并写入全部语义切片，摘要变化时自动重建。
"""

import os
import threading
from collections import defaultdict
from pathlib import Path

from chunking import corpus_digest

DENSE_DIM = 1024
DEFAULT_TORCH_THREADS = 2
OUTPUT_FIELDS = [
    "body",
    "source",
    "document",
    "product",
    "section",
    "table",
    "page",
]


def _configure_torch(torch):
    raw = os.getenv("TT_TORCH_THREADS", str(DEFAULT_TORCH_THREADS))
    try:
        threads = max(1, int(raw))
    except (TypeError, ValueError):
        threads = DEFAULT_TORCH_THREADS
    try:
        torch.set_num_threads(threads)
    except Exception:
        pass
    return threads


def _load_bge():
    import torch
    from transformers import AutoModel, AutoTokenizer

    _configure_torch(torch)
    path = Path(os.environ["BGE_PATH"])
    tok = AutoTokenizer.from_pretrained(path, local_files_only=True)
    model = AutoModel.from_pretrained(path, local_files_only=True).eval()
    sparse = torch.nn.Linear(model.config.hidden_size, 1)
    sparse.load_state_dict(
        torch.load(path / "sparse_linear.pt", map_location="cpu", weights_only=True)
    )
    return torch, tok, model, sparse


def _load_reranker(torch):
    from transformers import AutoModelForSequenceClassification, AutoTokenizer

    reranker = os.environ["RERANK_PATH"]
    rt = AutoTokenizer.from_pretrained(reranker, local_files_only=True)
    cross = AutoModelForSequenceClassification.from_pretrained(
        reranker, local_files_only=True
    ).eval()
    return rt, cross


class Encoder:
    """BGE-M3 dense/sparse encoder; the reranker is loaded lazily on first rank()."""

    def __init__(self, *, bge=None, reranker_loader=None):
        if bge is not None:
            self.torch, self.tok, self.model, self.sparse = bge
        else:
            self.torch, self.tok, self.model, self.sparse = _load_bge()
        self._reranker_loader = reranker_loader or _load_reranker
        self._rt = None
        self._cross = None
        self._lock = threading.RLock()

    @property
    def reranker_loaded(self):
        return self._cross is not None

    def _ensure_reranker(self):
        if self._cross is None:
            self._rt, self._cross = self._reranker_loader(self.torch)
        return self._rt, self._cross

    def encode(self, text):
        torch = self.torch
        with self._lock, torch.inference_mode():
            x = self.tok(text, max_length=768, truncation=True, return_tensors="pt")
            hidden = self.model(**x).last_hidden_state
            dense = torch.nn.functional.normalize(hidden[:, 0], dim=-1)[0].tolist()
            weights = torch.relu(self.sparse(hidden)).flatten().tolist()
            sparse = defaultdict(float)
            for token, weight in zip(x.input_ids[0].tolist(), weights):
                if weight > 0 and token not in self.tok.all_special_ids:
                    sparse[token] = max(sparse[token], weight)
            return dense, dict(sparse)

    def rank(self, question, docs):
        if not docs:
            return []
        torch = self.torch
        with self._lock:
            rt, cross = self._ensure_reranker()
            with torch.inference_mode():
                x = rt(
                    [question] * len(docs),
                    [d["body"] for d in docs],
                    padding=True,
                    truncation=True,
                    max_length=512,
                    return_tensors="pt",
                )
                scores = cross(**x).logits.flatten().tolist()
        return [d for _, d in sorted(zip(scores, docs), key=lambda p: -p[0])][:3]


class Hybrid:
    def __init__(self, docs, version=None, encoder=None, client=None):
        self.docs = list(docs)
        self.digest = corpus_digest(self.docs)
        self.version = version or self.digest[:16]
        self.name = "tti_" + self.version
        self.encoder = encoder if encoder is not None else Encoder()
        if client is None:
            from pymilvus import MilvusClient

            client = MilvusClient(
                uri=os.getenv("MILVUS_URI", "http://127.0.0.1:19530")
            )
        self.db = client
        self._ensure_collection()

    def _count(self):
        rows = self.db.query(self.name, filter="", output_fields=["count(*)"])
        return int(rows[0]["count(*)"]) if rows else 0

    def _collection_ready(self):
        try:
            self.db.load_collection(self.name)
            if self._count() != len(self.docs):
                return False
            if not self.docs:
                return True
            rows = self.db.query(
                self.name,
                filter="",
                output_fields=["corpus_digest"],
                limit=1,
            )
            return bool(rows) and rows[0].get("corpus_digest") == self.digest
        except Exception:
            return False

    def _create_collection(self):
        from pymilvus import DataType as T, Function, FunctionType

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
        schema.add_field("document", T.VARCHAR, max_length=256)
        schema.add_field("product", T.VARCHAR, max_length=64)
        schema.add_field("section", T.VARCHAR, max_length=512)
        schema.add_field("table", T.VARCHAR, max_length=256)
        schema.add_field("page", T.INT64)
        schema.add_field("corpus_digest", T.VARCHAR, max_length=64)
        schema.add_field("dense", T.FLOAT_VECTOR, dim=DENSE_DIM)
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
            self.name,
            schema=schema,
            index_params=idx,
            consistency_level="Strong",
        )

    def _upsert_all(self):
        rows = []
        for index, doc in enumerate(self.docs):
            dense, sparse = self.encoder.encode(doc["body"])
            rows.append(
                {
                    "id": index,
                    "body": doc["body"],
                    "source": doc["source"],
                    "document": doc.get("document", ""),
                    "product": doc.get("product", ""),
                    "section": doc.get("section", ""),
                    "table": doc.get("table", ""),
                    "page": int(doc.get("page", 0)),
                    "corpus_digest": self.digest,
                    "dense": dense,
                    "sparse": sparse,
                }
            )
        if rows:
            self.db.upsert(self.name, rows)

    def _ensure_collection(self):
        exists = bool(self.db.has_collection(self.name))
        if exists and self._collection_ready():
            return
        if exists:
            self.db.drop_collection(self.name)
        self._create_collection()
        self._upsert_all()
        self.db.load_collection(self.name)

    def search(self, queries, rerank_query=None, ensure_coverage=False):
        from pymilvus import AnnSearchRequest, RRFRanker

        if isinstance(queries, str):
            queries = [queries]
        candidates = {}
        per_query = []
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
                self.name,
                reqs,
                RRFRanker(),
                limit=6,
                output_fields=OUTPUT_FIELDS,
            )[0]
            entities = []
            for h in hits:
                entity = dict(h["entity"])
                candidates[h["id"]] = entity
                entities.append(entity)
            per_query.append((q, entities))
        ranked = self.encoder.rank(
            rerank_query or queries[0], list(candidates.values())
        )
        if ensure_coverage and len(queries) > 1:
            chosen = list(ranked[:3])
            covered = {doc.get("source") for doc in chosen}
            for q, entities in per_query:
                if not entities:
                    continue
                top = self.encoder.rank(q, entities)[:1]
                if top and top[0].get("source") not in covered:
                    if len(chosen) >= 3:
                        removed = chosen.pop()
                        covered.discard(removed.get("source"))
                    chosen.append(top[0])
                    covered.add(top[0].get("source"))
            ranked = chosen[:3]
        return ranked

    def dense_search(self, queries, rerank_query=None, limit=3):
        """BGE-M3 dense-vector-only retrieval (no sparse/BM25 fusion or rerank)."""
        if isinstance(queries, str):
            queries = [queries]
        candidates = {}
        for q in queries:
            dense, _ = self.encoder.encode(q)
            hits = self.db.search(
                self.name,
                data=[dense],
                anns_field="dense",
                search_params={"metric_type": "COSINE"},
                limit=max(6, limit * 2),
                output_fields=OUTPUT_FIELDS,
            )
            if hits and isinstance(hits[0], list):
                hits = hits[0]
            for hit in hits or []:
                row_id = hit.get("id", hit.get("pk"))
                entity = dict(hit.get("entity", hit))
                score = float(hit.get("distance", hit.get("score", 0.0)))
                existing = candidates.get(row_id)
                if existing is None or score > existing[0]:
                    candidates[row_id] = (score, entity)
        ordered = sorted(
            candidates.items(), key=lambda item: (-item[1][0], str(item[0]))
        )
        return [entity for _, (_, entity) in ordered[:limit]]

    search_dense = dense_search
