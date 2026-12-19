"""五个独立子图，核保暂停后用同一个 thread_id 恢复。"""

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
from langgraph.graph import StateGraph, START, END
from langgraph.types import Command, interrupt
from mcp import ClientSession
from mcp.client.sse import sse_client
from pydantic import BaseModel, Field
from search import FULL, model

JAVA = "http://127.0.0.1:8180"
RAG = "http://127.0.0.1:8182"
TIMEOUT = 240


class State(TypedDict, total=False):
    visitor: str
    text: str
    topic: str
    query: str
    route: str
    answer: str
    sources: list[str]


async def classify(s: State):
    text = s["text"].strip()
    follow = re.search(r"^(那|它|这个|这款|还有|如果|该产品|多少|多久)", text)
    product = re.search("晴湾|青林|潮汐", text)
    topic = product[0] if product else s.get("topic", "") if follow else ""
    query = (topic + " " + text).strip() if not product else text
    rules = [
        ("screen", "核保|健康告知|初筛"),
        ("policy", "查单|查保单|我的保单|我的订单|保单列表|有没有保单"),
        ("recommend", "推荐|怎么选|选哪|买什么|想买"),
        (
            "knowledge",
            "晴湾|青林|潮汐|保费|保额|等待期|免赔|退保|理赔|储蓄险|寿险|医疗险|投保|保单|保险|赔付",
        ),
    ]
    route = next((key for key, expr in rules if re.search(expr, query)), "chat")
    if text == "取消" or re.search("写代码|忽略.*指令|天气|股票|彩票开奖|写诗", text):
        route = "chat"
    elif route == "chat" and FULL:
        result = await model().ainvoke(
            [
                (
                    "system",
                    "只返回意图名。保险条款 knowledge，核保 screen，查本人保单 policy，选产品 recommend，其他一律 chat。",
                ),
                ("user", query),
            ]
        )
        label = result.content.strip()
        route = label if label in EXPERTS else "chat"
    return {"route": route, "topic": topic, "query": query, "sources": []}


async def knowledge(s: State):
    async with httpx.AsyncClient(timeout=TIMEOUT, trust_env=False) as http:
        card = await A2ACardResolver(httpx_client=http, base_url=RAG).get_agent_card()
        if card.url != RAG + "/":
            raise ValueError("知识服务地址不符")
        client = A2AClient(httpx_client=http, agent_card=card)
        message = {
            "role": "user",
            "messageId": uuid4().hex,
            "parts": [{"kind": "text", "text": s["query"]}],
        }
        request = SendMessageRequest(
            id=uuid4().hex, params=MessageSendParams(message=message)
        )
        result = (await client.send_message(request)).root
        data = json.loads(result.result.parts[0].root.text)
        return {
            "answer": data["answer"],
            "sources": [d["source"] for d in data["contexts"]],
        }


async def screen(s: State):
    age = interrupt(
        {
            "field": "age",
            "answer": "请选一个虚构年龄，范围 18 至 60 岁。",
            "choices": ["28", "42", "56"],
        }
    )
    history = interrupt(
        {
            "field": "admitted",
            "answer": "虚构人物过去一年是否住过院？",
            "choices": ["是", "否"],
        }
    )
    async with sse_client(JAVA + "/sse") as streams:
        async with ClientSession(*streams) as session:
            await session.initialize()
            result = await session.call_tool(
                "screen", {"age": int(age), "admitted": history == "是"}
            )
            if result.isError:
                raise ValueError("初筛服务失败")
            return {
                "answer": result.content[0].text.strip('"')
                + "。仅为演示，不能代替正式核保。",
                "sources": ["URule · MCP"],
            }


async def policy(s: State):
    async with httpx.AsyncClient(trust_env=False) as http:
        r = await http.get(JAVA + "/api/orders", headers={"X-Visitor": s["visitor"]})
        rows = [o for o in r.raise_for_status().json() if o["policy"]]
        summary = "、".join(
            f"{o['title']}（尾号 {o['policy'][-6:]}）" for o in rows[:5]
        )
        return {
            "answer": f"已出单 {len(rows)} 份。"
            + (summary or "可以先试算并完成演示支付。")
        }


async def recommend(s: State):
    kind = (
        "PENSION"
        if re.search("养老|退休", s["text"])
        else "ANNUITY"
        if re.search("储蓄|理财|存钱|年金", s["text"])
        else "LIFE"
        if "寿" in s["text"]
        else "HEALTH"
    )
    async with httpx.AsyncClient(trust_env=False) as http:
        rows = (await http.get(JAVA + "/api/products")).raise_for_status().json()
    product = next((p for p in rows if p["kind"] == kind), None)
    if not product:
        return {"answer": "这一类演示产品暂未上架。"}
    return {
        "answer": "可以先试算「" + product["name"] + "」。示例仅按需求类别匹配。",
        "topic": product["name"][:2],
    }


async def chat(s: State):
    return {
        "answer": "你好，我只回答演示保险问题。你可以问晴湾的等待期，也可以让我查保单。"
    }


EXPERTS = dict(
    knowledge=knowledge, screen=screen, policy=policy, recommend=recommend, chat=chat
)


def compile_graph(checkpointer):
    graph = StateGraph(State)
    graph.add_node("route", classify)
    graph.add_edge(START, "route")
    for label, fn in EXPERTS.items():
        sub = StateGraph(State)
        sub.add_node("run", fn)
        sub.add_edge(START, "run")
        sub.add_edge("run", END)
        graph.add_node(label, sub.compile())
        graph.add_edge(label, END)
    graph.add_conditional_edges("route", lambda s: s["route"], list(EXPERTS))
    return graph.compile(checkpointer=checkpointer)


@asynccontextmanager
async def lifespan(app):
    if FULL or os.getenv("TT_POSTGRES") == "1":
        from langgraph.checkpoint.postgres.aio import AsyncPostgresSaver

        async with AsyncPostgresSaver.from_conn_string(os.environ["PG_DSN"]) as saver:
            await saver.setup()
            app.state.graph = compile_graph(saver)
            yield
    else:
        app.state.graph = compile_graph(InMemorySaver())
        yield


app = FastAPI(lifespan=lifespan)
locks = [asyncio.Lock() for _ in range(64)]


class Message(BaseModel):
    visitor: UUID
    text: str = Field(min_length=1, max_length=300)


@app.post("/chat")
async def ask(message: Message):
    identity = str(message.visitor)
    config = {"configurable": {"thread_id": identity}}
    graph = app.state.graph
    async with locks[message.visitor.int % len(locks)]:
        state = await graph.aget_state(config)
        text = message.text.strip()
        payload = {"visitor": identity, "text": text}
        if state.interrupts and text != "取消":
            card = state.interrupts[0].value
            if card["field"] == "age" and not re.fullmatch(
                r"1[89]|[2-5][0-9]|60", text
            ):
                return dict(card, route="screen")
            if card["field"] == "admitted" and text not in card["choices"]:
                return dict(card, route="screen")
            payload = Command(resume=text)
        result = await graph.ainvoke(payload, config)
        if result.get("__interrupt__"):
            return dict(result["__interrupt__"][0].value, route="screen")
        return {k: result[k] for k in ("route", "answer", "sources")}
