"""Local document processing, hybrid retrieval and answer generation.

Public API facade kept stable for the advisor, knowledge service, evaluation
script and tests.  Implementation is split into ``search_core`` (shared
constants/cache keys/model helpers), ``search_routing`` (guardrails and
strategy routing) and ``search_corpus`` (retrieval, cache and answers).
"""

from search_core import (
    BACKENDS,
    FULL,
    GUARD_MESSAGES,
    MISSING_ANSWER,
    SOURCE,
    STRATEGIES,
    cache_key,
    chat_options,
    chunks,
    model,
    normalize_question,
    question_digest,
    rewrites,
    tokens,
)
from search_routing import (
    CLASSIFY_SYSTEM,
    COMPARE_RE,
    COMPOUND_RE,
    DECOMPOSE_NOISE_RE,
    DECOMPOSE_SYSTEM,
    DOMAIN_RE,
    EXPLICIT_FACT_RE,
    HYDE_SYSTEM,
    OFF_DOMAIN_RE,
    PROMPT_INJECTION_PATTERNS,
    PRODUCT_RE,
    PRODUCT_TABLE,
    SCENARIO_RE,
    STEP_BACK_RE,
    STEP_BACK_SYSTEM,
    StrategyDecision,
    StrategySelector,
    _content_text,
    _decompose_aspect,
    _dedupe,
    _ensure_product_coverage,
    _invoke_llm,
    _product_entities,
    _product_mentions,
    detect_guard,
    parse_strategy_label,
    rule_decompose,
    rule_hyde,
    rule_select,
    rule_step_back,
)
from search_corpus import (
    GENERIC_QUESTION_TERMS,
    SYSTEM_ANSWER_PROMPT,
    Corpus,
    MemoryCache,
    _core_terms,
    _enough_local_evidence,
)
