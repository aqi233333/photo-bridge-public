"""Generate PhotoBridge's built-in LUTs and thumbnails from original formulas.

Run with Python 3.10+ from any directory. Only the catalog is read. No LUTs,
photos, profiles, fonts, or textures are used as inputs.
"""
from dataclasses import dataclass
import json
import math
from pathlib import Path
import struct
import zlib

ASSETS = Path(__file__).resolve().parents[1] / "app/src/main/assets"
GRID = 64
TILES = 8
THUMB_SIZE = 256
RGB = tuple[float, float, float]


@dataclass(frozen=True)
class Look:
    contrast: float
    saturation: float
    lift: float
    exposure: float
    shadow_tint: RGB
    highlight_tint: RGB


LOOKS = {
    "lifestyle": Look(1.10, 1.07, 0.00, 0.015, (-.012, .000, .018), (.027, .011, -.015)),
    "portrait": Look(.92, .89, .015, .025, (.015, -.005, -.010), (.035, .012, .004)),
    "street": Look(1.31, .71, .00, -.028, (-.030, .004, .022), (.017, .007, -.008)),
    "soft": Look(.76, .84, .048, .018, (.018, .006, .021), (.020, .006, .004)),
    "fresh": Look(.96, .94, .023, .046, (-.022, .029, .026), (.002, .025, .029)),
    "soft_pink": Look(.84, .81, .036, .063, (.036, -.007, .020), (.042, .006, .024)),
    "film": Look(1.17, .84, .047, -.012, (-.022, .016, .029), (.049, .031, -.032)),
    "blue_tone": Look(1.19, .94, .010, -.019, (-.037, -.006, .067), (-.035, .006, .060)),
    "cyberpunk": Look(1.29, 1.29, .012, -.010, (.023, -.044, .083), (-.051, .050, .071)),
    "teal_orange": Look(1.23, 1.04, .016, .006, (-.064, .026, .041), (.072, .032, -.061)),
    "black_gold": Look(1.41, .48, .004, -.021, (.005, .001, -.013), (.089, .043, -.068)),
}


def mix(a, b, weight):
    return a + (b - a) * weight


def smooth(value):
    value = min(1.0, max(0.0, value))
    return value * value * (3 - 2 * value)


def grade(red, green, blue, look):
    luma = .2126 * red + .7152 * green + .0722 * blue
    midtone = 4 * luma * (1 - luma)
    toned = look.lift + (1 - look.lift) * (
        luma + (look.contrast - 1) * (luma - .5) * midtone + look.exposure * midtone
    )
    blend = smooth((luma - .20) / .65)
    tint_strength = min(1.0, 5.0 * min(luma, 1.0 - luma))
    return tuple(
        toned + (value - luma) * look.saturation + tint_strength * mix(shadow, highlight, blend)
        for value, shadow, highlight in zip((red, green, blue), look.shadow_tint, look.highlight_tint)
    )


def rgb_bytes(rgb):
    return bytes(max(0, min(255, round(value * 255))) for value in rgb)


def png_chunk(kind, payload):
    return struct.pack(">I", len(payload)) + kind + payload + struct.pack(">I", zlib.crc32(kind + payload))


def write_png(path, size, rows):
    scanlines = bytearray()
    for row in rows:
        scanlines.extend(b"\x01")
        scanlines.extend(row[:3])
        scanlines.extend((value - previous) & 255 for previous, value in zip(row, row[3:]))
    header = struct.pack(">IIBBBBB", size, size, 8, 2, 0, 0, 0)
    path.write_bytes(
        b"\x89PNG\r\n\x1a\n"
        + png_chunk(b"IHDR", header)
        + png_chunk(b"IDAT", zlib.compress(scanlines, 9))
        + png_chunk(b"IEND", b"")
    )


def lut_rows(look):
    levels = [i / (GRID - 1) for i in range(GRID)]
    for tile_y in range(TILES):
        for green in levels:
            row = bytearray()
            for tile_x in range(TILES):
                blue = levels[tile_y * TILES + tile_x]
                for red in levels:
                    row.extend(rgb_bytes(grade(red, green, blue, look)))
            yield row


def landscape(x, y):
    """An original dusk scene with warm sky, cool hills and reflected light."""
    horizon = .59
    sun_distance = math.hypot((x - .64) * 1.15, y - .34)
    glow = .40 * math.exp(-22 * sun_distance**2)
    sun = 1 - smooth((sun_distance - .060) / .008)
    sky_weight = smooth(y / horizon)
    sky = tuple(
        mix(mix(top, bottom, sky_weight), light, min(1.0, glow + .94 * sun))
        for top, bottom, light in zip((.21, .40, .66), (.90, .50, .36), (1.0, .94, .72))
    )
    far_ridge = .47 + .057 * math.sin(10 * x + .8) + .031 * math.sin(25 * x)
    near_ridge = .57 + .032 * math.sin(14 * x - .6) + .021 * math.sin(33 * x)
    if y < far_ridge:
        return sky
    if y < near_ridge and y < horizon:
        return (.34 + .12 * x, .41 + .06 * x, .54 + .03 * x)
    if y < horizon:
        return (.16 + .10 * x, .29 + .04 * x, .32 + .06 * x)
    reflection = math.exp(-35 * (x - .64)**2) * math.exp(-2.8 * (y - horizon))
    ripple = .5 + .5 * math.sin(y * 243 + 12 * math.sin(x * 12))
    water = smooth((y - horizon) / (1 - horizon))
    return tuple(
        mix(mix(shore, foreground, water), warm, reflection * (.30 + .35 * ripple))
        for shore, foreground, warm in zip((.41, .56, .63), (.09, .23, .30), (.94, .62, .41))
    )


def thumb_rows(scene, look):
    for row in scene:
        yield b"".join(rgb_bytes(grade(*color, look)) for color in row)


def main():
    entries = json.loads((ASSETS / "filters/catalog.json").read_text(encoding="utf-8"))["entries"]
    by_name = {entry["lut"].removeprefix("builtin:pb_original_"): entry for entry in entries}
    if len(entries) != len(LOOKS) or by_name.keys() != LOOKS.keys():
        raise ValueError("Catalog is out of sync with built-in look definitions")
    positions = [i / (THUMB_SIZE - 1) for i in range(THUMB_SIZE)]
    scene = [[landscape(x, y) for x in positions] for y in positions]
    for name, look in LOOKS.items():
        entry = by_name[name]
        write_png(ASSETS / f"luts/pb_original_{name}.png", GRID * TILES, lut_rows(look))
        write_png(ASSETS / entry["thumb"], THUMB_SIZE, thumb_rows(scene, look))


if __name__ == "__main__":
    main()
