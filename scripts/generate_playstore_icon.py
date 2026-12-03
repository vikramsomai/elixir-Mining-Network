"""Generate crisp 512x512 Google Play Store app icons matching Lynx Network 2.0 branding."""

from pathlib import Path
from PIL import Image, ImageDraw, ImageFilter

OUT_DIR = Path("store_assets")
SIZE = 512
SUPERSAMPLE = 4
WORK_SIZE = SIZE * SUPERSAMPLE  # 2048x2048 for razor-sharp anti-aliasing

# Brand palette from ic_launcher_foreground.xml, ic_launcher_background.xml & ic_lynx_logo_swiss.xml
BG_CHARCOAL = (13, 15, 18, 255)      # #0D0F12
HEX_FILL = (17, 20, 26, 255)         # #11141A subtle elevated tile
HEX_STROKE = (38, 44, 54, 255)       # #262C36 crisp hairline
WHITE = (255, 255, 255, 255)         # #FFFFFF
FLAME_ORANGE = (242, 84, 45, 255)    # #F2542D

# Coordinates scaled from ic_lynx_logo_swiss.xml (120x120 viewport)
SCALE = WORK_SIZE / 120.0


def scale_pts(pts, boost=1.0):
    cx = WORK_SIZE / 2.0
    cy = WORK_SIZE / 2.0
    out = []
    for x, y in pts:
        sx = cx + (x * SCALE - cx) * boost
        sy = cy + (y * SCALE - cy) * boost
        out.append((sx, sy))
    return out


# Outer Hex-Shield (from ic_lynx_logo_swiss.xml)
HEX_PTS = [
    (60, 14), (100, 37), (100, 83),
    (60, 106), (20, 83), (20, 37),
]

# Outer & inner contours of Apex Lynx Crown (120x120 viewport)
CROWN_OUTER = [
    (41.2, 34.4), (60.0, 49.8), (78.8, 34.4),
    (83.9, 60.0), (60.0, 83.9), (36.1, 60.0),
]
CROWN_INNER = [
    (46.3, 43.8), (43.8, 58.3), (60.0, 74.4),
    (76.2, 58.3), (73.7, 43.8), (60.0, 55.8),
]
CORE_DIAMOND = [
    (60.0, 59.6), (65.6, 65.1), (60.0, 70.7), (54.4, 65.1),
]


def draw_crown_and_core(canvas: Image.Image, mark_boost: float = 1.0, glow: bool = True) -> None:
    if glow:
        glow_layer = Image.new("RGBA", canvas.size, (0, 0, 0, 0))
        gd = ImageDraw.Draw(glow_layer)
        cx, cy = WORK_SIZE // 2, int(WORK_SIZE * 0.54)
        r = int(WORK_SIZE * 0.14 * mark_boost)
        gd.ellipse([cx - r, cy - r, cx + r, cy + r], fill=(242, 84, 45, 58))
        glow_layer = glow_layer.filter(ImageFilter.GaussianBlur(radius=int(WORK_SIZE * 0.045)))
        canvas.alpha_composite(glow_layer)

    # Render evenOdd crown mask
    crown_mask = Image.new("L", canvas.size, 0)
    md = ImageDraw.Draw(crown_mask)
    md.polygon(scale_pts(CROWN_OUTER, mark_boost), fill=255)
    md.polygon(scale_pts(CROWN_INNER, mark_boost), fill=0)

    white_layer = Image.new("RGBA", canvas.size, WHITE)
    canvas.paste(white_layer, (0, 0), crown_mask)

    draw = ImageDraw.Draw(canvas)
    draw.polygon(scale_pts(CORE_DIAMOND, mark_boost), fill=FLAME_ORANGE)


def build_play_icon(with_hex: bool = True) -> Image.Image:
    canvas = Image.new("RGBA", (WORK_SIZE, WORK_SIZE), BG_CHARCOAL)

    # Subtle ambient dark depth behind the mark
    ambient = Image.new("RGBA", (WORK_SIZE, WORK_SIZE), (0, 0, 0, 0))
    ad = ImageDraw.Draw(ambient)
    cx, cy = WORK_SIZE // 2, WORK_SIZE // 2
    r_amb = int(WORK_SIZE * 0.36)
    ad.ellipse([cx - r_amb, cy - r_amb, cx + r_amb, cy + r_amb], fill=(28, 34, 44, 150))
    ambient = ambient.filter(ImageFilter.GaussianBlur(radius=int(WORK_SIZE * 0.10)))
    canvas.alpha_composite(ambient)

    if with_hex:
        draw = ImageDraw.Draw(canvas)
        draw.polygon(scale_pts(HEX_PTS, boost=1.016), fill=HEX_STROKE)
        draw.polygon(scale_pts(HEX_PTS, boost=1.0), fill=HEX_FILL)
        draw_crown_and_core(canvas, mark_boost=1.08, glow=True)
    else:
        draw_crown_and_core(canvas, mark_boost=1.22, glow=True)

    # Flatten to opaque 32-bit RGBA/RGB full-bleed PNG (Google Play masks corners itself)
    out = canvas.resize((SIZE, SIZE), Image.Resampling.LANCZOS)
    return out


def build_squircle_preview(icon: Image.Image) -> Image.Image:
    preview = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
    mask = Image.new("L", (SIZE, SIZE), 0)
    md = ImageDraw.Draw(mask)
    md.rounded_rectangle([0, 0, SIZE - 1, SIZE - 1], radius=int(SIZE * 0.22), fill=255)
    preview.paste(icon, (0, 0), mask)
    return preview


def main() -> None:
    OUT_DIR.mkdir(parents=True, exist_ok=True)

    primary_icon = build_play_icon(with_hex=True)
    flat_icon = build_play_icon(with_hex=False)
    squircle_preview = build_squircle_preview(primary_icon)

    primary_path = OUT_DIR / "google_play_icon_512x512.png"
    compat_path = OUT_DIR / "icon-512x512.png"
    flat_path = OUT_DIR / "google_play_icon_flat_512x512.png"
    preview_path = OUT_DIR / "google_play_icon_preview_squircle.png"

    primary_icon.save(primary_path, format="PNG", optimize=True)
    primary_icon.save(compat_path, format="PNG", optimize=True)
    flat_icon.save(flat_path, format="PNG", optimize=True)
    squircle_preview.save(preview_path, format="PNG", optimize=True)

    for p in (primary_path, compat_path, flat_path, preview_path):
        im = Image.open(p)
        print(f"Saved {p} -> {im.size[0]}x{im.size[1]} ({im.mode}, {p.stat().st_size} bytes)")


if __name__ == "__main__":
    main()
