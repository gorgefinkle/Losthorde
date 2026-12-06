#!/usr/bin/env python3
"""Render upright, texture-accurate Crawler GIFs from the Blockbench model."""
import argparse
import json
import math
from pathlib import Path
from PIL import Image, ImageDraw, ImageChops


def vec_add(a, b):
    return [a[i] + b[i] for i in range(3)]


def vec_sub(a, b):
    return [a[i] - b[i] for i in range(3)]


def dot(a, b):
    return sum(a[i] * b[i] for i in range(3))


def cross(a, b):
    return [
        a[1] * b[2] - a[2] * b[1],
        a[2] * b[0] - a[0] * b[2],
        a[0] * b[1] - a[1] * b[0],
    ]


def norm(v):
    length = math.sqrt(dot(v, v))
    return [c / length for c in v] if length else [0.0, 0.0, 0.0]


def rotate_vector(point, rotation):
    """Blockbench XYZ Euler rotation, in degrees."""
    x, y, z = point
    rx, ry, rz = [math.radians(float(v)) for v in rotation]
    cx, sx = math.cos(rx), math.sin(rx)
    cy, sy = math.cos(ry), math.sin(ry)
    cz, sz = math.cos(rz), math.sin(rz)
    # X, then Y, then Z.
    y, z = cx * y - sx * z, sx * y + cx * z
    x, z = cy * x + sy * z, -sy * x + cy * z
    x, y = cz * x - sz * y, sz * x + cz * y
    return [x, y, z]


def rotate_about(point, origin, rotation):
    return vec_add(origin, rotate_vector(vec_sub(point, origin), rotation))


def key_value(key):
    data = key.get("data_points") or [{}]
    point = data[0]
    return [float(point.get(axis, 0) or 0) for axis in ("x", "y", "z")]


def catmull(p0, p1, p2, p3, t):
    return [
        0.5 * (
            2 * p1[i]
            + (-p0[i] + p2[i]) * t
            + (2*p0[i] - 5*p1[i] + 4*p2[i] - p3[i]) * t*t
            + (-p0[i] + 3*p1[i] - 3*p2[i] + p3[i]) * t*t*t
        )
        for i in range(3)
    ]


def sample_track(animator, channel, time_value):
    if not animator:
        return [0.0, 0.0, 0.0]
    keys = sorted(
        (k for k in animator.get("keyframes", []) if k.get("channel") == channel),
        key=lambda k: float(k.get("time", 0)),
    )
    if not keys:
        return [0.0, 0.0, 0.0]
    if time_value <= float(keys[0]["time"]):
        return key_value(keys[0])
    if time_value >= float(keys[-1]["time"]):
        return key_value(keys[-1])
    for index in range(len(keys) - 1):
        left, right = keys[index], keys[index + 1]
        t0, t1 = float(left["time"]), float(right["time"])
        if t0 <= time_value <= t1:
            if t1 - t0 <= 1e-9:
                return key_value(right)
            t = (time_value - t0) / (t1 - t0)
            if left.get("interpolation") == "catmullrom":
                p0 = key_value(keys[max(0, index - 1)])
                p1 = key_value(left)
                p2 = key_value(right)
                p3 = key_value(keys[min(len(keys) - 1, index + 2)])
                return catmull(p0, p1, p2, p3, t)
            a, b = key_value(left), key_value(right)
            return [a[i] + (b[i] - a[i]) * t for i in range(3)]
    return key_value(keys[-1])


def solve_linear(matrix, rhs):
    """Small 8x8 Gaussian elimination solver for a perspective UV warp."""
    n = len(rhs)
    a = [list(matrix[i]) + [rhs[i]] for i in range(n)]
    for col in range(n):
        pivot = max(range(col, n), key=lambda row: abs(a[row][col]))
        if abs(a[pivot][col]) < 1e-10:
            raise ValueError("Degenerate face projection")
        a[col], a[pivot] = a[pivot], a[col]
        divisor = a[col][col]
        for j in range(col, n + 1):
            a[col][j] /= divisor
        for row in range(n):
            if row == col:
                continue
            factor = a[row][col]
            if factor:
                for j in range(col, n + 1):
                    a[row][j] -= factor * a[col][j]
    return [a[i][n] for i in range(n)]


def perspective_coefficients(destination, source):
    matrix, rhs = [], []
    for (x, y), (u, v) in zip(destination, source):
        matrix.append([x, y, 1, 0, 0, 0, -u*x, -u*y])
        rhs.append(u)
        matrix.append([0, 0, 0, x, y, 1, -v*x, -v*y])
        rhs.append(v)
    return solve_linear(matrix, rhs)


FACE_VERTICES = {
    "north": lambda x0,x1,y0,y1,z0,z1: [(x0,y1,z0),(x1,y1,z0),(x1,y0,z0),(x0,y0,z0)],
    "south": lambda x0,x1,y0,y1,z0,z1: [(x1,y1,z1),(x0,y1,z1),(x0,y0,z1),(x1,y0,z1)],
    "east":  lambda x0,x1,y0,y1,z0,z1: [(x1,y1,z0),(x1,y1,z1),(x1,y0,z1),(x1,y0,z0)],
    "west":  lambda x0,x1,y0,y1,z0,z1: [(x0,y1,z1),(x0,y1,z0),(x0,y0,z0),(x0,y0,z1)],
    "up":    lambda x0,x1,y0,y1,z0,z1: [(x0,y1,z1),(x1,y1,z1),(x1,y1,z0),(x0,y1,z0)],
    "down":  lambda x0,x1,y0,y1,z0,z1: [(x0,y0,z0),(x1,y0,z0),(x1,y0,z1),(x0,y0,z1)],
}


def crawler_compatible_texture(source):
    """Match the integrated BetterModel pack: add the full left-arm UV island."""
    image = source.convert("RGBA").copy()
    # Copy the 16x12 side-face UV island from the original right arm to the
    # dedicated left-arm island. Destination trails source by eight pixels.
    for y in range(12):
        for x in range(16):
            image.putpixel((32 + x, 52 + y), image.getpixel((40 + x, 20 + y)))
    # Copy the upper and lower end caps into their dedicated left-arm islands.
    for y in range(4):
        for x in range(4):
            image.putpixel((36 + x, 48 + y), image.getpixel((44 + x, 16 + y)))
            image.putpixel((40 + x, 48 + y), image.getpixel((48 + x, 16 + y)))
    for y in range(52, 64):
        for x in range(32, 48):
            if image.getpixel((x, y))[3] == 0:
                raise ValueError(f"Empty left-arm UV texel at {x},{y}")
    bone_pattern = [
        [0,1,2,3,3,2,1,0], [1,2,3,4,4,3,2,1],
        [1,2,3,4,4,3,2,1], [0,1,2,3,3,2,1,0],
        [0,1,2,3,3,2,1,0], [1,2,3,4,4,3,2,1],
        [1,2,2,3,3,2,2,1], [0,1,1,2,2,1,1,0],
    ]
    bone_palettes = [
        [(156,124,77,255),(183,153,99,255),(214,192,142,255),(234,220,183,255),(243,233,209,255)],
        [(149,118,75,255),(179,148,96,255),(210,186,136,255),(231,213,173,255),(242,230,201,255)],
        [(161,132,85,255),(188,160,106,255),(219,198,152,255),(236,223,187,255),(245,236,213,255)],
        [(151,123,80,255),(184,155,103,255),(213,191,145,255),(235,221,184,255),(244,233,208,255)],
    ]
    for tile, base_x in enumerate((24,32,40,48)):
        for y in range(8):
            for x in range(8):
                image.putpixel((base_x+x,y), bone_palettes[tile][bone_pattern[y][x]])
    return image


class CrawlerRenderer:
    def __init__(self, model, texture):
        self.model = model
        self.texture = texture.convert("RGBA")
        self.groups = {g["uuid"]: g for g in model["groups"]}
        self.group_parent = {}
        self.element_group = {}
        self.elements = {e["uuid"]: e for e in model["elements"]}
        # Low front three-quarter view: keep the crawl plane level in frame,
        # rather than looking down at the model from a steep angle.
        self.camera = [48.0, 18.0, -20.0]
        self.target = [0.0, 14.0, 0.0]
        forward = norm(vec_sub(self.target, self.camera))
        self.right = norm(cross([0.0, 1.0, 0.0], forward))
        self.up = norm(cross(forward, self.right))
        self.forward = forward

        def visit(nodes, parent=None):
            for node in nodes:
                if isinstance(node, str):
                    if node in self.elements and parent:
                        self.element_group[node] = parent
                else:
                    group_id = node["uuid"]
                    if parent:
                        self.group_parent[group_id] = parent
                    visit(node.get("children", []), group_id)
        visit(model.get("outliner", []))
        # Use the groups' own child lists as a fallback if a Blockbench outliner node omits an element.
        for group in model["groups"]:
            for child in group.get("children", []):
                if isinstance(child, str) and child in self.elements:
                    self.element_group.setdefault(child, group["uuid"])

    def group_chain(self, group_id):
        chain = []
        seen = set()
        while group_id and group_id not in seen:
            seen.add(group_id)
            group = self.groups.get(group_id)
            if not group:
                break
            chain.append(group)
            group_id = self.group_parent.get(group_id)
        return chain  # child to root, which is the correct transform order

    def transform_vertex(self, point, element, chain, animation_tracks, time_value):
        element_rotation = element.get("rotation", [0, 0, 0])
        if any(abs(float(v)) > 1e-8 for v in element_rotation):
            point = rotate_about(point, element.get("origin", [0,0,0]), element_rotation)
        for group in chain:
            animator = animation_tracks.get(group["uuid"])
            animated_rotation = sample_track(animator, "rotation", time_value)
            animated_position = sample_track(animator, "position", time_value)
            static_rotation = group.get("rotation", [0,0,0])
            rotation = [float(static_rotation[i]) + animated_rotation[i] for i in range(3)]
            point = rotate_about(point, group.get("origin", [0,0,0]), rotation)
            point = vec_add(point, animated_position)
        return point

    def project(self, point):
        relative = vec_sub(point, self.target)
        return (dot(relative, self.right), dot(relative, self.up), dot(relative, self.forward))

    def pose_faces(self, animation, time_value, hidden_groups=None, visible_groups=None):
        hidden_groups = set(hidden_groups or ())
        visible_groups = set(visible_groups or ())
        tracks = animation.get("animators", {})
        rendered = []
        all_projected = []
        for element in self.model["elements"]:
            x0,y0,z0 = [float(v) for v in element["from"]]
            x1,y1,z1 = [float(v) for v in element["to"]]
            owner = self.element_group.get(element["uuid"])
            chain = self.group_chain(owner)
            if any(group.get("name") in hidden_groups for group in chain):
                continue
            if any(group.get("visibility", True) is False and group.get("name") not in visible_groups
                   for group in chain):
                continue
            mirror_uv = any(group.get("mirror_uv", False) for group in chain)
            for face_name, make_vertices in FACE_VERTICES.items():
                uv_face_name = face_name
                if mirror_uv and face_name == "east":
                    uv_face_name = "west"
                elif mirror_uv and face_name == "west":
                    uv_face_name = "east"
                face = element.get("faces", {}).get(uv_face_name)
                if not face or "uv" not in face:
                    continue
                uv = [float(v) for v in face["uv"]]
                if uv[2] <= uv[0] or uv[3] <= uv[1]:
                    continue
                vertices = [self.transform_vertex(list(p), element, chain, tracks, time_value)
                            for p in make_vertices(x0,x1,y0,y1,z0,z1)]
                normal = cross(vec_sub(vertices[1], vertices[0]), vec_sub(vertices[2], vertices[0]))
                centre = [sum(p[i] for p in vertices)/4.0 for i in range(3)]
                if dot(normal, vec_sub(self.camera, centre)) <= 1e-7:
                    continue
                projected = [self.project(p) for p in vertices]
                all_projected.extend(projected)
                depth = sum(p[2] for p in projected) / 4.0
                rendered.append((depth, projected, uv, element["name"], face_name, mirror_uv))
        return rendered, all_projected

    def draw_face(self, canvas, face_record, scale, centre_x, min_y, floor_y):
        _, projected, uv, element_name, face_name, mirror_uv = face_record
        destination = [
            (canvas.size[0]/2 + (p[0] - centre_x) * scale,
             floor_y - (p[1] - min_y) * scale)
            for p in projected
        ]
        u0,v0,u1,v1 = uv
        crop = self.texture.crop((int(round(u0)),int(round(v0)),int(round(u1)),int(round(v1))))
        if mirror_uv:
            crop = crop.transpose(Image.Transpose.FLIP_LEFT_RIGHT)
        if crop.width < 1 or crop.height < 1:
            return
        w,h = crop.size
        source = [(0,0),(w,0),(w,h),(0,h)]
        try:
            coeff = perspective_coefficients(destination, source)
        except ValueError:
            return
        warped = crop.transform(
            canvas.size, Image.Transform.PERSPECTIVE, coeff,
            resample=Image.Resampling.NEAREST
        )
        polygon_mask = Image.new("L", canvas.size, 0)
        ImageDraw.Draw(polygon_mask).polygon(destination, fill=255)
        # Texture transparency is part of the material, not black paint.
        # Combine the projected polygon with the warped PNG alpha channel;
        # otherwise transparent zombie-skin UV islands become black boxes.
        mask = ImageChops.multiply(polygon_mask, warped.getchannel("A"))
        canvas.paste(warped.convert("RGB"), (0,0), mask)

    def frame(self, faces, scale, centre_x, min_y, floor_y):
        canvas = Image.new("RGB", (420, 260), (232, 235, 231))
        draw = ImageDraw.Draw(canvas)
        draw.rectangle((0, floor_y+7, 420, 260), fill=(207, 212, 207))
        draw.line((0, floor_y+6, 420, floor_y+6), fill=(177, 184, 179), width=2)
        shadow_width = max(75, min(290, int(scale * 17)))
        draw.ellipse((210-shadow_width//2, floor_y-2, 210+shadow_width//2, floor_y+9),
                     fill=(185, 191, 186))
        # Paint distant surfaces first, then the nearer side of the model.
        for face_record in sorted(faces, key=lambda item: item[0], reverse=True):
            self.draw_face(canvas, face_record, scale, centre_x, min_y, floor_y)
        # Keep the preview texture-only: drawing every face edge creates a wireframe
        # over the skin and makes a voxel crawler look like a rigging diagram.
        return canvas


def sample_times(animation, count):
    length = float(animation["length"])
    if animation.get("loop") == "loop":
        return [length * i / count for i in range(count)]
    return [length * i / max(1, count-1) for i in range(count)]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--model", required=True)
    parser.add_argument("--texture", required=True)
    parser.add_argument("--output-dir", required=True)
    args = parser.parse_args()

    model = json.loads(Path(args.model).read_text(encoding="utf-8"))
    raw_texture = Image.open(args.texture).convert("RGBA")
    if raw_texture.size != (64,64):
        raise SystemExit(f"Expected 64x64 zombie skin, got {raw_texture.size}")
    # Use the same populated left-arm skin that BetterModelPackHook injects.
    texture = crawler_compatible_texture(raw_texture)
    root = next((g for g in model["groups"] if g["name"] == "root"), None)
    if not root or root.get("rotation") != [-90,0,0]:
        raise SystemExit("Crawler root must retain the approved horizontal -90 degree rotation")
    names = {e["name"] for e in model["elements"]}
    if {"shoe_left","shoe_right"} & names:
        raise SystemExit("Crawler preview rejected: the model still contains separate feet")
    for side, expected_from, expected_to in (
        ("left", [-4,0,-2], [0,12,2]),
        ("right", [0,0,-2], [4,12,2]),
    ):
        element = next((e for e in model["elements"] if e["name"] == "leg_"+side), None)
        group = next((g for g in model["groups"] if g["name"] == "leg_"+side), None)
        if not element or not group or element["from"] != expected_from or element["to"] != expected_to:
            raise SystemExit(f"Crawler {side} leg is not one 4x12x4 prism")
        if group.get("children") != [element["uuid"]]:
            raise SystemExit(f"Crawler {side} leg still has attached child meshes")

    output = Path(args.output_dir)
    output.mkdir(parents=True, exist_ok=True)
    renderer = CrawlerRenderer(model, texture)
    for animation_name, filename, count, hold_frames in (
        ("crawl", "Crawler_Crawl_Corrected.gif", 20, 0),
        ("attack", "Crawler_Attack_Corrected.gif", 22, 4),
        ("damage", "Crawler_Damage_Corrected.gif", 12, 10),
        ("death", "Crawler_Death_Corrected.gif", 30, 10),
    ):
        animation = next((a for a in model["animations"] if a["name"] == animation_name), None)
        if not animation:
            raise SystemExit(f"Missing Crawler {animation_name} animation")
        times = sample_times(animation, count)
        poses = [renderer.pose_faces(animation, t) for t in times]
        all_xy = [p for _, projected in poses for p in projected]
        if not all_xy:
            raise SystemExit(f"Crawler {animation_name} has no visible rendered geometry")
        min_x = min(p[0] for p in all_xy)
        max_x = max(p[0] for p in all_xy)
        min_y = min(p[1] for p in all_xy)
        max_y = max(p[1] for p in all_xy)
        width = max(1.0, max_x - min_x)
        height = max(1.0, max_y - min_y)
        scale = min(340.0 / width, 172.0 / height)
        centre_x = (min_x + max_x) / 2.0
        floor_y = 222.0
        frames = [
            renderer.frame(faces, scale, centre_x, min_y, floor_y)
            for faces, _ in poses
        ]
        if hold_frames:
            frames.extend([frames[-1].copy() for _ in range(hold_frames)])
        durations = [max(40, int(float(animation["length"]) * 1000 / count))] * count
        if hold_frames:
            durations.extend([100] * hold_frames)
        paletted = [frame.convert("P", palette=Image.Palette.ADAPTIVE, colors=256)
                    for frame in frames]
        target = output / filename
        paletted[0].save(
            target, save_all=True, append_images=paletted[1:],
            duration=durations, loop=0, optimize=False, disposal=2
        )
        print(f"Rendered {target} ({len(frames)} frames, {target.stat().st_size} bytes, upright side/three-quarter view)")


if __name__ == "__main__":
    main()
