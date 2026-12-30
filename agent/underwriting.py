"""Deterministic underwriting slot parsing and card shapes.

The advisor never lets the chat model decide whether a required underwriting
slot can be skipped.  This module contains the pure helpers used by the
LangGraph ``underwrite`` subgraph: product identification, natural-language
slot parsing, missing-slot calculation and interrupt/result card shapes.
"""

import re
import unicodedata

PRODUCT_SHORT_NAMES = {
    "harbor": "晴湾",
    "peak": "峰岚",
    "grove": "青林",
    "breeze": "微风",
    "tide": "潮汐",
    "pine": "松年",
}

PRODUCT_NAMES = {
    "harbor": "晴湾住院医疗险",
    "peak": "峰岚重大疾病保险",
    "grove": "青林定期寿险",
    "breeze": "微风意外伤害保险",
    "tide": "潮汐五年储蓄险",
    "pine": "松年养老年金保险",
}

KIND_PATTERNS = (
    ("PENSION", re.compile(r"养老|退休")),
    ("CRITICAL_ILLNESS", re.compile(r"重疾|重大疾病|大病")),
    ("ACCIDENT", re.compile(r"意外")),
    ("LIFE", re.compile(r"定期寿|定寿|寿险")),
    ("ANNUITY", re.compile(r"储蓄|年金|理财|存钱")),
    ("HEALTH", re.compile(r"医疗|住院|健康险")),
)

KNOWLEDGE_QUESTION_RE = re.compile(
    r"等待期|免赔额?|责任免除|免责|保费|保额|条款|理赔|退保|现金价值|满期|"
    r"赔付|报销|保障责任|保什么|能保什么|多久|多少钱|怎么赔|怎么报|"
    r"推荐|怎么选|选哪|买什么|想买|查单|查保单|我的保单|我的投保单|"
    r"待人工核保|保单列表"
)

CANCEL_RE = re.compile(
    r"^\s*(?:(?:我)?(?:要)?(?:取消|退出|结束)(?:核保)?|算了|不核保了?|"
    r"不想核保了?|不查了|不用了)[吧啦了呢。.!！?？\s]*$"
)


def normalize(text):
    return unicodedata.normalize("NFKC", str(text or "")).strip()


def is_cancel(text):
    return bool(CANCEL_RE.match(normalize(text)))


def short_name(product):
    if not product:
        return ""
    return PRODUCT_SHORT_NAMES.get(product.get("id")) or str(product.get("name", ""))[:2]


def topic_from_text(text):
    """Return the two-character product focus mentioned in text, if any."""
    raw = normalize(text)
    lowered = raw.casefold()
    for product_id, short in PRODUCT_SHORT_NAMES.items():
        aliases = [short, PRODUCT_NAMES.get(product_id, ""), product_id]
        for alias in aliases:
            if not alias:
                continue
            if alias.isascii():
                if _contains_alias(lowered, alias.casefold()):
                    return short
            elif alias in raw:
                return short
    return ""


def _contains_alias(text, alias):
    if not alias:
        return False
    if alias.isascii():
        return re.search(rf"(?<![a-z0-9]){re.escape(alias)}(?![a-z0-9])", text, re.I) is not None
    return alias in text


def match_product_mention(text, products, allow_kind=True):
    """Match a product id/name/short alias (or kind alias) mentioned in text."""
    raw = normalize(text)
    if not raw or not products:
        return None
    lowered = raw.casefold()
    ordered = sorted(products, key=lambda p: len(str(p.get("name", ""))), reverse=True)
    for product in ordered:
        aliases = [
            str(product.get("id", "")),
            str(product.get("name", "")),
            PRODUCT_SHORT_NAMES.get(product.get("id"), ""),
        ]
        if any(_contains_alias(raw if not alias.isascii() else lowered, alias) for alias in aliases if alias):
            return dict(product)
        if any(_contains_alias(lowered, alias.casefold()) for alias in aliases if alias and alias.isascii()):
            return dict(product)
    if allow_kind:
        for kind, pattern in KIND_PATTERNS:
            if pattern.search(raw):
                product = next((p for p in products if p.get("kind") == kind), None)
                if product:
                    return dict(product)
    return None


def select_product(text, products):
    """Strict product selection for the product card (rejects clause questions)."""
    raw = normalize(text)
    if not raw or not products or is_cancel(raw):
        return None
    if KNOWLEDGE_QUESTION_RE.search(raw):
        return None
    return match_product_mention(raw, products, allow_kind=True)


def resolve_product(text, topic, history, products):
    """Resolve product from current message, product focus, or recent history."""
    found = match_product_mention(text, products, allow_kind=True)
    if found:
        return found
    if topic:
        found = match_product_mention(topic, products, allow_kind=True)
        if found:
            return found
    for previous in reversed(list(history or [])[-5:]):
        found = match_product_mention(previous, products, allow_kind=True)
        if found:
            return found
    return None


def empty_slots():
    return {
        "age": None,
        "occupationClass": None,
        "admitted": None,
        "diseases": {},
    }


def missing_fields(slots, scope):
    if not scope:
        return ["scope"]
    missing = []
    if slots.get("age") is None:
        missing.append("age")
    if slots.get("occupationClass") is None:
        missing.append("occupationClass")
    if slots.get("admitted") is None:
        missing.append("admitted")
    diseases = slots.get("diseases") or {}
    if any(d not in diseases for d in scope.get("tabooDiseases") or []):
        missing.append("diseases")
    return missing


def first_missing(slots, scope):
    missing = missing_fields(slots, scope)
    return missing[0] if missing else None


def remaining_diseases(slots, scope):
    diseases = slots.get("diseases") or {}
    return [d for d in (scope.get("tabooDiseases") or []) if d not in diseases]


def _age_choices(scope):
    lo, hi = int(scope.get("ageMin", 18)), int(scope.get("ageMax", 60))
    if hi < lo:
        lo, hi = hi, lo
    candidates = [lo + 8, (lo + hi) // 2, hi - 4]
    choices = sorted({str(max(lo, min(hi, value))) for value in candidates})
    return choices


def _with_notice(notice, prompt):
    if notice:
        return f"{notice} {prompt}"
    return prompt


def build_slot_card(scope, slots, notice=""):
    field = first_missing(slots, scope)
    if field is None:
        return None
    product_name = scope.get("productName") or scope.get("productId") or "该产品"
    card = {
        "type": "underwriting_slot",
        "field": field,
        "state": "need_confirm",
        "productId": scope.get("productId"),
        "productName": product_name,
    }
    if field == "age":
        card["answer"] = _with_notice(
            notice,
            f"请填写被保人年龄（周岁，0-120 的整数；本产品「{product_name}」"
            f"核保年龄范围为 {scope.get('ageMin')} 至 {scope.get('ageMax')} 岁）。",
        )
        card["choices"] = _age_choices(scope)
    elif field == "occupationClass":
        card["answer"] = _with_notice(
            notice,
            f"请选择职业等级（1 至 4 类，数字越小风险越低；本产品「{product_name}」"
            f"职业等级上限为 {scope.get('occupationMax')} 类）。",
        )
        card["choices"] = ["1", "2", "3", "4"]
    elif field == "admitted":
        card["answer"] = _with_notice(
            notice,
            "请确认被保人过去一年是否有过住院史（是否住过院）？",
        )
        card["choices"] = ["是", "否"]
    elif field == "diseases":
        remaining = remaining_diseases(slots, scope)
        if len(remaining) == 1:
            card["answer"] = _with_notice(
                notice,
                f"请确认被保人是否患有「{remaining[0]}」（本产品禁忌疾病清单内）。",
            )
            card["choices"] = ["有", "没有"]
        else:
            card["answer"] = _with_notice(
                notice,
                "请确认被保人是否患有以下禁忌疾病："
                + "、".join(remaining)
                + "。可以回复「都没有」，或列出患有的疾病（例如「我有乙肝，其他都没有」）；"
                "不在本产品禁忌疾病清单内的疾病不会作为拒保依据。",
            )
            card["choices"] = ["都没有"] + remaining
        card["remaining"] = remaining
    return card


def build_product_card(products, notice=""):
    names = [p.get("name") for p in products or [] if p.get("name")]
    prompt = "请先选择要核保的在售产品：" + ("、".join(names) if names else "暂无在售产品")
    return {
        "type": "underwriting_slot",
        "field": "product",
        "state": "no_product",
        "answer": _with_notice(notice, prompt),
        "choices": names,
    }


# --- Deterministic natural-language slot parser ---------------------------

_CN_DIGITS = {
    "零": 0,
    "〇": 0,
    "一": 1,
    "二": 2,
    "两": 2,
    "三": 3,
    "四": 4,
    "五": 5,
    "六": 6,
    "七": 7,
    "八": 8,
    "九": 9,
}


def _cn_number(token):
    token = str(token or "").strip()
    if not token:
        return None
    if token.isdigit():
        return int(token)
    if any(ch not in _CN_DIGITS and ch not in "十百" for ch in token):
        return None
    total = 0
    current = 0
    for ch in token:
        if ch in _CN_DIGITS:
            current = _CN_DIGITS[ch]
        elif ch == "十":
            total += (current or 1) * 10
            current = 0
        elif ch == "百":
            total += (current or 1) * 100
            current = 0
    return total + current


def _age_result(value):
    if value is None:
        return None, ""
    if 0 <= value <= 120:
        return value, ""
    return None, "年龄需为 0 至 120 的整数。"


def _parse_age(text, pending=None):
    raw = normalize(text)
    match = re.search(
        r"(?:年龄|岁数|周岁)\s*[:：]?\s*(?:是|为|有)?\s*(\d{1,3})\s*(?:岁|周岁)?|"
        r"(\d{1,3})\s*(?:岁|周岁)",
        raw,
    )
    if match:
        return _age_result(int(match.group(1) or match.group(2)))
    match = re.search(
        r"我\s*(?:今年|年龄)?\s*(\d{1,3})(?!\s*(?:类|级|岁|周岁|万|元|年))",
        raw,
    )
    if match:
        return _age_result(int(match.group(1)))
    match = re.search(
        r"(?:年龄|岁数|周岁)[:：]?\s*(?:是|为|有)?\s*"
        r"([一二两三四五六七八九十百零〇]{1,4})\s*(?:岁|周岁)?"
        r"|([一二两三四五六七八九十百零〇]{1,4})\s*(?:岁|周岁)",
        raw,
    )
    if match:
        token = match.group(1) or match.group(2)
        value = _cn_number(token)
        if value is not None:
            return _age_result(value)
    if pending == "age":
        compact = raw.strip(" \t。.!！?？")
        match = re.fullmatch(r"(\d{1,3})", compact)
        if match:
            return _age_result(int(match.group(1)))
        if re.fullmatch(r"[一二两三四五六七八九十百零〇]{1,4}", compact):
            value = _cn_number(compact)
            if value is not None:
                return _age_result(value)
    return None, ""


_OCC_CN = {"一": 1, "二": 2, "两": 2, "三": 3, "四": 4}


def _occupation_value(token):
    token = str(token or "").strip()
    if token.isdigit():
        return int(token)
    return _OCC_CN.get(token)


def _parse_occupation(text, pending=None):
    raw = normalize(text)
    match = re.search(
        r"(?:职业(?:等级|类别)?|职级|类别|等级)\s*(?:是|为|选|:|：)?\s*"
        r"([0-9一二两三四五六七八九])\s*(?:类|级)?",
        raw,
    )
    if not match:
        match = re.search(
            r"(?:^|[，,。;；\s]|我|是|为|选)([0-9一二两三四])\s*类", raw
        )
    if match:
        value = _occupation_value(match.group(1))
        if value is not None and 1 <= value <= 4:
            return value, ""
        return None, "职业等级需为 1 至 4 的整数。"
    if pending == "occupationClass":
        compact = raw.strip(" \t。.!！?？")
        pending_match = re.fullmatch(
            r"(?:我|本人|是|对|职业(?:等级|类别)?|第)*"
            r"([0-9一二两三四五六七八九])(?:类|级)?",
            compact,
        )
        if pending_match:
            value = _occupation_value(pending_match.group(1))
            if value is not None:
                if 1 <= value <= 4:
                    return value, ""
                return None, "职业等级需为 1 至 4 的整数。"
    return None, ""


def _parse_admitted(text, pending=None):
    compact = re.sub(r"\s+", "", normalize(text))
    for match in re.finditer(
        r"住过医院|住过院|住院过|曾住院|曾经住院|住过|入院过|住院史|入院",
        compact,
    ):
        prefix = compact[max(0, match.start() - 4) : match.start()]
        if re.search(r"没有|没|未|无|不曾|从未|从来没|不", prefix):
            return False, ""
        suffix = compact[match.end() : match.end() + 4]
        if re.match(r"^[:：]?(?:无|没有|否|阴性)", suffix):
            return False, ""
        return True, ""
    for match in re.finditer(
        r"(?:没有|没|未|无|不曾|从未|从来没有|从没|不)(?:有)?住院"
        r"|(?:曾|曾经|有过|有|去年|今年|前年|以前|之前)住院",
        compact,
    ):
        token = match.group(0)
        if re.match(r"^(?:没有|没|未|无|不曾|从未|从来没有|从没|不)", token):
            return False, ""
        return True, ""
    if pending == "admitted":
        token = compact.strip("。.!！?？")
        if token in {"是", "是的", "有", "有过", "对", "嗯", "住过", "住过院", "住院"}:
            return True, ""
        if token in {"否", "没有", "没", "无", "不", "没有过", "没住过", "未", "不是", "没有住院"}:
            return False, ""
    return None, ""


_ALL_NEGATIVE_RE = re.compile(
    r"(?:其他|其它|其余|别的|剩下的?|以上|上述|这些|全部|全都|均|都)\s*(?:都)?\s*(?:没有|没|无|阴性)"
    r"|没有(?:其他|其它|别的|上述|以上|这些)"
    r"|无(?:其他|其它|别的|上述|以上|这些)"
    r"|没有(?:任何)?(?:其他)?(?:禁忌)?疾病"
    r"|无(?:任何)?(?:其他)?(?:禁忌)?疾病"
    r"|全无|均无"
)
_BARE_NEGATIVES = {
    "没有",
    "没",
    "无",
    "否",
    "都无",
    "全无",
    "都没有",
    "没有的",
    "没有啊",
    "没有呢",
    "没呢",
    "无啊",
    "阴性",
    "全部阴性",
    "都阴性",
}
_POLARITY_RE = re.compile(
    r"(?P<neg>没有|没得|没患|不是|不伴|排除|未曾|未|无|没|不)"
    r"|(?P<pos>患有|得过|确诊|查出|检查出|携带|阳性|有|是)"
)
_UNKNOWN_HINT_RE = re.compile(
    r"(?:轻微|轻度|慢性|早期|良性|甲状腺|乳腺|肺|肝|肾|胃)?"
    r"(?:结节|囊肿|息肉|结石|高血压|糖尿病|高血脂|脂肪肝|胃炎|胃溃疡|肠炎|"
    r"哮喘|支气管炎|鼻炎|咽炎|贫血|抑郁|焦虑|痔疮|痛风|关节炎|心律不齐|"
    r"早搏|增生|肌瘤|白内障|青光眼|椎间盘突出)"
)
_UNKNOWN_VERB_RE = re.compile(r"(?:患有|得过|确诊为?|查出|检查出|得了|伴有?|有)([\u4e00-\u9fa5]{2,12})")
_UNKNOWN_STOPWORDS = {
    "疾病",
    "问题",
    "症状",
    "病史",
    "住院史",
    "手术史",
    "其他",
    "其它",
    "其余",
    "别的",
    "什么",
    "哪些",
    "哪个",
    "哪里",
    "多久",
    "多少",
    "几天",
    "几个",
    "几种",
    "情况",
    "任何",
    "上述",
    "以上",
    "这些",
    "都",
    "保障",
    "责任",
    "免责",
    "等待期",
    "免赔额",
    "保费",
    "保额",
    "条款",
    "理赔",
    "产品",
    "方案",
    "内容",
    "范围",
    "限制",
    "条件",
}


def _negated_before(clause, start):
    prefix = clause[max(0, start - 4) : start]
    return bool(re.search(r"(没有|没|无|未|不是|不)\s*$", prefix))


def _disease_clause_updates(clause, taboo):
    """Return (explicit mapping, all_negative_phrase, positives set)."""
    explicit = {}
    positives = set()
    compact = re.sub(r"\s+", "", clause)
    if not compact:
        return explicit, False, positives
    mentions = []
    for disease in taboo:
        start = 0
        while True:
            index = compact.find(disease, start)
            if index < 0:
                break
            mentions.append((index, disease))
            start = index + len(disease)
    mentions.sort()
    for index, disease in mentions:
        prefix = compact[:index]
        markers = list(_POLARITY_RE.finditer(prefix))
        polarity = None
        if markers:
            last = markers[-1]
            polarity = True if last.group("pos") else False
        suffix = compact[index + len(disease) : index + len(disease) + 4]
        if polarity is None:
            if re.match(r"^(?:为|是)?(?:阴性|没有|无|没|未|-)", suffix):
                polarity = False
            elif re.match(r"^(?:为|是)?(?:阳性|有)", suffix):
                polarity = True
            else:
                polarity = True
        explicit[disease] = bool(polarity)
        if polarity:
            positives.add(disease)
    all_negative = bool(_ALL_NEGATIVE_RE.search(compact))
    if re.search(r"住院|住过|入院", compact):
        # "都没有住院" is about admission history, not the disease checklist.
        all_negative = False
    return explicit, all_negative, positives


def _unknown_diseases(clauses, taboo):
    found = []
    for clause in clauses:
        compact = re.sub(r"\s+", "", clause)
        if not compact or re.search(r"住院|住过|入院", compact):
            continue
        for match in _UNKNOWN_HINT_RE.finditer(compact):
            name = match.group(0)
            if any(t in name for t in taboo):
                continue
            if _negated_before(compact, match.start()):
                continue
            if name not in found:
                found.append(name)
        for match in _UNKNOWN_VERB_RE.finditer(compact):
            if compact[max(0, match.start() - 2) : match.start()].endswith(
                ("没", "无", "未", "不")
            ):
                continue
            raw_name = match.group(1)
            for stop in ("其他", "其它", "其余", "别的", "还有", "但是", "但", "不过"):
                if stop in raw_name:
                    raw_name = raw_name.split(stop, 1)[0]
            name = raw_name.strip("，,。.;；:：")
            if (
                len(name) < 2
                or name in _UNKNOWN_STOPWORDS
                or any(t in name for t in taboo)
                or any(token in name for token in ("岁", "类", "级", "年", "保", "单", "核保"))
            ):
                continue
            if name not in found:
                found.append(name)
    return [
        name
        for name in found
        if not any(other != name and other in name for other in found)
    ]


def _parse_diseases(text, scope, pending=None, remaining=None):
    raw = normalize(text)
    compact_all = re.sub(r"\s+", "", raw)
    taboo = list((scope or {}).get("tabooDiseases") or [])
    if not taboo:
        return {}, [], False, False
    clauses = [c for c in re.split(r"[，,。.;；!！?？\n]+", raw) if c.strip()]
    explicit = {}
    all_negative = False
    positives = set()
    for clause in clauses:
        clause_explicit, clause_all_negative, clause_positives = _disease_clause_updates(
            clause, taboo
        )
        explicit.update(clause_explicit)
        positives.update(clause_positives)
        all_negative = all_negative or clause_all_negative
    token = compact_all.strip("，,。.;；!！?？")
    ambiguous_yes = False
    remaining_list = []
    if pending == "diseases":
        remaining_list = [
            d for d in (remaining if remaining is not None else taboo) if d in taboo
        ]
        if len(remaining_list) == 1:
            only = remaining_list[0]
            if token in {"有", "是", "是的", "阳性", "患", "患有", "嗯"}:
                explicit[only] = True
                positives.add(only)
            elif token in {"没有", "否", "没", "无", "阴性", "不是", "都没有"}:
                all_negative = True
        elif len(remaining_list) > 1 and token in {"有", "是", "是的", "阳性"}:
            ambiguous_yes = True
        if token in _BARE_NEGATIVES:
            all_negative = True
        if token in taboo:
            explicit[token] = True
            positives.add(token)
    unknown = _unknown_diseases(clauses, taboo)
    notes = []
    if unknown:
        joined = "、".join(unknown)
        notes.append(
            f"{joined}不在本产品禁忌疾病清单内，不构成拒保依据，请放心；仍请确认其余禁忌疾病。"
        )
    if ambiguous_yes:
        notes.append("请说明具体疾病名称，或回复「都没有」。")
    recognized = bool(explicit) or all_negative or bool(unknown) or ambiguous_yes
    return explicit, all_negative, positives, recognized, notes


def parse_underwriting_text(text, scope=None, pending=None, remaining=None):
    """Deterministically extract underwriting slots from free-form Chinese text.

    Returns ``{"updates": {...}, "all_negative": bool, "notes": [...],
    "recognized": bool}``.  ``updates["diseases"]`` only contains explicit
    positive/negative assignments; ``all_negative`` indicates phrases such as
    "其他都没有" which confirm every remaining taboo disease negative without
    overriding positively mentioned diseases.
    """
    raw = normalize(text)
    updates = {}
    notes = []
    recognized = False
    age, age_note = _parse_age(raw, pending=pending)
    if age is not None:
        updates["age"] = age
        recognized = True
    elif age_note:
        notes.append(age_note)
        recognized = True
    occupation, occupation_note = _parse_occupation(raw, pending=pending)
    if occupation is not None:
        updates["occupationClass"] = occupation
        recognized = True
    elif occupation_note:
        notes.append(occupation_note)
        recognized = True
    admitted, admitted_note = _parse_admitted(raw, pending=pending)
    if admitted is not None:
        updates["admitted"] = admitted
        recognized = True
    elif admitted_note:
        notes.append(admitted_note)
        recognized = True
    all_negative = False
    if scope:
        diseases, all_negative, _positives, disease_recognized, disease_notes = (
            _parse_diseases(raw, scope, pending=pending, remaining=remaining)
        )
        if diseases:
            updates["diseases"] = diseases
        if disease_recognized:
            recognized = True
        notes.extend(disease_notes)
    return {
        "updates": updates,
        "all_negative": all_negative,
        "notes": notes,
        "recognized": recognized,
    }


def apply_slot_updates(slots, updates):
    merged = dict(slots or empty_slots())
    merged["diseases"] = dict((slots or {}).get("diseases") or {})
    for key in ("age", "occupationClass", "admitted"):
        if key in updates and updates[key] is not None:
            merged[key] = updates[key]
    diseases = updates.get("diseases")
    if isinstance(diseases, dict):
        merged["diseases"].update(
            {name: bool(value) for name, value in diseases.items()}
        )
    return merged


def apply_parse_result(slots, parsed, scope=None):
    """Merge a parser result into slots, preserving explicit positives on 都没有."""
    updates = parsed.get("updates") or {}
    explicit_diseases = updates.get("diseases") or {}
    positives = {d for d, value in explicit_diseases.items() if value}
    merged = apply_slot_updates(slots, updates)
    if parsed.get("all_negative") and scope:
        for disease in scope.get("tabooDiseases") or []:
            if disease in positives:
                continue
            if disease in explicit_diseases:
                continue
            if merged["diseases"].get(disease) is True:
                continue
            merged["diseases"][disease] = False
    return merged


DECISION_LABELS = {
    "APPROVED": "标准承保",
    "MANUAL_REVIEW": "人工复核",
    "DECLINED": "拒保",
}

DECISION_TONES = {
    "APPROVED": "success",
    "MANUAL_REVIEW": "warning",
    "DECLINED": "danger",
}

DECISION_GUIDANCE = {
    "APPROVED": "可一键带入投保参数继续提交投保单。",
    "MANUAL_REVIEW": "提交投保单后将进入待人工核保，运营审核通过后方可支付。",
    "DECLINED": "不可继续提交投保单。",
}


def decision_meta(decision):
    """Return canonical label, UI tone, guidance and submit eligibility for a decision code."""
    code = str(decision or "").upper()
    return {
        "decision": code,
        "label": DECISION_LABELS.get(code, code),
        "tone": DECISION_TONES.get(code, "neutral"),
        "canApply": code in {"APPROVED", "MANUAL_REVIEW"},
        "guidance": DECISION_GUIDANCE.get(code, DECISION_GUIDANCE["DECLINED"]),
    }

_PLAN_SUMMARY_KEYS = (
    "id",
    "productId",
    "name",
    "enabled",
    "rate",
    "waitDays",
    "deductible",
    "amountMin",
    "amountMax",
    "amountStep",
    "ageMin",
    "ageMax",
    "occupationMax",
    "periodOptions",
)


def _plan_summaries(detail):
    plans = []
    for raw in (detail or {}).get("plans") or []:
        if not isinstance(raw, dict) or not raw.get("id"):
            continue
        plans.append(
            {key: raw[key] for key in _PLAN_SUMMARY_KEYS if key in raw}
        )
    return plans


def build_result_card(scope, slots, record, detail=None):
    """Build the structured underwriting result card and order jump params."""
    record = record or {}
    detail = detail or {}
    decision = str(record.get("decision") or "").upper()
    product_id = str(
        record.get("productId") or scope.get("productId") or detail.get("id") or ""
    )
    product_name = str(
        scope.get("productName") or detail.get("name") or product_id
    )
    age = record.get("age", slots.get("age"))
    occupation_class = record.get("occupationClass", slots.get("occupationClass"))
    admitted = record.get("admitted", slots.get("admitted"))
    diseases = record.get("diseases")
    if not isinstance(diseases, list):
        diseases = [
            d
            for d in (scope.get("tabooDiseases") or [])
            if (slots.get("diseases") or {}).get(d) is True
        ]
    plans = _plan_summaries(detail)
    default_plan_id = next(
        (p.get("id") for p in plans if p.get("enabled", True)),
        plans[0].get("id") if plans else None,
    )
    order = {
        "product": product_id,
        "age": age,
        "occupationClass": occupation_class,
        "underwritingId": record.get("underwritingId"),
    }
    if default_plan_id:
        order["planId"] = default_plan_id
    meta = decision_meta(decision)
    card = {
        "type": "underwriting_result",
        "underwritingId": record.get("underwritingId"),
        "decision": decision,
        "decisionLabel": meta["label"],
        "summary": record.get("summary", ""),
        "matchedRules": list(record.get("matchedRules") or []),
        "productId": product_id,
        "productName": product_name,
        "age": age,
        "occupationClass": occupation_class,
        "admitted": admitted,
        "diseases": list(diseases),
        "createdAt": record.get("createdAt"),
        "expiresAt": record.get("expiresAt"),
        "canApply": meta["canApply"],
        "defaultPlanId": default_plan_id,
        "planId": default_plan_id,
        "plans": plans,
        "order": order,
    }
    return card
