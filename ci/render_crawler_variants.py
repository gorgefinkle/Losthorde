#!/usr/bin/env python3
"""Render a real-texture 4x4 preview of intact and all 15 Crawler limb-loss combinations."""
import argparse
import json
import sys
from pathlib import Path
from PIL import Image, ImageDraw

sys.path.insert(0, str(Path(__file__).resolve().parent))
from render_crawler_gifs import CrawlerRenderer, crawler_compatible_texture

BITS = [
    ("left arm", "arm_left", "bone_arm_left", 1),
    ("right arm", "arm_right", "bone_arm_right", 2),
    ("left leg", "leg_left", "bone_leg_left", 4),
    ("right leg", "leg_right", "bone_leg_right", 8),
]

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--model", required=True)
    parser.add_argument("--texture", required=True)
    parser.add_argument("--output", required=True)
    args = parser.parse_args()
    model = json.loads(Path(args.model).read_text(encoding="utf-8"))
    texture = crawler_compatible_texture(Image.open(args.texture).convert("RGBA"))
    renderer = CrawlerRenderer(model, texture)
    crawl = next(a for a in model["animations"] if a["name"] == "crawl")
    variants, all_points = [], []
    for mask in range(16):
        hidden, visible = set(), set()
        missing = [label for label, limb, bone, bit in BITS if mask & bit]
        for label, limb, bone, bit in BITS:
            if mask & bit:
                hidden.add(limb)
                visible.add(bone)
            else:
                hidden.add(bone)
        faces, projected = renderer.pose_faces(crawl, 0.0, hidden_groups=hidden, visible_groups=visible)
        variants.append((missing, faces))
        all_points.extend(projected)
    if not all_points:
        raise SystemExit("No Crawler variant geometry rendered")
    min_x, max_x = min(p[0] for p in all_points), max(p[0] for p in all_points)
    min_y, max_y = min(p[1] for p in all_points), max(p[1] for p in all_points)
    scale = min(340.0/max(1.0,max_x-min_x), 172.0/max(1.0,max_y-min_y))
    center_x = (min_x+max_x)/2.0
    sheet = Image.new("RGB",(1680,1136),(232,235,231))
    for index,(missing,faces) in enumerate(variants):
        frame = renderer.frame(faces,scale,center_x,min_y,222.0)
        label = "INTACT" if not missing else "MISSING: " + " + ".join(missing).upper()
        draw=ImageDraw.Draw(frame)
        draw.rectangle((0,0,420,22),fill=(35,39,37))
        draw.text((10,5),label,fill=(245,244,232))
        sheet.paste(frame,((index%4)*420,(index//4)*284))
    output=Path(args.output)
    output.parent.mkdir(parents=True,exist_ok=True)
    sheet.save(output,optimize=True)
    print(f"Rendered all 16 Crawler limb variants to {output} ({output.stat().st_size} bytes)")

if __name__=="__main__":
    main()
