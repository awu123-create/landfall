#!/usr/bin/env python3
"""Generate the deterministic short demo video used by the Sprint-2 seed.

The video is a 4-second 1280x720 H.264 MP4 built from the deterministic
`post-18.jpg` cover, so the demo machine does not need any online media.

Requirements:
    - ffmpeg on PATH (Windows: `winget install Gyan.FFmpeg`, then reopen the shell)
    - seed/images/post-18.jpg (run seed/generate-images.py first)

Usage:
    python seed/generate-video.py [--out seed/videos]
"""

from __future__ import annotations

import argparse
import shutil
import subprocess
import sys
from pathlib import Path


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", default="seed/videos", help="output directory (default: seed/videos)")
    parser.add_argument("--cover", default="seed/images/post-18.jpg", help="source cover image")
    args = parser.parse_args()

    ffmpeg = shutil.which("ffmpeg")
    if not ffmpeg:
        print(
            "找不到 ffmpeg。请先安装（Windows: winget install Gyan.FFmpeg），重开终端后重试。",
            file=sys.stderr,
        )
        return 1

    cover = Path(args.cover).resolve()
    if not cover.is_file():
        print(f"缺少封面图：{cover}（先运行 python seed/generate-images.py）", file=sys.stderr)
        return 1

    out_dir = Path(args.out).resolve()
    out_dir.mkdir(parents=True, exist_ok=True)
    target = out_dir / "demo-01.mp4"

    command = [
        ffmpeg,
        "-y",
        "-loop", "1",
        "-i", str(cover),
        "-t", "4",
        "-vf", "scale=1280:720:force_original_aspect_ratio=increase,crop=1280:720,format=yuv420p",
        "-r", "24",
        "-c:v", "libx264",
        "-preset", "veryfast",
        "-crf", "28",
        "-pix_fmt", "yuv420p",
        "-movflags", "+faststart",
        str(target),
    ]
    print("生成视频：", " ".join(command))
    completed = subprocess.run(command, capture_output=True, text=True)
    if completed.returncode != 0:
        print(completed.stderr[-2000:], file=sys.stderr)
        return completed.returncode
    size_kb = target.stat().st_size / 1024
    print(f"{target.name}: 1280x720 4s {size_kb:.1f} KB")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
