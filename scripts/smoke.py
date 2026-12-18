"""对运行中的三个服务发出真实请求，仅使用虚构访客。"""

import sys
import os
import time
from uuid import uuid4
import httpx


def verify_services(visitor):
    import psycopg
    from redis import Redis

    server = os.getenv("NACOS_ADDR", "127.0.0.1:18848")
    for service_name, port in (
        ("tiantian-gateway", 8180),
        ("tiantian-insurance", 8183),
        ("tiantian-rule", 8184),
    ):
        r = httpx.get(
            f"http://{server}/nacos/v1/ns/instance/list",
            params={"serviceName": service_name},
            trust_env=False,
            timeout=10,
        )
        hosts = r.raise_for_status().json()["hosts"]
        assert any(h["healthy"] and h["port"] == port for h in hosts), (
            f"{service_name} 实例不健康: {hosts}"
        )
    with psycopg.connect(os.environ["PG_DSN"]) as db:
        count = db.execute(
            "SELECT COUNT(*) FROM checkpoints WHERE thread_id=%s", (visitor,)
        ).fetchone()[0]
        assert count > 0
    cache = Redis(host="127.0.0.1", port=26379, password=os.environ["STACK_PASSWORD"])
    prefix = "hybrid-" + os.environ["LLM_MODEL"] if "--full" in sys.argv else "bm25"
    assert next(cache.scan_iter(match="tti:faq:" + prefix + ":*"), None) is not None
    print(
        f"Nacos 三服务实例健康，已找到 {count} 个会话检查点和当前检索模式的问答缓存"
    )


def check():
    user = {"X-Visitor": str(uuid4())}
    order = {"product": "harbor", "age": 28, "amount": 300000}
    key = {"Idempotency-Key": str(uuid4())}
    with httpx.Client(
        base_url="http://127.0.0.1:8180/api/",
        headers=user,
        timeout=300,
        trust_env=False,
    ) as api:

        def chat(text):
            return api.post("chat", json={"text": text}).raise_for_status().json()

        assert api.post("quote", json=order).raise_for_status().json()["premium"] == 360
        assert api.post("quote", json=dict(order, age=61)).status_code == 400
        assert (
            api.post("quote", json=dict(order, product="tide", amount=10000)).json()[
                "maturity"
            ]
            > 50000
        )
        before = {
            r["day_key"]: r["pv"] for r in api.get("metrics").raise_for_status().json()
        }
        event = {"id": str(uuid4()), "member": True, "page": "home"}
        for _ in range(2):
            api.post("events", json=event).raise_for_status()
        created = api.post("orders", json=order, headers=key).raise_for_status().json()
        assert api.post("orders", json=order, headers=key).json()["id"] == created["id"]
        assert (
            api.post("orders", json=dict(order, age=35), headers=key).status_code == 409
        )
        for _ in range(60):
            if api.get("orders").json()[0]["state"] == "PENDING":
                break
            time.sleep(1)
        else:
            raise AssertionError("异步受理超时")
        pay = "orders/" + created["id"]
        if api.get("mode").json()["sandbox"]:
            assert api.post(pay + "/simulate").status_code == 403
            assert (
                api.post(pay + "/sandbox")
                .json()["url"]
                .startswith("https://openapi-sandbox.dl.alipaydev.com/")
            )
            print("沙箱支付链接已签名，请另行验证买家操作和回调")
        else:
            policy = api.post(pay + "/simulate").raise_for_status().json()["policy"]
            assert policy and api.post(pay + "/simulate").json()["policy"] == policy
            assert policy[-6:] in chat("我的保单")["answer"]
        assert not api.get("orders", headers={"X-Visitor": str(uuid4())}).json()
        assert chat("推荐医疗险")["route"] == "recommend"
        answer = chat("它的等待期多久")
        assert answer["route"] == "knowledge" and answer["sources"]
        if "--full" in sys.argv:
            assert "30" in answer["answer"] or "三十" in answer["answer"], (
                "等待期未命中"
            )
            assert any(source.startswith("guide.md#2.") for source in answer["sources"])
        assert chat("今天天气如何")["route"] == "chat"
        for age, label in [("28", "通过"), ("56", "人工")]:
            assert chat("核保")["field"] == "age"
            assert chat("17")["field"] == "age"
            assert chat(age)["field"] == "admitted"
            assert label in chat("否")["answer"]
        assert chat("核保")["field"] == "age"
        assert chat("取消")["route"] == "chat"
        if "--full" in sys.argv:
            assert chat("我刚才没看懂，可以解释一下吗")["route"] in {
                "chat",
                "knowledge",
            }
        for _ in range(90):
            if any(
                row["pv"] > before.get(row["day_key"], 0)
                and row["uv"] > 0
                and row["dau"] > 0
                for row in api.get("metrics").json()
            ):
                break
            time.sleep(1)
        else:
            raise AssertionError("日汇总无数据")
    if os.getenv("SPRING_PROFILES_ACTIVE") == "full":
        verify_services(user["X-Visitor"])
    print("联调检查完成")


if __name__ == "__main__":
    check()
