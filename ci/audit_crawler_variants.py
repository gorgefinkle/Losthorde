#!/usr/bin/env python3
"""Structural audit for per-entity Crawler limb-loss groups and exposed bone UV tiles."""
import json
import sys
from pathlib import Path

model = json.loads(Path(sys.argv[1]).read_text(encoding="utf-8"))
groups = {g["name"]: g for g in model["groups"]}
elements = {e["name"]: e for e in model["elements"]}
parents = {"bone_arm_left":"torso","bone_arm_right":"torso","bone_leg_left":"root","bone_leg_right":"root"}
tiles = {"bone_arm_left":24,"bone_arm_right":32,"bone_leg_left":40,"bone_leg_right":48}
for name, parent in parents.items():
    group = groups[name]
    assert group.get("visibility") is False
    assert group["uuid"] in groups[parent]["children"]
    shaft = elements[name]
    tip = elements["bone_tip_" + name.removeprefix("bone_")]
    assert shaft["uuid"] in group["children"] and tip["uuid"] in group["children"]
    x = tiles[name]
    assert shaft["faces"]["north"]["uv"] == [x,0,x+2,4]
    assert tip["faces"]["north"]["uv"] == [x+4,4,x+6,6]
# The arm bone is a rigid replacement spur: it shares the original arm
# socket exactly, follows only the torso parent, and has no animator of its own.
all_bone_uuids = {groups[name]["uuid"] for name in (
    "bone_arm_left", "bone_arm_right", "bone_leg_left", "bone_leg_right"
)}
for side in ("left", "right"):
    arm = groups["arm_" + side]
    bone = groups["bone_arm_" + side]
    arm_element = elements["arm_" + side]
    assert bone["origin"] == arm["origin"], f"{side} shoulder bone must use the exact original shoulder pivot"
    assert bone["origin"][1] >= elements["torso"]["to"][1] - 3.0, f"{side} shoulder bone must emerge from the upper torso side, not its middle"
    assert bone["rotation"] == arm["rotation"], f"{side} shoulder bone must keep the original arm orientation"
    assert bone["uuid"] in groups["torso"]["children"], f"{side} shoulder bone must inherit torso motion only"
    for animation in model.get("animations", []):
        for animator in animation.get("animators", {}).values():
            assert animator.get("name") != bone["name"], f"{side} shoulder bone must not have independent animation"
            assert animator.get("uuid") != bone["uuid"], f"{side} shoulder bone must not have independent animation"
    shaft = elements["bone_arm_" + side]
    tip = elements["bone_tip_arm_" + side]
    assert shaft["origin"] == bone["origin"] and tip["origin"] == bone["origin"]
    shaft_size = [shaft["to"][i] - shaft["from"][i] for i in range(3)]
    tip_size = [tip["to"][i] - tip["from"][i] for i in range(3)]
    assert shaft_size[0] <= 2.6 and shaft_size[1] <= 1.1 and shaft_size[2] <= 1.1, f"{side} exposed bone shaft must remain a short lateral stump"
    assert tip_size[0] <= 1.1 and tip_size[1] <= 1.7 and tip_size[2] <= 1.4, f"{side} exposed bone tip must remain small"
    torso = elements["torso"]
    if side == "left":
        assert shaft["from"][0] < torso["from"][0] < shaft["to"][0], "left bone shaft must cross the left torso shoulder wall"
    else:
        assert shaft["from"][0] < torso["to"][0] < shaft["to"][0], "right bone shaft must cross the right torso shoulder wall"
for side in ("left","right"):
    # Each exposed leg fragment sits half a block inward from the original leg center
    # so it clears the torso edge while remaining attached to its own stump.
    inward = 0.5 if side == "left" else -0.5
    leg_bone = groups["bone_leg_"+side]
    leg_group = groups["leg_"+side]
    assert abs((leg_bone["origin"][0] - leg_group["origin"][0]) - inward) < 1e-6, f"{side} leg bone must shift 0.5 blocks toward the opposite leg"
    for animation in model.get("animations", []):
        for animator in animation.get("animators", {}).values():
            assert animator.get("uuid") != leg_bone["uuid"], f"{side} leg bone must remain static"
    assert groups["arm_"+side]["uuid"] in groups["torso"]["children"]
    assert groups["leg_"+side]["uuid"] in groups["root"]["children"]
    assert len(groups["arm_"+side]["children"]) == 1
    assert len(groups["leg_"+side]["children"]) == 1
print("Crawler limb-loss audit passed: all 16 appearances are representable, four bone spurs are hidden by default, and intact single-piece limbs remain unchanged.")
