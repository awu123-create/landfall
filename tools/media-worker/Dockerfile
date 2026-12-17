# Landfall media-worker：仅需 Python 标准库 + FFmpeg，不安装任何 pip 依赖。
# 以非 root 用户运行，工作目录固定 /tmp/media-worker（健康检查凭 heartbeat 文件判断存活）。
FROM python:3.12-alpine

RUN apk add --no-cache ffmpeg \
    && adduser -D -H -u 10001 worker \
    && mkdir -p /tmp/media-worker \
    && chown -R worker:worker /tmp/media-worker

WORKDIR /app
COPY --chown=worker:worker worker.py /app/worker.py

USER worker
ENV PYTHONUNBUFFERED=1 \
    WORK_DIR=/tmp/media-worker

HEALTHCHECK --interval=30s --timeout=5s --start-period=20s --retries=3 \
    CMD test -f /tmp/media-worker/heartbeat && find /tmp/media-worker/heartbeat -mmin -2 | grep -q heartbeat

CMD ["python", "/app/worker.py"]