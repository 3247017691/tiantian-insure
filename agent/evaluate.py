"""对固定保险用例执行检索回归，可选使用 RAGAS 逐条判分。"""

import argparse
import asyncio
import json
import math
import os
import statistics
from pathlib import Path

from search import Corpus, FULL, chat_options


async def evaluate(judge, report, concurrency):
    if judge and not FULL:
        raise SystemExit("请先配置全栈模型")
    if judge:
        from openai import AsyncOpenAI
        from ragas.llms import llm_factory
        from ragas.metrics.collections import Faithfulness, ContextRecall

        llm = llm_factory(
            os.environ["LLM_MODEL"],
            client=AsyncOpenAI(timeout=75, max_retries=1),
            **chat_options(),
        )
        faith = Faithfulness(llm=llm)
        recall = ContextRecall(llm=llm)
    corpus = Corpus()
    cases = json.loads(
        Path(__file__).with_name("cases.json").read_text(encoding="utf8")
    )
    limit = asyncio.Semaphore(concurrency)

    async def run(query, expected, reference):
        async with limit:
            # 每次判分都重新检索、生成，不使用已有 FAQ 缓存。
            result = await asyncio.to_thread(corpus.generate, query)
            docs = [c["body"] for c in result["contexts"]]
            sources = [c["source"] for c in result["contexts"]]
            row = {
                "hit1": int(any(s.startswith(expected) for s in sources[:1])),
                "hit3": int(any(s.startswith(expected) for s in sources)),
            }
            if judge:
                args = dict(user_input=query, retrieved_contexts=docs)
                f, r = await asyncio.gather(
                    faith.ascore(**args, response=result["answer"]),
                    recall.ascore(**args, reference=reference),
                )
                row.update(faithfulness=f.value, context_recall=r.value)
                if not all(math.isfinite(v) and 0 <= v <= 1 for v in row.values()):
                    raise ValueError("判分无效，不能计入均值")
            print(query, row, flush=True)
            return {
                "question": query,
                "sources": [c["source"] for c in result["contexts"]],
                "metrics": row,
            }

    rows = await asyncio.gather(*(run(*case) for case in cases))
    means = {
        k: statistics.mean(row["metrics"][k] for row in rows)
        for k in rows[0]["metrics"]
    }
    print("n =", len(rows), means, flush=True)
    if report:
        report.parent.mkdir(parents=True, exist_ok=True)
        data = {
            "backend": "hybrid" if FULL else "bm25",
            "corpus": corpus.version,
            "model": os.environ["LLM_MODEL"] if FULL else None,
            "n": len(rows),
            "mean": means,
            "cases": rows,
        }
        report.write_text(
            json.dumps(data, ensure_ascii=False, indent=2, allow_nan=False) + "\n",
            encoding="utf8",
        )


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--ragas", action="store_true")
    parser.add_argument("--report", type=Path)
    parser.add_argument("--concurrency", type=int, choices=range(1, 5), default=2)
    args = parser.parse_args()
    asyncio.run(evaluate(args.ragas, args.report, args.concurrency))
