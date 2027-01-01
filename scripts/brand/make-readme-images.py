#!/usr/bin/env python3
"""Frames the rendered screens (synthetic data) for the README. Needs Pillow.

    ./gradlew :desktopPreview:renderScreens :wearPreview:renderWatchScreens && python3 scripts/brand/make-readme-images.py

It frames phone shots from docs/screenshots/phone and watch shots from docs/screenshots/watch, so both
renders have to be current.
"""
from pathlib import Path
from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parents[2]
SHOTS, OUT = ROOT / "docs/screenshots", ROOT / "docs/images"
INK, EDGE = (22, 32, 27, 255), (120, 130, 124, 255)
PHONES = {
    "phone-today": "today-content", "phone-timeline": "timeline-content", "phone-ask": "ask-answer", "phone-detail": "detail-content",
    "phone-goals": "goals-content", "phone-insights": "insights-month", "phone-shared": "shared-content", "phone-capture": "capture-on",
}
WATCHES = {
    "watch-today": "watch-01-today-preview", "watch-tile": "watch-22-tile-preview", "watch-quickadd": "watch-08-quickadd-preview",
    "watch-afford": "watch-13-afford-preview",
}
SS = 3  # drawn larger, then scaled down for smooth edges


def framed(src: Path, width: int, radius: float, bezel: int) -> Image.Image:
    im = Image.open(src).convert("RGBA")
    w, h = width * SS, round(width * SS * im.height / im.width)
    im = im.resize((w, h), Image.LANCZOS)
    b, r = bezel * SS, radius * SS
    out = Image.new("RGBA", (w + 2 * b, h + 2 * b))
    d = ImageDraw.Draw(out)
    # The thin lighter edge keeps the frame visible on a dark page.
    d.rounded_rectangle((0, 0, out.width - 1, out.height - 1), r + b, fill=INK, outline=EDGE, width=SS)
    mask = Image.new("L", (w, h))
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, w - 1, h - 1), r, fill=255)
    out.paste(im, (b, b), mask)
    return out.resize((out.width // SS, out.height // SS), Image.LANCZOS)


for name, shot in PHONES.items():
    framed(SHOTS / "phone" / f"{shot}.png", 540, 56, 12).quantize(256, method=Image.FASTOCTREE).save(OUT / f"{name}.png", optimize=True)
for name, shot in WATCHES.items():
    framed(SHOTS / "watch" / f"{shot}.png", 420, 210, 16).quantize(256, method=Image.FASTOCTREE).save(OUT / f"{name}.png", optimize=True)
