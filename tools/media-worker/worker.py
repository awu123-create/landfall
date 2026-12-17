#!/usr/bin/env python3
"""Landfall media-worker：拉取转码任务 → FFmpeg 切单文件 HLS → 上传切片 → 回报结果。

设计约束（与后端契约为一体）：
* 只依赖 Python 标准库 + 容器内 ffmpeg/ffprobe，不引入 pip 依赖；
* 只持有 ``X-Worker-Token`` 与后端签发的预签名地址，不接触数据库、Redis 或对象存储凭据；
* 单任务最多尝试两次（首跑 + 一次重试），全部失败才回报 ``fail``；
* 失败路径绝不触碰 ``play_mode``：改状态是后端 ``fail`` 接口的职责，worker 只描述原因。
"""

from __future__ import annotations

import hashlib
import json
import os
import signal
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
from pathlib import Path
from typing import Any

BACKEND_URL = os.environ.get("BACKEND_URL", "http://backend:8080").rstrip("/")
WORKER_TOKEN = os.environ.get("MEDIA_WORKER_TOKEN", "").strip()
POLL_SECONDS = float(os.environ.get("POLL_SECONDS", "5"))
HTTP_TIMEOUT_SECONDS = float(os.environ.get("HTTP_TIMEOUT_SECONDS", "60"))
FFMPEG = os.environ.get("FFMPEG_BIN", "ffmpeg")
FFPROBE = os.environ.get("FFPROBE_BIN", "ffprobe")
FFMPEG_TIMEOUT_SECONDS = int(os.environ.get("FFMPEG_TIMEOUT_SECONDS", "120"))
HLS_SEGMENT_SECONDS = os.environ.get("HLS_SEGMENT_SECONDS", "6")
WORK_DIR = Path(os.environ.get("WORK_DIR", "/tmp/media-worker"))
HEARTBEAT = WORK_DIR / "heartbeat"
PLAYLIST_MAX_BYTES = 64 * 1024

RUNNING = True


def log(event: str, **fields: Any) -> None:
    """结构化单行日志，便于 `docker logs` 与 grep 定位。"""
    payload = {"ts": time.strftime("%Y-%m-%dT%H:%M:%S%z"), "event": event}
    payload.update(fields)
    print(json.dumps(payload, ensure_ascii=False), flush=True)


def request_json(method: str, path: str, body: Any | None = None) -> tuple[int, Any]:
    data = None if body is None else json.dumps(body).encode("utf-8")
    request = urllib.request.Request(BACKEND_URL + path, data=data, method=method)
    request.add_header("X-Worker-Token", WORKER_TOKEN)
    if data is not None:
        request.add_header("Content-Type", "application/json")
    try:
        with urllib.request.urlopen(request, timeout=HTTP_TIMEOUT_SECONDS) as response:
            raw = response.read()
            status = response.status
    except urllib.error.HTTPError as error:
        detail = error.read().decode("utf-8", "replace")[:500]
        return error.code, detail
    if not raw:
        return status, None
    try:
        return status, json.loads(raw.decode("utf-8"))
    except json.JSONDecodeError:
        return status, raw.decode("utf-8", "replace")


def claim_job() -> dict[str, Any] | None:
    status, payload = request_json("POST", "/api/v1/internal/media/jobs/claim")
    if status == 204:
        return None
    if status == 200 and isinstance(payload, dict):
        return payload
    raise RuntimeError(f"claim 失败: HTTP {status} {payload}")


def request_upload_target(asset_id: str, sha256_hex: str) -> dict[str, Any]:
    status, payload = request_json(
        "POST", f"/api/v1/internal/media/jobs/{asset_id}/upload-target", {"sha256": sha256_hex}
    )
    if status != 200 or not isinstance(payload, dict):
        raise RuntimeError(f"upload-target 失败: HTTP {status} {payload}")
    return payload


def report_complete(asset_id: str, payload: dict[str, Any]) -> None:
    status, body = request_json("POST", f"/api/v1/internal/media/jobs/{asset_id}/complete", payload)
    if status != 204:
        raise RuntimeError(f"complete 失败: HTTP {status} {body}")


def report_fail(asset_id: str, reason: str) -> None:
    try:
        status, body = request_json(
            "POST", f"/api/v1/internal/media/jobs/{asset_id}/fail", {"reason": reason[:400]}
        )
        if status != 204:
            log("fail_report_rejected", assetId=asset_id, status=status, body=str(body)[:200])
    except Exception as error:  # noqa: BLE001 - 回报失败不能掩盖原始错误
        log("fail_report_error", assetId=asset_id, error=str(error))


def download(url: str, target: Path) -> None:
    request = urllib.request.Request(url, method="GET")
    with urllib.request.urlopen(request, timeout=HTTP_TIMEOUT_SECONDS) as response, target.open("wb") as sink:
        while chunk := response.read(1024 * 256):
            sink.write(chunk)


def put_object(target: dict[str, Any], content: bytes) -> None:
    request = urllib.request.Request(
        target["url"], data=content, method=target.get("method", "PUT")
    )
    for name, value in (target.get("headers") or {}).items():
        request.add_header(name, value)
    try:
        with urllib.request.urlopen(request, timeout=HTTP_TIMEOUT_SECONDS) as response:
            if response.status not in (200, 201):
                raise RuntimeError(f"对象存储拒绝写入: HTTP {response.status}")
    except urllib.error.HTTPError as error:
        detail = error.read().decode("utf-8", "replace")[:300]
        raise RuntimeError(f"对象存储拒绝写入: HTTP {error.code} {detail}") from error


def run_ffmpeg(source: Path, work_dir: Path) -> Path:
    """切成单文件 HLS；相对文件名保证 m3u8 里的 URI 就是 `stream.ts`。"""
    command = [
        FFMPEG,
        "-hide_banner",
        "-loglevel",
        "error",
        "-y",
        "-i",
        str(source),
        "-c:v",
        "libx264",
        "-preset",
        "veryfast",
        "-crf",
        "23",
        "-c:a",
        "aac",
        "-b:a",
        "96k",
        "-f",
        "hls",
        "-hls_time",
        str(HLS_SEGMENT_SECONDS),
        "-hls_playlist_type",
        "vod",
        "-hls_segment_type",
        "mpegts",
        "-hls_list_size",
        "0",
        "-hls_flags",
        "single_file",
        "-hls_segment_filename",
        "stream.ts",
        "stream.m3u8",
    ]
    completed = subprocess.run(
        command,
        cwd=work_dir,
        capture_output=True,
        text=True,
        timeout=FFMPEG_TIMEOUT_SECONDS,
        check=False,
    )
    if completed.returncode != 0:
        raise RuntimeError(f"ffmpeg 退出码 {completed.returncode}: {completed.stderr.strip()[:300]}")
    playlist = work_dir / "stream.m3u8"
    if not playlist.is_file():
        raise RuntimeError("ffmpeg 未产出 stream.m3u8")
    return playlist


def probe_media(source: Path) -> tuple[float | None, int | None, int | None]:
    command = [
        FFPROBE,
        "-v",
        "error",
        "-select_streams",
        "v:0",
        "-show_entries",
        "stream=width,height:format=duration",
        "-of",
        "json",
        str(source),
    ]
    completed = subprocess.run(
        command, capture_output=True, text=True, timeout=30, check=False
    )
    if completed.returncode != 0:
        log("probe_failed", stderr=completed.stderr.strip()[:200])
        return None, None, None
    try:
        payload = json.loads(completed.stdout or "{}")
    except json.JSONDecodeError:
        return None, None, None
    streams = payload.get("streams") or [{}]
    stream = streams[0] if streams else {}
    duration_raw = (payload.get("format") or {}).get("duration")
    duration = float(duration_raw) if duration_raw not in (None, "N/A") else None
    width = stream.get("width")
    height = stream.get("height")
    return duration, width, height


def process_job(job: dict[str, Any]) -> None:
    asset_id = job["assetId"]
    WORK_DIR.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=WORK_DIR, prefix="job-") as tmp:
        job_dir = Path(tmp)
        source = job_dir / "source.bin"
        log("download_start", assetId=asset_id)
        download(job["sourceUrl"], source)

        log("transcode_start", assetId=asset_id, sourceBytes=source.stat().st_size)
        playlist_path = run_ffmpeg(source, job_dir)
        segment_path = job_dir / "stream.ts"
        if not segment_path.is_file():
            raise RuntimeError("ffmpeg 未产出 stream.ts")

        playlist = playlist_path.read_text(encoding="utf-8")
        if len(playlist.encode("utf-8")) > PLAYLIST_MAX_BYTES:
            raise RuntimeError("m3u8 文本超过服务端 64KB 上限")
        if not playlist.lstrip().startswith("#EXTM3U"):
            raise RuntimeError("m3u8 缺少 #EXTM3U 头")

        segment = segment_path.read_bytes()
        digest = hashlib.sha256(segment).hexdigest()
        duration, width, height = probe_media(source)

        target = request_upload_target(asset_id, digest)
        if target.get("key") != job.get("streamKey"):
            raise RuntimeError(f"服务端签发的对象 Key 与领单不一致: {target.get('key')}")
        put_object(target, segment)

        report_complete(
            asset_id,
            {
                "playlist": playlist,
                "sizeBytes": len(segment),
                "sha256": digest,
                "durationSeconds": duration,
                "width": width,
                "height": height,
            },
        )
        log(
            "job_completed",
            assetId=asset_id,
            segmentBytes=len(segment),
            durationSeconds=duration,
            width=width,
            height=height,
        )


def handle_job(job: dict[str, Any]) -> None:
    """单任务首跑 + 一次重试；两次都失败才回报 fail。"""
    last_error: Exception | None = None
    for attempt in (1, 2):
        try:
            process_job(job)
            return
        except Exception as error:  # noqa: BLE001 - 记录后决定重试或回报失败
            last_error = error
            log("job_attempt_failed", assetId=job.get("assetId"), attempt=attempt, error=str(error)[:300])
            if attempt == 1:
                time.sleep(2)
    reason = f"worker 两次尝试均失败: {last_error}"
    report_fail(job["assetId"], reason)
    log("job_failed", assetId=job.get("assetId"), error=str(last_error)[:300])


def heartbeat() -> None:
    WORK_DIR.mkdir(parents=True, exist_ok=True)
    HEARTBEAT.write_text(str(time.time()), encoding="utf-8")


def handle_signal(signum: int, _frame: Any) -> None:
    global RUNNING
    RUNNING = False
    log("shutdown_requested", signal=signum)


def main() -> int:
    signal.signal(signal.SIGTERM, handle_signal)
    signal.signal(signal.SIGINT, handle_signal)

    if not WORKER_TOKEN:
        log("config_error", reason="MEDIA_WORKER_TOKEN 为空，worker 拒绝启动")
        return 2
    if not backend_ready():
        return 3

    log("worker_started", backend=BACKEND_URL, pollSeconds=POLL_SECONDS)
    while RUNNING:
        try:
            job = claim_job()
            if job is None:
                heartbeat()
                time.sleep(POLL_SECONDS)
                continue
            log("job_claimed", assetId=job.get("assetId"))
            handle_job(job)
        except RuntimeError as error:
            log("poll_failed", error=str(error)[:300])
            time.sleep(POLL_SECONDS)
        except Exception as error:  # noqa: BLE001 - 单次轮询异常不应让进程退出
            log("poll_unexpected_error", error=str(error)[:300])
            time.sleep(POLL_SECONDS)
        heartbeat()

    log("worker_stopped")
    return 0


def backend_ready() -> bool:
    """启动期探活：后端未就绪时不空转报错，直接退出让容器重启策略接管。"""
    for attempt in range(1, 31):
        try:
            status, _ = request_json("GET", "/api/v1/public/health")
            if status == 200:
                return True
        except Exception as error:  # noqa: BLE001
            log("backend_probe_failed", attempt=attempt, error=str(error)[:200])
        time.sleep(2)
    log("config_error", reason="后端健康检查 60 秒内未通过")
    return False


if __name__ == "__main__":
    sys.exit(main())