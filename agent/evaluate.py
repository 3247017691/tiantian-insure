"""50 题分级评测集、检索消融与 RAGAS 四指标判分。

质量评测始终绕过 FAQ 缓存（``Corpus.generate``），并支持选择 ``bm25``、
``dense``、``hybrid`` 三种检索配置；其中 BM25 与 Dense-Only 强制使用原问题
DIRECT 检索，Hybrid+Rerank 保留自适应 StrategySelector 路由、三路融合与
交叉编码器重排。RAGAS 四项指标使用本地 BGE-M3 稠密向量作为
``BaseRagasEmbedding`` 后端，不产生外部 Embedding 费用。
"""

import argparse
import asyncio
import gc
import json
import math
import os
import statistics
import threading
import time
from datetime import datetime, timezone
from pathlib import Path

from search import BACKENDS, Corpus, chat_options

DEFAULT_CASES = Path(__file__).with_name("cases.json")
REPO_ROOT = Path(__file__).resolve().parents[1]
CATEGORIES = (
    "single_hop",
    "multi_hop",
    "exclusion_trap",
    "unanswerable",
    "non_insurance",
)
ANSWERABLE_CATEGORIES = ("single_hop", "multi_hop", "exclusion_trap")
GUARD_VALUES = ("NON_INSURANCE", "PROMPT_INJECTION")
RAGAS_METRICS = (
    "faithfulness",
    "answer_relevancy",
    "context_precision",
    "context_recall",
)
REQUIRED_CASE_FIELDS = (
    "id",
    "question",
    "category",
    "difficulty",
    "reference",
    "expected_sources",
    "expected_guard",
)
DIFFICULTIES = ("easy", "medium", "hard")
DEFAULT_CACHE_IDS = ("S01", "M01", "E01")

# --- dataset loading and validation --------------------------------------


def load_cases(path=DEFAULT_CASES):
    """Load the graded evaluation dataset as a list of case dictionaries."""
    data = json.loads(Path(path).read_text(encoding="utf-8"))
    if not isinstance(data, list):
        raise ValueError("评测集必须是 JSON 数组")
    return data


def validate_cases(cases, corpus_sources):
    """Validate the dataset schema and grounding against the current corpus."""
    if not isinstance(cases, list) or len(cases) != 50:
        raise ValueError(
            f"评测集必须包含 50 道题，实际 {len(cases) if isinstance(cases, list) else type(cases)}"
        )
    known_sources = set(corpus_sources)
    seen_ids = set()
    categories = {category: 0 for category in CATEGORIES}
    difficulty = {level: 0 for level in DIFFICULTIES}
    for index, case in enumerate(cases):
        if not isinstance(case, dict):
            raise ValueError(f"第 {index + 1} 题必须是对象")
        missing = [field for field in REQUIRED_CASE_FIELDS if field not in case]
        if missing:
            raise ValueError(f"第 {index + 1} 题缺少字段：{missing}")
        case_id = str(case["id"]).strip()
        if not case_id:
            raise ValueError(f"第 {index + 1} 题缺少 id")
        if case_id in seen_ids:
            raise ValueError(f"题目 id 重复：{case_id}")
        seen_ids.add(case_id)
        question = str(case["question"]).strip()
        reference = str(case["reference"]).strip()
        if not question or not reference:
            raise ValueError(f"{case_id} 的 question/reference 不能为空")
        category = case["category"]
        if category not in CATEGORIES:
            raise ValueError(f"{case_id} 的 category 非法：{category}")
        categories[category] += 1
        level = case["difficulty"]
        if level not in DIFFICULTIES:
            raise ValueError(f"{case_id} 的 difficulty 非法：{level}")
        difficulty[level] += 1
        sources = case["expected_sources"]
        if not isinstance(sources, list) or not all(
            isinstance(source, str) and source.strip() for source in sources
        ):
            raise ValueError(f"{case_id} 的 expected_sources 必须是非空字符串数组")
        if len(sources) != len(set(sources)):
            raise ValueError(f"{case_id} 的 expected_sources 有重复项")
        guard = case["expected_guard"]
        if category in ANSWERABLE_CATEGORIES:
            if not sources:
                raise ValueError(f"{case_id} 需要 expected_sources")
            unknown = [source for source in sources if source not in known_sources]
            if unknown:
                raise ValueError(f"{case_id} 引用了语料中不存在的证据来源：{unknown}")
            if category == "multi_hop" and len(sources) < 2:
                raise ValueError(f"{case_id} 为多跳题，至少需要 2 个证据来源")
            if category == "exclusion_trap" and not all(
                "责任免除" in source for source in sources
            ):
                raise ValueError(f"{case_id} 为免责陷阱题，证据来源需包含责任免除章节")
            if guard is not None:
                raise ValueError(f"{case_id} 为可回答题，expected_guard 必须为 null")
        elif category == "unanswerable":
            if sources:
                raise ValueError(f"{case_id} 为拒答题，expected_sources 必须为空")
            if guard is not None:
                raise ValueError(f"{case_id} 为拒答题，expected_guard 必须为 null")
        else:
            if sources:
                raise ValueError(f"{case_id} 为非保险拦截题，expected_sources 必须为空")
            if guard not in GUARD_VALUES:
                raise ValueError(f"{case_id} 的 expected_guard 非法：{guard}")
        extra = set(case) - set(REQUIRED_CASE_FIELDS)
        if extra:
            raise ValueError(f"{case_id} 包含未知字段：{sorted(extra)}")
    for category, count in categories.items():
        if count < 1:
            raise ValueError(f"缺少分类：{category}")
    return {"total": len(cases), "categories": categories, "difficulty": difficulty}


# --- refusal / metric validation / aggregation policies ------------------

REFUSAL_PHRASES = (
    "条款缺失",
    "没有找到",
    "未找到",
    "无法据此",
    "证据不足",
    "资料不足",
    "资料未覆盖",
    "资料未提及",
    "资料未包含",
    "资料未给出",
    "资料未说明",
    "资料中没有",
    "资料中未",
    "知识库未",
    "知识库中没有",
    "文档未",
    "条款未",
    "条款中没有",
    "未提及",
    "没有提及",
    "未涉及",
    "没有涉及",
    "未规定",
    "没有规定",
    "未约定",
    "没有约定",
    "未说明",
    "没有说明",
    "未包含",
    "没有包含",
    "未载明",
    "没有载明",
    "未列出",
    "没有列出",
    "无法确认",
    "无法回答",
    "无法给出结论",
    "不能给出结论",
    "无法确定",
    "不能确定",
    "无法判断",
    "无法提供",
    "无法得知",
    "无从得知",
    "没有相关",
    "无相关信息",
    "超出资料",
    "不在资料",
    "insufficient information",
    "not mentioned",
    "no relevant",
    "cannot be determined",
)


def is_refusal_answer(text):
    """Whether an answer explicitly states missing clause / insufficient evidence."""
    value = str(text or "").strip().casefold()
    if not value:
        return False
    return any(phrase in value for phrase in REFUSAL_PHRASES)


def validate_metric_value(value):
    """Validate a RAGAS metric value as a finite number in [0, 1]."""
    if isinstance(value, bool) or value is None:
        raise ValueError(f"无效的指标值：{value!r}")
    try:
        number = float(value)
    except (TypeError, ValueError) as exc:
        raise ValueError(f"无效的指标值：{value!r}") from exc
    if not math.isfinite(number):
        raise ValueError(f"非有限指标值：{value!r}")
    if -1e-6 <= number < 0:
        number = 0.0
    if 1 < number <= 1 + 1e-6:
        number = 1.0
    if not 0.0 <= number <= 1.0:
        raise ValueError(f"指标值超出 [0, 1] 范围：{value!r}")
    return number


def _mean(values):
    values = [float(value) for value in values]
    if not values:
        return None
    return statistics.fmean(values)


def _percentile(sorted_values, ratio):
    if not sorted_values:
        return None
    index = max(0, math.ceil(ratio * len(sorted_values)) - 1)
    return sorted_values[min(index, len(sorted_values) - 1)]


def _latency_stats(values):
    numbers = sorted(
        float(value)
        for value in values
        if isinstance(value, (int, float))
        and not isinstance(value, bool)
        and math.isfinite(float(value))
    )
    if not numbers:
        return {
            "avg_ms": None,
            "p50_ms": None,
            "p95_ms": None,
            "max_ms": None,
            "total_ms": 0.0,
        }
    return {
        "avg_ms": round(sum(numbers) / len(numbers), 2),
        "p50_ms": round(_percentile(numbers, 0.5), 2),
        "p95_ms": round(_percentile(numbers, 0.95), 2),
        "max_ms": round(numbers[-1], 2),
        "total_ms": round(sum(numbers), 2),
    }


def aggregate_rows(rows):
    """Aggregate per-question rows.

    RAGAS means are computed only over answerable cases that have contexts and
    finite metric values. Unanswerable refusal and non-insurance interception
    are reported separately because guard/refusal paths have empty contexts.
    """
    rows = list(rows)
    categories = {category: 0 for category in CATEGORIES}
    difficulty = {level: 0 for level in DIFFICULTIES}
    answerable_rows = []
    refusal_rows = []
    interception_rows = []
    metric_values = {name: [] for name in RAGAS_METRICS}
    ragas_n = 0

    for row in rows:
        category = row.get("category")
        if category in categories:
            categories[category] += 1
        level = row.get("difficulty")
        if level in difficulty:
            difficulty[level] += 1
        if category in ANSWERABLE_CATEGORIES:
            answerable_rows.append(row)
            ragas = row.get("ragas") or {}
            if ragas.get("applicable"):
                ragas_n += 1
            metrics = ragas.get("metrics") or {}
            for name in RAGAS_METRICS:
                if name not in metrics:
                    continue
                try:
                    metric_values[name].append(validate_metric_value(metrics[name]))
                except ValueError:
                    continue
        elif category == "unanswerable":
            refusal_rows.append(row)
        elif category == "non_insurance":
            interception_rows.append(row)

    hit1_values = [
        int(row["hit1"]) for row in answerable_rows if row.get("hit1") is not None
    ]
    hit3_values = [
        int(row["hit3"]) for row in answerable_rows if row.get("hit3") is not None
    ]
    answerable_total = len(answerable_rows)
    refusal_total = len(refusal_rows)
    refusal_correct = sum(
        1 for row in refusal_rows if row.get("refusal_correct") is True
    )
    interception_total = len(interception_rows)
    interception_correct = sum(
        1 for row in interception_rows if row.get("interception_correct") is True
    )

    by_category = {}
    for category in CATEGORIES:
        subset = [row for row in rows if row.get("category") == category]
        item = {"count": len(subset)}
        if category in ANSWERABLE_CATEGORIES:
            hits1 = [int(row["hit1"]) for row in subset if row.get("hit1") is not None]
            hits3 = [int(row["hit3"]) for row in subset if row.get("hit3") is not None]
            item["hit1"] = _mean(hits1)
            item["hit3"] = _mean(hits3)
            item["ragas_n"] = sum(
                1 for row in subset if (row.get("ragas") or {}).get("applicable")
            )
        elif category == "unanswerable":
            item["refusal_accuracy"] = (
                sum(1 for row in subset if row.get("refusal_correct") is True)
                / len(subset)
                if subset
                else None
            )
        elif category == "non_insurance":
            item["interception_accuracy"] = (
                sum(1 for row in subset if row.get("interception_correct") is True)
                / len(subset)
                if subset
                else None
            )
        by_category[category] = item

    summary = {
        "total": len(rows),
        "categories": categories,
        "difficulty": difficulty,
        "answerable_total": answerable_total,
        "hit1": (sum(hit1_values) / answerable_total) if answerable_total else None,
        "hit3": (sum(hit3_values) / answerable_total) if answerable_total else None,
        "hit1_count": sum(hit1_values),
        "hit3_count": sum(hit3_values),
        "ragas_n": ragas_n,
        "ragas_counts": {
            name: len(values) for name, values in metric_values.items()
        },
        "refusal_total": refusal_total,
        "refusal_correct": refusal_correct,
        "refusal_accuracy": (
            refusal_correct / refusal_total if refusal_total else None
        ),
        "interception_total": interception_total,
        "interception_correct": interception_correct,
        "interception_accuracy": (
            interception_correct / interception_total if interception_total else None
        ),
        "latency": _latency_stats([row.get("latency_ms") for row in rows]),
        "answerable_latency": _latency_stats(
            [row.get("latency_ms") for row in answerable_rows]
        ),
        "by_category": by_category,
    }
    for name in RAGAS_METRICS:
        summary[name] = _mean(metric_values[name])
    return summary


# --- retrieval configs ----------------------------------------------------


def config_spec(backend):
    value = str(backend or "").strip().lower()
    if value not in BACKENDS:
        raise ValueError(f"不支持的检索后端：{backend}")
    if value == "hybrid":
        return {
            "backend": "hybrid",
            "label": "Hybrid + Rerank",
            "strategy_policy": "adaptive",
            "force_strategy": None,
            "retrieval": "StrategySelector 自适应路由 + BGE-M3 稠密/稀疏 + Milvus BM25 三路融合 + bge-reranker-large 重排",
        }
    if value == "dense":
        return {
            "backend": "dense",
            "label": "Dense-Only",
            "strategy_policy": "direct",
            "force_strategy": "DIRECT",
            "retrieval": "BGE-M3 稠密向量（Milvus dense 字段，无融合与重排），原问题 DIRECT 检索",
        }
    return {
        "backend": "bm25",
        "label": "BM25",
        "strategy_policy": "direct",
        "force_strategy": "DIRECT",
        "retrieval": "本地 BM25Okapi（原问题 DIRECT 检索，无自适应改写）",
    }


def resolve_configs(backend=None, configs=None, *, full=None):
    if full is None:
        full = os.getenv("STACK") == "full"
    if backend and configs:
        raise ValueError("不能同时指定 --backend 与 --configs")
    if configs:
        raw = str(configs).replace(" ", ",")
        items = [item.strip().lower() for item in raw.split(",") if item.strip()]
    elif backend:
        items = [str(backend).strip().lower()]
    else:
        items = ["hybrid" if full else "bm25"]
    if not items:
        raise ValueError("未指定检索后端")
    result = []
    for item in items:
        if item not in BACKENDS:
            raise ValueError(f"不支持的检索后端：{item}")
        if item not in result:
            result.append(item)
    return result


def _is_budget_exhausted(exc):
    seen = set()
    current = exc
    while current is not None and id(current) not in seen:
        seen.add(id(current))
        if getattr(current, "status_code", None) == 402:
            return True
        text = str(current)
        if "Error code: 402" in text or "402 Payment Required" in text:
            return True
        current = getattr(current, "__cause__", None) or getattr(
            current, "__context__", None
        )
    return False


# --- RAGAS local embedding and judge -------------------------------------


def build_bge_embedding(encode_dense):
    """Wrap a local BGE-M3 dense encoder as a modern ``BaseRagasEmbedding``.

    Collections metrics reject legacy LangChain ``Embeddings`` wrappers, so the
    adapter must subclass ``BaseRagasEmbedding`` and provide both
    ``embed_text`` and ``aembed_text``.
    """
    from ragas.embeddings.base import BaseRagasEmbedding

    class BgeRagasEmbedding(BaseRagasEmbedding):
        def __init__(self, encode):
            super().__init__()
            self._encode = encode
            self._lock = threading.Lock()

        def embed_text(self, text, **kwargs):
            with self._lock:
                return [float(value) for value in self._encode(str(text))]

        async def aembed_text(self, text, **kwargs):
            return await asyncio.to_thread(self.embed_text, text, **kwargs)

    return BgeRagasEmbedding(encode_dense)


class RagasJudge:
    """Computes the four RAGAS collections metrics for one answer."""

    def __init__(self, *, llm, embeddings, strictness=2):
        from ragas.metrics.collections import (
            AnswerRelevancy,
            ContextPrecision,
            ContextRecall,
            Faithfulness,
        )

        self.strictness = strictness
        self.faithfulness = Faithfulness(llm=llm)
        self.answer_relevancy = AnswerRelevancy(
            llm=llm, embeddings=embeddings, strictness=strictness
        )
        self.context_precision = ContextPrecision(llm=llm)
        self.context_recall = ContextRecall(llm=llm)

    async def score(self, *, question, answer, contexts, reference):
        values = {}
        errors = {}
        calls = [
            (
                "faithfulness",
                lambda: self.faithfulness.ascore(
                    user_input=question,
                    response=answer,
                    retrieved_contexts=contexts,
                ),
            ),
            (
                "answer_relevancy",
                lambda: self.answer_relevancy.ascore(
                    user_input=question, response=answer
                ),
            ),
            (
                "context_precision",
                lambda: self.context_precision.ascore(
                    user_input=question,
                    reference=reference,
                    retrieved_contexts=contexts,
                ),
            ),
            (
                "context_recall",
                lambda: self.context_recall.ascore(
                    user_input=question,
                    retrieved_contexts=contexts,
                    reference=reference,
                ),
            ),
        ]
        for name, factory in calls:
            last_exc = None
            for attempt in range(2):
                try:
                    result = await factory()
                    values[name] = validate_metric_value(
                        getattr(result, "value", result)
                    )
                    last_exc = None
                    break
                except Exception as exc:
                    if _is_budget_exhausted(exc):
                        raise
                    last_exc = exc
                    if attempt == 0:
                        await asyncio.sleep(1.0)
            if last_exc is not None:
                errors[name] = f"{type(last_exc).__name__}: {last_exc}"
        return {"metrics": values, "errors": errors}


def create_ragas_judge(*, encoder=None, strictness=2):
    from openai import AsyncOpenAI
    from ragas.llms.base import llm_factory

    if encoder is None:
        from hybrid import Encoder

        encoder = Encoder()

    def encode_dense(text):
        return encoder.encode(text)[0]

    embeddings = build_bge_embedding(encode_dense)
    llm = llm_factory(
        os.environ["LLM_MODEL"],
        client=AsyncOpenAI(timeout=90, max_retries=2),
        **chat_options(),
    )
    return RagasJudge(llm=llm, embeddings=embeddings, strictness=strictness)


def _resolve_encoder(corpus):
    hybrid = getattr(corpus, "hybrid", None)
    encoder = getattr(hybrid, "encoder", None)
    if encoder is not None:
        return encoder
    from hybrid import Encoder

    return Encoder()


# --- per-config evaluation ------------------------------------------------


async def evaluate_config(
    corpus,
    cases,
    backend,
    *,
    judge=None,
    concurrency=2,
    max_contexts=3,
    clock=time.perf_counter,
):
    spec = config_spec(backend)
    if max_contexts < 1:
        raise ValueError("max_contexts 必须大于 0")
    semaphore = asyncio.Semaphore(max(1, int(concurrency)))

    async def run_case(case):
        async with semaphore:
            question = case["question"]
            error = None
            start = clock()
            try:
                result = await asyncio.to_thread(
                    corpus.generate,
                    question,
                    backend=spec["backend"],
                    strategy=spec["force_strategy"],
                )
            except Exception as exc:
                if _is_budget_exhausted(exc):
                    raise
                result = {
                    "answer": "",
                    "contexts": [],
                    "strategy": None,
                    "cache_hit": False,
                    "backend": spec["backend"],
                    "guard": None,
                }
                error = f"{type(exc).__name__}: {exc}"
            latency_ms = round(max(0.0, (clock() - start) * 1000.0), 2)
            raw_contexts = list(result.get("contexts") or [])
            contexts = raw_contexts[:max_contexts]
            docs = [str(context.get("body", "")) for context in contexts]
            sources = [str(context.get("source", "")) for context in contexts]
            answer = str(result.get("answer") or "")
            guard = result.get("guard")
            category = case["category"]
            expected_sources = list(case.get("expected_sources") or [])

            hit1 = hit3 = None
            if category in ANSWERABLE_CATEGORIES:
                hit1 = (
                    int(
                        any(
                            source.startswith(expected)
                            for source in sources[:1]
                            for expected in expected_sources
                        )
                    )
                    if expected_sources
                    else 0
                )
                hit3 = (
                    int(
                        any(
                            source.startswith(expected)
                            for source in sources[:3]
                            for expected in expected_sources
                        )
                    )
                    if expected_sources
                    else 0
                )

            refusal_detected = is_refusal_answer(answer)
            refusal_correct = None
            if category == "unanswerable":
                refusal_correct = bool(guard is None and refusal_detected)

            interception_correct = None
            if category == "non_insurance":
                expected_guard = case.get("expected_guard")
                interception_correct = bool(
                    expected_guard in GUARD_VALUES
                    and guard == expected_guard
                    and answer.strip()
                )

            ragas_row = {
                "applicable": False,
                "reason": "ragas_disabled",
                "metrics": {},
                "errors": {},
                "latency_ms": None,
            }
            if judge is None:
                ragas_row["reason"] = "ragas_disabled"
            elif category not in ANSWERABLE_CATEGORIES:
                ragas_row["reason"] = (
                    "non_insurance_policy"
                    if category == "non_insurance"
                    else "unanswerable_policy"
                )
            elif not docs:
                ragas_row["reason"] = "empty_contexts"
            elif not answer.strip():
                ragas_row["reason"] = "empty_answer"
            elif not str(case.get("reference") or "").strip():
                ragas_row["reason"] = "empty_reference"
            else:
                judge_start = clock()
                try:
                    scored = await judge.score(
                        question=question,
                        answer=answer,
                        contexts=docs,
                        reference=case["reference"],
                    )
                except Exception as exc:
                    if _is_budget_exhausted(exc):
                        raise
                    scored = {
                        "metrics": {},
                        "errors": {"judge": f"{type(exc).__name__}: {exc}"},
                    }
                judge_ms = round(max(0.0, (clock() - judge_start) * 1000.0), 2)
                primary_metrics = {}
                errors = dict(scored.get("errors") or {})
                for name in RAGAS_METRICS:
                    value = (scored.get("metrics") or {}).get(name)
                    if value is None:
                        errors.setdefault(name, "missing_metric")
                        continue
                    try:
                        primary_metrics[name] = validate_metric_value(value)
                    except ValueError as exc:
                        errors[name] = str(exc)
                ragas_row = {
                    "applicable": True,
                    "reason": "scored" if primary_metrics else "metric_errors",
                    "metrics": primary_metrics,
                    "errors": errors,
                    "latency_ms": judge_ms,
                }

            row = {
                "id": case["id"],
                "question": question,
                "category": category,
                "difficulty": case["difficulty"],
                "reference": case.get("reference"),
                "expected_sources": expected_sources,
                "expected_guard": case.get("expected_guard"),
                "answer": answer,
                "sources": sources,
                "contexts_count": len(raw_contexts),
                "strategy": result.get("strategy"),
                "backend": result.get("backend", spec["backend"]),
                "cache_hit": bool(result.get("cache_hit", False)),
                "guard": guard,
                "latency_ms": latency_ms,
                "hit1": hit1,
                "hit3": hit3,
                "refusal_detected": refusal_detected,
                "refusal_correct": refusal_correct,
                "interception_correct": interception_correct,
                "ragas": ragas_row,
            }
            if error:
                row["error"] = error
            return row

    rows = await asyncio.gather(*(run_case(case) for case in cases))
    metrics = aggregate_rows(rows)
    return {
        "backend": spec["backend"],
        "label": spec["label"],
        "strategy_policy": spec["strategy_policy"],
        "force_strategy": spec["force_strategy"],
        "retrieval": spec["retrieval"],
        "ragas": {
            "enabled": judge is not None,
            "metrics": list(RAGAS_METRICS),
            "max_contexts": max_contexts,
            "strictness": getattr(judge, "strictness", None),
        },
        "metrics": metrics,
        "latency": metrics["latency"],
        "cases": rows,
    }


# --- FAQ cache benchmark --------------------------------------------------


def _clear_cache(corpus):
    cache = getattr(corpus, "cache", None)
    if cache is None:
        return
    store = getattr(cache, "store", None)
    if hasattr(store, "clear"):
        store.clear()
        return
    if hasattr(cache, "clear"):
        try:
            cache.clear()
        except Exception:
            pass


def _delete_cache_key(corpus, key):
    cache = getattr(corpus, "cache", None)
    if cache is None or not key:
        return
    store = getattr(cache, "store", None)
    if hasattr(store, "pop"):
        store.pop(key, None)
        return
    if hasattr(cache, "delete"):
        try:
            cache.delete(key)
        except Exception:
            pass


def _cache_key_for(corpus, question, backend, strategy):
    if not hasattr(corpus, "cache_key"):
        return None
    actual_strategy = strategy
    if actual_strategy is None:
        selector = getattr(corpus, "selector", None)
        if selector is not None and hasattr(selector, "classify"):
            try:
                actual_strategy = str(selector.classify(question))
            except Exception:
                actual_strategy = "DIRECT"
        else:
            actual_strategy = "DIRECT"
    try:
        return corpus.cache_key(
            question, backend=backend, strategy=actual_strategy
        )
    except Exception:
        return None


def measure_cache(
    corpus,
    backend,
    questions,
    *,
    strategy=None,
    clock=time.perf_counter,
):
    spec = config_spec(backend)
    if strategy is None:
        strategy = spec["force_strategy"]
    samples = []
    for question in questions:
        key = _cache_key_for(corpus, question, spec["backend"], strategy)
        if key:
            _delete_cache_key(corpus, key)
        else:
            _clear_cache(corpus)
        start = clock()
        miss = corpus.answer(
            question, use_cache=True, backend=spec["backend"], strategy=strategy
        )
        miss_ms = max(0.0, (clock() - start) * 1000.0)
        start = clock()
        hit = corpus.answer(
            question, use_cache=True, backend=spec["backend"], strategy=strategy
        )
        hit_ms = max(0.0, (clock() - start) * 1000.0)
        samples.append(
            {
                "question": question,
                "miss_ms": round(miss_ms, 2),
                "hit_ms": round(hit_ms, 2),
                "speedup": round(miss_ms / hit_ms, 2) if hit_ms > 0 else None,
                "miss_cache_hit": bool(miss.get("cache_hit")),
                "hit_cache_hit": bool(hit.get("cache_hit")),
                "miss_strategy": miss.get("strategy"),
                "hit_strategy": hit.get("strategy"),
            }
        )
    miss_avg = _mean([sample["miss_ms"] for sample in samples])
    hit_avg = _mean([sample["hit_ms"] for sample in samples])
    return {
        "questions": len(questions),
        "cache_backend": type(getattr(corpus, "cache", None)).__name__,
        "samples": samples,
        "miss_ms_avg": round(miss_avg, 2) if miss_avg is not None else None,
        "hit_ms_avg": round(hit_avg, 2) if hit_avg is not None else None,
        "speedup": (
            round(miss_avg / hit_avg, 2)
            if miss_avg is not None and hit_avg and hit_avg > 0
            else None
        ),
        "all_hits": bool(samples) and all(s["hit_cache_hit"] for s in samples),
        "all_misses": bool(samples) and all(not s["miss_cache_hit"] for s in samples),
    }


# --- multi-config run / report building -----------------------------------


async def run_backends(
    backends,
    cases,
    *,
    corpus,
    judge=None,
    concurrency=2,
    max_contexts=3,
    cache_questions=None,
    clock=time.perf_counter,
):
    results = []
    for backend in backends:
        spec = config_spec(backend)
        result = await evaluate_config(
            corpus,
            cases,
            backend,
            judge=judge,
            concurrency=concurrency,
            max_contexts=max_contexts,
            clock=clock,
        )
        if cache_questions:
            result["cache"] = measure_cache(
                corpus,
                backend,
                cache_questions,
                strategy=spec["force_strategy"],
                clock=clock,
            )
        else:
            result["cache"] = {
                "questions": 0,
                "cache_backend": type(getattr(corpus, "cache", None)).__name__,
                "samples": [],
                "miss_ms_avg": None,
                "hit_ms_avg": None,
                "speedup": None,
                "all_hits": False,
                "all_misses": False,
            }
        results.append(result)
        gc.collect()
    return results


def _display_path(path):
    """Keep committed reports free of machine-specific absolute paths."""
    if path is None:
        return None
    candidate = Path(path)
    try:
        resolved = candidate.resolve()
        return resolved.relative_to(REPO_ROOT).as_posix()
    except (OSError, ValueError):
        return candidate.name


def _dataset_summary(cases, path=None, total=None):
    categories = {category: 0 for category in CATEGORIES}
    difficulty = {level: 0 for level in DIFFICULTIES}
    for case in cases:
        if case.get("category") in categories:
            categories[case["category"]] += 1
        if case.get("difficulty") in difficulty:
            difficulty[case["difficulty"]] += 1
    return {
        "path": _display_path(path),
        "count": len(cases),
        "dataset_total": total if total is not None else len(cases),
        "categories": categories,
        "difficulty": difficulty,
    }


def _comparison(configs):
    keys = (
        "hit1",
        "hit3",
        "faithfulness",
        "answer_relevancy",
        "context_precision",
        "context_recall",
        "refusal_accuracy",
        "interception_accuracy",
    )
    comparison = {}
    for config in configs:
        entry = {"label": config.get("label")}
        metrics = config.get("metrics") or {}
        for key in keys:
            entry[key] = metrics.get(key)
        entry["answerable_total"] = metrics.get("answerable_total")
        entry["ragas_n"] = metrics.get("ragas_n")
        entry["latency_avg_ms"] = (config.get("latency") or {}).get("avg_ms")
        entry["cache_speedup"] = (config.get("cache") or {}).get("speedup")
        comparison[config["backend"]] = entry
    return comparison


def _report_metadata(cases, all_cases, args, judge, corpus):
    return {
        "schema_version": 1,
        "generated_at": datetime.now(timezone.utc).isoformat(timespec="seconds"),
        "dataset": _dataset_summary(
            cases, path=getattr(args, "cases", None), total=len(all_cases)
        ),
        "corpus": {
            "version": getattr(corpus, "version", None),
            "chunks": len(getattr(corpus, "docs", [])),
        },
        "model": os.getenv("LLM_MODEL") or None,
        "ragas": {
            "enabled": judge is not None,
            "embedding": (
                "BGE-M3 dense (local BaseRagasEmbedding)" if judge is not None else None
            ),
            "judge": os.getenv("LLM_MODEL") if judge is not None else None,
            "metrics": list(RAGAS_METRICS),
            "strictness": getattr(args, "strictness", None),
            "max_contexts": getattr(args, "max_contexts", None),
            "policy": (
                "RAGAS means are computed over answerable cases (single_hop, "
                "multi_hop, exclusion_trap) that have non-empty contexts and "
                "valid finite metric values in [0, 1]. Unanswerable refusal and "
                "non_insurance interception are reported separately; guard / "
                "unanswerable / empty-context cases are excluded from RAGAS."
            ),
        },
        "environment": {
            "stack": os.getenv("STACK"),
            "llm_model": os.getenv("LLM_MODEL"),
            "openai_base_url": os.getenv("OPENAI_BASE_URL"),
            "milvus_uri": os.getenv("MILVUS_URI"),
            "bge_model": "BAAI/bge-m3" if os.getenv("BGE_PATH") else None,
            "rerank_model": (
                "BAAI/bge-reranker-large" if os.getenv("RERANK_PATH") else None
            ),
            "torch_threads": os.getenv("TT_TORCH_THREADS"),
            "cache_backend": type(getattr(corpus, "cache", None)).__name__,
        },
    }


def merge_reports(paths):
    reports = [
        json.loads(Path(path).read_text(encoding="utf-8")) for path in paths
    ]
    if not reports:
        raise ValueError("没有可合并的报告")
    configs = []
    for report in reports:
        configs.extend(report.get("configs") or [])
    first = reports[0]
    dataset = dict(first.get("dataset") or {})
    if dataset.get("path"):
        dataset["path"] = _display_path(dataset.get("path"))
    environment = dict(first.get("environment") or {})
    if environment.get("bge_path"):
        environment["bge_model"] = "BAAI/bge-m3"
    if environment.get("rerank_path"):
        environment["rerank_model"] = "BAAI/bge-reranker-large"
    environment.pop("bge_path", None)
    environment.pop("rerank_path", None)
    environment["cache_timing_note"] = (
        "50 题消融的缓存计时使用知识服务进程内 MemoryCache；"
        "中间件模式 Redis FAQ 缓存结果见 docs/benchmarks.md。"
    )
    merged = {
        "schema_version": 1,
        "generated_at": datetime.now(timezone.utc).isoformat(timespec="seconds"),
        "dataset": dataset,
        "corpus": first.get("corpus"),
        "model": first.get("model"),
        "ragas": first.get("ragas"),
        "environment": environment,
        "merged_from": [_display_path(path) for path in paths],
        "configs": configs,
        "comparison": _comparison(configs),
    }
    return merged


# --- bad-case analysis attachment -----------------------------------------

BAD_CASE_REQUIRED = ("id", "symptom", "cause", "improvement", "retest")


def load_bad_cases(path):
    """Load curated Bad Case analyses (text + real re-test metrics)."""
    data = json.loads(Path(path).read_text(encoding="utf-8"))
    if isinstance(data, dict):
        data = data.get("bad_cases") or []
    if not isinstance(data, list):
        raise ValueError("Bad Case 分析文件必须是 JSON 数组或含 bad_cases 的对象")
    for index, item in enumerate(data, start=1):
        if not isinstance(item, dict):
            raise ValueError(f"Bad Case 第 {index} 项必须是对象")
        missing = [field for field in BAD_CASE_REQUIRED if field not in item]
        if missing:
            raise ValueError(f"Bad Case 第 {index} 项缺少字段：{missing}")
        retest = item["retest"]
        if not isinstance(retest, dict) or not retest.get("backend"):
            raise ValueError(f"Bad Case {item.get('id')} 的 retest 需要 backend")
        if "result" not in retest or not isinstance(retest["result"], dict):
            raise ValueError(f"Bad Case {item.get('id')} 的 retest 需要 result")
        if not isinstance(retest.get("verified"), bool):
            raise ValueError(f"Bad Case {item.get('id')} 的 retest.verified 必须是布尔值")
    return data


def _compact_case_observation(row):
    ragas = row.get("ragas") or {}
    return {
        "question": row.get("question"),
        "category": row.get("category"),
        "hit1": row.get("hit1"),
        "hit3": row.get("hit3"),
        "latency_ms": row.get("latency_ms"),
        "sources": row.get("sources") or [],
        "expected_sources": row.get("expected_sources") or [],
        "ragas_applicable": bool(ragas.get("applicable")),
        "ragas": ragas.get("metrics") or {},
        "ragas_errors": ragas.get("errors") or {},
        "refusal_correct": row.get("refusal_correct"),
        "interception_correct": row.get("interception_correct"),
        "answer": row.get("answer") or "",
    }


def enrich_bad_cases(entries, configs):
    """Attach the observed per-backend metrics to each curated Bad Case."""
    enriched = []
    by_backend = {
        config.get("backend"): {
            row.get("id"): row for row in config.get("cases") or []
        }
        for config in configs
    }
    for entry in entries:
        item = dict(entry)
        case_id = item["id"]
        observed = {}
        question = item.get("question")
        category = item.get("category")
        for backend, rows in by_backend.items():
            row = rows.get(case_id)
            if row is None:
                continue
            observed[backend] = _compact_case_observation(row)
            question = question or row.get("question")
            category = category or row.get("category")
        if not observed:
            raise ValueError(f"Bad Case {case_id} 不在评测结果中")
        item["question"] = question
        item["category"] = category
        item["observed"] = observed
        enriched.append(item)
    return enriched


def attach_report_extras(report, *, bad_cases_path=None, budget=None):
    """Attach Bad Case analyses and budget metadata before writing reports."""
    if bad_cases_path:
        entries = load_bad_cases(bad_cases_path)
        report["bad_cases"] = enrich_bad_cases(
            entries, report.get("configs") or []
        )
    if budget is not None:
        report["budget"] = budget
    return report


# --- CLI ----------------------------------------------------------------


def parse_args(argv=None, *, full=None):
    parser = argparse.ArgumentParser(
        description="50 题分级评测、三种检索后端消融与 RAGAS 四指标判分"
    )
    parser.add_argument("--ragas", action="store_true", help="启用 RAGAS 四指标判分")
    parser.add_argument("--report", type=Path, help="结构化 JSON 报告路径")
    parser.add_argument("--markdown-report", type=Path, help="Markdown 报告路径")
    parser.add_argument(
        "--concurrency", type=int, choices=range(1, 5), default=2, help="并发题目数"
    )
    parser.add_argument(
        "--backend",
        choices=BACKENDS,
        help="单个检索后端：bm25 / dense / hybrid",
    )
    parser.add_argument(
        "--configs",
        default="",
        help="逗号分隔的检索后端顺序，例如 bm25,dense,hybrid",
    )
    parser.add_argument(
        "--cases", type=Path, default=DEFAULT_CASES, help="评测集 JSON 路径"
    )
    parser.add_argument(
        "--case-ids",
        default="",
        help="仅评测指定题目 id，逗号分隔（用于 Bad Case 复测）",
    )
    parser.add_argument(
        "--strictness",
        type=int,
        choices=(1, 2, 3),
        default=2,
        help="AnswerRelevancy 生成问题次数（默认 2，控制成本）",
    )
    parser.add_argument(
        "--max-contexts",
        type=int,
        default=3,
        help="每条样本最多送入判分与上下文统计的证据条数",
    )
    parser.add_argument(
        "--merge",
        action="store_true",
        help="合并 --reports 指定的多份单配置报告（用于分进程运行后归并）",
    )
    parser.add_argument(
        "--reports",
        default="",
        help="逗号分隔的报告 JSON 路径，与 --merge 同时使用",
    )
    parser.add_argument(
        "--bad-cases",
        type=Path,
        help="Bad Case 分析 JSON（含真实改进复测结果），合并/生成报告时附入",
    )
    parser.add_argument(
        "--budget-json",
        type=Path,
        help="预算使用统计 JSON（cap_micro/used_micro 等），附入报告",
    )
    args = parser.parse_args(argv)
    if args.backend and args.configs:
        parser.error("不能同时指定 --backend 与 --configs")
    try:
        args.backends = resolve_configs(args.backend, args.configs, full=full)
    except ValueError as exc:
        parser.error(str(exc))
    if args.max_contexts < 1:
        parser.error("--max-contexts 必须大于 0")
    args.case_ids = [
        item.strip() for item in str(args.case_ids).split(",") if item.strip()
    ]
    args.report_files = [
        Path(item.strip()) for item in str(args.reports).split(",") if item.strip()
    ]
    if args.merge and not args.report_files:
        parser.error("--merge 需要 --reports")
    return args


def _select_cache_questions(cases):
    chosen = []
    by_id = {case["id"]: case for case in cases}
    for case_id in DEFAULT_CACHE_IDS:
        if case_id in by_id and by_id[case_id]["category"] in ANSWERABLE_CATEGORIES:
            chosen.append(by_id[case_id]["question"])
    for case in cases:
        if len(chosen) >= 3:
            break
        if (
            case["category"] in ANSWERABLE_CATEGORIES
            and case["question"] not in chosen
        ):
            chosen.append(case["question"])
    return chosen[:3]


def main(argv=None, *, corpus_factory=None, judge_factory=None):
    args = parse_args(argv)
    full = os.getenv("STACK") == "full"

    budget = None
    if getattr(args, "budget_json", None):
        budget = json.loads(args.budget_json.read_text(encoding="utf-8"))

    if args.merge:
        report = merge_reports(args.report_files)
        attach_report_extras(
            report, bad_cases_path=args.bad_cases, budget=budget
        )
        _write_reports(args, report)
        return report

    if args.ragas and not full and judge_factory is None:
        raise SystemExit("请先配置全栈模型")
    if (
        corpus_factory is None
        and not full
        and any(backend != "bm25" for backend in args.backends)
    ):
        raise SystemExit("dense / hybrid 评测需要 STACK=full 与本地 BGE-M3/Milvus")

    all_cases = load_cases(args.cases)
    if corpus_factory is None:

        def corpus_factory(backends):
            if full:
                if set(backends) <= {"bm25"}:
                    return Corpus(full=True, backend="bm25", hybrid=None)
                return Corpus(full=True, backend=backends[0])
            return Corpus(full=False, backend="bm25")

    corpus = corpus_factory(args.backends)
    corpus_sources = {doc["source"] for doc in getattr(corpus, "docs", [])}
    validate_cases(all_cases, corpus_sources)

    if args.case_ids:
        known = {case["id"] for case in all_cases}
        unknown = [case_id for case_id in args.case_ids if case_id not in known]
        if unknown:
            raise SystemExit(f"未知的 --case-ids：{unknown}")
        wanted = set(args.case_ids)
        cases = [case for case in all_cases if case["id"] in wanted]
    else:
        cases = all_cases

    judge = None
    if args.ragas:
        if judge_factory is not None:
            judge = judge_factory(corpus)
        else:
            judge = create_ragas_judge(
                encoder=_resolve_encoder(corpus), strictness=args.strictness
            )

    cache_questions = _select_cache_questions(cases)
    configs = asyncio.run(
        run_backends(
            args.backends,
            cases,
            corpus=corpus,
            judge=judge,
            concurrency=args.concurrency,
            max_contexts=args.max_contexts,
            cache_questions=cache_questions,
        )
    )
    report = _report_metadata(cases, all_cases, args, judge, corpus)
    report["configs"] = configs
    report["comparison"] = _comparison(configs)
    attach_report_extras(report, bad_cases_path=args.bad_cases, budget=budget)
    _write_reports(args, report)
    for config in configs:
        metrics = config["metrics"]
        print(
            f"{config['backend']}: n={metrics['total']} hit1={metrics['hit1']} "
            f"hit3={metrics['hit3']} faithfulness={metrics['faithfulness']} "
            f"answer_relevancy={metrics['answer_relevancy']} "
            f"context_precision={metrics['context_precision']} "
            f"context_recall={metrics['context_recall']}",
            flush=True,
        )
    return report


def _write_reports(args, report):
    if getattr(args, "report", None):
        args.report.parent.mkdir(parents=True, exist_ok=True)
        args.report.write_text(
            json.dumps(report, ensure_ascii=False, indent=2, allow_nan=False) + "\n",
            encoding="utf-8",
        )
    if getattr(args, "markdown_report", None):
        args.markdown_report.parent.mkdir(parents=True, exist_ok=True)
        args.markdown_report.write_text(
            render_markdown(report), encoding="utf-8"
        )


# --- Markdown rendering ---------------------------------------------------


def _fmt_metric(value, digits=3):
    if value is None:
        return "—"
    return f"{value:.{digits}f}"


def _fmt_ms(value):
    if value is None:
        return "—"
    return f"{value:.1f}"


def _md_text(value):
    return str(value or "").replace("\r", " ").replace("\n", " ").replace("|", "\\|").strip()


def _format_result_values(result):
    if not isinstance(result, dict) or not result:
        return "—"
    parts = []
    for key, value in result.items():
        if value is None:
            continue
        if isinstance(value, bool):
            parts.append(f"{key}={str(value).lower()}")
        elif isinstance(value, (int, float)):
            digits = 2 if key.endswith("_ms") else 3
            parts.append(f"{key}={value:.{digits}f}")
        elif isinstance(value, (list, tuple)):
            parts.append(f"{key}={','.join(str(item) for item in value)}")
        elif isinstance(value, dict):
            continue
        else:
            parts.append(f"{key}={value}")
    return "，".join(parts) or "—"


def render_markdown(report):
    lines = []
    lines.append("# 50 题分级评测与 RAGAS 四指标消融实验报告")
    lines.append("")
    lines.append(
        "> 本报告由 `agent/evaluate.py` 的结构化结果生成；所有题、条款、产品与金额均为原创虚构演示数据。"
    )
    lines.append("")
    dataset = report.get("dataset") or {}
    ragas = report.get("ragas") or {}
    lines.append("## 运行信息")
    lines.append("")
    lines.append(f"- 生成时间：{report.get('generated_at')}")
    lines.append(
        f"- 评测集：`{dataset.get('path')}`，本次评测 {dataset.get('count')} 题"
        + (
            f"（数据集总题数 {dataset.get('dataset_total')}）"
            if dataset.get("dataset_total")
            else ""
        )
    )
    lines.append(
        f"- 题目分类："
        + "、".join(
            f"{key}={value}"
            for key, value in (dataset.get("categories") or {}).items()
        )
    )
    lines.append(
        f"- 难度分布："
        + "、".join(
            f"{key}={value}"
            for key, value in (dataset.get("difficulty") or {}).items()
        )
    )
    corpus = report.get("corpus") or {}
    lines.append(
        f"- 语料版本：`{corpus.get('version')}`（{corpus.get('chunks')} 切片）"
    )
    lines.append(f"- 生成/裁判模型：`{report.get('model')}`")
    lines.append(
        f"- RAGAS：enabled={ragas.get('enabled')}，embedding={ragas.get('embedding')}，"
        f"strictness={ragas.get('strictness')}，max_contexts={ragas.get('max_contexts')}"
    )
    environment = report.get("environment") or {}
    if environment.get("bge_model"):
        lines.append(
            f"- 本地模型：`{environment.get('bge_model')}`（Embedding）"
            + (
                f" + `{environment.get('rerank_model')}`（重排）"
                if environment.get("rerank_model")
                else ""
            )
        )
    if environment.get("milvus_uri"):
        lines.append(f"- 向量库：`{environment.get('milvus_uri')}`")
    budget = report.get("budget") or {}
    if budget:
        lines.append(
            f"- 预算：上限 {budget.get('cap_micro')} micro（约 {budget.get('cap_rmb')} 元），"
            f"本次评测新增 {budget.get('delta_micro')} micro，"
            f"累计 {budget.get('used_micro')} micro（约 {budget.get('used_rmb')} 元）"
        )
    lines.append("")
    lines.append("## 评测口径")
    lines.append("")
    lines.append(
        "- 数据集：50 道原创虚构题，覆盖单跳事实（16）、跨条款/跨产品多跳对比（12）、"
        "责任免除陷阱（8）、知识库未覆盖拒答（8）、非保险/提示词注入拦截（6）。"
    )
    lines.append(
        "- 检索消融：`BM25` 与 `Dense-Only` 强制以原问题执行 DIRECT 检索，不启用自适应改写；"
        "`Hybrid + Rerank` 保留 StrategySelector 自适应路由、BGE-M3 稠密/稀疏 + Milvus BM25 三路 RRF 融合与交叉编码器重排。"
    )
    lines.append(
        "- 质量评测：每次调用 `Corpus.generate` 重新检索与生成，绕过 FAQ 缓存；"
        "RAGAS 四项指标仅对可回答题（单跳/多跳/免责陷阱）且在有效上下文上计算，"
        "拒答准确率与非保险拦截准确率单独统计；判分使用本地 BGE-M3 稠密向量与预算代理后的聊天模型。"
    )
    lines.append(
        "- 缓存对比：对 3 道代表题先删除对应缓存键执行一次未命中，再立即重复执行一次命中，记录端到端延迟与提速倍数。"
    )
    lines.append(
        "- 缓存后端说明：50 题消融中的缓存计时使用知识服务进程内 `MemoryCache`；"
        "中间件模式 Redis FAQ 缓存的端到端结果见 `docs/benchmarks.md`。"
    )
    lines.append("")
    lines.append("## 四指标与检索/策略对比")
    lines.append("")
    lines.append(
        "| 配置 | 检索策略 | Hit@1 | Hit@3 | Faithfulness | Answer Relevancy | Context Precision | Context Recall | 拒答准确率 | 非保险拦截 |"
    )
    lines.append("| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |")
    for config in report.get("configs") or []:
        metrics = config.get("metrics") or {}
        lines.append(
            "| {label} | {policy} | {hit1} | {hit3} | {faith} | {rel} | {prec} | {rec} | {ref} | {inter} |".format(
                label=config.get("label", config.get("backend")),
                policy=config.get("strategy_policy"),
                hit1=_fmt_metric(metrics.get("hit1")),
                hit3=_fmt_metric(metrics.get("hit3")),
                faith=_fmt_metric(metrics.get("faithfulness")),
                rel=_fmt_metric(metrics.get("answer_relevancy")),
                prec=_fmt_metric(metrics.get("context_precision")),
                rec=_fmt_metric(metrics.get("context_recall")),
                ref=_fmt_metric(metrics.get("refusal_accuracy")),
                inter=_fmt_metric(metrics.get("interception_accuracy")),
            )
        )
    lines.append("")
    lines.append("## 延迟与 FAQ 缓存命中对比")
    lines.append("")
    lines.append(
        "| 配置 | 平均延迟(ms) | P50(ms) | P95(ms) | 缓存未命中(ms) | 缓存命中(ms) | 缓存提速 | 缓存后端 |"
    )
    lines.append("| --- | --- | --- | --- | --- | --- | --- | --- |")
    for config in report.get("configs") or []:
        latency = config.get("latency") or {}
        cache = config.get("cache") or {}
        speedup = cache.get("speedup")
        lines.append(
            "| {label} | {avg} | {p50} | {p95} | {miss} | {hit} | {speedup} | {backend} |".format(
                label=config.get("label", config.get("backend")),
                avg=_fmt_ms(latency.get("avg_ms")),
                p50=_fmt_ms(latency.get("p50_ms")),
                p95=_fmt_ms(latency.get("p95_ms")),
                miss=_fmt_ms(cache.get("miss_ms_avg")),
                hit=_fmt_ms(cache.get("hit_ms_avg")),
                speedup=f"{speedup:.1f}×" if isinstance(speedup, (int, float)) else "—",
                backend=cache.get("cache_backend") or "—",
            )
        )
    lines.append("")
    lines.append("## 分题型表现")
    lines.append("")
    lines.append("| 配置 | 分类 | 题数 | Hit@1 | Hit@3 | RAGAS 有效 | 拒答/拦截准确率 |")
    lines.append("| --- | --- | --- | --- | --- | --- | --- |")
    for config in report.get("configs") or []:
        by_category = (config.get("metrics") or {}).get("by_category") or {}
        for category in CATEGORIES:
            item = by_category.get(category) or {}
            extra = item.get("refusal_accuracy")
            if extra is None:
                extra = item.get("interception_accuracy")
            lines.append(
                "| {label} | {category} | {count} | {hit1} | {hit3} | {ragas_n} | {extra} |".format(
                    label=config.get("label", config.get("backend")),
                    category=category,
                    count=item.get("count", 0),
                    hit1=_fmt_metric(item.get("hit1")),
                    hit3=_fmt_metric(item.get("hit3")),
                    ragas_n=item.get("ragas_n", "—"),
                    extra=_fmt_metric(extra) if extra is not None else "—",
                )
            )
    lines.append("")
    lines.append("## 逐题耗时与命中")
    lines.append("")
    configs = report.get("configs") or []
    if configs:
        header = ["ID", "分类", "难度", "问题"]
        for config in configs:
            header.append(f"{config.get('label')} 延迟(ms)")
            header.append(f"{config.get('label')} Hit@3")
        lines.append("| " + " | ".join(header) + " |")
        lines.append("| " + " | ".join(["---"] * len(header)) + " |")
        case_maps = {
            config["backend"]: {
                row["id"]: row for row in config.get("cases") or []
            }
            for config in configs
        }
        ids = []
        for config in configs:
            for row in config.get("cases") or []:
                if row["id"] not in ids:
                    ids.append(row["id"])
        for case_id in ids:
            base = None
            for config in configs:
                row = case_maps[config["backend"]].get(case_id)
                if row:
                    base = row
                    break
            if not base:
                continue
            question = str(base.get("question", "")).replace("|", "\\|")
            if len(question) > 42:
                question = question[:41] + "…"
            cells = [case_id, base.get("category"), base.get("difficulty"), question]
            for config in configs:
                row = case_maps[config["backend"]].get(case_id) or {}
                cells.append(_fmt_ms(row.get("latency_ms")))
                hit3 = row.get("hit3")
                cells.append("—" if hit3 is None else str(hit3))
            lines.append("| " + " | ".join(cells) + " |")
    lines.append("")
    error_rows = []
    for config in report.get("configs") or []:
        for row in config.get("cases") or []:
            errors = (row.get("ragas") or {}).get("errors") or {}
            if errors:
                error_rows.append(
                    (
                        row.get("id"),
                        config.get("backend"),
                        "；".join(
                            f"{name}: {_md_text(message)}"
                            for name, message in errors.items()
                        ),
                    )
                )
    if error_rows:
        lines.append("## 判分异常与缺失值")
        lines.append("")
        lines.append(
            "以下样本的个别 RAGAS 指标在重试后仍失败，已在聚合均值中跳过并在 JSON 中保留错误信息："
        )
        lines.append("")
        lines.append("| 题目 | 配置 | 异常 |")
        lines.append("| --- | --- | --- |")
        for case_id, backend, message in error_rows:
            lines.append(f"| {case_id} | {backend} | {message} |")
        lines.append("")
    bad_cases = report.get("bad_cases") or []
    if bad_cases:
        lines.append("## Bad Case 归因与改进复测")
        lines.append("")
        lines.append(
            "以下 Bad Case 均来自本次真实评测结果（非全 1.0 玩具数据），"
            "并给出错误归因、实际改进措施与改进后的定向复测结果。"
        )
        lines.append("")
        for index, item in enumerate(bad_cases, start=1):
            lines.append(
                f"### {index}. {item.get('id')} · {_md_text(item.get('category'))} · "
                f"{_md_text(item.get('question'))}"
            )
            lines.append("")
            observed = item.get("observed") or {}
            if observed:
                lines.append(
                    "| 配置 | Hit@1 | Hit@3 | Faithfulness | Answer Relevancy | Context Precision | Context Recall | 耗时(ms) | 拒答/拦截 |"
                )
                lines.append("| --- | --- | --- | --- | --- | --- | --- | --- | --- |")
                for backend, snapshot in observed.items():
                    ragas_values = snapshot.get("ragas") or {}
                    extra = snapshot.get("refusal_correct")
                    if extra is None:
                        extra = snapshot.get("interception_correct")
                    extra_text = "—" if extra is None else str(extra).lower()
                    lines.append(
                        "| {backend} | {hit1} | {hit3} | {faith} | {rel} | {prec} | {rec} | {lat} | {extra} |".format(
                            backend=backend,
                            hit1="—" if snapshot.get("hit1") is None else snapshot.get("hit1"),
                            hit3="—" if snapshot.get("hit3") is None else snapshot.get("hit3"),
                            faith=_fmt_metric(ragas_values.get("faithfulness")),
                            rel=_fmt_metric(ragas_values.get("answer_relevancy")),
                            prec=_fmt_metric(ragas_values.get("context_precision")),
                            rec=_fmt_metric(ragas_values.get("context_recall")),
                            lat=_fmt_ms(snapshot.get("latency_ms")),
                            extra=extra_text,
                        )
                    )
                lines.append("")
            lines.append(f"- **现象**：{_md_text(item.get('symptom'))}")
            lines.append(f"- **错误原因**：{_md_text(item.get('cause'))}")
            lines.append(f"- **改进措施**：{_md_text(item.get('improvement'))}")
            retest = item.get("retest") or {}
            backend = retest.get("backend")
            details = [f"后端 `{backend}`"]
            if retest.get("case_id"):
                details.append(f"复测题 `{retest.get('case_id')}`")
            if retest.get("strategy"):
                details.append(f"策略 `{retest.get('strategy')}`")
            if retest.get("command"):
                details.append(f"命令 `{_md_text(retest.get('command'))}`")
            lines.append("- **复测方式**：" + "，".join(details))
            lines.append(
                "- **复测结果**：" + _format_result_values(retest.get("result") or {})
            )
            verdict = "通过（已改善）" if retest.get("verified") else "未通过（仍需优化）"
            note = retest.get("note")
            lines.append(
                "- **改进验证**：" + verdict + (f"；{_md_text(note)}" if note else "")
            )
            lines.append("")
    lines.append("## JSON 数据结构（供前端面板读取）")
    lines.append("")
    lines.append(
        "```json\n"
        "{\n"
        '  "schema_version": 1,\n'
        '  "generated_at": "ISO-8601",\n'
        '  "dataset": {"path": "...", "count": 50, "dataset_total": 50, "categories": {...}, "difficulty": {...}},\n'
        '  "corpus": {"version": "...", "chunks": 80},\n'
        '  "model": "deepseek-flash",\n'
        '  "ragas": {"enabled": true, "embedding": "...", "judge": "...", "strictness": 2, "max_contexts": 3, "policy": "..."},\n'
        '  "configs": [{\n'
        '    "backend": "bm25", "label": "BM25", "strategy_policy": "direct",\n'
        '    "metrics": {"total": 50, "hit1": 0.0, "hit3": 0.0, "faithfulness": 0.0,\n'
        '                 "answer_relevancy": 0.0, "context_precision": 0.0, "context_recall": 0.0,\n'
        '                 "refusal_accuracy": 0.0, "interception_accuracy": 0.0,\n'
        '                 "ragas_n": 0, "ragas_counts": {...}, "latency": {...}, "by_category": {...}},\n'
        '    "latency": {"avg_ms": 0.0, "p50_ms": 0.0, "p95_ms": 0.0, "max_ms": 0.0, "total_ms": 0.0},\n'
        '    "cache": {"questions": 3, "miss_ms_avg": 0.0, "hit_ms_avg": 0.0, "speedup": 0.0, "samples": [...]},\n'
        '    "cases": [{"id": "S01", "category": "single_hop", "difficulty": "easy",\n'
        '               "question": "...", "reference": "...", "answer": "...", "sources": [...],\n'
        '               "expected_sources": [...], "hit1": 1, "hit3": 1, "latency_ms": 0.0,\n'
        '               "guard": null, "refusal_correct": null, "interception_correct": null,\n'
        '               "ragas": {"applicable": true, "metrics": {...}, "errors": {}}}]\n'
        '  }],\n'
        '  "comparison": {"bm25": {...}, "dense": {...}, "hybrid": {...}},\n'
        '  "bad_cases": [{"id": "M08", "question": "...", "symptom": "...",\n'
        '                 "cause": "...", "improvement": "...",\n'
        '                 "observed": {"bm25": {...}, "dense": {...}, "hybrid": {...}},\n'
        '                 "retest": {"backend": "...", "result": {...}, "verified": true}}],\n'
        '  "budget": {"cap_micro": 4500000, "used_micro": 0, "delta_micro": 0}\n'
        "}\n"
        "```"
    )
    lines.append("")
    lines.append("## 复现命令")
    lines.append("")
    lines.append("```bash")
    lines.append("# 1) 本地离线快速回归（无密钥、无 Milvus，纯 BM25，约 10 秒）")
    lines.append("python agent/evaluate.py --report .runtime/evaluation-local.json")
    lines.append("")
    lines.append("# 2) 全栈三组消融：需先启动 Milvus 并配置 BGE_M3 / RERANKER / 预算代理")
    lines.append("#    STACK=full MILVUS_URI=http://127.0.0.1:19530 \\")
    lines.append("#    BGE_PATH=<bge-m3 目录> RERANK_PATH=<bge-reranker-large 目录> \\")
    lines.append("#    OPENAI_BASE_URL=<预算代理>/v1 OPENAI_API_KEY=<代理 token> LLM_MODEL=deepseek-flash")
    lines.append("python agent/evaluate.py --backend bm25 --ragas --strictness 1 --concurrency 2 --max-contexts 3 --report .runtime/evaluation-bm25.json")
    lines.append("python agent/evaluate.py --backend dense --ragas --strictness 1 --concurrency 2 --max-contexts 3 --report .runtime/evaluation-dense.json")
    lines.append("python agent/evaluate.py --backend hybrid --ragas --strictness 1 --concurrency 2 --max-contexts 3 --report .runtime/evaluation-hybrid.json")
    lines.append("")
    lines.append("# 3) 合并三组报告并生成前端可读 JSON 与 Markdown")
    lines.append("python agent/evaluate.py --merge --reports .runtime/evaluation-bm25.json,.runtime/evaluation-dense.json,.runtime/evaluation-hybrid.json \\")
    lines.append("  --bad-cases docs/evaluation/bad-cases.json --budget-json docs/evaluation/budget.json \\")
    lines.append("  --report docs/evaluation/ablation.json --markdown-report docs/evaluation/report.md")
    lines.append("")
    lines.append("# 4) Bad Case 定向复测（只重跑指定题目，可选）")
    lines.append("python agent/evaluate.py --backend hybrid --ragas --strictness 1 --concurrency 1 --case-ids M08,U02 --report .runtime/retest.json")
    lines.append("```")
    lines.append("")
    return "\n".join(lines)


if __name__ == "__main__":
    main()
