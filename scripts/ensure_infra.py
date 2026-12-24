#!/usr/bin/env python3
"""启动本地 PostgreSQL / Redis / MinIO 基础设施，并确保 .env 中的凭据对旧数据卷真实可用。

`make up` / `make verify` / `make reset` 每次都清空数据卷全新初始化；只有 `make infra-up`
为了本地调试保留数据卷，因此这里额外做两件 `pg_isready` 和 MinIO liveness 探活做不到的事：
1. 用当前凭据真正登录一次 PostgreSQL 当前库（走非回环 IP 触发 scram-sha-256，因为官方镜像
   对容器内 127.0.0.1 是 trust；旧卷改密码/库名后 `pg_isready` 和容器内回环 psql 都会漏报）。
2. 直连 127.0.0.1（绕过系统/环境代理）用当前 S3 凭据签一次 ListBuckets。

只有确认是「容器已拉起但凭据/持久化状态不匹配」或「长时间未就绪」才自动 `down -v` 重建一次；
若 `docker compose up -d` 本身失败（如端口被其他进程占用），直接报错退出，绝不删已有数据卷。
"""

from __future__ import annotations

import datetime
import hashlib
import hmac
import http.client
import os
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
INFRA_SERVICES = ("postgres", "redis", "minio")


def load_dotenv(path: Path) -> dict[str, str]:
    values: dict[str, str] = {}
    if not path.is_file():
        return values
    for raw_line in path.read_text(encoding="utf-8").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#"):
            continue
        if line.startswith("export "):
            line = line[len("export ") :].lstrip()
        if "=" not in line:
            continue
        key, value = line.split("=", 1)
        value = value.strip()
        if len(value) >= 2 and value[0] == value[-1] and value[0] in ("'", '"'):
            value = value[1:-1]
        values[key.strip()] = value
    return values


DOT_ENV = load_dotenv(ROOT / ".env")


def setting(name: str, default: str) -> str:
    # 与 docker compose `${VAR:-default}` 语义一致：空字符串同样回落到默认值。
    for source in (os.environ.get(name), DOT_ENV.get(name)):
        if source is not None and source != "":
            return source
    return default


def run_compose(*args: str) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        ["docker", "compose", *args],
        cwd=ROOT,
        capture_output=True,
        text=True,
        check=False,
    )


def last_line(text: str) -> str:
    lines = text.strip().splitlines()
    return lines[-1] if lines else "unknown"


# 仅这些持久化状态失配才立刻放弃重试；启动中/恢复期（starting up、not yet accepting connections、
# in recovery mode、shutting down）和 too many clients 等瞬时 FATAL 一律留给轮询窗口自然恢复。
def is_pg_credential_mismatch(err: str) -> bool:
    return (
        "password authentication failed" in err
        or "does not exist" in err
        or "no pg_hba.conf entry" in err
    )


def postgres_status() -> tuple[bool, bool, str]:
    """返回 (是否通过, 是否凭据/库失配, 错误摘要)。"""
    result = run_compose(
        "exec",
        "-T",
        "-e",
        f"PGPASSWORD={setting('POSTGRES_PASSWORD', 'landfall123')}",
        "postgres",
        "sh",
        "-c",
        'IP=$(hostname -i | cut -d" " -f1); exec psql -w -h "$IP" -U "$1" -d "$2" -tAc "SELECT 1"',
        "sh",
        setting("POSTGRES_USER", "landfall"),
        setting("POSTGRES_DB", "landfall"),
    )
    if result.returncode == 0 and result.stdout.strip() == "1":
        return True, False, ""
    err = last_line(result.stderr or result.stdout)
    return False, is_pg_credential_mismatch(err), err


def _sign_v4(key: bytes, msg: str) -> bytes:
    return hmac.new(key, msg.encode("utf-8"), hashlib.sha256).digest()


def s3_status() -> tuple[bool, bool, str]:
    # 直接用 http.client 连 127.0.0.1，彻底绕过 urllib 默认的系统代理 / *_proxy 环境变量；
    # 端口取本机映射端口，避免 S3_ENDPOINT 配成容器内主机名（如 http://minio:9000）时宿主机解析不到。
    port = int(setting("S3_PORT", "9000"))
    access_key = setting("S3_ACCESS_KEY", "landfall")
    secret_key = setting("S3_SECRET_KEY", "landfall123")
    region = setting("S3_REGION", "us-east-1")

    now = datetime.datetime.now(datetime.timezone.utc)
    amz_date = now.strftime("%Y%m%dT%H%M%SZ")
    date_stamp = now.strftime("%Y%m%d")
    payload_hash = hashlib.sha256(b"").hexdigest()
    signed_headers = "host;x-amz-content-sha256;x-amz-date"
    host = f"127.0.0.1:{port}"
    canonical_request = "\n".join(
        [
            "GET",
            "/",
            "",
            f"host:{host}\nx-amz-content-sha256:{payload_hash}\nx-amz-date:{amz_date}",
            "",
            signed_headers,
            payload_hash,
        ]
    )
    scope = f"{date_stamp}/{region}/s3/aws4_request"
    string_to_sign = "\n".join(
        ["AWS4-HMAC-SHA256", amz_date, scope, hashlib.sha256(canonical_request.encode("utf-8")).hexdigest()]
    )
    signing_key = _sign_v4(
        _sign_v4(_sign_v4(_sign_v4(f"AWS4{secret_key}".encode("utf-8"), date_stamp), region), "s3"),
        "aws4_request",
    )
    signature = hmac.new(signing_key, string_to_sign.encode("utf-8"), hashlib.sha256).hexdigest()
    authorization = (
        f"AWS4-HMAC-SHA256 Credential={access_key}/{scope}, "
        f"SignedHeaders={signed_headers}, Signature={signature}"
    )

    conn = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
    try:
        conn.request(
            "GET",
            "/",
            headers={
                "Host": host,
                "Authorization": authorization,
                "x-amz-date": amz_date,
                "x-amz-content-sha256": payload_hash,
            },
        )
        response = conn.getresponse()
        body = response.read(512).decode("utf-8", errors="replace")
        if response.status == 200:
            return True, False, ""
        for code in ("SignatureDoesNotMatch", "InvalidAccessKeyId", "AccessDenied"):
            if code in body:
                return False, True, f"HTTP {response.status} {code}"
        # RequestTimeTooSkewed 等临时 403/429 不算凭据失配，交给轮询窗口等待时钟/服务恢复。
        return False, False, f"HTTP {response.status}"
    except (http.client.HTTPException, OSError) as exc:
        return False, False, f"连接失败：{exc}"
    finally:
        conn.close()


def redis_status() -> tuple[bool, bool, str]:
    result = run_compose("exec", "-T", "redis", "redis-cli", "ping")
    if result.returncode == 0 and result.stdout.strip() == "PONG":
        return True, False, ""
    return False, False, last_line(result.stderr or result.stdout)


def probe_once() -> tuple[bool, bool, list[str]]:
    """返回 (是否全部就绪, 是否凭据失配, 失配说明列表)；其余瞬时错误留给轮询窗口等待。"""
    checks = {"PostgreSQL": postgres_status(), "MinIO": s3_status(), "Redis": redis_status()}
    failures = [f"{name}: {err}" for name, (ok, _, err) in checks.items() if not ok]
    mismatch = any(is_mismatch for ok, is_mismatch, _ in checks.values() if not ok)
    return not failures, mismatch, failures


def wait_ready(timeout_seconds: float) -> tuple[bool, list[str]]:
    deadline = time.monotonic() + timeout_seconds
    failures: list[str] = []
    while time.monotonic() < deadline:
        ready, mismatch, failures = probe_once()
        if ready or mismatch:
            return ready, failures
        time.sleep(2)
    return False, failures


def start_infra() -> bool:
    result = run_compose("up", "-d", *INFRA_SERVICES)
    if result.returncode != 0:
        print(f"[infra-up] docker compose up -d 执行失败（不删除任何数据卷）：{last_line(result.stderr or result.stdout)}", file=sys.stderr)
        return False
    return True


def dump_logs() -> None:
    logs = run_compose("logs", "--no-color", "--tail=60", "postgres", "redis", "minio")
    print(logs.stdout + logs.stderr, file=sys.stderr)


def main() -> int:
    if not start_infra():
        dump_logs()
        return 1

    ready, failures = wait_ready(60)
    if ready:
        print("[infra-up] PostgreSQL + Redis + MinIO 就绪（数据卷已复用且凭据校验通过）")
        return 0

    print("[infra-up] 检测到旧数据卷凭据/状态未就绪：", file=sys.stderr)
    for item in failures:
        print(f"  - {item}", file=sys.stderr)
    print("[infra-up] 自动清空本地数据卷并重新初始化...", file=sys.stderr)

    down = run_compose("--profile", "worker", "down", "-v", "--remove-orphans")
    if down.returncode != 0:
        print(down.stderr or down.stdout, file=sys.stderr)
        return down.returncode
    if not start_infra():
        dump_logs()
        return 1

    ready, failures = wait_ready(90)
    if ready:
        print("[infra-up] 数据卷已重建，PostgreSQL + Redis + MinIO 就绪且凭据校验通过")
        return 0

    for item in failures:
        print(f"[infra-up] 重建后仍未就绪：{item}", file=sys.stderr)
    dump_logs()
    return 1


if __name__ == "__main__":
    sys.exit(main())
