"""五个独立子图：知识问答、确定性核保槽位状态机、产品推荐、查单与闲聊。

核保子图由代码驱动的确定性槽位状态机控制状态流转：
``no_product -> no_scope -> need_confirm -> ready -> result``。缺失槽位通过
LangGraph ``interrupt`` 卡片追问，全部确认后才调用 MCP ``underwrite_evaluate``。
所有外部边界（MCP、网关 HTTP、A2A 知识服务）均保留可替换的异步函数。
"""

import asyncio
import json
import os
import re
from contextlib import asynccontextmanager
from typing import TypedDict
from uuid import UUID, uuid4

import httpx
from a2a.client import A2ACardResolver, A2AClient
from a2a.types import MessageSendParams, SendMessageRequest
from fastapi import FastAPI
from langgraph.checkpoint.memory import InMemorySaver
from langgraph.graph import END, START, StateGraph
from langgraph.types import Command, interrupt
from mcp import ClientSession
from mcp.client.sse import sse_client
from pydantic import BaseModel, Field
from search import (
    FULL,
    GUARD_MESSAGES,
    OFF_DOMAIN_RE,
    detect_guard,
    model,
)
from underwriting import (
    DECISION_LABELS,
    apply_parse_result,
    decision_meta,
    build_product_card,
    build_result_card,
    build_slot_card,
    empty_slots,
    first_missing,
    is_cancel,
    missing_fields,
    parse_underwriting_text,
    remaining_diseases,
    resolve_product,
    select_product,
    short_name,
    topic_from_text,
)

JAVA = "http://127.0.0.1:8180"
RAG = "http://127.0.0.1:8182"
TIMEOUT = 240

CANCEL_ANSWER = "已取消本次核保，未生成核保结论。"


class State(TypedDict, total=False):
    visitor: str
    text: str
    topic: str
    query: str
    route: str
    answer: str
    sources: list[str]
    strategy: str | None
    cache_hit: bool | None
    history: list[str]
    # Response/result card fields
    type: str | None
    field: str | None
    choices: list[str] | None
    card: dict | None
    recommendations: list[dict] | None
    policies: list[dict] | None
    manualReviewOrders: list[dict] | None
    # Deterministic underwrite slot state machine
    uw_state: str
    uw_products: list[dict]
    uw_product: dict | None
    uw_scope: dict | None
    uw_slots: dict
    uw_notice: str
    uw_result: dict | None
    uw_error: str | None
    uw_cancelled: bool


# --- Outermost external boundaries (stubbed in tests) --------------------


class ToolCallError(RuntimeError):
    pass


def _mcp_http_factory(**kwargs):
    return httpx.AsyncClient(trust_env=False, **kwargs)


def _content_text(result):
    parts = []
    for item in getattr(result, "content", None) or []:
        text = getattr(item, "text", None)
        if text is None and isinstance(item, dict):
            text = item.get("text")
        if text is not None:
            parts.append(str(text))
    return "".join(parts)


def parse_tool_result(result):
    """Parse MCP tool results robustly: object JSON text, quoted JSON strings."""
    if getattr(result, "isError", False):
        message = _content_text(result) or "MCP 工具调用失败"
        raise ToolCallError(message)
    structured = getattr(result, "structuredContent", None)
    if structured is None:
        structured = getattr(result, "structured_content", None)
    if isinstance(structured, dict):
        return structured
    text = _content_text(result).strip()
    if not text:
        raise ToolCallError("MCP 工具未返回内容")
    try:
        value = json.loads(text)
    except json.JSONDecodeError as exc:
        raise ToolCallError(f"MCP 工具返回无法解析: {text[:200]}") from exc
    if isinstance(value, str):
        try:
            value = json.loads(value)
        except json.JSONDecodeError:
            pass
    return value


async def mcp_call(tool, arguments):
    """Call a tool on the Java rule service MCP SSE endpoint."""
    async with sse_client(
        JAVA + "/sse",
        httpx_client_factory=_mcp_http_factory,
        sse_read_timeout=1800,
    ) as streams:
        async with ClientSession(*streams) as session:
            await session.initialize()
            result = await session.call_tool(tool, arguments)
            return parse_tool_result(result)


async def api_get(path, headers=None):
    """GET a JSON resource from the Java gateway."""
    async with httpx.AsyncClient(timeout=TIMEOUT, trust_env=False) as http:
        response = await http.get(JAVA + path, headers=headers or {})
        response.raise_for_status()
        return response.json()


async def query_knowledge_service(question):
    """Call the A2A knowledge service and return its decoded payload."""
    async with httpx.AsyncClient(timeout=TIMEOUT, trust_env=False) as http:
        card = await A2ACardResolver(httpx_client=http, base_url=RAG).get_agent_card()
        if card.url != RAG + "/":
            raise ValueError("知识服务地址不符")
        client = A2AClient(httpx_client=http, agent_card=card)
        message = {
            "role": "user",
            "messageId": uuid4().hex,
            "parts": [{"kind": "text", "text": question}],
        }
        request = SendMessageRequest(
            id=uuid4().hex, params=MessageSendParams(message=message)
        )
        result = (await client.send_message(request)).root
        return json.loads(result.result.parts[0].root.text)


# --- Routing and shared context ------------------------------------------


_ROUTE_RULES = (
    ("underwrite", r"核保|核保范围|初筛"),
    (
        "policy",
        r"查单|查保单|我的保单|保单列表|有没有保单|我的投保单|"
        r"待人工核保|人工核保.{0,6}(状态|进度|单)|投保单.{0,6}(状态|进度|列表)",
    ),
    ("recommend", r"推荐|怎么选|选哪|买什么|想买"),
    (
        "knowledge",
        r"晴湾|峰岚|青林|微风|潮汐|松年|保费|保额|等待期|免赔|免责|"
        r"责任免除|退保|理赔|储蓄险|寿险|医疗险|重疾|意外险|年金|投保|"
        r"保单|保险|赔付|报销|条款|保障责任|现金价值|满期|给付",
    ),
)


def _rule_route(query):
    return next(
        (key for key, expr in _ROUTE_RULES if re.search(expr, query)), None
    )


def _follow_query(topic, text):
    """Resolve pronouns/ellipsis against the tracked product focus."""
    if not topic:
        return text
    resolved = re.sub(r"(它们的|它的)", f"{topic}的", text)
    resolved = re.sub(
        r"这款产品|这款|该产品|该款|此产品|这个产品|它们|它",
        topic,
        resolved,
    )
    if topic not in resolved:
        resolved = f"{topic}的{text}"
    return resolved


async def classify(s: State):
    text = s["text"].strip()
    history = (s.get("history") or []) + [text]
    history = history[-10:]
    mentioned = topic_from_text(text)
    prior_topic = s.get("topic", "") or ""
    follow = bool(
        re.search(
            r"^(那|它|这个|这款|该产品|该款|此产品|还有|如果|那么|多少|多久)",
            text,
        )
        or re.search(r"(它的|它们|这款|该产品|该款|此产品|这个产品)", text)
    )
    if (
        not mentioned
        and prior_topic
        and re.match(
            r"^(等待期|免赔额?|责任免除|免责|保障责任|保费|保额|理赔|退保|现金价值|满期|怎么赔|赔付|报销)",
            text,
        )
    ):
        follow = True
    topic = mentioned or (prior_topic if follow else "")
    query = (
        text
        if mentioned
        else (_follow_query(topic, text) if topic and follow else text)
    )

    guard = detect_guard(text)
    route = "chitchat"
    if is_cancel(text):
        route = "chitchat"
    elif guard == "PROMPT_INJECTION":
        route = "chitchat"
    elif guard == "NON_INSURANCE" and OFF_DOMAIN_RE.search(text):
        route = "chitchat"
    else:
        route = _rule_route(query) or "chitchat"
        if route == "chitchat" and FULL and guard is None:
            try:
                result = await model().ainvoke(
                    [
                        (
                            "system",
                            "只返回意图名。保险条款 knowledge，核保 underwrite，"
                            "查本人保单 policy，选产品 recommend，其他一律 chitchat。",
                        ),
                        ("user", query),
                    ]
                )
                label = result.content.strip()
                if label in ("knowledge", "underwrite", "recommend", "policy", "chitchat"):
                    route = label
            except Exception:
                route = "chitchat"
    if route == "underwrite" and not mentioned and prior_topic and not follow:
        topic = prior_topic
        query = text
    if route != "knowledge" and route != "underwrite" and not mentioned and not follow:
        topic = ""

    reset = {
        "uw_state": "idle",
        "uw_products": [],
        "uw_product": None,
        "uw_scope": None,
        "uw_slots": empty_slots(),
        "uw_notice": "",
        "uw_result": None,
        "uw_error": None,
        "uw_cancelled": False,
    }
    if route == "underwrite":
        reset["uw_state"] = "no_product"
    return {
        "route": route,
        "topic": topic,
        "query": query,
        "history": history,
        "answer": "",
        "sources": [],
        "strategy": None,
        "cache_hit": None,
        "type": None,
        "field": None,
        "choices": None,
        "card": None,
        "recommendations": None,
        "policies": None,
        "manualReviewOrders": None,
        **reset,
    }


# --- Knowledge subgraph ---------------------------------------------------


async def knowledge(s: State):
    payload = await query_knowledge_service(s["query"])
    contexts = payload.get("contexts") or []
    sources = [c.get("source") for c in contexts if c.get("source")]
    result = {
        "answer": payload.get("answer", ""),
        "sources": sources,
    }
    if payload.get("strategy") is not None:
        result["strategy"] = payload["strategy"]
    if payload.get("cache_hit") is not None:
        result["cache_hit"] = bool(payload["cache_hit"])
    return result


# --- Underwrite deterministic slot state machine --------------------------


def _resume_text(value):
    if isinstance(value, dict):
        if value.get("action") == "cancel" or value.get("cancel"):
            return None
        if "text" in value:
            return str(value["text"])
        return None
    return str(value)


def _cancelled_update():
    return {
        "route": "chitchat",
        "answer": CANCEL_ANSWER,
        "sources": [],
        "uw_state": "cancelled",
        "uw_cancelled": True,
    }


def _normalize_scope(raw, product):
    if not isinstance(raw, dict):
        raise ToolCallError("核保范围返回格式不正确")
    product_id = str(raw.get("productId") or product.get("id") or "")
    if not product_id:
        raise ToolCallError("核保范围缺少产品标识")
    taboo = raw.get("tabooDiseases") or []
    if not isinstance(taboo, list):
        raise ToolCallError("核保范围禁忌疾病清单格式不正确")
    return {
        "productId": product_id,
        "productName": str(raw.get("productName") or product.get("name") or ""),
        "ageMin": int(raw.get("ageMin", 0)),
        "ageMax": int(raw.get("ageMax", 120)),
        "reviewAge": int(raw.get("reviewAge", 120)),
        "occupationMax": int(raw.get("occupationMax", 4)),
        "tabooDiseases": [str(d) for d in taboo if str(d).strip()],
    }


async def uw_prepare(s: State):
    try:
        products = await api_get("/api/products")
    except Exception as exc:  # pragma: no cover - network error path
        return {
            "uw_error": str(exc),
            "uw_state": "no_product",
            "route": "underwrite",
            "type": "underwriting_error",
            "answer": f"暂时无法读取在售产品目录：{exc}",
            "sources": [],
        }
    product = resolve_product(
        s.get("text", ""), s.get("topic", ""), s.get("history") or [], products
    )
    if product:
        return {
            "uw_products": products,
            "uw_product": product,
            "uw_state": "no_scope",
            "topic": short_name(product),
        }
    return {
        "uw_products": products,
        "uw_product": None,
        "uw_state": "no_product",
    }


async def uw_ask_product(s: State):
    card = build_product_card(s.get("uw_products") or [], s.get("uw_notice") or "")
    answer = interrupt(card)
    text = _resume_text(answer)
    if text is None or is_cancel(text):
        return _cancelled_update()
    product = select_product(text, s.get("uw_products") or [])
    if product:
        return {
            "uw_product": product,
            "uw_state": "no_scope",
            "uw_notice": "",
            "topic": short_name(product),
        }
    return {
        "uw_notice": "未识别到在售产品，请从选项中选择或直接输入产品名称。",
        "uw_state": "no_product",
    }


async def uw_scope(s: State):
    product = s.get("uw_product") or {}
    try:
        raw = await mcp_call("underwrite_scope", {"productId": product.get("id")})
        scope = _normalize_scope(raw, product)
    except Exception as exc:
        return {
            "uw_error": str(exc),
            "uw_state": "no_product",
            "route": "underwrite",
            "type": "underwriting_error",
            "answer": f"查询产品核保范围失败：{exc}",
            "sources": ["URule · MCP"],
        }
    slots = s.get("uw_slots") or empty_slots()
    notes = []
    messages = list(s.get("history") or [])
    current = s.get("text", "")
    if not messages or messages[-1] != current:
        messages.append(current)
    for message in messages[-5:]:
        parsed = parse_underwriting_text(message, scope, pending=None)
        slots = apply_parse_result(slots, parsed, scope)
        notes.extend(parsed["notes"])
    notice = " ".join(dict.fromkeys(note for note in notes if note))
    return {
        "uw_scope": scope,
        "uw_state": "need_confirm",
        "uw_slots": slots,
        "uw_notice": notice,
        "topic": short_name(product),
    }


def uw_check(s: State):
    if s.get("uw_cancelled"):
        return {"uw_state": "cancelled"}
    missing = missing_fields(s.get("uw_slots") or empty_slots(), s.get("uw_scope"))
    return {"uw_state": "ready" if not missing else "need_confirm"}


_PENDING_LABELS = {
    "age": "年龄",
    "occupationClass": "职业等级",
    "admitted": "住院史",
    "diseases": "禁忌疾病",
}


async def uw_ask_slot(s: State):
    scope = s.get("uw_scope") or {}
    slots = s.get("uw_slots") or empty_slots()
    pending = first_missing(slots, scope)
    remaining = remaining_diseases(slots, scope) if pending == "diseases" else None
    card = build_slot_card(scope, slots, s.get("uw_notice") or "")
    answer = interrupt(card)
    text = _resume_text(answer)
    if text is None or is_cancel(text):
        return _cancelled_update()
    parsed = parse_underwriting_text(
        text, scope, pending=pending, remaining=remaining
    )
    new_slots = apply_parse_result(slots, parsed, scope)
    notes = list(dict.fromkeys(note for note in parsed["notes"] if note))
    still_missing = first_missing(new_slots, scope)
    if still_missing == pending:
        if not parsed["recognized"] and not notes:
            label = _PENDING_LABELS.get(pending, pending)
            notes.append(f"未能识别{label}信息，请按提示重新输入，或输入「取消」退出核保。")
    notice = " ".join(notes)
    return {
        "uw_slots": new_slots,
        "uw_state": "need_confirm",
        "uw_notice": notice,
    }


def _normalize_record(raw):
    if not isinstance(raw, dict):
        raise ToolCallError("核保评估返回格式不正确")
    decision = str(raw.get("decision") or "").upper()
    if decision not in DECISION_LABELS:
        raise ToolCallError(f"核保结论无效: {decision or '空'}")
    if not raw.get("underwritingId"):
        raise ToolCallError("核保评估缺少结论编号")
    return {**raw, "decision": decision}


async def uw_evaluate(s: State):
    scope = s.get("uw_scope") or {}
    slots = s.get("uw_slots") or empty_slots()
    product = s.get("uw_product") or {}
    product_id = str(scope.get("productId") or product.get("id") or "")
    positives = [
        d
        for d in (scope.get("tabooDiseases") or [])
        if (slots.get("diseases") or {}).get(d) is True
    ]
    arguments = {
        "visitorId": s.get("visitor"),
        "productId": product_id,
        "age": int(slots["age"]),
        "occupationClass": int(slots["occupationClass"]),
        "admitted": bool(slots["admitted"]),
        "diseases": positives,
    }
    try:
        raw = await mcp_call("underwrite_evaluate", arguments)
        record = _normalize_record(raw)
    except Exception as exc:
        return {
            "route": "underwrite",
            "type": "underwriting_error",
            "answer": f"核保评估失败：{exc}",
            "sources": ["URule · MCP"],
            "uw_state": "result",
            "uw_error": str(exc),
        }
    try:
        detail = await api_get(f"/api/products/{product_id}")
    except Exception:
        detail = {
            "id": product_id,
            "name": scope.get("productName") or product.get("name") or "",
            "plans": [],
        }
    card = build_result_card(scope, slots, record, detail)
    decision = card["decision"]
    meta = decision_meta(decision)
    label = card["decisionLabel"] or meta["label"]
    parts = [f"核保结论：{label}（{decision}）。{card['summary']}。"]
    if meta["tone"] == "success":
        parts.append("可一键带入投保参数继续提交投保单。")
    elif meta["canApply"]:
        parts.append("提交投保单后将进入待人工核保，运营审核通过后方可支付。")
    else:
        parts.append("不可继续提交投保单。")
    notice = s.get("uw_notice") or ""
    answer = (notice + " " if notice else "") + "".join(parts)
    return {
        "route": "underwrite",
        "type": "underwriting_result",
        "answer": answer,
        "sources": ["URule · MCP"],
        "card": card,
        "uw_result": card,
        "uw_state": "result",
        "topic": short_name(product if product else {"id": product_id}),
    }


def _route_prepare(s: State):
    if s.get("uw_error"):
        return "done"
    return "scope" if s.get("uw_product") else "ask_product"


def _route_product(s: State):
    if s.get("uw_cancelled") or s.get("uw_state") == "cancelled":
        return "done"
    return "scope" if s.get("uw_product") else "ask_product"


def _route_scope(s: State):
    if s.get("uw_error"):
        return "done"
    return "check"


def _route_check(s: State):
    if s.get("uw_cancelled") or s.get("uw_state") == "cancelled":
        return "done"
    if s.get("uw_state") == "ready":
        return "evaluate"
    return "ask_slot"


def _route_slot(s: State):
    if s.get("uw_cancelled") or s.get("uw_state") == "cancelled":
        return "done"
    return "check"


def _done(s: State):
    return {}


def build_underwrite_graph():
    graph = StateGraph(State)
    graph.add_node("prepare", uw_prepare)
    graph.add_node("ask_product", uw_ask_product)
    graph.add_node("scope", uw_scope)
    graph.add_node("check", uw_check)
    graph.add_node("ask_slot", uw_ask_slot)
    graph.add_node("evaluate", uw_evaluate)
    graph.add_node("done", _done)
    graph.add_edge(START, "prepare")
    graph.add_conditional_edges(
        "prepare",
        _route_prepare,
        {"scope": "scope", "ask_product": "ask_product", "done": "done"},
    )
    graph.add_conditional_edges(
        "ask_product",
        _route_product,
        {"scope": "scope", "ask_product": "ask_product", "done": "done"},
    )
    graph.add_conditional_edges(
        "scope", _route_scope, {"check": "check", "done": "done"}
    )
    graph.add_conditional_edges(
        "check",
        _route_check,
        {"ask_slot": "ask_slot", "evaluate": "evaluate", "done": "done"},
    )
    graph.add_conditional_edges(
        "ask_slot", _route_slot, {"check": "check", "done": "done"}
    )
    graph.add_edge("evaluate", "done")
    graph.add_edge("done", END)
    return graph.compile()


# --- Policy, recommend and chitchat subgraphs -----------------------------

KIND_LABELS = {
    "HEALTH": "医疗险",
    "CRITICAL_ILLNESS": "重疾险",
    "LIFE": "定期寿险",
    "ACCIDENT": "意外险",
    "ANNUITY": "储蓄年金",
    "PENSION": "养老年金",
}

_RECOMMEND_KIND_RULES = (
    ("PENSION", r"养老|退休"),
    ("CRITICAL_ILLNESS", r"重疾|重大疾病|大病"),
    ("ACCIDENT", r"意外"),
    ("LIFE", r"定期寿|定寿|寿险"),
    ("ANNUITY", r"储蓄|理财|存钱|年金"),
    ("HEALTH", r"医疗|住院|健康"),
)


def _recommend_kind(text):
    for kind, expr in _RECOMMEND_KIND_RULES:
        if re.search(expr, text):
            return kind
    return None


async def policy(s: State):
    rows = await api_get("/api/orders", headers={"X-Visitor": s["visitor"]})
    issued = [o for o in rows if o.get("policy")]
    manual = [o for o in rows if o.get("state") == "UNDERWRITING_REVIEW"]
    issued_summary = "、".join(
        f"{o['title']}（尾号 {o['policy'][-6:]}）" for o in issued[:5]
    )
    manual_summary = "、".join(
        f"{o['title']}（投保单尾号 {str(o.get('id', ''))[-6:]}）" for o in manual[:5]
    )
    answer = (
        f"已出单 {len(issued)} 份。"
        + (issued_summary or "可以先试算并完成演示支付。")
        + f"待人工核保 {len(manual)} 笔。"
        + (manual_summary or "暂无待人工核保的投保单。")
    )
    return {
        "answer": answer,
        "policies": issued,
        "manualReviewOrders": manual,
    }


async def recommend(s: State):
    text = s["text"]
    kind = _recommend_kind(text)
    rows = await api_get("/api/products")
    if kind:
        product = next((p for p in rows if p["kind"] == kind), None)
        if not product:
            return {"answer": "这一类演示产品暂未上架。"}
        name = product["name"]
        recs = [
            {
                "id": product["id"],
                "name": name,
                "kind": product["kind"],
                "kindLabel": KIND_LABELS.get(product["kind"], product["kind"]),
            }
        ]
        return {
            "answer": (
                f"根据你的需求，建议先了解「{name}」（{KIND_LABELS.get(kind, kind)}）。"
                "可以先试算，或告诉我「帮我核保」继续核保。"
            ),
            "topic": short_name(product),
            "recommendations": recs,
        }
    recs = [
        {
            "id": p["id"],
            "name": p["name"],
            "kind": p["kind"],
            "kindLabel": KIND_LABELS.get(p["kind"], p["kind"]),
        }
        for p in rows
    ]
    listing = "、".join(
        f"{p['name']}（{KIND_LABELS.get(p['kind'], p['kind'])}）" for p in rows
    )
    return {
        "answer": "当前在售产品：" + listing + "。可以告诉我需求类别，我再为你推荐。",
        "recommendations": recs,
    }


async def chitchat(s: State):
    text = s.get("text", "")
    if is_cancel(text):
        return {
            "answer": "当前没有进行中的核保流程。可以说「帮我核保」开始核保，或直接提问保险条款。"
        }
    guard = detect_guard(text)
    if guard == "PROMPT_INJECTION":
        return {"answer": GUARD_MESSAGES["PROMPT_INJECTION"]}
    if guard == "NON_INSURANCE":
        return {"answer": GUARD_MESSAGES["NON_INSURANCE"]}
    return {
        "answer": "你好，我是小保，只回答演示保险相关问题。可以问晴湾的等待期，也可以让我帮你核保、推荐产品或查保单。"
    }


EXPERTS = {
    "knowledge": knowledge,
    "underwrite": build_underwrite_graph,
    "recommend": recommend,
    "policy": policy,
    "chitchat": chitchat,
}


def compile_graph(checkpointer):
    graph = StateGraph(State)
    graph.add_node("route", classify)
    graph.add_edge(START, "route")
    labels = ["knowledge", "underwrite", "recommend", "policy", "chitchat"]
    for label in labels:
        if label == "underwrite":
            sub = build_underwrite_graph()
        else:
            sub = StateGraph(State)
            sub.add_node("run", EXPERTS[label])
            sub.add_edge(START, "run")
            sub.add_edge("run", END)
            sub = sub.compile()
        graph.add_node(label, sub)
        graph.add_edge(label, END)
    graph.add_conditional_edges("route", lambda s: s["route"], labels)
    return graph.compile(checkpointer=checkpointer)


def _interrupt_response(result):
    card = result["__interrupt__"][0].value
    if not isinstance(card, dict):
        card = {"answer": str(card)}
    payload = dict(card)
    payload["route"] = "underwrite"
    payload.setdefault("sources", [])
    return payload


def _final_response(result):
    allowed = (
        "route",
        "type",
        "answer",
        "sources",
        "strategy",
        "cache_hit",
        "field",
        "choices",
        "card",
        "recommendations",
        "policies",
        "manualReviewOrders",
    )
    payload = {key: result[key] for key in allowed if result.get(key) is not None}
    if result.get("topic"):
        payload["topic"] = result["topic"]
    payload["route"] = result.get("route") or "chitchat"
    payload.setdefault("answer", result.get("answer", "") or "")
    payload["sources"] = list(result.get("sources") or [])
    return payload


def _response(result):
    if result.get("__interrupt__"):
        return _interrupt_response(result)
    return _final_response(result)


def _intent_hint(text):
    guard = detect_guard(text)
    if guard == "PROMPT_INJECTION":
        return "chitchat"
    if guard == "NON_INSURANCE" and OFF_DOMAIN_RE.search(text):
        if re.fullmatch(
            r"\s*(你好|您好|在吗|hi|hello)[!！。.?\s]*", text, re.I
        ):
            return None
        return "chitchat"
    return _rule_route(text)


def _looks_like_answer(text, card, values):
    field = card.get("field")
    choices = card.get("choices") or []
    if text.strip() in choices:
        return True
    if field == "product":
        return (
            select_product(text, values.get("uw_products") or []) is not None
        )
    scope = values.get("uw_scope") or {}
    slots = values.get("uw_slots") or empty_slots()
    pending = field if field in {"age", "occupationClass", "admitted", "diseases"} else None
    if pending is None:
        pending = first_missing(slots, scope)
    remaining = (
        remaining_diseases(slots, scope) if pending == "diseases" else None
    )
    parsed = parse_underwriting_text(
        text, scope, pending=pending, remaining=remaining
    )
    return bool(parsed.get("recognized"))


def _should_switch(text, card, values):
    if _looks_like_answer(text, card, values):
        return False
    return _intent_hint(text) in {"knowledge", "recommend", "policy", "chitchat"}


@asynccontextmanager
async def lifespan(application, graph=None):
    if graph is not None:
        application.state.graph = graph
        yield
        return
    if FULL or os.getenv("TT_POSTGRES") == "1":
        from langgraph.checkpoint.postgres.aio import AsyncPostgresSaver

        async with AsyncPostgresSaver.from_conn_string(os.environ["PG_DSN"]) as saver:
            await saver.setup()
            application.state.graph = compile_graph(saver)
            yield
    else:
        application.state.graph = compile_graph(InMemorySaver())
        yield


locks = [asyncio.Lock() for _ in range(64)]


class Message(BaseModel):
    visitor: UUID
    text: str = Field(min_length=1, max_length=300)


def create_app(graph=None):
    @asynccontextmanager
    async def app_lifespan(application):
        async with lifespan(application, graph):
            yield

    application = FastAPI(lifespan=app_lifespan)

    @application.post("/chat")
    async def ask(message: Message):
        identity = str(message.visitor)
        config = {"configurable": {"thread_id": identity}}
        agent_graph = application.state.graph
        async with locks[message.visitor.int % len(locks)]:
            state = await agent_graph.aget_state(config)
            text = message.text.strip()
            if state.interrupts:
                card = state.interrupts[0].value
                if not isinstance(card, dict):
                    card = {"answer": str(card)}
                if is_cancel(text):
                    result = await agent_graph.ainvoke(
                        Command(resume={"action": "cancel"}), config
                    )
                elif _should_switch(text, card, state.values):
                    await agent_graph.ainvoke(
                        Command(resume={"action": "cancel"}), config
                    )
                    result = await agent_graph.ainvoke(
                        {"visitor": identity, "text": text}, config
                    )
                else:
                    result = await agent_graph.ainvoke(
                        Command(resume=text), config
                    )
            else:
                result = await agent_graph.ainvoke(
                    {"visitor": identity, "text": text}, config
                )
            return _response(result)

    return application


app = create_app()
