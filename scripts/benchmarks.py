"""可复现的本机性能基准脚本。

默认在本地无 Docker 栈（H2 内存库 + 本地调度器 + 进程内 FAQ 缓存）上运行，
可通过 ``--middleware`` 指定中间件环境（MySQL + RabbitMQ + Redis + Nacos + XXL-JOB，
本地 BM25），或 ``--full`` 指定七容器全栈环境。脚本自动启动未运行的
``scripts/start.py``（可用 ``--no-start`` 复用已启动的栈），并把三组对比数据写入
``site/data/benchmarks.json``（供工作台报告视图读取）和 ``docs/benchmarks.md``
（仓库固化报告）；``--merge-inputs`` 可合并本地与中间件/全栈报告。所有数据均为
本机单机实测，非生产压测。
"""

from __future__ import annotations

import argparse
import fnmatch
import json
import math
import os
import platform
import shutil
import subprocess
import sys
import tempfile
import time
import uuid
import zipfile
from datetime import datetime, timezone
from pathlib import Path

import httpx

ROOT = Path(__file__).resolve().parents[1]
RUNTIME = ROOT / ".runtime"

GROUP_ORDER = "投保受理（同步入库 vs 异步受理）"
GROUP_AGGREGATE = "聚合查询（明细实时聚合 vs 日汇总表预统计）"
GROUP_FAQ = "FAQ 缓存（未命中 vs 命中）"

FAQ_QUESTIONS = [
    "晴湾住院医疗险基础版的等待期是多少天？",
    "峰岚重大疾病保险的等待期是多少天？",
    "微风意外伤害保险基础版的免赔额是多少元？",
    "对比晴湾住院医疗险和峰岚重大疾病保险的等待期，哪个更长？",
    "保险理赔的一般流程是什么？",
]
ORDER_PAYLOAD = {
    "product": "harbor",
    "planId": "harbor-basic",
    "age": 28,
    "amount": 300000,
}
CLASS_PATH_SEP = os.pathsep


def _round(value, digits=3):
    number = round(float(value), digits)
    return 0.0 if number == 0 else number


def percentile(sorted_values, p):
    """Linear-interpolation percentile over an already sorted list."""
    if not sorted_values:
        return None
    if len(sorted_values) == 1:
        return float(sorted_values[0])
    rank = (len(sorted_values) - 1) * p
    lower = math.floor(rank)
    upper = math.ceil(rank)
    if lower == upper:
        return float(sorted_values[lower])
    weight = rank - lower
    return float(sorted_values[lower] * (1 - weight) + sorted_values[upper] * weight)


def summarize(samples):
    values = [max(0.0, float(value)) for value in samples]
    if not values:
        raise ValueError("至少需要一个样本")
    ordered = sorted(values)
    return {
        "count": len(values),
        "avg": _round(sum(values) / len(values)),
        "p50": _round(percentile(ordered, 0.50)),
        "p95": _round(percentile(ordered, 0.95)),
        "min": _round(ordered[0]),
        "max": _round(ordered[-1]),
        "samples": [_round(value) for value in values],
    }


def _java_version():
    try:
        java = shutil.which("java") or "java"
        completed = subprocess.run(
            [java, "-version"],
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=10,
        )
        text = (completed.stderr or completed.stdout or "").strip().splitlines()
        if text:
            first = text[0]
            if 'version "' in first:
                return first.split('version "', 1)[1].split('"', 1)[0]
            return first.strip()
    except Exception:
        pass
    return "unknown"


MODES = ("local", "middleware", "full")


def uses_middleware(mode):
    return mode in {"middleware", "full"}


def environment_info(mode):
    import psutil

    if mode not in MODES:
        raise ValueError(f"未知基准运行模式: {mode}")
    memory_gb = _round(psutil.virtual_memory().total / (1024**3), 1)
    mode_labels = {
        "local": "本地 H2 内存库 + 本地调度器 + 进程内缓存",
        "middleware": "中间件 MySQL + RabbitMQ + Redis + Nacos + XXL-JOB + 本地 BM25",
        "full": "全栈 MySQL + RabbitMQ + Redis + Nacos + XXL-JOB + Milvus/BGE/模型",
    }
    return {
        "mode": mode,
        "mode_label": mode_labels[mode],
        "uses_middleware": uses_middleware(mode),
        "date": datetime.now().strftime("%Y-%m-%d"),
        "os": platform.platform(),
        "machine": platform.machine(),
        "python": platform.python_version(),
        "java": _java_version(),
        "cpu_count": os.cpu_count() or 0,
        "memory_gb": memory_gb,
        "order_backend": (
            "MySQL 8.4.8 + RabbitMQ (tiantian.apply)"
            if uses_middleware(mode)
            else "H2 in-memory + LocalOrderDispatcher (JVM 调度器)"
        ),
        "faq_cache_backend": (
            "Redis (tti:faq:*)" if uses_middleware(mode) else "MemoryCache (知识服务进程内)"
        ),
        "single_machine": True,
    }


_MAVEN_REPO_CACHE = None


def _maven_local_repo():
    global _MAVEN_REPO_CACHE
    if _MAVEN_REPO_CACHE is not None:
        return _MAVEN_REPO_CACHE
    candidates = []
    mvn = shutil.which("mvn") or shutil.which("mvn.cmd")
    if mvn:
        try:
            completed = subprocess.run(
                [
                    mvn,
                    "-q",
                    "help:evaluate",
                    "-Dexpression=settings.localRepository",
                    "-DforceStdout",
                ],
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
                timeout=60,
            )
            if completed.returncode == 0:
                lines = [
                    line.strip()
                    for line in completed.stdout.splitlines()
                    if line.strip() and "INFO" not in line and not line.strip().startswith("[")
                ]
                if lines:
                    candidates.append(Path(lines[-1]))
        except Exception:
            pass
    candidates.append(Path.home() / ".m2" / "repository")
    for candidate in candidates:
        if candidate.is_dir():
            _MAVEN_REPO_CACHE = candidate
            return candidate
    _MAVEN_REPO_CACHE = candidates[-1]
    return _MAVEN_REPO_CACHE


def _dependency_jar(kind, extract_dir):
    env_name = {"h2": "H2_JAR", "mysql": "MYSQL_JDBC_JAR"}[kind]
    explicit = os.environ.get(env_name)
    if explicit and Path(explicit).is_file():
        return Path(explicit)
    fat_jar = ROOT / "platform" / "insurance" / "target" / "insurance.jar"
    if fat_jar.is_file():
        pattern = "h2-*.jar" if kind == "h2" else "mysql-connector*.jar"
        with zipfile.ZipFile(fat_jar) as archive:
            for name in archive.namelist():
                if name.startswith("BOOT-INF/lib/") and fnmatch.fnmatch(
                    Path(name).name, pattern
                ):
                    target = Path(extract_dir) / Path(name).name
                    target.write_bytes(archive.read(name))
                    return target
    repository = _maven_local_repo()
    if kind == "h2":
        candidates = sorted(
            (repository / "com" / "h2database" / "h2").glob("*/h2-*.jar")
        )
    else:
        candidates = [
            path
            for path in sorted(
                (repository / "com" / "mysql" / "mysql-connector-j").glob(
                    "*/mysql-connector-j-*.jar"
                )
            )
            if not path.name.endswith("-sources.jar")
        ] + sorted(
            (repository / "mysql" / "mysql-connector-java").glob(
                "*/mysql-connector-java-*.jar"
            )
        )
    if candidates:
        return candidates[-1]
    raise RuntimeError(
        f"找不到 {kind} JDBC 驱动：请先构建 platform/insurance/target/insurance.jar"
        f"（mvn -B -f platform/pom.xml -DskipTests package）或设置 {env_name}"
    )


def run_aggregate_helper(dataset, iterations, warmup, mode, timeout=300):
    """编译并运行 scripts/BenchmarkSql.java，返回其 JSON 结果。"""
    javac = shutil.which("javac")
    java = shutil.which("java")
    if not javac or not java:
        raise RuntimeError("聚合基准需要本机 JDK（javac/java）")
    with tempfile.TemporaryDirectory(prefix="tti-benchmark-") as tmp:
        tmp_path = Path(tmp)
        kind = "mysql" if uses_middleware(mode) else "h2"
        jar = _dependency_jar(kind, tmp_path)
        classes = tmp_path / "classes"
        classes.mkdir()
        source = ROOT / "scripts" / "BenchmarkSql.java"
        compile_cmd = [
            javac,
            "-encoding",
            "UTF-8",
            "-cp",
            str(jar),
            "-d",
            str(classes),
            str(source),
        ]
        compiled = subprocess.run(
            compile_cmd,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=120,
        )
        if compiled.returncode != 0:
            raise RuntimeError("编译 BenchmarkSql.java 失败: " + compiled.stderr.strip())
        if uses_middleware(mode):
            password = os.environ.get("STACK_PASSWORD")
            if not password:
                password_file = RUNTIME / "STACK_PASSWORD"
                if password_file.is_file():
                    password = password_file.read_text(encoding="utf8").strip()
            if not password:
                raise RuntimeError(
                    "中间件/全栈模式查询 MySQL 需要 STACK_PASSWORD 或 .runtime/STACK_PASSWORD"
                )
            jdbc_url = (
                "jdbc:mysql://127.0.0.1:23306/tiantian"
                "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai"
            )
            user = "tiantian"
            schema_args = []
        else:
            password = ""
            jdbc_url = (
                "jdbc:h2:mem:tti_benchmark;MODE=MySQL;"
                "DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;QUERY_CACHE_SIZE=0"
            )
            user = "sa"
            schema_args = [
                "--schema",
                str(ROOT / "platform" / "insurance" / "src" / "main" / "resources" / "schema.sql"),
            ]
        run_cmd = [
            java,
            "-cp",
            f"{classes}{CLASS_PATH_SEP}{jar}",
            "BenchmarkSql",
            "--url",
            jdbc_url,
            "--user",
            user,
            "--password",
            password,
            "--rows",
            str(dataset),
            "--iterations",
            str(iterations),
            "--warmup",
            str(warmup),
            *schema_args,
        ]
        completed = subprocess.run(
            run_cmd,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=timeout,
        )
        if completed.returncode != 0:
            raise RuntimeError(
                "聚合基准执行失败:\n"
                + (completed.stderr or completed.stdout or "").strip()[-2000:]
            )
        lines = [line.strip() for line in completed.stdout.splitlines() if line.strip()]
        if not lines:
            raise RuntimeError("聚合基准未输出结果")
        try:
            return json.loads(lines[-1])
        except json.JSONDecodeError as exc:
            raise RuntimeError("聚合基准输出不是合法 JSON: " + lines[-1][:500]) from exc


def benchmark_order_sync(base_url, iterations, warmup, mode):
    """Measure the opt-in sync accept baseline (APP_SYNC_ACCEPT=true): POST returns PENDING directly."""
    middleware = uses_middleware(mode)
    timeout = httpx.Timeout(90.0 if middleware else 30.0, connect=10.0)
    samples = []
    with httpx.Client(trust_env=False, timeout=timeout) as client:
        for index in range(iterations + warmup):
            visitor = str(uuid.uuid4())
            key = str(uuid.uuid4())
            headers = {"X-Visitor": visitor, "Idempotency-Key": key}
            start = time.perf_counter()
            response = client.post(
                f"{base_url}/api/orders", headers=headers, json=ORDER_PAYLOAD
            )
            elapsed = (time.perf_counter() - start) * 1000.0
            if response.status_code != 202:
                raise RuntimeError(
                    f"同步受理基线失败: HTTP {response.status_code} {response.text[:300]}"
                )
            order = response.json()
            state = order.get("state")
            if state != "PENDING":
                raise RuntimeError(
                    "同步受理基线要求 POST /api/orders 直接返回 PENDING"
                    f"（当前 {state}）；请确认启动保险服务时设置 APP_SYNC_ACCEPT=true"
                )
            if index >= warmup:
                samples.append(elapsed)
    return summarize(samples)


def benchmark_order(base_url, iterations, warmup, mode, sync_accept_ms=None):
    middleware = uses_middleware(mode)
    mode_label = {"local": "本地模式", "middleware": "中间件模式", "full": "全栈模式"}[mode]
    case_label = (
        f"{mode_label} · n={iterations} · MySQL + RabbitMQ 异步受理 + 同步受理基线 · 本机回环"
        if middleware
        else f"{mode_label} · n={iterations} · 本地 H2 + JVM 调度器 + 同步受理基线 · 本机回环"
    )
    polling_ms = 2
    timeout = httpx.Timeout(90.0 if middleware else 30.0, connect=10.0)
    submit_samples = []
    total_samples = []
    increment_samples = []
    with httpx.Client(trust_env=False, timeout=timeout) as client:
        for index in range(iterations + warmup):
            visitor = str(uuid.uuid4())
            key = str(uuid.uuid4())
            headers = {"X-Visitor": visitor, "Idempotency-Key": key}
            start = time.perf_counter()
            response = client.post(
                f"{base_url}/api/orders", headers=headers, json=ORDER_PAYLOAD
            )
            if response.status_code != 202:
                raise RuntimeError(
                    f"下单基准失败: HTTP {response.status_code} {response.text[:300]}"
                )
            submitted = time.perf_counter()
            order = response.json()
            order_id = order.get("id")
            if not order_id:
                raise RuntimeError("下单响应缺少 id")
            state = order.get("state")
            deadline = time.perf_counter() + (30 if middleware else 10)
            while state != "PENDING":
                if time.perf_counter() > deadline:
                    raise RuntimeError(f"等待投保单 {order_id} 进入 PENDING 超时（当前 {state}）")
                time.sleep(polling_ms / 1000.0)
                listing = client.get(
                    f"{base_url}/api/orders", headers={"X-Visitor": visitor}
                )
                if listing.status_code != 200:
                    raise RuntimeError(
                        f"轮询投保单失败: HTTP {listing.status_code} {listing.text[:300]}"
                    )
                matched = next(
                    (row for row in listing.json() if row.get("id") == order_id), None
                )
                if matched is None:
                    raise RuntimeError(f"轮询未找到投保单 {order_id}")
                state = matched.get("state")
                if state in {"CLOSED", "ISSUED", "UNDERWRITING_REVIEW"}:
                    raise RuntimeError(f"投保单 {order_id} 未进入 PENDING 而变为 {state}")
            accepted = time.perf_counter()
            if index >= warmup:
                submit_samples.append((submitted - start) * 1000.0)
                total_samples.append((accepted - start) * 1000.0)
                increment_samples.append(max(0.0, (accepted - submitted) * 1000.0))
    submit = summarize(submit_samples)
    total = summarize(total_samples)
    increment = summarize(increment_samples)
    details = {
        "mode": mode,
        "group": GROUP_ORDER,
        "iterations": iterations,
        "warmup": warmup,
        "poll_interval_ms": polling_ms,
        "queue_backend": (
            "RabbitMQ (tiantian.apply)" if middleware else "LocalOrderDispatcher (JVM 调度器)"
        ),
        "submit_ms": submit,
        "accept_total_ms": total,
        "accept_increment_ms": increment,
        "sync_accept_ms": sync_accept_ms,
    }
    rows = []
    order_items = []
    if sync_accept_ms is not None:
        order_items.append(
            (
                "同步受理基线（POST 直接返回 PENDING，APP_SYNC_ACCEPT=true）",
                sync_accept_ms,
                "同步基线：保险服务开启 app.sync-accept 时，POST /api/orders 内直接执行 accept 将 QUEUED→PENDING，"
                "不经过队列/调度器；仍包含 HTTP 回环、幂等锁、四步试算、锁价快照写库与状态条件更新",
            )
        )
    order_items.extend(
        [
            (
                "同步入库（POST /api/orders 仅写库返回 QUEUED）",
                submit,
                "异步默认路径下的 POST /api/orders 耗时：完成幂等锁、试算与锁价快照写库并返回 QUEUED；含 HTTP 回环",
            ),
            (
                "异步受理（提交→PENDING，含队列/调度器消费）",
                total,
                "异步默认路径：提交→PENDING 全流程；"
                + ("经 RabbitMQ tiantian.apply 队列消费" if middleware else "经 LocalOrderDispatcher JVM 调度器"),
            ),
            (
                "异步受理增量（提交响应→PENDING）",
                increment,
                f"异步提交响应到 PENDING 的差值，轮询间隔 {polling_ms} ms，含轮询开销",
            ),
        ]
    )
    for name, stats, note in order_items:
        for metric in ("P50", "P95"):
            rows.append(
                {
                    "mode": mode,
                    "group": GROUP_ORDER,
                    "name": name,
                    "case": case_label,
                    "metric": metric,
                    "value": stats[metric.lower()],
                    "unit": "ms",
                    "note": note,
                }
            )
    return details, rows


def benchmark_aggregate(dataset, iterations, warmup, mode):
    raw = run_aggregate_helper(dataset, iterations, warmup, mode)
    if not isinstance(raw, dict) or "samples" not in raw or "dataset" not in raw:
        raise RuntimeError("聚合基准 JSON 结构不完整")
    samples = raw["samples"]
    expected = ("detail_day_ms", "daily_day_ms", "detail_week_ms", "daily_week_ms")
    for key in expected:
        if key not in samples or not isinstance(samples[key], list):
            raise RuntimeError(f"聚合基准缺少样本 {key}")
    stats = {key: summarize(samples[key]) for key in expected}
    engine = str(raw.get("engine") or ("MySQL" if uses_middleware(mode) else "H2"))
    dataset_info = raw["dataset"]
    details = {
        "mode": mode,
        "group": GROUP_AGGREGATE,
        "engine": engine,
        "dataset": dataset_info,
        "iterations": iterations,
        "warmup": warmup,
        "detail_day_ms": stats["detail_day_ms"],
        "daily_day_ms": stats["daily_day_ms"],
        "detail_week_ms": stats["detail_week_ms"],
        "daily_week_ms": stats["daily_week_ms"],
    }
    mode_label = {"local": "本地模式", "middleware": "中间件模式", "full": "全栈模式"}[mode]
    case_label = (
        f"{mode_label} · n={iterations} · {dataset_info['rows']} 条明细 / "
        f"{dataset_info['days']} 天 · {engine}"
    )
    rows = []
    for name, key, note in (
        (
            "明细实时聚合（visit 单日 PV/UV/DAU）",
            "detail_day_ms",
            "扫描 visit 明细表 COUNT(*) 与 COUNT(DISTINCT visitor/member_id)",
        ),
        (
            "日汇总表查询（daily 单日）",
            "daily_day_ms",
            "预统计日汇总表单日点查",
        ),
        (
            "明细实时聚合（visit 近 7 日分组）",
            "detail_week_ms",
            "visit 明细近 7 日 GROUP BY 实时聚合",
        ),
        (
            "日汇总表查询（daily 近 7 日看板）",
            "daily_week_ms",
            "与 GET /api/metrics 相同的日汇总看板查询",
        ),
    ):
        for metric in ("P50", "P95"):
            rows.append(
                {
                    "mode": mode,
                    "group": GROUP_AGGREGATE,
                    "name": name,
                    "case": case_label,
                    "metric": metric,
                    "value": stats[key][metric.lower()],
                    "unit": "ms",
                    "note": note,
                }
            )
    return details, rows


def _clear_redis_faq_cache():
    password = os.environ.get("STACK_PASSWORD")
    if not password:
        password_file = RUNTIME / "STACK_PASSWORD"
        if password_file.is_file():
            password = password_file.read_text(encoding="utf8").strip()
    if not password:
        raise RuntimeError(
            "中间件/全栈模式清除 Redis 缓存需要 STACK_PASSWORD 或 .runtime/STACK_PASSWORD"
        )
    try:
        import redis as redis_lib
    except ImportError as exc:
        raise RuntimeError("中间件/全栈模式需要 redis Python 包（agent/requirements.txt）") from exc
    client = redis_lib.Redis(
        host="127.0.0.1", port=26379, password=password, socket_connect_timeout=5
    )
    client.ping()
    keys = list(client.scan_iter(match="tti:faq:*"))
    if keys:
        client.delete(*keys)
    return len(keys)


def benchmark_faq(base_url, questions, hit_repeats, mode):
    middleware = uses_middleware(mode)
    cleared = 0
    if middleware:
        cleared = _clear_redis_faq_cache()
    miss_samples = []
    hit_samples = []
    per_question = []
    timeout = httpx.Timeout(300.0 if middleware else 60.0, connect=10.0)
    with httpx.Client(trust_env=False, timeout=timeout) as client:
        for question in questions:
            visitor = str(uuid.uuid4())
            headers = {"X-Visitor": visitor}
            start = time.perf_counter()
            response = client.post(
                f"{base_url}/api/chat", headers=headers, json={"text": question}
            )
            miss_ms = (time.perf_counter() - start) * 1000.0
            if response.status_code != 200:
                raise RuntimeError(
                    f"FAQ 未命中请求失败: HTTP {response.status_code} {response.text[:300]}"
                )
            payload = response.json()
            if payload.get("route") != "knowledge" or not payload.get("sources"):
                raise RuntimeError(
                    f"FAQ 基准问题未走知识路由: {question} -> {payload.get('route')}"
                )
            if payload.get("strategy") is None:
                raise RuntimeError(f"FAQ 响应缺少 strategy 字段: {question}")
            if payload.get("cache_hit") is not False:
                raise RuntimeError(
                    "FAQ 缓存未命中校验失败：首次请求 cache_hit 并非 false（缓存可能已预热）。"
                    "本地模式请先重启本地栈或使用脚本自动启动的全新本地栈；完整模式会先清理 Redis。"
                    f" 问题：{question}"
                )
            miss_answer = payload.get("answer")
            miss_sources = payload.get("sources")
            miss_samples.append(miss_ms)
            hits = []
            for _ in range(hit_repeats):
                start = time.perf_counter()
                again = client.post(
                    f"{base_url}/api/chat", headers=headers, json={"text": question}
                )
                hit_ms = (time.perf_counter() - start) * 1000.0
                if again.status_code != 200:
                    raise RuntimeError(
                        f"FAQ 缓存命中请求失败: HTTP {again.status_code} {again.text[:300]}"
                    )
                hit_payload = again.json()
                if hit_payload.get("route") != "knowledge" or not hit_payload.get("sources"):
                    raise RuntimeError(f"FAQ 命中请求未走知识路由: {question}")
                if hit_payload.get("cache_hit") is not True:
                    raise RuntimeError(
                        f"FAQ 缓存命中校验失败：重复请求 cache_hit 并非 true。问题：{question}"
                    )
                if (
                    hit_payload.get("answer") != miss_answer
                    or hit_payload.get("sources") != miss_sources
                ):
                    raise RuntimeError(f"FAQ 缓存命中返回内容与未命中不一致: {question}")
                hits.append(hit_ms)
            hit_samples.extend(hits)
            per_question.append(
                {
                    "question": question,
                    "strategy": payload.get("strategy"),
                    "miss_ms": _round(miss_ms),
                    "hit_ms_avg": _round(sum(hits) / len(hits)),
                    "miss_cache_hit": False,
                    "hit_all_cache_hit": True,
                }
            )
    miss = summarize(miss_samples)
    hit = summarize(hit_samples)
    speedup = _round(miss["avg"] / hit["avg"], 2) if hit["avg"] > 0 else None
    mode_label = {"local": "本地模式", "middleware": "中间件模式", "full": "全栈模式"}[mode]
    details = {
        "mode": mode,
        "group": GROUP_FAQ,
        "cache_backend": "Redis (tti:faq:*)" if middleware else "MemoryCache (知识服务进程内)",
        "cleared_keys": cleared,
        "questions_count": len(questions),
        "hit_repeats": hit_repeats,
        "questions": per_question,
        "miss_ms": miss,
        "hit_ms": hit,
        "speedup_avg": speedup,
        "samples": per_question,
    }
    case_label = (
        f"{mode_label} · n={len(questions)} 题 × 命中 {hit_repeats} 次 · "
        + ("Redis" if middleware else "MemoryCache")
        + " · 经网关 /api/chat"
    )
    rows = []
    for name, stats, note in (
        (
            "FAQ 缓存未命中（/api/chat 端到端）",
            miss,
            "首次请求断言 cache_hit=false，经网关/助手/A2A 检索生成",
        ),
        (
            "FAQ 缓存命中（/api/chat 端到端）",
            hit,
            "重复请求断言 cache_hit=true 且回答与出处一致",
        ),
    ):
        for metric in ("P50", "P95"):
            rows.append(
                {
                    "mode": mode,
                    "group": GROUP_FAQ,
                    "name": name,
                    "case": case_label,
                    "metric": metric,
                    "value": stats[metric.lower()],
                    "unit": "ms",
                    "note": note,
                }
            )
    if speedup is not None:
        rows.append(
            {
                "mode": mode,
                "group": GROUP_FAQ,
                "name": "平均提速（未命中均值 / 命中均值）",
                "case": case_label,
                "metric": "平均",
                "value": speedup,
                "unit": "x",
                "note": "同一问题首次未命中与重复命中的平均延迟比",
            }
        )
    return details, rows


class StackManager:
    """按需启动 scripts/start.py，并在脚本结束时清理它拉起的进程树。"""

    def __init__(self, base_url, mode, no_start, skip_build):
        self.base_url = base_url.rstrip("/")
        self.mode = mode
        self.no_start = no_start
        self.skip_build = skip_build
        self.process = None
        self.log_file = None
        self.env_overrides = {}
        self.active_env = None

    def _http_ready(self):
        try:
            response = httpx.get(
                f"{self.base_url}/api/products",
                trust_env=False,
                timeout=2.0,
            )
            return response.status_code == 200
        except Exception:
            return False

    def _log_text(self):
        if self.log_file is None:
            return ""
        try:
            self.log_file.flush()
            position = self.log_file.tell()
            self.log_file.seek(0)
            raw = self.log_file.read()
            self.log_file.seek(position)
            return raw.decode("utf8", errors="replace")
        except OSError:
            return ""

    def ensure(self, env_overrides=None):
        desired_env = (
            dict(env_overrides)
            if env_overrides is not None
            else dict(self.env_overrides)
        )
        self.env_overrides = dict(desired_env)
        if self.no_start:
            return
        if self.process is not None:
            if (
                self.process.poll() is None
                and self.active_env == desired_env
                and self._http_ready()
            ):
                return
            self.stop()
        elif self._http_ready():
            if desired_env.get("APP_SYNC_ACCEPT") == "true":
                raise RuntimeError(
                    "端口 8180 已有运行中的服务，无法启动 APP_SYNC_ACCEPT=true 独立同步基线栈；"
                    "请先停止占用进程或使用 --no-start"
                )
            return
        RUNTIME.mkdir(parents=True, exist_ok=True)
        command = [sys.executable, str(ROOT / "scripts" / "start.py")]
        if self.mode == "full":
            command.append("--full")
        elif self.mode == "middleware":
            command.append("--middleware")
        if self.skip_build:
            command.append("--skip-build")
        env = dict(os.environ, PYTHONUTF8="1", **desired_env)
        # 子进程输出写入临时文件句柄，不落盘到可预测路径。
        self.log_file = tempfile.TemporaryFile(mode="w+b")
        self.process = subprocess.Popen(
            command,
            cwd=ROOT,
            env=env,
            stdout=self.log_file,
            stderr=subprocess.STDOUT,
        )
        deadline = time.time() + 900
        while time.time() < deadline:
            if self.process.poll() is not None:
                tail = self._log_text()[-4000:]
                self.stop()
                raise RuntimeError(
                    f"启动测试栈失败（退出码 {self.process.returncode if self.process else '?'}）:\n{tail}"
                )
            if "已就绪" in self._log_text() and self._http_ready():
                self.active_env = dict(desired_env)
                return
            time.sleep(1)
        self.stop()
        raise RuntimeError("启动测试栈超时，请检查启动日志")

    def stop(self):
        process = self.process
        if process is not None:
            try:
                import psutil

                parent = psutil.Process(process.pid)
                children = parent.children(recursive=True)
                for child in children:
                    try:
                        child.terminate()
                    except psutil.Error:
                        pass
                try:
                    parent.terminate()
                except psutil.Error:
                    pass
                _, alive = psutil.wait_procs([parent, *children], timeout=10)
                for item in alive:
                    try:
                        item.kill()
                    except psutil.Error:
                        pass
            except Exception:
                pass
            try:
                process.wait(timeout=10)
            except Exception:
                try:
                    process.kill()
                except Exception:
                    pass
            self.process = None
            self.active_env = None
        if self.log_file is not None:
            try:
                self.log_file.close()
            except Exception:
                pass
            self.log_file = None


def build_payload(args, environment, details, rows):
    pieces = []
    conditions = {
        "local_single_machine": True,
        "mode": environment["mode"],
        "note": "本机单机实测，非生产压测；数据仅用于可复现对比。",
    }
    if "order" in details:
        order = details["order"]
        conditions.update(
            order_iterations=order["iterations"],
            order_warmup=order["warmup"],
            order_poll_interval_ms=order["poll_interval_ms"],
            order_sync_accept_measured=order.get("sync_accept_ms") is not None,
        )
        pieces.append(
            f"投保单 {order['iterations']} 次迭代（预热 {order['warmup']}，轮询 {order['poll_interval_ms']} ms，"
            + ("含同步受理基线" if order.get("sync_accept_ms") is not None else "无同步受理基线")
            + "）"
        )
    if "aggregate" in details:
        aggregate = details["aggregate"]
        conditions.update(
            aggregate_dataset_rows=aggregate["dataset"]["rows"],
            aggregate_days=aggregate["dataset"]["days"],
            aggregate_iterations=aggregate["iterations"],
            aggregate_warmup=aggregate["warmup"],
        )
        pieces.append(
            f"聚合基准 {aggregate['dataset']['rows']} 条明细 / {aggregate['dataset']['days']} 天 × "
            f"{aggregate['iterations']} 次迭代（预热 {aggregate['warmup']}）"
        )
    if "faq" in details:
        faq = details["faq"]
        conditions.update(
            faq_questions=faq["questions_count"],
            faq_hit_repeats=faq["hit_repeats"],
        )
        pieces.append(
            f"FAQ {faq['questions_count']} 题 × 命中重复 {faq['hit_repeats']} 次"
        )
    date = environment["date"]
    note = (
        f"本机单机实测（{date}，{environment['mode']} / {environment['mode_label']}）："
        + "；".join(pieces)
        + "。仅用于可复现对比，不代表生产容量或线上 SLA。"
    )
    return {
        "schema_version": 1,
        "generated_at": datetime.now(timezone.utc).isoformat(timespec="seconds"),
        "environment": environment,
        "conditions": conditions,
        "note": note,
        "benchmarks": rows,
        "details": details,
    }


def load_payload(path):
    payload = json.loads(Path(path).read_text(encoding="utf8"))
    if not isinstance(payload, dict) or not isinstance(payload.get("benchmarks"), list):
        raise ValueError(f"基准报告格式不正确: {path}")
    return payload


def merge_payloads(payloads):
    """Merge single-environment reports into one multi-environment report."""
    if not payloads:
        raise ValueError("至少需要一个基准报告")
    if len(payloads) == 1:
        return payloads[0]
    runs = []
    rows = []
    details = {}
    modes = []
    for payload in payloads:
        env = payload.get("environment") or {}
        mode = env.get("mode") or "local"
        if mode in modes:
            raise ValueError(f"合并报告存在重复运行模式: {mode}")
        modes.append(mode)
        for row in payload.get("benchmarks") or []:
            item = dict(row)
            item.setdefault("mode", mode)
            rows.append(item)
        details[mode] = payload.get("details") or {}
        runs.append(
            {
                "generated_at": payload.get("generated_at"),
                "environment": env,
                "conditions": payload.get("conditions") or {},
                "note": payload.get("note") or "",
            }
        )
    labels = " + ".join(
        str(run["environment"].get("mode_label") or run["environment"].get("mode", ""))
        for run in runs
    )
    generated = max((run.get("generated_at") or "") for run in runs)
    return {
        "schema_version": 1,
        "generated_at": generated,
        "environment": {
            "mode": "multi",
            "modes": modes,
            "mode_label": f"多环境对比（{labels}）",
            "runs": [run["environment"] for run in runs],
        },
        "conditions": {
            "local_single_machine": True,
            "runs": [run["conditions"] for run in runs],
        },
        "note": (
            f"本机单机多环境实测（{labels}），非生产压测；"
            "数据仅用于可复现对比，不代表生产容量或线上 SLA。"
        ),
        "benchmarks": rows,
        "details": details,
        "runs": runs,
    }


def _env_bullets(env, cond, details, generated_at):
    lines = [
        f"- 生成时间：`{generated_at}`",
        f"- 实测日期：{env['date']}（本机单机）",
        f"- 运行模式：{env.get('mode', 'local')} / {env['mode_label']}",
        f"- 操作系统：{env['os']}（{env['machine']}）",
        f"- 运行时：Python {env['python']}，Java {env['java']}，CPU {env['cpu_count']} 逻辑核，内存约 {env['memory_gb']} GB",
        f"- 投保单受理后端：{env['order_backend']}",
        f"- FAQ 缓存后端：{env['faq_cache_backend']}",
        f"- 条件说明：{cond['note']}",
    ]
    if "order" in details:
        lines.append(
            f"- 投保单基准：{details['order']['iterations']} 次迭代，预热 {details['order']['warmup']} 次，"
            f"轮询间隔 {details['order']['poll_interval_ms']} ms"
        )
    if "aggregate" in details:
        ds = details["aggregate"]["dataset"]
        lines.append(
            f"- 聚合基准：{ds['rows']} 条合成访问明细 / {ds['days']} 天，"
            f"{details['aggregate']['iterations']} 次迭代，预热 {details['aggregate']['warmup']} 次，"
            f"引擎 {details['aggregate']['engine']}"
        )
        lines.append(
            f"- 聚合数据集摘要：visitors={ds['visitors']}、members={ds['members']}、"
            f"day pv/uv/dau={ds['pv_day']}/{ds['uv_day']}/{ds['dau_day']}、"
            f"week pv/uv/dau={ds['pv_week']}/{ds['uv_week']}/{ds['dau_week']}"
        )
    if "faq" in details:
        lines.append(
            f"- FAQ 基准：{details['faq']['questions_count']} 道题，命中重复 {details['faq']['hit_repeats']} 次"
            + (
                f"，测量前清理 Redis 键 {details['faq']['cleared_keys']} 个"
                if env.get("mode") in {"middleware", "full"}
                else ""
            )
        )
    return lines


def _measurement_method(lines, details, env):
    mode = env.get("mode", "local")
    if "order" in details:
        async_backend = (
            "中间件/全栈模式由 RabbitMQ `tiantian.apply` 队列消费完成。"
            if mode in {"middleware", "full"}
            else "本地模式由 `LocalOrderDispatcher` JVM 调度器完成异步受理。"
        )
        sync_note = (
            "「同步受理基线」由脚本另行以 `APP_SYNC_ACCEPT=true` 启动同一测试栈测量：`POST /api/orders` 在返回前直接执行 "
            "`accept` 将 `QUEUED` 置为 `PENDING`，不经过队列或调度器。"
            if details["order"].get("sync_accept_ms") is not None
            else "本次运行未测量同步受理基线（`--no-start` 复用已启动栈时不重启切换 `APP_SYNC_ACCEPT`）。"
        )
        lines += [
            "### 1. 同步受理基线 vs 异步受理",
            "",
            "经网关 `POST /api/orders` 提交虚构投保单：「同步入库」为异步默认路径下 `POST /api/orders` 同步完成幂等锁、四步试算、"
            "锁价快照写库并返回 `QUEUED` 的耗时；「异步受理」为从提交开始轮询 `GET /api/orders` 到状态变为 `PENDING` 的总耗时。"
            "「异步受理增量」为提交响应返回到 `PENDING` 的差值。"
            + sync_note
            + async_backend
            + "轮询本身会引入少量观测开销。",
            "",
        ]
    if "aggregate" in details:
        lines += [
            "### 2. 明细实时聚合 vs 日汇总表预统计",
            "",
            f"使用与应用相同的 `schema.sql` 在 {details['aggregate']['engine']} 中写入 {details['aggregate']['dataset']['rows']} 条"
            f"确定性合成访问事件（均匀分布在 {details['aggregate']['dataset']['days']} 个历史日期），先按日聚合写入 `daily`，"
            "再分别测量单日与近 7 日的 `visit` 明细聚合 SQL 和 `daily` 预统计查询 SQL。"
            + (
                "每次计时新建并关闭 PreparedStatement，同时将 H2 `QUERY_CACHE_SIZE` 设为 0，避免重复相同 SQL 命中结果缓存造成虚高；"
                if "H2" in details["aggregate"]["engine"]
                else "每次计时新建并关闭 PreparedStatement，避免连接/语句缓存造成虚高；"
            )
            + "重复执行取分布，预热后计时。",
            "",
        ]
    if "faq" in details:
        lines += [
            "### 3. FAQ 缓存未命中 vs 命中",
            "",
            "经网关 `POST /api/chat` 对每道问题发起首次请求，断言响应 `route=knowledge`、带 `strategy` 且 `cache_hit=false`；"
            "随后重复同一问题并断言 `cache_hit=true` 且回答与出处一致。首次与命中均记录端到端 HTTP 延迟；"
            "本地模式使用知识服务进程内 `MemoryCache` 并依赖全新启动的测试栈保证冷缓存，中间件/全栈模式测量前清理 Redis `tti:faq:*` 键。",
            "",
        ]


def _result_table(lines, rows):
    lines += [
        "| 模式 | 分组 | 基准项 | 场景 | 指标 | 数值 | 单位 | 说明 |",
        "| --- | --- | --- | --- | --- | ---: | --- | --- |",
    ]
    for row in rows:
        lines.append(
            f"| {row.get('mode', '—')} | {row['group']} | {row['name']} | {row['case']} | {row['metric']} | "
            f"{row['value']} | {row['unit']} | {row['note']} |"
        )


def _detail_groups(details):
    if any(key in details for key in ("order", "aggregate", "faq")):
        return [(None, details)]
    return [
        (mode, group)
        for mode, group in details.items()
        if isinstance(group, dict)
    ]


def _detail_tables(lines, details):
    for mode, group in _detail_groups(details):
        prefix = f"{mode} · " if mode else ""
        if "order" in group:
            order = group["order"]
            lines += [
                "",
                f"### {prefix}投保单受理明细统计（ms）",
                "",
                "| 指标 | 样本数 | 平均 | P50 | P95 | 最小 | 最大 |",
                "| --- | ---: | ---: | ---: | ---: | ---: | ---: |",
            ]
            order_metrics = []
            if order.get("sync_accept_ms") is not None:
                order_metrics.append(("同步受理基线", "sync_accept_ms"))
            order_metrics.extend(
                [
                    ("同步入库（返回 QUEUED）", "submit_ms"),
                    ("异步受理总耗时", "accept_total_ms"),
                    ("异步受理增量", "accept_increment_ms"),
                ]
            )
            for label, key in order_metrics:
                stats = order[key]
                lines.append(
                    f"| {label} | {stats['count']} | {stats['avg']} | {stats['p50']} | {stats['p95']} | {stats['min']} | {stats['max']} |"
                )
        if "aggregate" in group:
            aggregate = group["aggregate"]
            lines += [
                "",
                f"### {prefix}聚合查询明细统计（ms）",
                "",
                "| 指标 | 样本数 | 平均 | P50 | P95 | 最小 | 最大 |",
                "| --- | ---: | ---: | ---: | ---: | ---: | ---: |",
            ]
            for label, key in (
                ("明细实时聚合（单日）", "detail_day_ms"),
                ("日汇总表查询（单日）", "daily_day_ms"),
                ("明细实时聚合（近 7 日）", "detail_week_ms"),
                ("日汇总表查询（近 7 日）", "daily_week_ms"),
            ):
                stats = aggregate[key]
                lines.append(
                    f"| {label} | {stats['count']} | {stats['avg']} | {stats['p50']} | {stats['p95']} | {stats['min']} | {stats['max']} |"
                )
        if "faq" in group:
            faq = group["faq"]
            lines += [
                "",
                f"### {prefix}FAQ 缓存明细统计（ms）",
                "",
                "| 指标 | 样本数 | 平均 | P50 | P95 | 最小 | 最大 |",
                "| --- | ---: | ---: | ---: | ---: | ---: | ---: |",
            ]
            for label, key in (("缓存未命中", "miss_ms"), ("缓存命中", "hit_ms")):
                stats = faq[key]
                lines.append(
                    f"| {label} | {stats['count']} | {stats['avg']} | {stats['p50']} | {stats['p95']} | {stats['min']} | {stats['max']} |"
                )
            if faq.get("speedup_avg") is not None:
                lines += ["", f"平均提速：**{faq['speedup_avg']}×**（未命中平均 / 命中平均）。"]
            lines += ["", "| 问题 | 策略 | 未命中(ms) | 命中平均(ms) |", "| --- | --- | ---: | ---: |"]
            for item in faq["questions"]:
                lines.append(
                    f"| {item['question']} | {item['strategy']} | {item['miss_ms']} | {item['hit_ms_avg']} |"
                )


def _repro_and_bounds(lines):
    lines += [
        "",
        "## 复现方式",
        "",
        "```bash",
        "# 本地无 Docker（自动构建/启动本地栈，先测同步受理基线，再以默认异步栈测其余基准；已构建可加 --skip-build）",
        "python scripts/benchmarks.py",
        "# 复用已启动的默认异步本地栈（不重启，仅测异步路径）",
        "python scripts/benchmarks.py --no-start",
        "# 中间件模式（WSL Docker + 6 容器 + 本地 BM25；自动启动时同样先测同步受理基线）",
        "TT_WSL_DISTRO=Ubuntu COMPOSE_PROJECT_NAME=tti_v2_bench python scripts/benchmarks.py --middleware --skip-build",
        "TT_WSL_DISTRO=Ubuntu COMPOSE_PROJECT_NAME=tti_v2_bench python scripts/start.py --middleware --down",
        "# 复用已启动的默认异步中间件栈（不重启，仅测异步路径）",
        "python scripts/benchmarks.py --middleware --skip-build --no-start",
        "# 全栈模式（7 容器 + Milvus/BGE/模型，需已启动或提供模型环境变量）",
        "python scripts/benchmarks.py --full --skip-build --no-start",
        "# 合并本地与中间件/全栈报告（写入 site/data/benchmarks.json 与 docs/benchmarks.md）",
        "python scripts/benchmarks.py --merge-inputs .runtime/bench-local.json,.runtime/bench-middleware.json",
        "# 仅运行某一个分量（用于快速检查）",
        "python scripts/benchmarks.py --aggregate-only --dataset 600 --aggregate-iterations 3",
        "python scripts/benchmarks.py --http-only --no-start --url http://127.0.0.1:8180/",
        "```",
        "",
        "## 边界说明",
        "",
        "- 以上均为本机单机、回环 HTTP 与合成明细数据测量，不是生产压测，也不能推导线上 SLA 或真实容量。",
        "- 延迟受本机 CPU、内存、JDK/Python 版本、容器是否在 WSL 中运行以及后台负载影响；重复运行会得到相近但不完全一致的分布。",
        "- 「同步受理基线」为 `APP_SYNC_ACCEPT=true` 时 POST /api/orders 内直接受理并返回 PENDING 的耗时；「同步入库」为默认异步路径下 POST 仅写库返回 QUEUED 的耗时；「异步受理」为提交→PENDING（本地为 LocalOrderDispatcher，中间件/全栈为 RabbitMQ `tiantian.apply`）。",
        "- `site/data/benchmarks.json` 与本报告由同一次运行或 `--merge-inputs` 合并生成，字段 `environment`/`runs`/`conditions`/`details` 保留运行模式与完整样本，便于复核。",
        "",
    ]


def render_markdown(data):
    if data.get("runs"):
        return render_combined_markdown(data)
    env = data["environment"]
    cond = data["conditions"]
    details = data["details"]
    lines = [
        "# 本机性能基准实测",
        "",
        "> 本报告由 `scripts/benchmarks.py` 自动生成；所有数字均来自本机单机实测，非生产压测，仅用于可复现的工程对比。",
        "",
        "## 测试条件与环境",
        "",
        *_env_bullets(env, cond, details, data["generated_at"]),
        "",
        "## 测量口径",
        "",
    ]
    _measurement_method(lines, details, env)
    lines += ["## 基准结果", ""]
    _result_table(lines, data["benchmarks"])
    _detail_tables(lines, details)
    _repro_and_bounds(lines)
    return "\n".join(lines)


def render_combined_markdown(data):
    lines = [
        "# 本机性能基准实测（多环境对比）",
        "",
        "> 本报告由 `scripts/benchmarks.py` 自动生成并合并多个运行模式；所有数字均来自本机单机实测，非生产压测，仅用于可复现的工程对比。",
        "",
        "## 测试条件与环境",
        "",
        f"- 生成时间：`{data['generated_at']}`",
        f"- 运行模式：{data['environment']['mode_label']}",
    ]
    for run in data.get("runs") or []:
        env = run["environment"]
        lines += [
            "",
            f"### {env.get('mode', 'local')} · {env['mode_label']}",
            "",
            *_env_bullets(
                env,
                run.get("conditions") or {},
                (data.get("details") or {}).get(env.get("mode"), {}),
                run.get("generated_at") or data["generated_at"],
            ),
        ]
    lines += ["", "## 测量口径", ""]
    seen_modes = set()
    for run in data.get("runs") or []:
        env = run["environment"]
        mode = env.get("mode")
        if mode in seen_modes:
            continue
        seen_modes.add(mode)
        details = (data.get("details") or {}).get(mode, {})
        if len(seen_modes) > 1:
            lines += [f"### 运行模式：{mode} / {env['mode_label']}", ""]
        _measurement_method(lines, details, env)
    lines += ["## 基准结果", ""]
    _result_table(lines, data["benchmarks"])
    _detail_tables(lines, data.get("details") or {})
    _repro_and_bounds(lines)
    return "\n".join(lines)


def parse_args(argv=None):
    parser = argparse.ArgumentParser(
        description=(
            "可复现的本机性能基准：同步入库 vs 异步受理、明细聚合 vs 日汇总、FAQ 缓存未命中 vs 命中。"
            "默认自动启动本地 H2 栈并写入 site/data/benchmarks.json 与 docs/benchmarks.md；"
            "可用 --middleware 测量中间件（MySQL/RabbitMQ/Redis/本地 BM25），--full 测量全栈，--merge-inputs 合并多环境报告。"
        )
    )
    parser.add_argument("--url", default="http://127.0.0.1:8180", help="网关地址（默认本地 8180）")
    parser.add_argument(
        "--middleware",
        action="store_true",
        help="中间件模式（MySQL + RabbitMQ + Redis + Nacos + XXL-JOB 六容器，本地 BM25）",
    )
    parser.add_argument(
        "--full", action="store_true", help="全栈模式（MySQL + RabbitMQ + Redis + Milvus/BGE/模型）"
    )
    parser.add_argument("--no-start", action="store_true", help="不自动启动测试栈，复用已启动服务")
    parser.add_argument("--skip-build", action="store_true", help="自动启动栈时跳过 Maven 构建")
    parser.add_argument(
        "--merge-inputs",
        default=None,
        help="逗号分隔的已有 JSON 基准报告路径，合并为多环境报告并写入输出文件（不执行测量）",
    )
    parser.add_argument(
        "--aggregate-only",
        action="store_true",
        help="仅运行数据库聚合对比（H2/MySQL），不启动应用栈",
    )
    parser.add_argument(
        "--http-only",
        action="store_true",
        help="仅运行投保单受理与 FAQ 缓存 HTTP 对比，跳过聚合基准",
    )
    parser.add_argument("--iterations", type=int, default=30, help="投保单基准迭代次数（默认 30）")
    parser.add_argument("--order-warmup", type=int, default=3, help="投保单基准预热次数（默认 3）")
    parser.add_argument("--dataset", type=int, default=50000, help="聚合基准明细行数（默认 50000）")
    parser.add_argument(
        "--aggregate-iterations", type=int, default=15, help="聚合查询每项迭代次数（默认 15）"
    )
    parser.add_argument(
        "--aggregate-warmup", type=int, default=3, help="聚合查询预热次数（默认 3）"
    )
    parser.add_argument(
        "--faq-questions",
        type=int,
        default=None,
        help="FAQ 基准题数（默认本地/中间件 5 题、全栈 3 题）",
    )
    parser.add_argument(
        "--faq-hit-repeats", type=int, default=5, help="FAQ 命中每题重复次数（默认 5）"
    )
    parser.add_argument(
        "--output-json",
        default=str(ROOT / "site" / "data" / "benchmarks.json"),
        help="JSON 输出路径（默认 site/data/benchmarks.json）",
    )
    parser.add_argument(
        "--output-md",
        default=str(ROOT / "docs" / "benchmarks.md"),
        help="Markdown 报告输出路径（默认 docs/benchmarks.md）",
    )
    args = parser.parse_args(argv)
    if args.full and args.middleware:
        parser.error("不能同时指定 --full 与 --middleware")
    if args.aggregate_only and args.http_only:
        parser.error("不能同时指定 --aggregate-only 与 --http-only")
    if args.merge_inputs and (args.aggregate_only or args.http_only):
        parser.error("--merge-inputs 不能与 --aggregate-only/--http-only 同时使用")
    if args.iterations < 1 or args.order_warmup < 0:
        parser.error("--iterations 必须大于 0，--order-warmup 不能为负")
    if args.dataset < 1 or args.aggregate_iterations < 1 or args.aggregate_warmup < 0:
        parser.error("--dataset/--aggregate-iterations 必须大于 0，--aggregate-warmup 不能为负")
    if args.faq_hit_repeats < 1:
        parser.error("--faq-hit-repeats 必须大于 0")
    if args.faq_questions is not None:
        if args.faq_questions < 1 or args.faq_questions > len(FAQ_QUESTIONS):
            parser.error(f"--faq-questions 需在 1 至 {len(FAQ_QUESTIONS)} 之间")
    return args


def _write_outputs(args, payload):
    json_path = Path(args.output_json)
    md_path = Path(args.output_md)
    json_path.parent.mkdir(parents=True, exist_ok=True)
    md_path.parent.mkdir(parents=True, exist_ok=True)
    json_path.write_text(
        json.dumps(payload, ensure_ascii=False, indent=2) + "\n", encoding="utf8"
    )
    md_path.write_text(render_markdown(payload), encoding="utf8")
    return json_path, md_path


def main(argv=None):
    args = parse_args(argv)
    if args.merge_inputs:
        paths = [part.strip() for part in args.merge_inputs.split(",") if part.strip()]
        if not paths:
            print("性能基准失败: --merge-inputs 未提供输入文件", file=sys.stderr)
            return 1
        try:
            payload = merge_payloads([load_payload(path) for path in paths])
            json_path, md_path = _write_outputs(args, payload)
        except Exception as exc:
            print(f"性能基准失败: {exc}", file=sys.stderr)
            return 1
        print(f"性能基准报告已合并：{json_path} 与 {md_path}")
        for row in payload["benchmarks"]:
            print(
                f"  {row.get('mode', '—')} | {row['group']} | {row['name']} | "
                f"{row['metric']}={row['value']} {row['unit']}"
            )
        return 0
    mode = "full" if args.full else "middleware" if args.middleware else "local"
    run_order = not args.aggregate_only
    run_aggregate = not args.http_only
    run_faq = not args.aggregate_only
    questions = FAQ_QUESTIONS[
        : (
            args.faq_questions
            if args.faq_questions is not None
            else (3 if mode == "full" else len(FAQ_QUESTIONS))
        )
    ]
    base_url = args.url.rstrip("/")
    environment = environment_info(mode)
    if "aggregate_engine" not in environment:
        environment["aggregate_engine"] = "not_measured"
    details = {}
    rows = []
    stack = None
    try:
        stack = StackManager(base_url, mode, args.no_start, args.skip_build)
        sync_accept_ms = None
        if run_order and not args.no_start:
            # 单独以 APP_SYNC_ACCEPT=true 拉起一次测试栈，测量直接写入 PENDING 的同步基线。
            stack.ensure({"APP_SYNC_ACCEPT": "true"})
            sync_accept_ms = benchmark_order_sync(
                base_url, args.iterations, args.order_warmup, mode
            )
            stack.stop()
        if run_order or run_faq:
            stack.ensure({"APP_SYNC_ACCEPT": "false"})
        if run_order:
            order_details, order_rows = benchmark_order(
                base_url, args.iterations, args.order_warmup, mode,
                sync_accept_ms=sync_accept_ms,
            )
            details["order"] = order_details
            rows.extend(order_rows)
        if run_aggregate:
            aggregate_details, aggregate_rows = benchmark_aggregate(
                args.dataset, args.aggregate_iterations, args.aggregate_warmup, mode
            )
            details["aggregate"] = aggregate_details
            environment["aggregate_engine"] = aggregate_details["engine"]
            rows.extend(aggregate_rows)
        if run_faq:
            faq_details, faq_rows = benchmark_faq(
                base_url, questions, args.faq_hit_repeats, mode
            )
            details["faq"] = faq_details
            rows.extend(faq_rows)
        payload = build_payload(args, environment, details, rows)
        json_path, md_path = _write_outputs(args, payload)
        print(
            f"性能基准完成（{environment['mode']} / {environment['mode_label']}）："
            f"已写入 {json_path} 与 {md_path}"
        )
        for row in rows:
            print(
                f"  {row['group']} | {row['name']} | {row['metric']}={row['value']} {row['unit']}"
            )
        return 0
    except Exception as exc:
        print(f"性能基准失败: {exc}", file=sys.stderr)
        return 1
    finally:
        if stack is not None:
            stack.stop()


if __name__ == "__main__":
    sys.exit(main())
