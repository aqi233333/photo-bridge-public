"""Generate original procedural preview backgrounds for the live-view screen.

All three images are rendered purely from gradients, polygons and blur; no
third-party photos, fonts, or textures are read. Output: 1536x1024 JPEGs under
app/src/main/res/drawable-nodpi/.
"""

from __future__ import annotations

import math
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter

W, H = 1536, 1024
OUT = Path(__file__).resolve().parents[1] / "app/src/main/res/drawable-nodpi"


def lerp(a: float, b: float, t: float) -> float:
    return a + (b - a) * t


def gradient(w: int, h: int, stops: list[tuple[float, tuple[int, int, int]]]) -> Image.Image:
    image = Image.new("RGB", (w, h))
    pixels = bytearray()
    for y in range(h):
        p = y / max(1, h - 1)
        i = 0
        while i + 1 < len(stops) and p > stops[i + 1][0]:
            i += 1
        p0, c0 = stops[i]
        p1, c1 = stops[min(i + 1, len(stops) - 1)]
        t = 0.0 if i + 1 >= len(stops) else (p - p0) / max(1e-6, p1 - p0)
        t = max(0.0, min(1.0, t))
        row = bytes(round(lerp(c0[k], c1[k], t)) for k in range(3))
        pixels.extend(row * w)
    image.frombytes(bytes(pixels))
    return image


def glow(image: Image.Image, center: tuple[int, int], radius: int, color: tuple[int, int, int], alpha: int) -> None:
    overlay = Image.new("RGBA", image.size, (0, 0, 0, 0))
    draw = ImageDraw.Draw(overlay)
    cx, cy = center
    draw.ellipse((cx - radius, cy - radius, cx + radius, cy + radius), fill=(*color, alpha))
    overlay = overlay.filter(ImageFilter.GaussianBlur(radius * 0.55))
    image.alpha_composite(overlay.convert("RGBA")) if image.mode == "RGBA" else image.paste(
        Image.alpha_composite(image.convert("RGBA"), overlay).convert("RGB")
    )


def ridge(draw: ImageDraw.ImageDraw, points: list[tuple[int, int]], color: tuple[int, int, int, int]) -> None:
    draw.polygon(points + [(W, H), (0, H)], fill=color)


def pine(draw: ImageDraw.ImageDraw, x: int, base_y: int, h: int, color: tuple[int, int, int, int]) -> None:
    tiers = 3
    for tier in range(tiers):
        top = base_y - h + tier * h // (tiers + 1)
        half = int(h * 0.18 + tier * h * 0.07)
        bottom = base_y - tier * h // (tiers + 2)
        draw.polygon([(x, top), (x - half, bottom), (x + half, bottom)], fill=color)
    draw.rectangle((x - max(1, h // 24), base_y - h // 6, x + max(1, h // 24), base_y), fill=color)


def save(image: Image.Image, name: str) -> None:
    OUT.mkdir(parents=True, exist_ok=True)
    image.convert("RGB").save(OUT / name, "JPEG", quality=90, optimize=True, progressive=True)
    print("wrote", OUT / name, image.size)


def forest() -> None:
    base = gradient(W, H, [
        (0.00, (31, 71, 66)),
        (0.35, (86, 136, 117)),
        (0.58, (205, 215, 170)),
        (0.66, (232, 222, 180)),
        (0.70, (92, 132, 107)),
        (1.00, (18, 45, 42)),
    ]).convert("RGBA")
    glow(base, (1080, 300), 230, (255, 236, 178), 125)
    draw = ImageDraw.Draw(base, "RGBA")
    ridge(draw, [(0, 615), (180, 520), (360, 568), (560, 486), (760, 548), (960, 500), (1180, 555), (1380, 512), (1536, 560)], (84, 124, 105, 150))
    ridge(draw, [(0, 690), (210, 600), (420, 655), (640, 596), (850, 668), (1080, 610), (1300, 660), (1536, 608)], (54, 95, 78, 185))
    for i in range(46):
        x = (i * 37 + (i * i) % 53) % W
        h = 110 + (i * 29) % 90
        pine(draw, x, 760 + (i * 13) % 30, h, (24, 58, 49, 210))
    ridge(draw, [(0, 800), (240, 748), (470, 786), (720, 738), (980, 790), (1240, 750), (1536, 792)], (19, 49, 42, 235))
    for i in range(30):
        x = (i * 59 + 23) % W
        h = 150 + (i * 41) % 110
        pine(draw, x, 1024, h, (10, 32, 28, 255))
    mist = gradient(W, H, [(0.0, (0, 0, 0)), (0.62, (0, 0, 0)), (0.72, (214, 226, 198)), (0.78, (0, 0, 0)), (1.0, (0, 0, 0))]).convert("L")
    haze = Image.new("RGBA", (W, H), (225, 236, 214, 0))
    haze.putalpha(mist.point(lambda v: int(v * 0.16)))
    base = Image.alpha_composite(base, haze)
    save(base, "forest.jpg")


def snow_lake() -> None:
    base = gradient(W, H, [
        (0.00, (24, 55, 88)),
        (0.28, (84, 133, 176)),
        (0.52, (196, 220, 228)),
        (0.60, (236, 238, 226)),
        (0.62, (126, 164, 184)),
        (0.80, (55, 92, 122)),
        (1.00, (18, 42, 66)),
    ]).convert("RGBA")
    glow(base, (420, 250), 260, (255, 244, 214), 115)
    draw = ImageDraw.Draw(base, "RGBA")
    far = [(0, 600), (200, 420), (320, 485), (520, 300), (650, 470), (790, 360), (960, 520), (1120, 405), (1300, 530), (1536, 450)]
    ridge(draw, far, (106, 139, 164, 170))
    peaks = [(0, 640), (150, 520), (360, 598), (585, 330), (780, 600), (950, 445), (1150, 590), (1330, 470), (1536, 610)]
    ridge(draw, peaks, (50, 82, 112, 245))
    caps = [
        ([(540, 405), (585, 330), (640, 400), (600, 425), (570, 398), (555, 430)], (228, 238, 242, 230)),
        ([(920, 495), (950, 445), (992, 500), (958, 522), (938, 500)], (222, 234, 240, 220)),
        ([(1300, 520), (1330, 470), (1372, 528), (1342, 548), (1318, 524)], (220, 232, 238, 220)),
    ]
    for points, color in caps:
        draw.polygon(points, fill=color)
    ridge(draw, [(0, 690), (260, 612), (520, 680), (800, 628), (1080, 688), (1320, 640), (1536, 676)], (36, 64, 92, 245))
    for i in range(38):
        y = 724 + i * 7
        alpha = max(8, 72 - i)
        width = 120 + (i * 47) % 520
        x = (i * 113) % (W - width)
        draw.rounded_rectangle((x, y, x + width, y + 3), radius=2, fill=(202, 224, 236, alpha))
    band = gradient(W, H, [(0.0, (0, 0, 0)), (0.60, (0, 0, 0)), (0.64, (230, 242, 246)), (0.72, (0, 0, 0)), (1.0, (0, 0, 0))]).convert("L")
    haze = Image.new("RGBA", (W, H), (220, 238, 244, 0))
    haze.putalpha(band.point(lambda v: int(v * 0.14)))
    base = Image.alpha_composite(base, haze)
    save(base, "snow_lake.jpg")


def dusk() -> None:
    base = gradient(W, H, [
        (0.00, (26, 28, 68)),
        (0.25, (74, 64, 118)),
        (0.48, (170, 92, 116)),
        (0.62, (238, 142, 96)),
        (0.68, (250, 190, 120)),
        (0.72, (64, 58, 92)),
        (0.88, (30, 36, 72)),
        (1.00, (14, 20, 46)),
    ]).convert("RGBA")
    glow(base, (790, 650), 300, (255, 205, 130), 165)
    draw = ImageDraw.Draw(base, "RGBA")
    draw.ellipse((716, 586, 864, 734), fill=(255, 230, 172, 235))
    ridge(draw, [(0, 690), (190, 610), (390, 660), (600, 585), (820, 665), (1040, 600), (1270, 655), (1536, 595)], (78, 62, 100, 210))
    ridge(draw, [(0, 735), (240, 665), (470, 712), (700, 648), (930, 718), (1170, 660), (1390, 710), (1536, 670)], (44, 40, 76, 240))
    ridge(draw, [(0, 790), (260, 742), (520, 782), (780, 732), (1040, 786), (1300, 744), (1536, 778)], (24, 24, 52, 255))
    for i in range(44):
        y = 800 + i * 5
        t = i / 44
        width = int(180 + 700 * (1 - t) + 80 * math.sin(i * 1.7))
        x = 790 - width // 2 + int(40 * math.sin(i * 0.9))
        alpha = max(6, int(92 * (1 - t)))
        draw.rounded_rectangle((x, y, x + width, y + 3), radius=2, fill=(255, 180, 118, alpha))
    save(base, "dusk.jpg")


if __name__ == "__main__":
    forest()
    snow_lake()
    dusk()
