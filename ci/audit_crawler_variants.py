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
for side in ("left","right"):
    assert groups["arm_"+side]["uuid"] in groups["torso"]["children"]
    assert groups["leg_"+side]["uuid"] in groups["root"]["children"]
    assert len(groups["arm_"+side]["children"]) == 1
    assert len(groups["leg_"+side]["children"]) == 1
print("Crawler limb-loss audit passed: all 16 appearances are representable, four bone spurs are hidden by default, and intact single-piece limbs remain unchanged.")
