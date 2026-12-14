#!/usr/bin/env python3
"""从 scripts/app-icon.jpg 生成网页、PWA 与桌面快捷方式图标。

用法：
    python scripts/make-app-icons.py
    powershell -ExecutionPolicy Bypass -File scripts/make-launcher-icon.ps1

图标源是一张 JPEG 图片，Node 标准库没有图像解码，所以这里用 Pillow 做裁切缩放；
生成完网页图标后，再跑 make-launcher-icon.ps1 把 icon-512.png 转成 SuperStar.ico。
"""
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter

ROOT = Path(__file__).resolve().parent.parent
SOURCE = ROOT / "scripts" / "app-icon.jpg"
PUBLIC = ROOT / "frontend" / "public"
ICONS = PUBLIC / "icons"
RESAMPLE = Image.Resampling.LANCZOS
CORNER_RATIO = 0.22


def load_square() -> Image.Image:
    """读源图并居中裁成正方形（源图 1279x1283，只裁掉上下各 2 像素）。"""
    image = Image.open(SOURCE).convert("RGB")
    width, height = image.size
    side = min(width, height)
    left = (width - side) // 2
    top = (height - side) // 2
    return image.crop((left, top, left + side, top + side))


def rounded_mask(size: int, radius_ratio: float = CORNER_RATIO) -> Image.Image:
    """圆角矩形蒙版。4 倍超采样再缩小，避免小尺寸圆角边缘出现锯齿。"""
    scale = 4
    mask = Image.new("L", (size * scale, size * scale), 0)
    draw = ImageDraw.Draw(mask)
    radius = round(size * scale * radius_ratio)
    draw.rounded_rectangle((0, 0, size * scale - 1, size * scale - 1), radius=radius, fill=255)
    return mask.resize((size, size), RESAMPLE)


def save_rounded(square: Image.Image, size: int, path: Path) -> None:
    icon = square.resize((size, size), RESAMPLE).convert("RGBA")
    icon.putalpha(rounded_mask(size))
    icon.save(path, optimize=True)
    print(f"wrote {path.relative_to(ROOT)} ({size}x{size})")


def save_opaque(square: Image.Image, size: int, path: Path) -> None:
    """不透明方图（给 iOS 主屏图标用，系统会自己切圆角）。"""
    square.resize((size, size), RESAMPLE).save(path, optimize=True)
    print(f"wrote {path.relative_to(ROOT)} ({size}x{size})")


def save_maskable(square: Image.Image, size: int, path: Path, *, content_ratio: float) -> None:
    """不透明方图，内容缩到中间，四周用同一张图的模糊版补边。

    桌面启动器会用圆形/圆角遮罩裁切 maskable 图标（安全区只有中心 80% 圆），
    缩一点内容并羽化边缘，猫耳不会被切掉，也不会出现硬接缝。
    """
    inner_size = round(size * content_ratio)
    offset = (size - inner_size) // 2
    background = square.resize((size, size), RESAMPLE).filter(ImageFilter.GaussianBlur(size * 0.08))
    inner = square.resize((inner_size, inner_size), RESAMPLE)

    mask = Image.new("L", (inner_size, inner_size), 0)
    draw = ImageDraw.Draw(mask)
    radius = round(inner_size * 0.12)
    draw.rounded_rectangle((0, 0, inner_size - 1, inner_size - 1), radius=radius, fill=255)
    mask = mask.filter(ImageFilter.GaussianBlur(inner_size * 0.02))

    background.paste(inner, (offset, offset), mask)
    background.save(path, optimize=True)
    print(f"wrote {path.relative_to(ROOT)} ({size}x{size})")


def main() -> None:
    ICONS.mkdir(parents=True, exist_ok=True)
    square = load_square()

    save_rounded(square, 192, ICONS / "icon-192.png")
    save_rounded(square, 512, ICONS / "icon-512.png")
    # maskable 的安全区只有中心 80% 圆，内容缩到 84% 并羽化补边
    save_maskable(square, 512, ICONS / "icon-maskable-512.png", content_ratio=0.84)

    # iOS 会自己切圆角，透明边会露黑底，所以给不透明方图
    save_opaque(square, 180, PUBLIC / "apple-touch-icon.png")

    # favicon.ico 内含 16/32/48 三个尺寸
    favicon = square.resize((256, 256), RESAMPLE).convert("RGBA")
    favicon.putalpha(rounded_mask(256))
    favicon.save(PUBLIC / "favicon.ico", format="ICO", sizes=[(16, 16), (32, 32), (48, 48)])
    print("wrote frontend/public/favicon.ico (16/32/48)")


if __name__ == "__main__":
    main()
