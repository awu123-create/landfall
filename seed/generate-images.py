#!/usr/bin/env python3
"""Generate the deterministic demo cover images used by the sprint-1 seed data.

The script is intentionally self-contained and offline: every image is drawn from
a fixed palette, a fixed caption and a fixed pseudo-random seed, so running it
again reproduces byte-comparable *content* (JPEG encoder output is stable for the
same Pillow version). The 17 image-post covers are generated at 800x1067 (3:4);
post-18 remains the 16:9 video cover. Commit both this script and the generated
`images/*.jpg` files so the demo machine does not need Pillow installed.

Usage:
    python seed/generate-images.py [--out seed/images]

Requirements: Pillow >= 10 and a CJK font (Windows: C:/Windows/Fonts/msyh.ttc).
"""

from __future__ import annotations

import argparse
import math
import random
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

FONT_CANDIDATES = (
    "C:/Windows/Fonts/msyh.ttc",
    "C:/Windows/Fonts/msyhbd.ttc",
    "C:/Windows/Fonts/simhei.ttf",
    "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
    "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
)

# (file name, width, height, palette start, palette end, title, subtitle, tag)
SPECS = (
    ("post-01.jpg", 800, 1067, (26, 92, 122), (95, 168, 190), "青岛 · 海风", "第一次去青岛", "旅行"),
    ("post-02.jpg", 800, 1067, (86, 54, 36), (168, 116, 78), "手冲记录", "从磨豆到出杯", "咖啡"),
    ("post-03.jpg", 800, 1067, (44, 52, 74), (104, 116, 148), "老城三个转角", "城市漫游", "摄影"),
    ("post-04.jpg", 800, 1067, (58, 76, 58), (118, 148, 108), "按颜色排书", "书架整理计划", "读书"),
    ("post-05.jpg", 800, 1067, (72, 40, 60), (146, 92, 122), "周五电影清单", "一个人的晚上", "周末"),
    ("post-06.jpg", 800, 1067, (88, 72, 40), (170, 146, 96), "很配合的猫", "快门 1/250s", "摄影"),
    ("post-07.jpg", 800, 1067, (40, 62, 70), (96, 132, 144), "雨天手写笔记", "咖啡馆的下午", "咖啡"),
    ("post-08.jpg", 800, 1067, (52, 52, 60), (112, 112, 126), "桌面改造", "从凌乱到顺手", "设计"),
    ("post-09.jpg", 800, 1067, (30, 82, 96), (86, 158, 172), "海边骑行 30km", "风很大但很值", "旅行"),
    ("post-10.jpg", 800, 1067, (110, 54, 42), (190, 108, 84), "番茄意面", "十五分钟一人食", "周末"),
    ("post-11.jpg", 800, 1067, (54, 64, 84), (118, 130, 156), "这周读的三本书", "十一月读书笔记", "读书"),
    ("post-12.jpg", 800, 1067, (70, 60, 44), (142, 124, 92), "老相机的颗粒感", "iso 800", "摄影"),
    ("post-13.jpg", 800, 1067, (34, 74, 58), (92, 146, 118), "湖边露营", "周末两天一夜", "旅行"),
    ("post-14.jpg", 800, 1067, (62, 50, 34), (132, 110, 76), "露营补给清单", "仅互关好友可见", "旅行"),
    # Sprint-2：多图作品（同一作品 3 张图，按 created_at 排序）与短视频封面。
    ("post-15.jpg", 800, 1067, (40, 70, 96), (94, 146, 178), "湖边第一张", "多图 · 01", "多图"),
    ("post-16.jpg", 800, 1067, (60, 86, 70), (120, 160, 120), "帐篷与天幕", "多图 · 02", "多图"),
    ("post-17.jpg", 800, 1067, (54, 64, 86), (120, 134, 168), "夜里的灯", "多图 · 03", "多图"),
    ("post-18.jpg", 1280, 720, (36, 60, 82), (188, 120, 96), "海边的日落", "短视频封面", "短片"),
)


def load_font(size: int, bold: bool = False) -> ImageFont.FreeTypeFont | ImageFont.ImageFont:
    candidates = FONT_CANDIDATES if not bold else tuple(reversed(FONT_CANDIDATES))
    for path in candidates:
        try:
            return ImageFont.truetype(path, size=size)
        except OSError:
            continue
    return ImageFont.load_default()


def lerp(start: tuple[int, int, int], end: tuple[int, int, int], ratio: float) -> tuple[int, int, int]:
    return tuple(round(a + (b - a) * ratio) for a, b in zip(start, end, strict=True))


def draw_gradient(canvas: Image.Image, start: tuple[int, int, int], end: tuple[int, int, int]) -> None:
    draw = ImageDraw.Draw(canvas)
    width, height = canvas.size
    for y in range(height):
        draw.line([(0, y), (width, y)], fill=lerp(start, end, y / max(height - 1, 1)))


def draw_scene(canvas: Image.Image, seed: int) -> None:
    draw = ImageDraw.Draw(canvas, "RGBA")
    rng = random.Random(seed)
    width, height = canvas.size
    for _ in range(14):
        radius = rng.randint(int(width * 0.05), int(width * 0.28))
        center_x = rng.randint(0, width)
        center_y = rng.randint(0, height)
        alpha = rng.randint(14, 40)
        draw.ellipse(
            [center_x - radius, center_y - radius, center_x + radius, center_y + radius],
            fill=(255, 255, 255, alpha),
        )
    for index in range(5):
        y = int(height * (0.18 + index * 0.14))
        offset = int(math.sin(index * 1.1 + seed) * width * 0.05)
        draw.line(
            [(int(width * 0.1) + offset, y), (int(width * 0.9) + offset, y - int(height * 0.03))],
            fill=(255, 255, 255, 26),
            width=max(2, width // 260),
        )


def draw_text_block(
    canvas: Image.Image,
    title: str,
    subtitle: str,
    tag: str,
    index: int,
    total: int,
) -> None:
    draw = ImageDraw.Draw(canvas, "RGBA")
    width, height = canvas.size
    title_font = load_font(max(30, width // 16), bold=True)
    body_font = load_font(max(18, width // 32))
    meta_font = load_font(max(16, width // 42))

    pad = int(width * 0.07)
    title_y = int(height * 0.58)
    draw.text((pad, title_y), title, font=title_font, fill=(255, 255, 255, 238))
    draw.text((pad, title_y + int(width * 0.09)), subtitle, font=body_font, fill=(255, 255, 255, 190))

    chip_top = int(height * 0.79)
    chip_width = int(draw.textlength(tag, font=meta_font)) + pad
    chip_height = int(width * 0.075)
    draw.rounded_rectangle(
        [pad, chip_top, pad + chip_width, chip_top + chip_height],
        radius=chip_height // 2,
        fill=(255, 255, 255, 46),
        outline=(255, 255, 255, 90),
        width=2,
    )
    draw.text((pad + pad // 2, chip_top + chip_height // 5), tag, font=meta_font, fill=(255, 255, 255, 230))

    footer = f"Landfall 演示图 {index:02d}/{total:02d}"
    footer_width = draw.textlength(footer, font=meta_font)
    draw.text(
        (width - pad - footer_width, height - pad - int(width * 0.03)),
        footer,
        font=meta_font,
        fill=(255, 255, 255, 150),
    )


def build(spec: tuple, index: int, total: int) -> Image.Image:
    name, width, height, start, end, title, subtitle, tag = spec
    canvas = Image.new("RGB", (width, height), start)
    draw_gradient(canvas, start, end)
    draw_scene(canvas, seed=index * 97 + width)
    draw_text_block(canvas, title, subtitle, tag, index, total)
    return canvas


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", default="seed/images", help="output directory (default: seed/images)")
    parser.add_argument("--quality", type=int, default=82, help="JPEG quality (default: 82)")
    args = parser.parse_args()

    out_dir = Path(args.out).resolve()
    out_dir.mkdir(parents=True, exist_ok=True)
    total = len(SPECS)
    for index, spec in enumerate(SPECS, start=1):
        image = build(spec, index, total)
        target = out_dir / spec[0]
        image.save(target, format="JPEG", quality=args.quality, optimize=True, progressive=True)
        size_kb = target.stat().st_size / 1024
        print(f"{target.name}: {image.width}x{image.height} {size_kb:.1f} KB")
    print(f"generated {total} images into {out_dir}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
