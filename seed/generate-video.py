#!/usr/bin/env python3
"""Generate the deterministic 4-second motion sample used by the Sprint-2 seed.

The clip is drawn offline with Pillow (sunset, moving sun/clouds/waves/birds and
a fading title), then encoded to H.264 MP4 with ffmpeg.  It intentionally does
not depend on any online media, so the demo machine only needs the committed
`seed/videos/demo-01.mp4`.

Requirements:
    - ffmpeg on PATH (Windows: `winget install Gyan.FFmpeg`, or use the
      `imageio-ffmpeg` wheel's bundled binary), and
    - Pillow plus a CJK font (Windows: C:/Windows/Fonts/msyh.ttc).

Usage:
    python seed/generate-video.py [--out seed/videos]
"""

from __future__ import annotations

import argparse
import math
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

FONT_CANDIDATES = (
    "C:/Windows/Fonts/msyh.ttc",
    "C:/Windows/Fonts/msyhbd.ttc",
    "C:/Windows/Fonts/simhei.ttf",
    "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
    "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
)


def load_font(size: int, bold: bool = False):
    candidates = FONT_CANDIDATES if not bold else tuple(reversed(FONT_CANDIDATES))
    for path in candidates:
        try:
            return ImageFont.truetype(path, size=size)
        except OSError:
            continue
    return ImageFont.load_default()


def lerp(a: tuple[int, int, int], b: tuple[int, int, int], t: float) -> tuple[int, int, int]:
    return tuple(round(x + (y - x) * t) for x, y in zip(a, b, strict=True))


def build_background(width: int, height: int) -> Image.Image:
    image = Image.new("RGB", (width, height))
    draw = ImageDraw.Draw(image)
    top = (24, 34, 70)
    mid = (120, 74, 112)
    horizon = (242, 142, 96)
    horizon_y = int(height * 0.62)
    for y in range(horizon_y):
        t = y / max(horizon_y - 1, 1)
        color = lerp(top, mid, t / 0.7) if t < 0.7 else lerp(mid, horizon, (t - 0.7) / 0.3)
        draw.line([(0, y), (width, y)], fill=color)
    # 海面
    sea_top = (18, 42, 62)
    sea_bottom = (8, 18, 34)
    for y in range(horizon_y, height):
        t = (y - horizon_y) / max(height - horizon_y - 1, 1)
        draw.line([(0, y), (width, y)], fill=lerp(sea_top, sea_bottom, t))
    return image


def draw_glow(image: Image.Image, center: tuple[int, int], radius: int, color: tuple[int, int, int], alpha: int) -> None:
    overlay = Image.new("RGBA", image.size, (0, 0, 0, 0))
    draw = ImageDraw.Draw(overlay)
    steps = 7
    for i in range(steps, 0, -1):
        r = int(radius * (0.5 + i / steps * 1.7))
        a = int(alpha * (1 - i / (steps + 1)) * 0.35)
        draw.ellipse([center[0] - r, center[1] - r, center[0] + r, center[1] + r], fill=color + (a,))
    image.alpha_composite(overlay)


def render_frames(width: int, height: int, seconds: int, fps: int) -> list[Path]:
    total = seconds * fps
    horizon_y = int(height * 0.62)
    background = build_background(width, height).convert("RGBA")
    title_font = load_font(58, bold=True)
    sub_font = load_font(24)
    meta_font = load_font(18)
    temp_dir = Path(tempfile.mkdtemp(prefix="landfall-video-"))
    frames: list[Path] = []

    for index in range(total):
        t = index / fps
        progress = index / max(total - 1, 1)
        frame = background.copy()
        overlay = Image.new("RGBA", frame.size, (0, 0, 0, 0))
        draw = ImageDraw.Draw(overlay)

        # 太阳缓慢下沉并轻微左右摆动
        sun_x = int(width * 0.5 + math.sin(progress * math.pi * 2) * width * 0.035)
        sun_y = int(height * 0.46 + progress * height * 0.05)
        draw_glow(frame, (sun_x, sun_y), 62, (255, 196, 120), 130)
        draw.ellipse([sun_x - 50, sun_y - 50, sun_x + 50, sun_y + 50], fill=(255, 214, 150, 255))

        # 云层横向漂移
        for cloud_index, (base_x, base_y, scale, speed) in enumerate(
            [(0.15, 0.18, 1.0, 0.055), (0.55, 0.28, 0.75, 0.035), (0.82, 0.12, 0.55, 0.07)]
        ):
            cx = int((base_x * width + progress * width * speed * 2) % (width + 200) - 100)
            cy = int(height * base_y + math.sin(progress * math.pi * 2 + cloud_index) * 6)
            for dx, dy, rx, ry in [(-70, 8, 90, 26), (0, 0, 110, 34), (70, 10, 80, 24)]:
                draw.ellipse(
                    [cx + int(dx * scale) - int(rx * scale), cy + int(dy * scale) - int(ry * scale),
                     cx + int(dx * scale) + int(rx * scale), cy + int(dy * scale) + int(ry * scale)],
                    fill=(255, 230, 210, 38),
                )

        # 海浪与太阳倒影
        for line_index in range(9):
            y = horizon_y + 18 + line_index * 24
            amp = 4 + line_index * 1.4
            phase = progress * math.pi * (2.2 + line_index * 0.15)
            points = []
            for x in range(0, width + 12, 12):
                points.append((x, y + math.sin(x / 60 + phase) * amp))
            alpha = 45 + line_index * 8
            draw.line(points, fill=(150, 210, 235, alpha), width=2)
        for line_index in range(7):
            y = horizon_y + 26 + line_index * 22
            width_factor = 1 - line_index / 9
            half = int(34 * width_factor + math.sin(progress * math.pi * 4 + line_index) * 8)
            draw.line(
                [(sun_x - half, y), (sun_x + half, y)],
                fill=(255, 220, 160, 50 + line_index * 8),
                width=2,
            )

        # 两只海鸟
        for bird_index, (base_y, speed, phase_shift) in enumerate([(0.30, 0.08, 0.0), (0.36, 0.06, 1.8)]):
            bx = int(width * 0.12 + progress * width * speed * 2 + phase_shift * 70) % (width + 120)
            by = int(height * base_y + math.sin(progress * math.pi * 2 + bird_index) * 12)
            draw.arc([bx - 16, by - 8, bx, by + 6], 200, 340, fill=(30, 30, 40, 220), width=2)
            draw.arc([bx, by - 8, bx + 16, by + 6], 200, 340, fill=(30, 30, 40, 220), width=2)

        # 标题淡入淡出
        fade_in = min(1.0, progress / 0.12)
        fade_out = min(1.0, (1 - progress) / 0.18)
        alpha = int(255 * min(fade_in, fade_out))
        if alpha > 0:
            title = "海边的日落"
            sub = "见屿 · 4 秒演示短片"
            tw = draw.textlength(title, font=title_font)
            sw = draw.textlength(sub, font=sub_font)
            draw.text(((width - tw) / 2, height * 0.18), title, font=title_font, fill=(255, 245, 225, alpha))
            draw.text(((width - sw) / 2, height * 0.18 + 76), sub, font=sub_font, fill=(255, 235, 215, int(alpha * 0.85)))
            draw.text((width - 130, height - 42), "Landfall", font=meta_font, fill=(255, 255, 255, int(alpha * 0.6)))

        frame = Image.alpha_composite(frame, overlay).convert("RGB")
        frame_path = temp_dir / f"frame-{index:03d}.png"
        frame.save(frame_path, format="PNG", optimize=False)
        frames.append(frame_path)
    return frames, temp_dir


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", default="seed/videos", help="output directory (default: seed/videos)")
    parser.add_argument("--width", type=int, default=1280)
    parser.add_argument("--height", type=int, default=720)
    parser.add_argument("--seconds", type=int, default=4)
    parser.add_argument("--fps", type=int, default=24)
    args = parser.parse_args()

    ffmpeg = shutil.which("ffmpeg")
    if not ffmpeg:
        print(
            "找不到 ffmpeg。请安装（Windows: winget install Gyan.FFmpeg），重开终端后重试。",
            file=sys.stderr,
        )
        return 1

    out_dir = Path(args.out).resolve()
    out_dir.mkdir(parents=True, exist_ok=True)
    target = out_dir / "demo-01.mp4"

    frames, frame_dir = render_frames(args.width, args.height, args.seconds, args.fps)
    try:
        command = [
            ffmpeg, "-y",
            "-framerate", str(args.fps),
            "-i", str(frame_dir / "frame-%03d.png"),
            "-t", str(args.seconds),
            "-c:v", "libx264",
            "-preset", "medium",
            "-crf", "23",
            "-pix_fmt", "yuv420p",
            "-movflags", "+faststart",
            str(target),
        ]
        print("生成视频：", " ".join(command))
        completed = subprocess.run(command, capture_output=True, text=True)
        if completed.returncode != 0:
            print(completed.stderr[-2500:], file=sys.stderr)
            return completed.returncode
    finally:
        shutil.rmtree(frame_dir, ignore_errors=True)

    size_kb = target.stat().st_size / 1024
    print(f"{target.name}: {args.width}x{args.height} {args.seconds}s {size_kb:.1f} KB")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
