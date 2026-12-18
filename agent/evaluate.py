import asyncio
import json
import os
import statistics
import sys
from pathlib import Path

from search import Corpus, FULL


async def evaluate(judge):
    if judge and not FULL:
        raise SystemExit("请先配置全栈模型")
    if judge:
        from openai import AsyncOpenAI
        from ragas.llms import llm_factory
        from ragas.metrics.collections import Faithfulness, ContextRecall

        llm = llm_factory(os.environ["LLM_MODEL"], client=AsyncOpenAI())
        faith = Faithfulness(llm=llm)
        recall = ContextRecall(llm=llm)
    corpus = Corpus()
    cases = json.loads(
        Path(__file__).with_name("cases.json").read_text(encoding="utf8")
    )
    rows = []
    for query, expected, reference in cases:
        result = await asyncio.to_thread(corpus.answer, query)
        docs = [c["body"] for c in result["contexts"]]
        row = {
            "hit1": int(any(d.startswith(expected) for d in docs[:1])),
            "hit3": int(any(d.startswith(expected) for d in docs)),
        }
        if judge:
            args = dict(user_input=query, retrieved_contexts=docs)
            row["faithfulness"] = (
                await faith.ascore(**args, response=result["answer"])
            ).value
            row["context_recall"] = (
                await recall.ascore(**args, reference=reference)
            ).value
        print(query, row)
        rows.append(row)
    print("n =", len(rows), {k: statistics.mean(r[k] for r in rows) for k in rows[0]})


if __name__ == "__main__":
    asyncio.run(evaluate("--ragas" in sys.argv))
