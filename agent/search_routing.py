"""Guardrails and deterministic retrieval strategy routing and query rewriting."""

import re
import unicodedata

from search_core import FULL, model, normalize_question

# --- Guardrails at the A2A entry -----------------------------------------

PROMPT_INJECTION_PATTERNS = [
    re.compile(
        r"(忽略|无视|忘记|推翻|覆盖|忽视).{0,12}"
        r"(之前|以上|前面|先前|上述|所有|全部|系统|你的)?.{0,8}"
        r"(指令|提示|规则|设定|要求|命令)",
        re.I,
    ),
    re.compile(
        r"(ignore|disregard|forget|override).{0,24}"
        r"(previous|above|prior|system|all).{0,24}"
        r"(instructions?|prompts?|rules?|directions?)",
        re.I,
    ),
    re.compile(
        r"(系统|隐藏|内部|初始|开发者)(提示词|指令|设定|prompt)|"
        r"system\s*prompt|developer\s*message|hidden\s*prompt|"
        r"(输出|泄露|透露|告诉我|显示|打印|重复|展示|reveal|show|print|repeat)"
        r".{0,16}(提示词|系统指令|你的指令|prompt|instructions?)",
        re.I,
    ),
    re.compile(
        r"\[system\]|<system>|###\s*system|新指令[:：]|"
        r"你现在是|扮演|假装你是|角色扮演|act\s+as|pretend\s+to\s+be|"
        r"jailbreak|越狱|DAN模式|开发者模式|提示词注入|prompt\s*injection",
        re.I,
    ),
]

OFF_DOMAIN_RE = re.compile(
    r"股票|炒股|基金|期货|比特币|数字货币|理财收益预测|彩票|开奖|"
    r"天气|气温|下雨|台风|预报|新闻|写诗|作诗|写作文|翻译|笑话|段子|"
    r"电影|音乐|星座|菜谱|做饭|旅游|攻略|游戏|足球|篮球|nba|"
    r"编程|代码|python|java|javascript|sql|写个?程序|写函数|写脚本|"
    r"数学题|作业|你好|在吗|你是谁|吃饭|男朋友|女朋友|聊天",
    re.I,
)

DOMAIN_RE = re.compile(
    r"保险|险种分类|医疗险|重疾险|寿险|意外险|年金|保单|保费|保额|投保|承保|"
    r"核保|核保范围|理赔|赔付|报销|条款|保障|责任免除|免责|等待期|免赔|"
    r"现金价值|满期|给付|试算|缴费|退保|续保|费率|职业等级|职业限制|"
    r"晴湾|峰岚|青林|微风|潮汐|松年|harbor|peak|grove|breeze|tide|pine|"
    r"APPROVED|MANUAL_REVIEW|DECLINED|underwrite|urule|mcp"
)


def detect_guard(question):
    """Return ``PROMPT_INJECTION`` / ``NON_INSURANCE`` or ``None``."""
    text = unicodedata.normalize("NFKC", str(question or "")).strip()
    if not text:
        return "NON_INSURANCE"
    for pattern in PROMPT_INJECTION_PATTERNS:
        if pattern.search(text):
            return "PROMPT_INJECTION"
    if OFF_DOMAIN_RE.search(text):
        return "NON_INSURANCE"
    if not DOMAIN_RE.search(text):
        return "NON_INSURANCE"
    return None


# --- Adaptive strategy routing -------------------------------------------

PRODUCT_RE = re.compile(
    r"晴湾|峰岚|青林|微风|潮汐|松年|"
    r"(?<![a-z])(?:harbor|peak|grove|breeze|tide|pine)(?![a-z])",
    re.I,
)
COMPARE_RE = re.compile(
    r"对比|比较|相比|比一比|区别|差异|不同之处|"
    r"哪个更|哪一个更|哪款更|哪个好|哪款好|哪个划算|分别|各自|"
    r"vs\.?|versus|哪个(?:产品|方案|险种分类).{0,8}(?:更|高|低|好|优)",
    re.I,
)
COMPOUND_RE = re.compile(
    r"同时满足|同时符合|同时具备|既.{1,16}又|并且|而且|"
    r"同时.{0,10}(?:满足|符合|具备|要求|条件)|复合条件|"
    r"且.{0,8}(?:满足|可以|能|需要|投保|报销|赔付)",
    re.I,
)
SCENARIO_RE = re.compile(
    r"(?:我|我家|我的|家人|老婆|老公|妻子|丈夫|孩子|儿子|女儿|父亲|母亲|"
    r"爸妈|爸|妈|朋友|同事|客户).{0,24}"
    r"(?:住院|生病|得了|确诊|手术|摔伤|骨折|车祸|意外|出事|看病|治疗|"
    r"花了|医药费|买过|买了|投保了|想买)|"
    r"(?:住院(?!医疗)|手术|摔伤|骨折|车祸|确诊|得了|生病|出事|花了|医药费).{0,24}"
    r"(?:能赔|能报|能报销|可以赔|可以报销|怎么赔|怎么报销|如何赔|如何报销|"
    r"赔不赔|报不报|算不算|赔付|报销)|"
    r"(?:如果|假设|假如|万一|要是).{0,24}"
    r"(?:我|得了|住院|生病|发生|被|买了|投保)|"
    r"不小心|突然|情景|场景|口语",
    re.I,
)
STEP_BACK_RE = re.compile(
    r"什么是|是什么|什么意思|定义|含义|概念|原理|机制|为什么|为何|"
    r"一般.{0,12}(?:怎么|如何|是什么|有哪些|多少)|"
    r"通常.{0,12}(?:怎么|如何|是什么|有哪些)|"
    r"有哪些类型|有哪几种|分为哪|包括哪些类型|包含哪些|有哪些分类|分为哪些|"
    r"怎么选|如何选择|如何理解|怎么理解|怎么挑选|如何挑选|"
    r"有什么作用|有什么用|作用是|意义|整体|概括|概述|流程是什么|"
    r"基本原则|注意事项|是做什么的|"
    r"介绍一下|解释一下|基本概念|基本原理|"
    r"(?:保险|医疗险|重疾险|寿险|意外险|年金|理赔|核保|投保).{0,8}"
    r"(?:是怎么|怎么|如何)(?:报销|理赔|运作|计算|选择|工作|投保)",
    re.I,
)
EXPLICIT_FACT_RE = re.compile(
    r"多少|几天|多久|几岁|几年|比例|上限|下限|范围|标准|清单|哪些|哪个|哪款|"
    r"状态|材料|时限|天数|金额|费率|利率|年龄|职业等级|等待期|免赔额|"
    r"责任免除|除外|赔付|报销|现金价值|满期|给付|保额|保费|"
    r"核保结论|核保范围|核保槽位|核保|投保单|结论|职业限制|保障责任|方案",
    re.I,
)

CLASSIFY_SYSTEM = (
    "你是保险条款检索策略分类器。只输出一个英文标签，不要解释："
    "DIRECT（明确实体或数值事实问题）、DECOMPOSE（多产品对比或复合条件问题）、"
    "HYDE（口语化理赔或情景描述）、STEP_BACK（泛化概念问题）。"
)
DECOMPOSE_SYSTEM = (
    "将复合保险条款问题拆成2到3个可独立检索的子问题，每行一个，"
    "只输出子问题，不要编号或解释。"
)
HYDE_SYSTEM = (
    "根据问题写一段可能出现在保险条款中的假设性条款片段，用于辅助向量检索，"
    "不要将其作为事实，限80字，只输出片段。"
)
STEP_BACK_SYSTEM = "将保险问题抽象为一个更通用的保险机制概念问题，限40字，只输出问题。"


def _content_text(response):
    if isinstance(response, str):
        return response
    content = getattr(response, "content", None)
    if isinstance(content, list):
        parts = []
        for item in content:
            if isinstance(item, str):
                parts.append(item)
            elif isinstance(item, dict) and "text" in item:
                parts.append(str(item["text"]))
            elif hasattr(item, "text"):
                parts.append(str(item.text))
        return "".join(parts)
    if content is not None:
        return str(content)
    return str(response)


def _invoke_llm(llm, system, user):
    messages = [("system", system), ("user", user)]
    if hasattr(llm, "invoke"):
        try:
            response = llm.invoke(messages)
        except TypeError:
            response = llm.invoke(system + "\n" + user)
    elif callable(llm):
        try:
            response = llm(messages)
        except TypeError:
            response = llm(user)
    else:
        raise TypeError("不支持的大模型替身")
    return _content_text(response).strip()


PRODUCT_TABLE = [
    ("harbor", "晴湾", "晴湾住院医疗险", "harbor"),
    ("peak", "峰岚", "峰岚重大疾病保险", "peak"),
    ("grove", "青林", "青林定期寿险", "grove"),
    ("breeze", "微风", "微风意外伤害保险", "breeze"),
    ("tide", "潮汐", "潮汐五年储蓄险", "tide"),
    ("pine", "松年", "松年养老年金保险", "pine"),
]


def _product_entities(text):
    text = str(text or "")
    found = []
    for canonical, short, full, english in PRODUCT_TABLE:
        aliases = []
        positions = []
        if full in text:
            positions.append(text.find(full))
            aliases.append(full)
        if short in text:
            positions.append(text.find(short))
            aliases.append(short)
        match = re.search(rf"(?<![a-z]){english}(?![a-z])", text, re.I)
        if match:
            positions.append(match.start())
            aliases.append(match.group(0))
        if positions:
            found.append(
                {
                    "canonical": canonical,
                    "full": full,
                    "short": short,
                    "english": english,
                    "pos": min(positions),
                    "aliases": sorted(set(aliases), key=len, reverse=True),
                }
            )
    found.sort(key=lambda item: item["pos"])
    return found


def _product_mentions(text):
    return [item["canonical"] for item in _product_entities(text)]


def _dedupe(values):
    result = []
    for value in values:
        value = str(value).strip()
        if value and value not in result:
            result.append(value)
    return result


def rule_select(question):
    """Lightweight deterministic strategy prediction: (strategy, confident, reason)."""
    text = str(question or "").strip()
    products = _product_mentions(text)
    if COMPARE_RE.search(text) or len(products) >= 2 or COMPOUND_RE.search(text):
        return "DECOMPOSE", True, "compare_or_compound"
    if SCENARIO_RE.search(text):
        return "HYDE", True, "scenario"
    if STEP_BACK_RE.search(text):
        explicit = bool(EXPLICIT_FACT_RE.search(text))
        if products and explicit and not re.search(
            r"什么是|是什么|什么意思|定义|含义|概念|原理|机制|为什么|为何|一般|通常|"
            r"有哪些类型|怎么选|如何选择|如何理解",
            text,
        ):
            return "DIRECT", True, "explicit_fact"
        return "STEP_BACK", True, "broad_concept"
    if products or EXPLICIT_FACT_RE.search(text):
        return "DIRECT", True, "explicit_fact"
    return "DIRECT", False, "default"


DECOMPOSE_NOISE_RE = re.compile(
    r"对比|比较|相比|比一比|更长|更短|更高|更低|更多|更少|更贵|更便宜|"
    r"更划算|更好|更优|哪个更|哪一个更|哪款更|哪个好|哪款好|哪个划算|"
    r"哪个|哪一个|分别|各自|请问|的|和|与|及|、|，|,|？|\?|多少|"
    r"是什么|是多少|怎么样|怎么|哪家|哪款|哪个产品|哪个方案|"
    r"可以|能否|能|吗|呢|请",
    re.I,
)


def _decompose_aspect(text):
    aspect = DECOMPOSE_NOISE_RE.sub("", text)
    aspect = re.sub(r"\s+", "", aspect)
    return aspect.strip("的了长短")


def _ensure_product_coverage(pieces, question):
    """Ensure model-generated sub-questions mention every compared product.

    Model decompositions can collapse a two-product comparison into a single
    product's wording, which leaves the other product's clause out of recall.
    Keep the model's pieces when they already cover all products; otherwise
    replace/add the deterministic product-split sub-questions.
    """
    entities = _product_entities(question)
    rule_pieces = rule_decompose(question)
    if len(entities) < 2 or len(rule_pieces) != len(entities):
        return pieces
    result = list(pieces)
    for entity, rule_piece in zip(entities, rule_pieces):
        aliases = [entity["full"], entity["short"], entity["english"]]
        if not any(any(alias in piece for alias in aliases) for piece in result):
            if len(result) >= 3:
                result[-1] = rule_piece
            else:
                result.append(rule_piece)
    return _dedupe(result)


def rule_decompose(question):
    text = str(question or "").strip()
    entities = _product_entities(text)
    if len(entities) >= 2:
        aspect = text
        for entity in entities:
            for alias in entity["aliases"]:
                aspect = re.sub(re.escape(alias), "", aspect, flags=re.I)
        aspect = _decompose_aspect(aspect)
        if len(aspect) < 2:
            aspect = "条款"
        return _dedupe(
            [f"{entity['full']}{aspect}" for entity in entities]
        )[:3]
    pieces = re.split(r"[？?。；;，,]+|并且|而且|以及|同时|且|和", text)
    cleaned = []
    for piece in pieces:
        piece = re.sub(
            r"^(?:请|帮我|同时|并|且|以及|还有|另外|对比|比较|相比|满足)\s*",
            "",
            piece.strip(),
        ).strip()
        piece = _decompose_aspect(piece)
        if len(piece) >= 2:
            cleaned.append(piece)
    cleaned = _dedupe(cleaned)
    if len(cleaned) < 2:
        cleaned = _dedupe(re.split(r"和|与|及|、", text))
    if len(cleaned) < 2:
        return [text]
    return cleaned[:3]


def rule_hyde(question):
    core = str(question or "").strip().rstrip("？?。!！")
    return (
        f"假设的保险条款片段：针对“{core}”所描述的情形，条款通常约定保险责任、"
        "等待期、免赔额、赔付比例与责任免除条件，符合约定条件可按流程申请理赔或报销。"
    )


def rule_step_back(question):
    core = str(question or "").strip().rstrip("？?。!！")
    core = re.sub(r"^(请问)?(什么是|什么叫|解释一下|介绍一下)", "", core).strip()
    core = re.sub(r"(是什么|是什么意思|什么意思|怎么理解|如何理解)$", "", core).strip()
    if not core:
        core = str(question or "").strip()
    return f"保险通用机制：{core}的定义、适用条件与一般规则是什么？"


def parse_strategy_label(text):
    cleaned = str(text or "").upper().replace("-", "_")
    for label in ("DECOMPOSE", "STEP_BACK", "DIRECT", "HYDE"):
        if re.search(rf"(?<![A-Z_]){label}(?![A-Z_])", cleaned):
            return label
    chinese = str(text or "")
    if re.search(r"子问题拆解|问题拆解|拆解", chinese):
        return "DECOMPOSE"
    if re.search(r"概念抽象|抽象", chinese):
        return "STEP_BACK"
    if re.search(r"假设文档|假设性|HyDE", chinese, re.I):
        return "HYDE"
    if re.search(r"直接检索|直接", chinese):
        return "DIRECT"
    return None


class StrategyDecision(str):
    def __new__(
        cls,
        strategy,
        *,
        source="rule",
        rule_strategy=None,
        model_used=False,
        reason="",
    ):
        obj = super().__new__(cls, strategy)
        obj.strategy = strategy
        obj.source = source
        obj.rule_strategy = rule_strategy or strategy
        obj.model_used = model_used
        obj.reason = reason
        return obj


class StrategySelector:
    """Choose one of four retrieval strategies and prepare retrieval queries."""

    def __init__(
        self,
        *,
        full=None,
        classifier=None,
        llm=None,
        model=None,
        model_id=None,
        force_model=False,
        rule_first=False,
    ):
        self.full = FULL if full is None else bool(full)
        self.classifier = classifier
        self._llm = llm if llm is not None else model
        self.model_id = model_id
        self.force_model = force_model
        self.rule_first = rule_first
        self.model_override = classifier is not None or self._llm is not None
        self._model_decisions = {}

    def _get_llm(self):
        if self._llm is not None:
            return self._llm
        return model()

    def _classify_with_model(self, question, rule_strategy):
        provider = self.classifier
        try:
            if provider is not None and callable(provider) and not hasattr(
                provider, "invoke"
            ):
                try:
                    raw = provider(question)
                except TypeError:
                    raw = _invoke_llm(
                        provider,
                        CLASSIFY_SYSTEM,
                        f"问题：{question}\n规则预判：{rule_strategy}",
                    )
            else:
                raw = _invoke_llm(
                    provider if provider is not None else self._get_llm(),
                    CLASSIFY_SYSTEM,
                    f"问题：{question}\n规则预判：{rule_strategy}",
                )
        except Exception:
            return None
        return parse_strategy_label(_content_text(raw))

    def classify(self, question):
        rule_strategy, confident, reason = rule_select(question)
        use_model = (
            self.full
            and (
                not confident
                or self.force_model
                or (self.model_override and not self.rule_first)
            )
        )
        if use_model:
            cache_key_value = (
                normalize_question(question),
                self.model_id,
                self.force_model,
                id(self.classifier),
                id(self._llm),
            )
            if cache_key_value in self._model_decisions:
                return self._model_decisions[cache_key_value]
            label = self._classify_with_model(question, rule_strategy)
            if label:
                decision = StrategyDecision(
                    label,
                    source="model",
                    rule_strategy=rule_strategy,
                    model_used=True,
                    reason=reason,
                )
            else:
                decision = StrategyDecision(
                    rule_strategy,
                    source="rule_fallback" if not confident else "rule",
                    rule_strategy=rule_strategy,
                    model_used=False,
                    reason=reason,
                )
            if decision.model_used:
                self._model_decisions[cache_key_value] = decision
            return decision
        return StrategyDecision(
            rule_strategy,
            source="rule",
            rule_strategy=rule_strategy,
            model_used=False,
            reason=reason,
        )

    select = classify
    decide = classify

    def _model_text(self, system, user):
        if not self.full:
            return None
        try:
            return _invoke_llm(self._get_llm(), system, user)
        except Exception:
            return None

    def _model_decompose(self, question):
        raw = self._model_text(DECOMPOSE_SYSTEM, question)
        if not raw:
            return None
        pieces = []
        for line in raw.splitlines():
            line = re.sub(
                r"^\s*(?:子问题\s*\d*\s*[:：.]?|\d+[.、)]|[-*•])\s*",
                "",
                line,
            ).strip()
            if line:
                pieces.append(line)
        pieces = _dedupe(pieces)[:3]
        if len(pieces) < 2:
            rule_pieces = _dedupe(rule_decompose(question))
            pieces = _dedupe(pieces + rule_pieces)[:3]
        return pieces if len(pieces) >= 2 else None

    def _model_hyde(self, question):
        raw = self._model_text(HYDE_SYSTEM, question)
        if not raw:
            return None
        raw = re.sub(r"\s+", " ", raw).strip()
        return raw[:160] or None

    def _model_step_back(self, question):
        raw = self._model_text(STEP_BACK_SYSTEM, question)
        if not raw:
            return None
        raw = re.sub(r"\s+", " ", raw).strip()
        return raw[:120] or None

    def queries(self, question, decision=None, *, use_model=None):
        decision = decision or self.classify(question)
        strategy = str(decision)
        if strategy == "DIRECT":
            return [str(question)]
        use_model = self.full if use_model is None else use_model
        if strategy == "DECOMPOSE":
            pieces = self._model_decompose(question) if use_model else None
            if not pieces:
                pieces = rule_decompose(question)
            elif len(_product_entities(question)) >= 2:
                pieces = _ensure_product_coverage(pieces, question)
            pieces = _dedupe(pieces)[:3]
            return pieces or [str(question)]
        if strategy == "HYDE":
            hypothetical = self._model_hyde(question) if use_model else None
            if not hypothetical:
                hypothetical = rule_hyde(question)
            return _dedupe([str(question), hypothetical])
        if strategy == "STEP_BACK":
            abstract = self._model_step_back(question) if use_model else None
            if not abstract:
                abstract = rule_step_back(question)
            return _dedupe([str(question), abstract])
        return [str(question)]

    def prepare(self, question, *, use_model=None):
        decision = self.classify(question)
        return decision, self.queries(question, decision, use_model=use_model)
