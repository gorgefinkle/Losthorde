#!/usr/bin/env python3
"""Audit Crawler attack/damage neck attachment and articulated death animation."""
import json
import math
import sys

path = sys.argv[1] if len(sys.argv) > 1 else "src/main/resources/bettermodel/models/deadstreets_crawler.bbmodel"
with open(path, encoding="utf-8") as stream:
    model = json.load(stream)

groups = {g["name"]: g for g in model["groups"]}
group_ids = {g["name"]: g["uuid"] for g in model["groups"]}
clips = {a["name"]: a for a in model["animations"]}

def values(key):
    p = key.get("data_points", [{}])[0]
    return [float(p.get(axis, 0) or 0) for axis in "xyz"]

def keys(animator, channel):
    return sorted((k for k in animator["keyframes"] if k["channel"] == channel),
                  key=lambda k: float(k["time"]))

def catmull(p0, p1, p2, p3, t):
    return [0.5 * (2*p1[i] + (-p0[i]+p2[i])*t
                   + (2*p0[i]-5*p1[i]+4*p2[i]-p3[i])*t*t
                   + (-p0[i]+3*p1[i]-3*p2[i]+p3[i])*t*t*t)
            for i in range(3)]

def sample(track, channel, time):
    ks = keys(track, channel)
    if not ks:
        return [0.0, 0.0, 0.0]
    vs = [values(k) for k in ks]
    ts = [float(k["time"]) for k in ks]
    if time <= ts[0]: return vs[0]
    if time >= ts[-1]: return vs[-1]
    for i in range(len(ts)-1):
        if ts[i] <= time <= ts[i+1]:
            u = (time-ts[i])/(ts[i+1]-ts[i])
            if ks[i].get("interpolation") == "catmullrom":
                return catmull(vs[max(0,i-1)],vs[i],vs[i+1],vs[min(len(vs)-1,i+2)],u)
            return [vs[i][j]+(vs[i+1][j]-vs[i][j])*u for j in range(3)]
    return vs[-1]

def rotate(point, angles):
    x,y,z = point
    rx,ry,rz = [math.radians(v) for v in angles]
    cx,sx,cy,sy,cz,sz = math.cos(rx),math.sin(rx),math.cos(ry),math.sin(ry),math.cos(rz),math.sin(rz)
    y,z = cx*y-sx*z, sx*y+cx*z
    x,z = cy*x+sy*z, -sy*x+cy*z
    x,y = cz*x-sz*y, sz*x+cz*y
    return [x,y,z]


head_cube = next(e for e in model["elements"] if e["name"] == "head")
torso_cube = next(e for e in model["elements"] if e["name"] == "torso")
root_group = groups["root"]
torso_group = groups["torso"]
for side in ("left", "right"):
    arm_group = groups["arm_" + side]
    arm_cube = next(e for e in model["elements"] if e["name"] == "arm_" + side)
    assert arm_group["uuid"] in torso_group["children"], f"Crawler {side} shoulder must inherit torso movement"
    assert arm_group["uuid"] not in root_group["children"], f"Crawler {side} arm must not float as a sibling of the torso"
    assert [arm_cube["to"][i]-arm_cube["from"][i] for i in range(3)] == [4,12,4], f"Crawler {side} must remain one uninterrupted arm prism"
    assert arm_cube["origin"] == arm_group["origin"], f"Crawler {side} arm pivot must remain at the shoulder"
    assert arm_cube["from"][0] <= (-4.5 if side == "left" else 3.5) and arm_cube["to"][0] >= (-3.5 if side == "left" else 4.5), f"Crawler {side} upper arm must overlap the torso at the shoulder seam"
assert head_cube["from"][1] <= torso_cube["to"][1] - 0.7, "Crawler head base must overlap the torso enough to hide the neck seam"
assert abs((head_cube["to"][1]-head_cube["from"][1])-8.0) < 1e-6, "Crawler head must preserve its 8-unit height while overlapping the torso"


bone_groups = {g["name"]: g for g in model["groups"]}
root_group = bone_groups["root"]
torso_group = bone_groups["torso"]
bone_tiles = {"bone_arm_left": 24, "bone_arm_right": 32, "bone_leg_left": 40, "bone_leg_right": 48}
for name, tile_x in bone_tiles.items():
    group = bone_groups.get(name)
    assert group is not None and group.get("visibility") is False, f"{name} must exist but stay hidden in the intact default"
    parent = torso_group if "arm" in name else root_group
    assert group["uuid"] in parent["children"], f"{name} must inherit its shoulder/hip movement"
    shaft = next(e for e in model["elements"] if e["name"] == name)
    tip = next(e for e in model["elements"] if e["name"] == "bone_tip_" + name.removeprefix("bone_"))
    assert shaft["uuid"] in group["children"] and tip["uuid"] in group["children"], f"{name} needs a shaft and exposed tip"
    assert shaft["faces"]["north"]["uv"] == [tile_x, 0, tile_x+2, 4], f"{name} shaft requires a unique bone UV tile"
    assert tip["faces"]["north"]["uv"] == [tile_x+4, 4, tile_x+6, 6], f"{name} tip requires a unique bone UV tile"
    assert all(face.get("texture") == 0 for piece in (shaft, tip) for face in piece["faces"].values())

for clip_name in ("attack", "damage", "death"):
    clip = clips.get(clip_name)
    assert clip is not None, f"Missing Crawler {clip_name} animation"
    tracks = {a["name"]: a for a in clip["animators"].values()}
    head, torso = tracks["head"], tracks["torso"]
    head_rot, head_pos = keys(head,"rotation"), keys(head,"position")
    torso_rot, torso_pos = keys(torso,"rotation"), keys(torso,"position")
    assert len(head_rot) >= 8, f"{clip_name}: head needs dense, smooth follow-through keys"
    assert len(head_pos) >= 8, f"{clip_name}: head neck pivot must follow torso translation"
    assert abs(float(head_rot[0]["time"])) < 1e-6 and abs(float(head_pos[0]["time"])) < 1e-6
    assert abs(float(head_rot[-1]["time"])-float(clip["length"])) < 1e-6
    assert abs(float(head_pos[-1]["time"])-float(clip["length"])) < 1e-6
    for key in head_pos:
        t = float(key["time"])
        angles = sample(torso,"rotation",t)
        translation = sample(torso,"position",t)
        expected = [rotate([0,12,0],angles)[i]-[0,12,0][i]+translation[i] for i in range(3)]
        actual = values(key)
        assert max(abs(expected[i]-actual[i]) for i in range(3)) < 0.08, (
            f"{clip_name}: head neck pivot is detached at {t:.3f}s (expected {expected}, got {actual})"
        )
    if clip_name == "attack":
        for bone_name in ("arm_left", "arm_right"):
            for position_key in keys(tracks[bone_name], "position"):
                assert max(abs(v) for v in values(position_key)) <= 0.05, f"attack/{bone_name}: shoulder pivot must not translate away from torso"
    if clip_name in ("attack","damage"):
        for key in head_rot:
            t = float(key["time"])
            base = sample(torso,"rotation",t)
            follow = values(key)
            assert max(abs(follow[i]-base[i]) for i in range(3)) <= 3.2, (
                f"{clip_name}: head is no longer following torso at {t:.3f}s"
            )

death = clips["death"]
assert death["loop"] == "once" and abs(float(death["length"])-1.8) < 1e-6
death_tracks = {a["name"]: a for a in death["animators"].values()}
required = {"root","head","torso","arm_left","arm_right","leg_left","leg_right"}
assert required <= death_tracks.keys(), f"Death clip missing articulated tracks: {required-death_tracks.keys()}"
for name in required:
    rot_keys = keys(death_tracks[name],"rotation")
    assert len(rot_keys) >= 6, f"Death/{name} does not animate through the collapse"
    assert abs(float(rot_keys[0]["time"])) < 1e-6
    assert abs(float(rot_keys[-1]["time"])-1.8) < 1e-6
assert len(keys(death_tracks["root"],"position")) >= 6
assert abs(values(keys(death_tracks["head"],"rotation")[-1])[1]) <= 10, "Death must keep the face directed toward the viewer"
for key in keys(death_tracks["head"], "rotation"):
    assert abs(values(key)[1]) <= 12, f"Death head yaw must not hide the face at {key['time']}s"
for bone_name in ("arm_left", "arm_right"):
    for position_key in keys(death_tracks[bone_name], "position"):
        assert max(abs(v) for v in values(position_key)) <= 0.3, f"death/{bone_name}: shoulder must remain seated against the torso"
assert max(abs(values(keys(death_tracks["arm_left"],"rotation")[-1])[2]),
           abs(values(keys(death_tracks["arm_right"],"rotation")[-1])[2])) >= 20, "Death should end with the arms released from the brace"
print("Crawler animation audit passed: neck-pivot attachment, torso-following head rotation, articulated 1.8-second death and final collapse pose.")
