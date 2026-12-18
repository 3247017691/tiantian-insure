"""从仓库根目录启动。仅管理本脚本启动的应用进程。"""

import argparse
import hashlib
import os
from pathlib import Path
import secrets
import shutil
import socket
import subprocess
import sys
import time
import psutil
import urllib.request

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
        url = "https://raw.githubusercontent.com/xuxueli/xxl-job/2.4.1/doc/db/tables_xxl_job.sql"
        raw = urllib.request.urlopen(url, timeout=30).read()
        if (
            hashlib.sha256(raw).hexdigest()
            != "f495e8a258111af4f79befad3c70256d656952cf56e64bd5db69494bf1fdcf36"
        ):
            raise SystemExit("XXL-JOB 初始化脚本校验失败")
        # 固定执行器地址让容器内的调度器能够访问宿主机上的执行器。
        init.write_bytes(
            raw
            + b"""
GRANT ALL ON xxl_job.* TO 'tiantian'@'%';
UPDATE xxl_job.xxl_job_group SET app_name='tiantian',title='tiantian',
 address_type=1,address_list='http://host.docker.internal:19999/' WHERE id=1;
UPDATE xxl_job.xxl_job_info SET executor_handler='aggregateVisits',job_desc='daily visits',
 schedule_conf='0 * * * * ?',trigger_status=1,trigger_next_time=UNIX_TIMESTAMP()*1000+10000 WHERE id=1;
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
    if args.full or args.middleware:
        infrastructure(env, args.full)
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
            [shutil.which("mvn") or "mvn", "-B", "-f", "platform/pom.xml", "package"],
            check=True,
        )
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
