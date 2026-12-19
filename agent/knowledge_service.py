"""独立的 A2A 知识服务。"""

import asyncio
import json

from a2a.server.agent_execution import AgentExecutor
from a2a.server.apps import A2AStarletteApplication
from a2a.server.request_handlers import DefaultRequestHandler
from a2a.server.tasks import InMemoryTaskStore
from a2a.types import AgentCapabilities, AgentCard, AgentSkill
from a2a.utils import new_agent_text_message
from search import Corpus, StrategySelector

corpus = Corpus()


class Knowledge(AgentExecutor):
    def __init__(self, corpus_service=None, corpus=None):
        self._corpus = corpus_service if corpus_service is not None else corpus

    async def execute(self, context, event_queue):
        text = context.get_user_input()
        if not 0 < len(text) <= 650:
            raise ValueError("问题长度超出范围")
        service = self._corpus if self._corpus is not None else corpus
        result = await asyncio.to_thread(service.answer, text)
        await event_queue.enqueue_event(
            new_agent_text_message(json.dumps(result, ensure_ascii=False))
        )

    async def cancel(self, context, event_queue):
        raise NotImplementedError("同步查询不支持撤销")


card = AgentCard(
    name="天天有保知识库",
    description="检索虚构产品资料",
    version="1.0.0",
    url="http://127.0.0.1:8182/",
    capabilities=AgentCapabilities(),
    default_input_modes=["text"],
    default_output_modes=["text"],
    skills=[
        AgentSkill(
            id="knowledge",
            name="演示条款检索",
            description="检索并返回引用",
            tags=["insurance"],
        )
    ],
)
handler = DefaultRequestHandler(
    agent_executor=Knowledge(), task_store=InMemoryTaskStore()
)
app = A2AStarletteApplication(agent_card=card, http_handler=handler).build()
