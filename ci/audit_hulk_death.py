#!/usr/bin/env python3
"""Offline structural and floor-contact audit for the weighted Hulk death clip."""
import json, math, sys

path = sys.argv[1] if len(sys.argv) > 1 else "src/main/resources/bettermodel/models/deadstreets_hulk.bbmodel"
with open(path, encoding="utf-8") as f:
    model = json.load(f)
clip = next(a for a in model["animations"] if a["name"] == "death")
groups = {g["uuid"]: g for g in model["groups"]}
parent = {child: g["uuid"] for g in model["groups"] for child in g["children"]}
tracks = {a["name"]: a for a in clip["animators"].values()}
required = {"root", "torso", "head", "arm_left", "arm_right", "leg_left", "leg_right"}
assert required <= tracks.keys(), f"Missing articulated death tracks: {required - tracks.keys()}"
assert abs(float(clip["length"]) - 1.8) < 1e-6

def keys(track, channel):
    return sorted((k for k in track["keyframes"] if k["channel"] == channel), key=lambda k: float(k["time"]))

def value(track, channel, t):
    ks = keys(track, channel)
    if not ks: return [0., 0., 0.]
    vs = [[float(k["data_points"][0].get(a, 0.)) for a in "xyz"] for k in ks]
    ts = [float(k["time"]) for k in ks]
    if t <= ts[0]: return vs[0]
    if t >= ts[-1]: return vs[-1]
    i = next(i for i in range(len(ts)-1) if ts[i] <= t <= ts[i+1])
    u = (t-ts[i])/(ts[i+1]-ts[i])
    if ks[i].get("interpolation") == "linear":
        return [vs[i][j] + (vs[i+1][j]-vs[i][j])*u for j in range(3)]
    p0,p1,p2,p3 = vs[max(0,i-1)],vs[i],vs[i+1],vs[min(len(vs)-1,i+2)]
    return [.5*(2*p1[j]+(-p0[j]+p2[j])*u+(2*p0[j]-5*p1[j]+4*p2[j]-p3[j])*u*u+(-p0[j]+3*p1[j]-3*p2[j]+p3[j])*u*u*u) for j in range(3)]

def mm(a,b): return [[sum(a[i][k]*b[k][j] for k in range(3)) for j in range(3)] for i in range(3)]
def mv(a,v): return [sum(a[i][k]*v[k] for k in range(3)) for i in range(3)]
def add(a,b): return [a[i]+b[i] for i in range(3)]
def sub(a,b): return [a[i]-b[i] for i in range(3)]
def rot(angles):
    x,y,z = [math.radians(v) for v in angles]
    cx,sx,cy,sy,cz,sz = math.cos(x),math.sin(x),math.cos(y),math.sin(y),math.cos(z),math.sin(z)
    rx=[[1,0,0],[0,cx,-sx],[0,sx,cx]]
    ry=[[cy,0,sy],[0,1,0],[-sy,0,cy]]
    rz=[[cz,-sz,0],[sz,cz,0],[0,0,1]]
    return mm(rz,mm(ry,rx))

def group_world(g,t,include_pos=True):
    track=tracks.get(g["name"])
    extra=value(track,"rotation",t) if track else [0.,0.,0.]
    r=rot([float(g["rotation"][i])+extra[i] for i in range(3)])
    o=[float(v) for v in g["origin"]]
    tr=sub(o,mv(r,o))
    if g["name"]=="root" and track and include_pos: tr=add(tr,value(track,"position",t))
    p=parent.get(g["uuid"])
    if p:
        pr,pt=group_world(groups[p],t,include_pos)
        tr=add(mv(pr,tr),pt); r=mm(pr,r)
    return r,tr

def element_corners(e,t):
    pts=[[x,y,z] for x in (float(e["from"][0]),float(e["to"][0]))
                   for y in (float(e["from"][1]),float(e["to"][1]))
                   for z in (float(e["from"][2]),float(e["to"][2]))]
    if e.get("rotation") and any(float(v) for v in e["rotation"]):
        r=rot(e["rotation"]); o=[float(v) for v in e.get("origin",[0,0,0])]
        pts=[add(o,mv(r,sub(p,o))) for p in pts]
    p=parent.get(e["uuid"])
    if p:
        r,tr=group_world(groups[p],t,True)
        pts=[add(mv(r,v),tr) for v in pts]
    return pts

def element_lows(t):
    return sorted((min(p[1] for p in element_corners(e,t)),e["name"]) for e in model["elements"])

root=tracks["root"]
rkeys=keys(root,"rotation")
assert len(rkeys)>=12
angle=lambda t:value(root,"rotation",t)[0]
assert abs(angle(.12))<.5 and angle(.48)>=25 and angle(.76)>=68
assert angle(.96)>=88 and angle(1.02)>90 and abs(angle(1.8)-90)<.5
assert len(keys(root,"position"))>=70
assert all(len(keys(tracks[n],"rotation"))>=12 for n in required-{"root"})
assert value(tracks["torso"],"rotation",.62)[0]>10
assert value(tracks["head"],"rotation",.48)[0]<-8
assert abs(value(tracks["head"],"rotation",1.02)[0])<=1
assert value(tracks["leg_left"],"rotation",.48)[0]<-15
assert abs(value(tracks["arm_left"],"rotation",.76)[2])>=70
assert abs(value(tracks["arm_right"],"rotation",.76)[2])>=70

# Audit head-to-torso articulation at every 10 ms sample, not only selected poses.
head_group=next(g for g in model["groups"] if g["name"]=="head")
torso_group=next(g for g in model["groups"] if g["name"]=="torso")
head_base=float(head_group["rotation"][0]); torso_base=float(torso_group["rotation"][0])
max_head_torso_delta=0.
for i in range(181):
    t=i/100.
    delta=abs((head_base+value(tracks["head"],"rotation",t)[0]) -
              (torso_base+value(tracks["torso"],"rotation",t)[0]))
    max_head_torso_delta=max(max_head_torso_delta,delta)
    assert delta<=21.0, f"Head folds into torso at {t:.2f}s (relative pitch {delta:.1f} degrees)"
    head_element=next(e for e in model["elements"] if e["name"]=="head")
    head_points=element_corners(head_element,t)
    assert all(math.isfinite(v) for point in head_points for v in point), f"Invalid head transform at {t:.2f}s"
    head_extent=[max(p[j] for p in head_points)-min(p[j] for p in head_points) for j in range(3)]
    assert sum(v>0.05 for v in head_extent)>=2, f"Head collapses at {t:.2f}s"
    for element in model["elements"]:
        points=element_corners(element,t)
        assert all(math.isfinite(v) for point in points for v in point), f"{element['name']} has an invalid transform at {t:.2f}s"
        extent=[max(p[j] for p in points)-min(p[j] for p in points) for j in range(3)]
        assert sum(v>0.05 for v in extent)>=2, f"{element['name']} collapses at {t:.2f}s"
bind_floor=element_lows(0.)[0][0]
contact_088=element_lows(.88)
contact_096=element_lows(.96)
contact_end=element_lows(1.8)
assert contact_088[0][1].startswith("shoe_"), contact_088[:3]
assert contact_096[0][1] in ("hulk_abdomen","torso"), contact_096[:3]
assert contact_end[0][1] in ("hulk_abdomen","torso"), contact_end[:3]
lo,hi=float("inf"),-float("inf")
for i in range(181):
    y=element_lows(i/100.)[0][0]
    lo=min(lo,y); hi=max(hi,y)
assert lo>=bind_floor-.18, f"Floor penetration: {lo:.3f} vs {bind_floor:.3f}"
assert hi<=bind_floor+1., f"Impact bounce too large: {hi:.3f} vs {bind_floor:.3f}"
assert element_lows(1.02)[0][0]>=bind_floor+.45
assert abs(element_lows(1.8)[0][0]-bind_floor)<=.02
print(f"Weighted Hulk death audit passed: delayed balance loss, accelerating articulated fall, boot-to-torso contact transfer, bounded impact rebound, floor-safe settle, continuous head clearance (max relative pitch {max_head_torso_delta:.1f} degrees; minimum {lo:.3f}, maximum {hi:.3f}).")
