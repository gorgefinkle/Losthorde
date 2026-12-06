#!/usr/bin/env python3
"""Render four true 3-D camera angles for each one-limb-missing Crawler variant."""
from __future__ import annotations

import json
import math
import sys
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(Path(__file__).resolve().parent))
from render_crawler_gifs import (  # noqa: E402
    CrawlerRenderer,
    crawler_compatible_texture,
    rotate_about,
    sample_times,
    vec_sub,
    cross,
    norm,
)


def set_camera(renderer: CrawlerRenderer, camera: list[float], target: list[float]) -> None:
    renderer.camera = camera
    renderer.target = target
    forward = norm(vec_sub(target, camera))
    renderer.right = norm(cross([0.0, 1.0, 0.0], forward))
    renderer.up = norm(cross(forward, renderer.right))
    renderer.forward = forward


def save_gif(renderer, animation, hidden_group, bone_group, output: Path, closeup_target=None,
             closeup_camera=None) -> tuple[int, int]:
    hidden = {hidden_group}
    visible = {bone_group}
    times = sample_times(animation, 20)
    # This branch's base preview renderer does not implement Blockbench group
    # visibility. Filter the actual element list for this render: remove the
    # missing limb cube and all bone meshes except this limb's shaft and tip.
    original_elements = renderer.model["elements"]
    bone_names = {bone_group, bone_group.replace("bone_", "bone_tip_")}
    renderer.model["elements"] = [
        element for element in original_elements
        if element["name"] != hidden_group
        and (not element["name"].startswith("bone_") or element["name"] in bone_names)
    ]
    try:
        poses = [renderer.pose_faces(animation, t) for t in times]
    finally:
        renderer.model["elements"] = original_elements

    # Fail the preview if the requested limb is still present or its actual
    # Blockbench bone meshes are not being rendered.
    for index, (faces, projected) in enumerate(poses):
        names = {record[3] for record in faces}
        if hidden_group in names:
            raise RuntimeError(f"{hidden_group} geometry leaked into frame {index}")
        if not (names & bone_names):
            raise RuntimeError(f"{bone_group} bone geometry is not visible in frame {index}")

    if closeup_target is not None:
        bone_points = [
            point
            for faces, _ in poses
            for record in faces
            if record[3] in bone_names
            for point in record[1]
        ]
        if not bone_points:
            raise RuntimeError(f"No projected points for {bone_group}")
        min_x = min(point[0] for point in bone_points)
        max_x = max(point[0] for point in bone_points)
        min_y = min(point[1] for point in bone_points)
        max_y = max(point[1] for point in bone_points)
        centre_x = (min_x + max_x) / 2.0
        centre_y = (min_y + max_y) / 2.0
        scale = 23.0
        floor_y = 260.0
        frame_min_y = centre_y - 130.0 / scale
    else:
        all_points = [point for _, projected in poses for point in projected]
        if not all_points:
            raise RuntimeError(f"No rendered geometry for {hidden_group}")
        min_x = min(point[0] for point in all_points)
        max_x = max(point[0] for point in all_points)
        min_y = min(point[1] for point in all_points)
        max_y = max(point[1] for point in all_points)
        width = max(1.0, max_x - min_x)
        height = max(1.0, max_y - min_y)
        scale = min(340.0 / width, 172.0 / height)
        centre_x = (min_x + max_x) / 2.0
        frame_min_y = min_y
        floor_y = 222.0

    frames = [
        renderer.frame(faces, scale, centre_x, frame_min_y, floor_y)
        for faces, _ in poses
    ]
    durations = [70] * len(frames)
    paletted = [
        frame.convert("P", palette=Image.Palette.ADAPTIVE, colors=256)
        for frame in frames
    ]
    output.parent.mkdir(parents=True, exist_ok=True)
    paletted[0].save(
        output,
        save_all=True,
        append_images=paletted[1:],
        duration=durations,
        loop=0,
        optimize=False,
        disposal=2,
    )
    return len(frames), output.stat().st_size


def main() -> None:
    import argparse

    parser = argparse.ArgumentParser()
    parser.add_argument("--model", required=True)
    parser.add_argument("--texture", required=True)
    parser.add_argument("--output-dir", required=True)
    args = parser.parse_args()

    model = json.loads(Path(args.model).read_text(encoding="utf-8"))
    raw_texture = Image.open(args.texture).convert("RGBA")
    if raw_texture.size != (64, 64):
        raise SystemExit(f"Expected 64x64 vanilla zombie texture, got {raw_texture.size}")
    texture = crawler_compatible_texture(raw_texture)

    root = next(group for group in model["groups"] if group["name"] == "root")
    if root.get("rotation") != [-90, 0, 0]:
        raise SystemExit("Crawler root rotation differs from the approved horizontal pose")

    animations = {animation["name"]: animation for animation in model["animations"]}
    animation = animations.get("crawl")
    if not animation:
        raise SystemExit("Crawler crawl animation is missing")

    output_dir = Path(args.output_dir)
    manifest = []
    variants = (
        ("arm_left", "bone_arm_left", [-5.5, 22.0, 0.0], -1.0),
        ("arm_right", "bone_arm_right", [5.5, 22.0, 0.0], 1.0),
        ("leg_left", "bone_leg_left", [-2.0, 10.0, 0.0], -1.0),
        ("leg_right", "bone_leg_right", [2.0, 10.0, 0.0], 1.0),
    )
    views = (
        ("Front_Three_Quarter", "front"),
        ("Rear_Three_Quarter", "rear"),
        ("Side_Profile", "side"),
        ("Stump_Close_Up", "closeup"),
    )

    for missing_group, bone_group, local_pivot, side in variants:
        world_pivot = rotate_about(local_pivot, root["origin"], root["rotation"])
        for view_name, view_kind in views:
            closeup = view_kind == "closeup"
            target = world_pivot if closeup else [0.0, 14.0, 0.0]
            # Keep the missing limb on the camera-facing side. The mirrored
            # variants need mirrored cameras or the torso occludes the stump.
            if view_kind == "front":
                camera = [side * 48.0, 18.0, -20.0]
            elif view_kind == "rear":
                camera = [side * 48.0, 18.0, 20.0]
            elif view_kind == "side":
                camera = [side * 60.0, 18.0, 0.0]
            else:
                camera = [
                    target[0] + side * 28.0,
                    target[1] + 10.0,
                    target[2] + 18.0,
                ]

            renderer = CrawlerRenderer(model, texture)
            set_camera(renderer, camera, target)
            filename = f"Crawler_Missing_{missing_group}_{view_name}.gif"
            path = output_dir / filename
            count, size = save_gif(
                renderer,
                animation,
                missing_group,
                bone_group,
                path,
                closeup_target=target if closeup else None,
                closeup_camera=camera if closeup else None,
            )
            manifest.append({
                "file": filename,
                "missing_limb": missing_group,
                "visible_bone_group": bone_group,
                "view": view_name,
                "frames": count,
                "bytes": size,
            })
            print(f"Rendered {filename}: {count} frames, {size} bytes")

    (output_dir / "manifest.json").write_text(
        json.dumps(manifest, indent=2) + "\n", encoding="utf-8"
    )


if __name__ == "__main__":
    main()
