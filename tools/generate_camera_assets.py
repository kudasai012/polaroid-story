#!/usr/bin/env python3
"""Generate the original Polaroid Story world camera palette and block mesh.

No reference photograph is read or embedded. Coordinates are Minecraft model
units (0..16); +Z is the lens direction and +Y is up.
"""
from __future__ import annotations

import json
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "src/main/resources/assets/polaroid_story"
TEXTURE_DIR = ASSETS / "textures/item"
MODEL_DIR = ASSETS / "models/item"

PALETTE = {
    "cream": (0, 0, "#F2E3BD"),
    "ink": (4, 0, "#17243A"),
    "teal": (8, 0, "#2A9D8F"),
    "coral": (12, 0, "#E76F51"),
    "gold": (0, 4, "#E9C46A"),
    "glass": (4, 4, "#73C9C6"),
    "white": (8, 4, "#FFF6DC"),
    "gray": (12, 4, "#657386"),
    "deep": (0, 8, "#101827"),
    "red": (4, 8, "#B84A3A"),
    "mint": (8, 8, "#8ED6C9"),
    "sand": (12, 8, "#D7C7A5"),
}
FACES = ("down", "up", "north", "south", "west", "east")


def uv(color: str) -> list[float]:
    x, y, _ = PALETTE[color]
    # Inset by half a texel so linear filtering cannot bleed into a neighbor.
    return [x + 0.5, y + 0.5, x + 3.5, y + 3.5]


def box(elements: list[dict], name: str, start: tuple[float, float, float],
        end: tuple[float, float, float], color: str, **overrides: str) -> None:
    faces = {}
    for face in FACES:
        faces[face] = {"texture": "#palette", "uv": uv(overrides.get(face, color))}
    elements.append({"name": name, "from": list(start), "to": list(end), "faces": faces})


def transformation(rotation: list[float], translation: list[float], scale: float) -> dict:
    return {"rotation": rotation, "translation": translation, "scale": [scale, scale, scale]}


def generate() -> None:
    TEXTURE_DIR.mkdir(parents=True, exist_ok=True)
    MODEL_DIR.mkdir(parents=True, exist_ok=True)

    image = Image.new("RGBA", (16, 16), (0, 0, 0, 0))
    for x, y, hex_color in PALETTE.values():
        color = tuple(int(hex_color[i:i + 2], 16) for i in (1, 3, 5)) + (255,)
        for py in range(y, y + 4):
            for px in range(x, x + 4):
                image.putpixel((px, py), color)
    image.save(TEXTURE_DIR / "camera_world.png", optimize=True)
    (TEXTURE_DIR / "camera_world.png.mcmeta").write_text(
        json.dumps({"texture": {"blur": False, "clamp": True}}, indent=2) + "\n",
        encoding="utf-8",
    )

    e: list[dict] = []
    # Soft, chunky silhouette with a dark bumper and a warm paper-colored shell.
    box(e, "bottom_bumper", (3.2, 4.2, 5.4), (12.8, 5.4, 10.6), "ink")
    box(e, "main_shell", (3.5, 5.2, 5.5), (12.5, 11.8, 10.5), "cream",
        up="white", down="sand", north="sand")
    box(e, "top_panel", (4.2, 11.8, 6.0), (11.8, 12.4, 10.0), "white", north="sand")
    box(e, "teal_front_stripe", (4.2, 6.4, 10.5), (11.8, 7.4, 10.85), "teal")
    box(e, "coral_side_stripe", (12.5, 6.5, 6.2), (12.85, 10.8, 7.2), "coral")

    # Rear screen faces the photographer in first person.
    box(e, "rear_panel", (4.4, 6.0, 5.15), (11.6, 10.8, 5.5), "sand")
    box(e, "rear_screen_bezel", (5.0, 6.8, 4.95), (8.4, 10.0, 5.15), "ink")
    box(e, "rear_screen", (5.45, 7.25, 4.82), (7.95, 9.55, 4.95), "glass", south="mint")
    box(e, "rear_screen_pixel", (5.8, 8.8, 4.72), (7.55, 9.2, 4.82), "white")

    # Stepped square lens: deliberately blocky rather than a photographed product.
    box(e, "lens_bezel_vertical", (5.8, 5.9, 10.5), (10.2, 10.9, 12.0), "ink")
    box(e, "lens_bezel_horizontal", (5.2, 6.5, 10.5), (10.8, 10.3, 12.0), "deep")
    box(e, "lens_middle_ring", (6.2, 6.4, 12.0), (9.8, 10.4, 12.65), "gray", south="teal")
    box(e, "lens_glass", (6.7, 6.9, 12.65), (9.3, 9.9, 13.0), "glass", south="mint")
    box(e, "lens_glint", (7.0, 8.8, 13.0), (7.8, 9.6, 13.12), "white")

    box(e, "flash_base", (10.7, 9.0, 10.5), (12.2, 10.8, 11.0), "ink")
    box(e, "flash_gold", (10.9, 9.2, 11.0), (12.0, 10.6, 11.25), "gold")
    box(e, "flash_light", (11.15, 9.45, 11.25), (11.75, 10.35, 11.35), "white")

    box(e, "viewfinder_base", (4.4, 12.4, 6.2), (7.0, 14.0, 8.2), "ink")
    box(e, "viewfinder_glass", (4.8, 12.8, 5.95), (6.6, 13.6, 6.2), "glass")
    box(e, "shutter_base", (10.0, 12.4, 6.4), (11.8, 13.0, 8.0), "ink")
    box(e, "red_shutter", (10.25, 13.0, 6.65), (11.55, 13.75, 7.75), "coral", up="red")

    box(e, "left_strap_lug", (2.8, 7.0, 6.4), (3.5, 9.0, 8.0), "ink")
    box(e, "left_strap_pin", (2.55, 7.4, 6.8), (2.8, 8.6, 7.6), "gold")
    box(e, "right_strap_lug", (12.5, 7.0, 6.4), (13.2, 9.0, 8.0), "ink")
    box(e, "right_strap_pin", (13.2, 7.4, 6.8), (13.45, 8.6, 7.6), "gold")

    hand = transformation([90, 180, 0], [0, 1.5, 3.0], 0.85)
    # Selfie view: show the lens side and a substantially larger camera.
    first = transformation([0, 0, -12], [0.5, 4.5, 1.13], 0.34)
    model = {
        "parent": "minecraft:block/block",
        "gui_light": "side",
        "textures": {
            "palette": "polaroid_story:item/camera_world",
            "particle": "polaroid_story:item/camera",
        },
        "elements": e,
        "display": {
            "thirdperson_righthand": hand,
            "thirdperson_lefthand": hand,
            "firstperson_righthand": first,
            "firstperson_lefthand": first,
            "ground": transformation([0, 0, 0], [0, 4, 0], 0.55),
            "fixed": transformation([0, 0, 0], [0, 0, 0], 0.65),
            "head": transformation([0, 180, 0], [0, 13, 7], 0.8),
            "gui": transformation([30, 225, 0], [0, 0, 0], 0.625),
        },
    }
    (MODEL_DIR / "camera_world.json").write_text(
        json.dumps(model, indent=2, ensure_ascii=False) + "\n", encoding="utf-8"
    )
    print(f"Generated {len(e)} original cuboids and 16x16 palette in {ASSETS}")


if __name__ == "__main__":
    generate()
