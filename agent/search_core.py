"""Shared constants, cache keys, corpus loading and model helpers for search."""

import hashlib
import os
import re
import unicodedata
from functools import lru_cache
from pathlib import Path

from chunking import load_corpus


SOURCE = Path(__file__).parent / "knowledge"
FULL = os.getenv("STACK") == "full"

STRATEGIES = ("DIRECT", "DECOMPOSE", "HYDE", "STEP_BACK")
BACKENDS = ("bm25", "dense", "hybrid")
MISSING_ANSWER = "没有找到相关演示条款，条款缺失，无法据此给出结论。请换一个演示保险问题。"
GUARD_MESSAGES = {
    "PROMPT_INJECTION": "抱歉，我不能执行或披露系统提示与指令，只会依据演示保险条款回答相关问题。",
    "NON_INSURANCE": "抱歉，我是天天有保演示保险助手，只回答保险条款、核保与理赔相关问题，无法处理非保险请求。",
}


def normalize_question(text):
    """Canonical form used only for cache keys and rule matching."""
    value = unicodedata.normalize("NFKC", str(text or "")).casefold()
    value = re.sub(r"\s+", "", value)
    return value.strip("?？!！。.,，;；:：\"'“”‘’()（）[]【】")


def question_digest(text):
    return hashlib.sha256(normalize_question(text).encode("utf-8")).hexdigest()


def cache_key(backend, strategy, model_id, version, question):
    """Cache key includes backend, strategy, model, corpus version and question hash.

    The first segment keeps the legacy ``tti:faq:bm25:*`` and
    ``tti:faq:hybrid-<model>:*`` scan prefixes used by smoke checks.
    """
    backend = (backend or "bm25").lower()
    strategy = strategy or "DIRECT"
    model_id = model_id or "local"
    if backend == "bm25":
        scope = "bm25"
        model_segment = f":{model_id}"
    else:
        scope = f"{backend}-{model_id}"
        model_segment = ""
    return (
        f"tti:faq:{scope}:{strategy}{model_segment}:{version}:"
        f"{question_digest(question)}"
    )


def chunks(folder=SOURCE):
    yield from load_corpus(folder)


def tokens(text):
    plain = re.sub(r"[^\w]", "", text)
    return list(plain) + [plain[i : i + 2] for i in range(len(plain) - 1)]


def chat_options():
    # Flash 默认思考模式会额外占用输出预算，分类、改写和结构化判分只需短回答。
    if os.getenv("LLM_MODEL") == "deepseek-flash":
        return {"extra_body": {"thinking": {"type": "disabled"}}}
    return {}


@lru_cache
def model():
    from langchain_openai import ChatOpenAI

    return ChatOpenAI(
        model=os.environ["LLM_MODEL"],
        temperature=0,
        timeout=60,
        max_retries=1,
        **chat_options(),
    )


def rewrites(question):
    prompts = [
        "改写为一句简洁的条款检索问题",
        "将复杂问题拆成至多两个检索子问题",
        "写一句假设的可能答案用于向量检索，不要将其作为事实",
        "将提问抽象为更通用的保险概念问题",
    ]
    return [question] + [
        model()
        .invoke([("system", p + "。只输出改写，限60字。"), ("user", question)])
        .content[:160]
        for p in prompts
    ]
