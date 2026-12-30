"""从仓库根目录启动。仅管理本脚本启动的应用进程。"""

import argparse
import hashlib
import http.client
import json
import os
from pathlib import Path
import secrets
import shutil
import socket
import ssl
import subprocess
import sys
import time
import psutil
import urllib.request
from urllib.parse import urlsplit

ROOT = Path(__file__).resolve().parents[1]
os.chdir(ROOT)
RUNTIME = ROOT / ".runtime"
RUNTIME.mkdir(exist_ok=True)

PORTS = (8180, 8181, 8182, 8183, 8184)
BACKEND_JAVA_SERVICES = (
    (8183, "platform/insurance/target/insurance.jar"),
    (8184, "platform/rule/target/rule.jar"),
)
GATEWAY_JAR = "platform/gateway/target/gateway.jar"
PYTHON_SERVICES = ((8181, "advisor:app"), (8182, "knowledge_service:app"))

XXL_JOB_SQL_HOST = "raw.githubusercontent.com"
XXL_JOB_SQL_PATH = "/xuxueli/xxl-job/2.4.1/doc/db/tables_xxl_job.sql"
XXL_JOB_SQL_URL = f"https://{XXL_JOB_SQL_HOST}{XXL_JOB_SQL_PATH}"
XXL_JOB_SQL_SHA256 = "f495e8a258111af4f79befad3c70256d656952cf56e64bd5db69494bf1fdcf36"
ALLOWED_XXL_JOB_SQL = {XXL_JOB_SQL_URL: XXL_JOB_SQL_SHA256}


def validate_xxl_job_sql_url(url):
    """只允许下载固定版本的 XXL-JOB 初始化脚本，防止 SSRF 与内容篡改。"""
    parsed = urlsplit(url)
    if (
        parsed.scheme != "https"
        or parsed.hostname != XXL_JOB_SQL_HOST
        or parsed.path != XXL_JOB_SQL_PATH
        or parsed.query
        or parsed.fragment
    ):
        raise SystemExit("XXL-JOB 初始化脚本地址不在允许列表")
    expected = ALLOWED_XXL_JOB_SQL.get(url)
    if expected is None:
        raise SystemExit("XXL-JOB 初始化脚本地址不在允许列表")
    return expected


def download_xxl_job_sql():
    expected = validate_xxl_job_sql_url(XXL_JOB_SQL_URL)
    # 直接连接固定主机与路径：不跟随重定向，校验 TLS 证书，并限制读取大小与摘要。
    connection = http.client.HTTPSConnection(
        XXL_JOB_SQL_HOST,
        timeout=30,
        context=ssl.create_default_context(),
    )
    try:
        connection.request(
            "GET",
            XXL_JOB_SQL_PATH,
            headers={"User-Agent": "tiantian-insure-bootstrap"},
        )
        response = connection.getresponse()
        if response.status != 200:
            raise SystemExit(f"XXL-JOB 初始化脚本下载失败: HTTP {response.status}")
        raw = response.read(2_000_001)
    finally:
        connection.close()
    if len(raw) > 2_000_000:
        raise SystemExit("XXL-JOB 初始化脚本超出大小限制")
    if hashlib.sha256(raw).hexdigest() != expected:
        raise SystemExit("XXL-JOB 初始化脚本校验失败")
    return raw


def compose(env, *args):
    distro = env.get("TT_WSL_DISTRO")
    cmd = ["docker", "compose"]
    if distro:
        if not shutil.which("wsl.exe"):
            raise SystemExit("TT_WSL_DISTRO 需要 Windows 上的 WSL")
        cmd = [
            "wsl.exe",
            "-d",
            distro,
            "--exec",
            *cmd,
            "-f",
            "compose.yaml",
            "-f",
            "scripts/compose.wsl.yaml",
        ]
        # 只向 WSL 传递本地容器需要的随机口令及项目名。
        env = {**env, "WSLENV": "STACK_PASSWORD:DB_ROOT_PASSWORD:COMPOSE_PROJECT_NAME"}
    elif not shutil.which("docker"):
        raise SystemExit(
            "需要 Docker Compose v2，或通过 TT_WSL_DISTRO 指定已安装 Docker 的发行版"
        )
    subprocess.run([*cmd, *args], env=env, check=True)


def infrastructure(env, full):
    for name in (
        [
            "LLM_MODEL",
            "OPENAI_BASE_URL",
            "OPENAI_API_KEY",
            "BGE_PATH",
            "RERANK_PATH",
        ]
        if full
        else []
    ):
        if not env.get(name):
            raise SystemExit("缺少环境变量 " + name)
    for name in ["BGE_PATH", "RERANK_PATH"]:
        if full and not Path(env[name]).is_dir():
            raise SystemExit("缺少模型目录 " + name)
    for name in ["STACK_PASSWORD", "DB_ROOT_PASSWORD"]:
        path = RUNTIME / name
        if not path.exists():
            path.write_text(secrets.token_hex(24), encoding="utf8")
            path.chmod(0o600)
        env[name] = path.read_text(encoding="utf8").strip()
    init = RUNTIME / "init.sql"
    if not init.exists():
        raw = download_xxl_job_sql()
        # 固定执行器地址让容器内的调度器能够访问宿主机上的执行器。
        init.write_bytes(
            raw
            + b"""
GRANT ALL ON xxl_job.* TO 'tiantian'@'%';
UPDATE xxl_job.xxl_job_group SET app_name='tiantian',title='tiantian',
 address_type=1,address_list='http://host.docker.internal:19999/' WHERE id=1;
UPDATE xxl_job.xxl_job_info SET executor_handler='aggregateVisits',job_desc='daily visits',
 schedule_conf='0 * * * * ?',trigger_status=1,trigger_next_time=UNIX_TIMESTAMP()*1000+10000 WHERE id=1;
INSERT IGNORE INTO xxl_job.xxl_job_info
 (id,job_group,job_desc,add_time,update_time,author,alarm_email,schedule_type,schedule_conf,
  misfire_strategy,executor_route_strategy,executor_handler,executor_param,executor_block_strategy,
  executor_timeout,executor_fail_retry_count,glue_type,glue_source,glue_remark,glue_updatetime,
  child_jobid,trigger_status,trigger_last_time,trigger_next_time)
VALUES
 (2,1,'compensate orders',NOW(),NOW(),'tiantian','','CRON','0/30 * * * * ?',
  'DO_NOTHING','FIRST','compensateOrders','','SERIAL_EXECUTION',
  0,0,'BEAN','','init',NOW(),
  '',1,0,UNIX_TIMESTAMP()*1000+10000);
UPDATE xxl_job.xxl_job_info SET executor_handler='compensateOrders',job_desc='compensate orders',
 schedule_conf='0/30 * * * * ?',trigger_status=1,trigger_next_time=UNIX_TIMESTAMP()*1000+10000 WHERE id=2;
"""
        )
    env.update(
        STACK="full" if full else "local",
        TT_REDIS="1",
        TT_POSTGRES="1",
        SPRING_PROFILES_ACTIVE="full",
        PG_DSN="postgresql://tiantian:"
        + env["STACK_PASSWORD"]
        + "@127.0.0.1:15432/tiantian",
    )
    services = [] if full else ["mysql", "redis", "postgres", "nacos", "rabbit", "xxl"]
    compose(env, "up", "-d", "--wait", "--wait-timeout", "240", *services)


def children(proc):
    try:
        return psutil.Process(proc.pid).children(recursive=True)
    except psutil.NoSuchProcess:
        return []


def stop_all(procs):
    # 先处理 Windows 虚拟环境等父进程创建的子孙进程，再终止父进程。
    for p in procs:
        if p.poll() is None:
            for child in children(p):
                try:
                    child.terminate()
                except psutil.NoSuchProcess:
                    pass
            try:
                p.terminate()
            except OSError:
                pass
    deadline = time.time() + 15
    for p in procs:
        if p.poll() is not None:
            continue
        try:
            p.wait(max(0.1, deadline - time.time()))
        except subprocess.TimeoutExpired:
            for child in children(p):
                try:
                    child.kill()
                except psutil.NoSuchProcess:
                    pass
            try:
                p.kill()
            except OSError:
                pass
            try:
                p.wait(5)
            except subprocess.TimeoutExpired:
                pass


def wait_for_nacos_registration(env, procs):
    """端口监听不代表 Nacos 注册已完成，等待三服务健康实例后再交给冒烟检查。"""
    nacos = env.get("NACOS_ADDR", "127.0.0.1:18848")
    pending = {"tiantian-gateway": 8180, "tiantian-insurance": 8183, "tiantian-rule": 8184}
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    deadline = time.time() + 60
    while pending and time.time() < deadline:
        if any(p.poll() is not None for p in procs):
            raise SystemExit("启动失败，请查看上方服务日志")
        for service, port in list(pending.items()):
            try:
                with opener.open(
                    f"http://{nacos}/nacos/v1/ns/instance/list?serviceName={service}",
                    timeout=3,
                ) as response:
                    hosts = json.load(response).get("hosts", [])
                if any(h.get("healthy") and h.get("port") == port for h in hosts):
                    pending.pop(service)
            except Exception:
                pass
        if pending:
            time.sleep(1)
    if pending:
        raise SystemExit("Nacos 服务注册超时: " + ", ".join(pending))


def wait_for_nacos_ready(env):
    """compose --wait 只保证容器运行，Nacos 就绪前不能启动 fail-fast 的服务。"""
    nacos = env.get("NACOS_ADDR", "127.0.0.1:18848")
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    deadline = time.time() + 120
    while time.time() < deadline:
        try:
            with opener.open(
                f"http://{nacos}/nacos/v1/console/health/readiness", timeout=3
            ) as response:
                if response.status == 200 and response.read().decode("utf8", "ignore").strip() == "OK":
                    return
        except Exception:
            pass
        time.sleep(1)
    raise SystemExit("Nacos 启动就绪超时")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--full", action="store_true")
    parser.add_argument(
        "--middleware", action="store_true", help="启用业务中间件，保留本地检索"
    )
    parser.add_argument("--skip-build", action="store_true")
    parser.add_argument("--verify", action="store_true", help="运行联调后退出")
    parser.add_argument(
        "--evaluate", action="store_true", help="启动前执行全栈 RAGAS 评测并退出"
    )
    parser.add_argument(
        "--down", action="store_true", help="停止本项目的 Compose 服务，保留数据"
    )
    args = parser.parse_args()
    env = dict(os.environ, PYTHONUTF8="1", NO_PROXY="localhost,127.0.0.1")
    if args.down:
        for name in ["STACK_PASSWORD", "DB_ROOT_PASSWORD"]:
            env[name] = (RUNTIME / name).read_text(encoding="utf8").strip()
        compose(env, "down")
        return
    if args.evaluate and not args.full:
        parser.error("--evaluate 需要 --full")
    procs = []
    keepalive = None
    try:
        # 仅由 Windows 客户端启动容器时，WSL 可能被系统判定为空闲。
        if (args.middleware or args.full) and env.get("TT_WSL_DISTRO"):
            keepalive = subprocess.Popen(
                ["wsl.exe", "-d", env["TT_WSL_DISTRO"], "--exec", "cat"],
                stdin=subprocess.PIPE,
                stdout=subprocess.DEVNULL,
            )
        if args.full or args.middleware:
            infrastructure(env, args.full)
            wait_for_nacos_ready(env)
        else:
            env.update(STACK="local", SPRING_PROFILES_ACTIVE="local", APP_SANDBOX="false")
        if args.evaluate:
            subprocess.run(
                [
                    sys.executable,
                    "agent/evaluate.py",
                    "--ragas",
                    "--report",
                    str(RUNTIME / "evaluation.json"),
                ],
                env=env,
                check=True,
            )
            return
        if not args.skip_build:
            subprocess.run(
                [shutil.which("mvn") or "mvn", "-B", "-f", "platform/pom.xml", "clean", "package"],
                check=True,
            )
        for port in PORTS:
            with socket.socket() as sock:
                if sock.connect_ex(("127.0.0.1", port)) == 0:
                    raise SystemExit(f"端口 {port} 已被占用")
        # 后端服务先启动，统一网关最后启动。
        for _, jar in BACKEND_JAVA_SERVICES:
            procs.append(subprocess.Popen(["java", "-jar", jar], env=env))
        for port, app in PYTHON_SERVICES:
            procs.append(
                subprocess.Popen(
                    [
                        sys.executable,
                        "-m",
                        "uvicorn",
                        app,
                        "--app-dir",
                        "agent",
                        "--port",
                        str(port),
                        "--loop",
                        "asyncio:SelectorEventLoop",
                    ],
                    env=env,
                )
            )
        procs.append(subprocess.Popen(["java", "-jar", GATEWAY_JAR], env=env))
        deadline = time.time() + 600
        for port in PORTS:
            while True:
                if any(p.poll() is not None for p in procs) or time.time() > deadline:
                    raise SystemExit("启动失败，请查看上方服务日志")
                try:
                    with socket.create_connection(("127.0.0.1", port), timeout=1):
                        break
                except OSError:
                    time.sleep(1)
        if env.get("SPRING_PROFILES_ACTIVE") == "full":
            wait_for_nacos_registration(env, procs)
        print("已就绪 http://127.0.0.1:8180/ ，按 Ctrl+C 停止应用", flush=True)
        if args.verify:
            subprocess.run(
                [sys.executable, "scripts/smoke.py"]
                + (["--full"] if args.full else []),
                env=env,
                check=True,
            )
            return
        while all(p.poll() is None for p in procs):
            time.sleep(1)
        raise SystemExit("有服务意外退出")
    except KeyboardInterrupt:
        pass
    finally:
        if keepalive:
            try:
                keepalive.stdin.close()
            except OSError:
                pass
            try:
                keepalive.wait(timeout=10)
            except subprocess.TimeoutExpired:
                keepalive.kill()
        stop_all(procs)


if __name__ == "__main__":
    main()
