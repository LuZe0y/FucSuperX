"""Build Adaptive Icon layers and legacy density fallbacks from the supplied source image.

The source is intentionally kept outside the project. The generated foreground has a
108x108dp-equivalent canvas, with the extracted logo reduced to 80% of the current
foreground size and kept inside the 66x66dp adaptive-icon safe area. Background is a
full-bleed theme color.
"""

from __future__ import annotations

import argparse
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFilter


BACKGROUND = (243, 246, 252, 255)
CANVAS = 432  # 108dp at xhdpi; drawable-nodpi keeps the layer density-independent.
SAFE = 240  # 60dp, leaving 12dp inside the 66dp safe area on each side.
SUBJECT_SCALE = 0.80  # Requested reduction relative to the currently generated icon.


def move_mask(mask: np.ndarray, dx: int, dy: int) -> np.ndarray:
    moved = np.zeros_like(mask)
    src_x0 = max(0, -dx)
    src_x1 = min(mask.shape[1], mask.shape[1] - dx)
    src_y0 = max(0, -dy)
    src_y1 = min(mask.shape[0], mask.shape[0] - dy)
    dst_x0 = max(0, dx)
    dst_x1 = dst_x0 + max(0, src_x1 - src_x0)
    dst_y0 = max(0, dy)
    dst_y1 = dst_y0 + max(0, src_y1 - src_y0)
    if src_x1 > src_x0 and src_y1 > src_y0:
        moved[dst_y0:dst_y1, dst_x0:dst_x1] = mask[src_y0:src_y1, src_x0:src_x1]
    return moved


def material_segment(
    coverage: np.ndarray,
    condition: np.ndarray,
) -> np.ndarray:
    raw = np.uint8(condition & (coverage > 0)) * 255
    # Close tiny holes from the source's bevel highlights while retaining the
    # rounded geometry of the reference logo.
    closed = Image.fromarray(raw, "L").filter(ImageFilter.MaxFilter(5)).filter(ImageFilter.MinFilter(5))
    return np.minimum(np.asarray(closed, dtype=np.uint8), np.uint8(np.round(coverage * 255)))


def gradient_layer(size: tuple[int, int], top: tuple[int, int, int], bottom: tuple[int, int, int]) -> np.ndarray:
    height, width = size[1], size[0]
    y, x = np.mgrid[0:height, 0:width]
    weight = np.clip((0.65 * x / max(1, width - 1) + 0.35 * y / max(1, height - 1)), 0, 1)[..., None]
    return np.uint8(np.round(np.asarray(top) * (1 - weight) + np.asarray(bottom) * weight))


def add_material_segment(canvas: Image.Image, mask: np.ndarray, top: tuple[int, int, int], bottom: tuple[int, int, int]) -> None:
    color = gradient_layer((mask.shape[1], mask.shape[0]), top, bottom)
    fill = Image.fromarray(np.dstack((color, mask)), "RGBA")
    canvas.alpha_composite(fill)

    # Narrow bevel strokes create a soft raised edge without a hard outline.
    front = mask.astype(np.int16)
    highlight = np.clip(front - move_mask(mask, 2, 2).astype(np.int16), 0, 255).astype(np.uint8)
    shadow = np.clip(front - move_mask(mask, -2, -2).astype(np.int16), 0, 255).astype(np.uint8)
    light = Image.fromarray(np.dstack((np.full_like(color, 255), np.uint8(highlight * 0.16))), "RGBA")
    dark = Image.fromarray(np.dstack((np.zeros_like(color), np.uint8(shadow * 0.11))), "RGBA")
    canvas.alpha_composite(light)
    canvas.alpha_composite(dark)


def extract_foreground(source: Path) -> tuple[Image.Image, Image.Image, tuple[int, int, int, int], float]:
    image = Image.open(source).convert("RGBA")
    rgb = np.asarray(image, dtype=np.float32)[..., :3]
    maxc = rgb.max(axis=2)
    minc = rgb.min(axis=2)
    chroma = maxc - minc

    # Colored logo pixels distinguish themselves from the neutral white backdrop and
    # its soft gray shadow. A low threshold preserves anti-aliased colored edges.
    seed = chroma > 15
    ys, xs = np.where(seed)
    if len(xs) == 0:
        raise ValueError("Could not separate the colored logo from the white background")
    left, right = int(xs.min()), int(xs.max()) + 1
    top, bottom = int(ys.min()), int(ys.max()) + 1

    # Keep a small source-space margin so edge antialiasing is not clipped before
    # the extracted image is fitted to the adaptive-icon safe area.
    pad = max(2, int(round(max(right - left, bottom - top) * 0.012)))
    left = max(0, left - pad)
    top = max(0, top - pad)
    right = min(image.width, right + pad)
    bottom = min(image.height, bottom + pad)

    crop = image.crop((left, top, right, bottom))
    crop_rgb = np.asarray(crop, dtype=np.float32)[..., :3]
    crop_max = crop_rgb.max(axis=2)
    crop_min = crop_rgb.min(axis=2)
    crop_chroma = crop_max - crop_min

    # Estimate coverage against the white source background from the darkest
    # channel, then unmatte the RGB values. This removes the white fringe that a
    # simple chroma-to-alpha conversion leaves around colored anti-aliased edges.
    coverage = np.clip((255.0 - crop_min - 5.0) / 220.0, 0.0, 1.0)
    coverage[crop_chroma < 8.0] = 0.0
    solid = Image.fromarray(np.uint8(crop_chroma > 55) * 255, "L").filter(ImageFilter.MinFilter(5))
    coverage[np.asarray(solid) > 127] = 1.0
    alpha = np.uint8(np.round(coverage * 255))
    r, g, b = crop_rgb[..., 0], crop_rgb[..., 1], crop_rgb[..., 2]
    segments = [
        ("red", material_segment(coverage, (r > g * 1.12) & (r > b * 1.10) & (r > 80)),
         (255, 75, 83), (214, 40, 55)),
        ("green", material_segment(coverage, (g > r * 1.06) & (g > b * 1.02) & (g > 70)),
         (80, 214, 110), (28, 164, 82)),
        ("yellow", material_segment(coverage,
                                     (r > 150) & (g > 105) & (b < 150) & (r > b * 1.35) & (g > b * 1.25)),
         (255, 216, 75), (238, 166, 25)),
        # Blue is drawn last at the crossing, preserving the layered X gesture.
        ("blue", material_segment(coverage, (b > r * 1.08) & (b > g * 1.02) & (b > 80)),
         (82, 166, 242), (38, 103, 197)),
    ]
    union = np.zeros_like(alpha)
    for _, mask, _, _ in segments:
        union = np.maximum(union, mask)
    bbox_mask = Image.fromarray(union, "L")
    bbox = bbox_mask.getbbox()
    if bbox is None:
        raise ValueError("Foreground segmentation produced an empty alpha mask")

    # Build all effects at source resolution, then downsample for smooth edges.
    logo = Image.new("RGBA", (crop.width, crop.height), (0, 0, 0, 0))
    shadow = Image.fromarray(np.dstack((np.zeros((*union.shape, 3), dtype=np.uint8),
                                        np.uint8(np.clip(union.astype(np.float32) * 0.22, 0, 255)))), "RGBA")
    shadow = shadow.filter(ImageFilter.GaussianBlur(9))
    shifted_shadow = Image.new("RGBA", shadow.size, (0, 0, 0, 0))
    shifted_shadow.alpha_composite(shadow, (0, 7))
    logo.alpha_composite(shifted_shadow)
    for _, mask, top_color, bottom_color in segments:
        add_material_segment(logo, mask, top_color, bottom_color)

    # Crop away source whitespace and keep only a small transparent antialias margin.
    pad = 10
    left, top, right, bottom = bbox
    bbox = (max(0, left - pad), max(0, top - pad), min(logo.width, right + pad), min(logo.height, bottom + pad))
    rgba = logo.crop(bbox)
    alpha_bbox = rgba.getchannel("A").getbbox()
    if alpha_bbox is None:
        raise ValueError("Material foreground produced an empty alpha mask")

    scale = min(SAFE / rgba.width, SAFE / rgba.height)
    resized = rgba.resize((max(1, round(rgba.width * scale)), max(1, round(rgba.height * scale))), Image.Resampling.LANCZOS)

    # Apply the requested reduction to the already-fitted current subject. The
    # second limit keeps the result inside the safe box if source proportions or
    # rounding ever make the fitted layer exceed it.
    applied_scale = min(SUBJECT_SCALE, SAFE / max(resized.width, resized.height))
    resized = resized.resize(
        (max(1, round(resized.width * applied_scale)), max(1, round(resized.height * applied_scale))),
        Image.Resampling.LANCZOS,
    )
    foreground = Image.new("RGBA", (CANVAS, CANVAS), (0, 0, 0, 0))
    foreground.alpha_composite(resized, ((CANVAS - resized.width) // 2, (CANVAS - resized.height) // 2))

    monochrome = Image.new("RGBA", (CANVAS, CANVAS), (0, 0, 0, 0))
    silhouette = Image.new("RGBA", resized.size, (255, 255, 255, 0))
    silhouette.putalpha(resized.getchannel("A"))
    monochrome.alpha_composite(silhouette, ((CANVAS - resized.width) // 2, (CANVAS - resized.height) // 2))
    return foreground, monochrome, (left, top, right, bottom), applied_scale


def write_png(path: Path, image: Image.Image) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    image.save(path, format="PNG", optimize=True)


def make_fallbacks(project: Path, foreground: Image.Image) -> None:
    for density, size in {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}.items():
        layer = foreground.resize((size, size), Image.Resampling.LANCZOS)
        icon = Image.new("RGBA", (size, size), BACKGROUND)
        icon.alpha_composite(layer)
        write_png(project / "res" / f"mipmap-{density}" / "ic_launcher.png", icon)

        round_icon = icon.copy()
        mask = Image.new("L", (size, size), 0)
        ImageDraw.Draw(mask).ellipse((0, 0, size - 1, size - 1), fill=255)
        round_icon.putalpha(mask)
        write_png(project / "res" / f"mipmap-{density}" / "ic_launcher_round.png", round_icon)


def write_xml(project: Path) -> None:
    anydpi = project / "res" / "mipmap-anydpi-v26"
    anydpi.mkdir(parents=True, exist_ok=True)
    xml = """<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/ic_launcher_background" />
    <foreground android:drawable="@drawable/ic_launcher_foreground" />
    <monochrome android:drawable="@drawable/ic_launcher_monochrome" />
</adaptive-icon>
"""
    (anydpi / "ic_launcher.xml").write_text(xml, encoding="utf-8")
    (anydpi / "ic_launcher_round.xml").write_text(xml, encoding="utf-8")

    values = project / "res" / "values"
    values.mkdir(parents=True, exist_ok=True)
    (values / "colors.xml").write_text(
        """<?xml version="1.0" encoding="utf-8"?>
<resources>
    <!-- Full-bleed adaptive-icon background; the source image's white field is not a foreground fringe. -->
    <color name="ic_launcher_background">#F3F6FC</color>
</resources>
""",
        encoding="utf-8",
    )


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("source", type=Path)
    parser.add_argument("project", type=Path)
    args = parser.parse_args()
    foreground, monochrome, source_bbox, applied_scale = extract_foreground(args.source)
    nodpi = args.project / "res" / "drawable-nodpi"
    write_png(nodpi / "ic_launcher_foreground.png", foreground)
    write_png(nodpi / "ic_launcher_monochrome.png", monochrome)
    make_fallbacks(args.project, foreground)
    write_xml(args.project)
    print({
        "source": str(args.source.resolve()),
        "source_size": Image.open(args.source).size,
        "subject_bbox": source_bbox,
        "foreground_canvas": [CANVAS, CANVAS],
        "foreground_safe_box": SAFE,
        "subject_scale_from_current": applied_scale,
        "background": "#F3F6FC",
        "fallback_densities": ["mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi"],
    })


if __name__ == "__main__":
    main()
