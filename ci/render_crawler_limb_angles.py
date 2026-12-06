# Multi-angle detached-limb previews for the latest r49 crawler model.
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
    up_hint = [0.0, 1.0, 0.0]
    if abs(forward[1]) > 0.96:
        up_hint = [0.0, 0.0, 1.0]
    renderer.right = norm(cross(up_hint, forward))
    renderer.up = norm(cross(forward, renderer.right))
    renderer.forward = forward


def save_gif(renderer, animation, hidden_group, bone_group, output: Path, closeup_target=None,
             closeup_camera=None) -> tuple[int, int]:
    hidden = {hidden_group}
    visible = {bone_group}
    times = sample_times(animation, 20)
    hidden = {hidden_group}
    visible = {bone_group}
    bone_names = {bone_group, bone_group.replace("bone_", "bone_tip_")}
    poses = [
        renderer.pose_faces(animation, t, hidden_groups=hidden, visible_groups=visible)
        for t in times
    ]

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
        # Include the actual torso/hip socket in the crop, not just the free
        # bone pieces, so the preview makes physical attachment inspectable.
        socket_screen = renderer.project(closeup_target)
        bone_points.append(socket_screen)
        min_x = min(point[0] for point in bone_points)
        max_x = max(point[0] for point in bone_points)
        min_y = min(point[1] for point in bone_points)
        max_y = max(point[1] for point in bone_points)
        centre_x = (min_x + max_x) / 2.0
        centre_y = (min_y + max_y) / 2.0
        scale = 23.0
        floor_y = 250.0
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



def save_feet_underside(renderer: CrawlerRenderer, animation, output: Path) -> tuple[int, int]:
    """Render only both real sole faces from a camera below the feet."""
    # Root pitch is -90 degrees, so the model-space down-face normals point
    # toward +Z in render space.
    set_camera(renderer, [0.0, 0.0, 64.0], [0.0, 0.0, 14.0])
    times = sample_times(animation, 20)
    poses = []
    for time_value in times:
        faces, projected = renderer.pose_faces(animation, time_value)
        soles = [
            face for face in faces
            if face[3] in {"leg_left", "leg_right"} and face[4] == "down"
        ]
        names = {face[3] for face in soles}
        if names != {"leg_left", "leg_right"}:
            raise RuntimeError(
                f"Both vanilla sole faces must be visible; found {sorted(names)}"
            )
        poses.append((soles, [point for face in soles for point in face[1]]))
    all_points = [point for _, points in poses for point in points]
    min_x = min(point[0] for point in all_points)
    max_x = max(point[0] for point in all_points)
    min_y = min(point[1] for point in all_points)
    max_y = max(point[1] for point in all_points)
    width = max(1.0, max_x - min_x)
    height = max(1.0, max_y - min_y)
    scale = min(300.0 / width, 150.0 / height)
    centre_x = (min_x + max_x) / 2.0
    floor_y = 205.0
    frame_min_y = min_y
    frames = [renderer.frame(faces, scale, centre_x, frame_min_y, floor_y)
              for faces, _ in poses]
    output.parent.mkdir(parents=True, exist_ok=True)
    frames[0].save(output.with_suffix(".png"))
    paletted = [frame.convert("P", palette=Image.Palette.ADAPTIVE, colors=256)
                for frame in frames]
    durations = [70] * len(frames)
    paletted[0].save(
        output, save_all=True, append_images=paletted[1:], duration=durations,
        loop=0, optimize=False, disposal=2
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

    # Exposed arm bones must share the exact pivot and rotation of the arm
    # group they replace. A drifting pivot makes the stump look like another head.
    model_groups = {group["name"]: group for group in model["groups"]}
    for side in ("left", "right"):
        arm = model_groups["arm_" + side]
        bone = model_groups["bone_arm_" + side]
        if bone.get("origin") != arm.get("origin") or bone.get("rotation") != arm.get("rotation"):
            raise SystemExit(
                f"bone_arm_{side} must use the original arm socket pivot and orientation"
            )

    # Bone stumps are static pieces attached to the torso, not animated arms.
    for side in ("left", "right"):
        arm_group = model_groups["arm_" + side]
        bone_group = model_groups["bone_arm_" + side]
        arm_element = next(e for e in model["elements"] if e["name"] == "arm_" + side)
        if (bone_group.get("origin")[0] != arm_group.get("origin")[0]
                or bone_group.get("origin")[2] != arm_group.get("origin")[2]
                or not (arm_element["from"][1] < bone_group.get("origin")[1] < arm_element["to"][1])
                or bone_group.get("rotation") != arm_group.get("rotation")):
            raise SystemExit(f"bone_arm_{side} must stay within the original stationary arm attachment seam")
        if bone_group["uuid"] not in model_groups["torso"]["children"]:
            raise SystemExit(f"bone_arm_{side} must inherit torso movement only")
        for clip in model["animations"]:
            for animator in clip.get("animators", {}).values():
                if animator.get("name") == bone_group["name"] or animator.get("uuid") == bone_group["uuid"]:
                    raise SystemExit(f"bone_arm_{side} must not have an independent animation track")

    # The shirt hem trim must not point into the transparent lower half of
    # the vanilla zombie skin; this was the source of the black rectangle.
    expected_trim_uvs = {
        "north": [20, 30, 28, 32],
        "east": [16, 30, 20, 32],
        "south": [28, 30, 32, 32],
        "west": [32, 30, 36, 32],
        "up": [20, 16, 28, 20],
        "down": [28, 16, 32, 20],
    }
    trim_element = next(e for e in model["elements"] if e["name"] == "shirt_trim")
    for face_name, expected in expected_trim_uvs.items():
        actual = trim_element["faces"][face_name]["uv"]
        if actual != expected:
            raise SystemExit(
                f"shirt_trim.{face_name} UV mismatch: expected {expected}, got {actual}"
            )
        u0, v0, u1, v1 = expected
        if texture.crop((u0, v0, u1, v1)).getchannel("A").getextrema() != (255, 255):
            raise SystemExit(f"shirt_trim.{face_name} still samples transparent texture pixels")

    # Reject any accidental UV mapping into transparent vanilla skin
    # regions. This catches black-box regressions before a GIF can be uploaded.
    for element in model["elements"]:
        for face_name, face in element.get("faces", {}).items():
            uv = face.get("uv")
            if not uv:
                continue
            u0, v0, u1, v1 = [int(round(value)) for value in uv]
            crop = texture.crop((u0, v0, u1, v1))
            if crop.width < 1 or crop.height < 1:
                raise SystemExit(f"{element['name']}.{face_name} has an empty UV crop")
            alpha_min, alpha_max = crop.getchannel("A").getextrema()
            if alpha_min != 255:
                raise SystemExit(
                    f"{element['name']}.{face_name} samples transparent texture texels"
                )

    # Validate the feet against the vanilla adult-zombie 64x64 UV layout.
    expected_foot_uvs = {
        "leg_right": {"down": [4, 28, 8, 32], "up": [4, 16, 8, 20]},
        "leg_left": {"down": [4, 28, 8, 32], "up": [4, 16, 8, 20]},
    }
    left_leg_group = next(g for g in model["groups"] if g["name"] == "leg_left")
    if left_leg_group.get("mirror_uv") is not True:
        raise SystemExit("left leg must mirror the vanilla zombie leg UV atlas")
    for name, expected in expected_foot_uvs.items():
        element = next(e for e in model["elements"] if e["name"] == name)
        for face_name, coordinates in expected.items():
            actual = element["faces"][face_name]["uv"]
            if actual != coordinates:
                raise SystemExit(
                    f"{name}.{face_name} UV mismatch: expected {coordinates}, got {actual}"
                )

    output_dir = Path(args.output_dir)
    manifest = []
    variants = (
        ("arm_left", "bone_arm_left", [-5.5, 16.0, 0.0], -1.0),
        ("arm_right", "bone_arm_right", [5.5, 16.0, 0.0], 1.0),
        ("leg_left", "bone_leg_left", [-2.0, 13.5, 0.0], -1.0),
        ("leg_right", "bone_leg_right", [2.0, 13.5, 0.0], 1.0),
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
            # The arm shafts now project laterally out of the shoulder.
            # Use cameras across the body to show their full exposed length;
            # end-on cameras make a connected shaft look like a floating nub.
            is_arm = missing_group.startswith("arm_")
            if view_kind == "front":
                camera = ([side * 18.0, 22.0, -52.0] if is_arm
                          else [side * 48.0, 18.0, -20.0])
            elif view_kind == "rear":
                camera = ([side * 18.0, 22.0, 52.0] if is_arm
                          else [side * 48.0, 18.0, 20.0])
            elif view_kind == "side":
                camera = ([0.0, 22.0, -65.0] if is_arm
                          else [side * 60.0, 18.0, 0.0])
            else:
                camera = (
                    [target[0] + side * 10.0, target[1] + 8.0, target[2] - 28.0]
                    if is_arm else
                    [target[0] + side * 28.0, target[1] + 10.0, target[2] + 18.0]
                )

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

    feet_renderer = CrawlerRenderer(model, texture)
    feet_output = output_dir / "Crawler_Feet_Underside_UV_Check.gif"
    count, size = save_feet_underside(feet_renderer, animation, feet_output)
    manifest.append({
        "file": feet_output.name,
        "view": "feet_underside_uv_check",
        "frames": count,
        "bytes": size,
        "right_foot_down_uv": [4, 28, 8, 32],
        "left_foot_down_uv": [4, 28, 8, 32],
        "left_leg_mirror_uv": True,
    })
    (output_dir / "manifest.json").write_text(
        json.dumps(manifest, indent=2) + "\n", encoding="utf-8"
    )
    print(f"Rendered {feet_output.name}: {count} frames, {size} bytes")


if __name__ == "__main__":
    main()
