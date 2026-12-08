#!/usr/bin/env python3
"""Render preview-only Hulk-weighted motion studies from the current Popper bbmodel.

The source .bbmodel is read-only. Preview rig corrections:
- move each forearm pivot to the actual elbow line (Y=20.5)
- split lower legs into preview-only shin pivots for the fall
These changes exist only in this renderer and are NOT written back to the model.
"""
import base64
import io
import json
import math
import random
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageEnhance, ImageFilter, ImageChops

ROOT = Path(__file__).resolve().parents[1]
MODEL_PATH = ROOT / "deadstreets_popper (1).bbmodel"
OUT = ROOT / "popper_hulk_motion_previews"
OUT.mkdir(parents=True, exist_ok=True)

W, H = 440, 520
FPS = 24
BG_TOP = (34, 43, 48)
BG_BOTTOM = (16, 22, 26)

MODEL = json.loads(MODEL_PATH.read_text(encoding="utf-8"))
ELEMENTS = {e["uuid"]: e for e in MODEL["elements"]}
GROUPS = {g["uuid"]: g for g in MODEL["groups"]}
TEX = None
if MODEL.get("textures"):
    src = MODEL["textures"][0].get("source", "")
    if src.startswith("data:image"):
        TEX = Image.open(io.BytesIO(base64.b64decode(src.split(",", 1)[1]))).convert("RGBA")

def rot_matrix(rot):
    x, y, z = [math.radians(float(v)) for v in rot]
    cx, sx = math.cos(x), math.sin(x)
    cy, sy = math.cos(y), math.sin(y)
    cz, sz = math.cos(z), math.sin(z)
    rx = np.array([[1,0,0],[0,cx,-sx],[0,sx,cx]], dtype=float)
    ry = np.array([[cy,0,sy],[0,1,0],[-sy,0,cy]], dtype=float)
    rz = np.array([[cz,-sz,0],[sz,cz,0],[0,0,1]], dtype=float)
    return rz @ ry @ rx

# Rebuild parent chains from the Blockbench outliner.
ELEMENT_CHAIN = {}
def walk_outliner(node, chain=()):
    if isinstance(node, str):
        if node in ELEMENTS:
            ELEMENT_CHAIN[node] = list(chain)
        return
    group = GROUPS.get(node.get("uuid"))
    if not group:
        return
    next_chain = chain + (group["name"],)
    for child in node.get("children", []):
        walk_outliner(child, next_chain)
for item in MODEL.get("outliner", []):
    walk_outliner(item)

ORIGINS = {g["name"]: np.array(g.get("origin", [0,0,0]), dtype=float) for g in MODEL["groups"]}
ORIGINS["forearm_r"] = np.array([10, 20.5, -1], dtype=float)
ORIGINS["forearm_l"] = np.array([-10, 20.5, -1], dtype=float)
ORIGINS["shin_r"] = np.array([4, 5, 0], dtype=float)
ORIGINS["shin_l"] = np.array([-4, 5, 0], dtype=float)

# (pivot, launch velocity, angular velocity). Values are preview-space only.
# Cubes sharing a key stay together as a recognizable anatomical section.
EXPLOSION_PARTS = {
    "enlarged zombie head": ((0,35,-1), (-28,25,8), (300,260,420)),
    "heavy square jaw": ((0,35,-1), (-28,25,8), (300,260,420)),
    "neck core": ((0,31,-1), (-15,18,0), (340,260,320)),
    "upper torso shirt block": ((0,27,0), (0,24,-4), (220,300,280)),
    "broad shoulder yoke": ((0,29,0), (0,24,-4), (220,300,280)),
    "forward shirt chest panel": ((0,27,-3), (0,24,-4), (220,300,280)),
    "front waist band": ((0,13,-3), (0,4,5), (240,340,260)),
    "central torso abdomen": ((0,17,0), (0,11,8), (240,300,220)),
    "lower forward belly voxel": ((0,14,-5), (0,11,8), (240,300,220)),
    "upper forward belly voxel": ((0,19,-5), (0,11,8), (240,300,220)),
    "lower hanging belly lip": ((0,10,-4), (0,11,8), (240,300,220)),
    "left abdomen side lobe": ((-8,16,0), (-36,20,4), (300,260,360)),
    "right abdomen side lobe": ((8,16,0), (36,20,-4), (300,260,360)),
    "right upper arm": ((10,27,0), (45,23,-4), (320,280,420)),
    "right swollen forearm": ((10,20.5,-1), (58,29,8), (380,300,500)),
    "right block hand": ((10,20.5,-1), (58,29,8), (380,300,500)),
    "left upper arm": ((-10,27,0), (-45,22,4), (320,280,420)),
    "left swollen forearm": ((-10,20.5,-1), (-58,28,-8), (380,300,500)),
    "left block hand": ((-10,20.5,-1), (-58,28,-8), (380,300,500)),
    "right upper leg": ((4,9,0), (28,16,-3), (360,260,360)),
    "right lower leg": ((4,5,0), (40,22,-5), (420,320,500)),
    "right broad foot": ((4,2,0), (52,15,-8), (380,360,540)),
    "left upper leg": ((-4,9,0), (-28,16,3), (360,260,360)),
    "left lower leg": ((-4,5,0), (-40,22,5), (420,320,500)),
    "left broad foot": ((-4,2,0), (-52,15,8), (380,360,540)),
}

def get_chain(element):
    chain = list(ELEMENT_CHAIN.get(element["uuid"], []))
    name = element.get("name", "")
    if name in ("right lower leg", "right broad foot"):
        chain.append("shin_r")
    elif name in ("left lower leg", "left broad foot"):
        chain.append("shin_l")
    return chain

def apply_pose(point, chain, pose, element=None):
    p = np.array(point, dtype=float)
    if element and element.get("rotation"):
        origin = np.array(element.get("origin", [0,0,0]), dtype=float)
        p = origin + rot_matrix(element["rotation"]) @ (p - origin)
    # Child pivots rotate first; parent transforms then carry the complete child rig.
    for name in reversed(chain):
        data = pose.get(name, {})
        origin = ORIGINS.get(name, np.zeros(3))
        r = rot_matrix(data.get("r", (0,0,0)))
        p = origin + r @ (p - origin) + np.array(data.get("p", (0,0,0)), dtype=float)

    # At the death burst, move intact pieces of the authored model as rigid,
    # textured body parts. Each part keeps its real cube geometry and UVs.
    if element is not None and "_explode_t" in pose:
        part = EXPLOSION_PARTS.get(element.get("name", ""))
        if part:
            pivot, velocity, spin = part
            elapsed = max(0.0, float(pose["_explode_t"]) - 0.98)
            if elapsed > 0.0:
                pivot_world = np.array(pivot, dtype=float)
                for group_name in reversed(chain):
                    data = pose.get(group_name, {})
                    origin = ORIGINS.get(group_name, np.zeros(3))
                    r = rot_matrix(data.get("r", (0,0,0)))
                    pivot_world = origin + r @ (pivot_world - origin) + np.array(
                        data.get("p", (0,0,0)), dtype=float)
                tumble = rot_matrix(np.array(spin, dtype=float) * elapsed)
                displacement = np.array(velocity, dtype=float) * elapsed
                displacement[1] -= 17.0 * elapsed * elapsed
                p = pivot_world + tumble @ (p - pivot_world) + displacement
    return p

def interp_pose(keys, t):
    if t <= keys[0][0]:
        return keys[0][1]
    if t >= keys[-1][0]:
        return keys[-1][1]
    for i in range(len(keys)-1):
        t0, p0 = keys[i]
        t1, p1 = keys[i+1]
        if t0 <= t <= t1:
            u = (t-t0)/(t1-t0)
            # A little faster through the power stroke than through anticipation/recovery.
            u = u*u*(3-2*u)
            out = {}
            for name in set(p0) | set(p1):
                a = p0.get(name, {})
                b = p1.get(name, {})
                da = np.array(a.get("r", (0,0,0)), dtype=float)
                db = np.array(b.get("r", (0,0,0)), dtype=float)
                pa = np.array(a.get("p", (0,0,0)), dtype=float)
                pb = np.array(b.get("p", (0,0,0)), dtype=float)
                out[name] = {"r": tuple(da + (db-da)*u), "p": tuple(pa+(pb-pa)*u)}
            return out
    return keys[-1][1]

def pose(**kwargs):
    out = {}
    for name, value in kwargs.items():
        if isinstance(value, dict):
            out[name] = value
        else:
            out[name] = {"r": value}
    return out

# Hulk-weighted movement: hold the mass in anticipation, drive through a single
# unmistakable power stroke, then let the body and arms settle with a delay.
ATTACK = [
    (0.00, pose()),
    (0.22, pose(pelvis=(0,-14,-3), chest=(-11,-20,-4), neck=(3,0,0), head=(7,0,3),
                 arm_r=(-40,0,8), forearm_r=(80,0,0),
                 arm_l=(20,0,-20), forearm_l=(46,0,0))),
    (0.37, pose(pelvis=(-4,15,2), chest=(-25,28,6), neck=(-4,0,-2), head=(3,0,-3),
                 arm_r=(70,0,3), forearm_r=(2,0,0),
                 arm_l=(27,0,-20), forearm_l=(39,0,0))),
    (0.48, pose(pelvis=(-2,20,1), chest=(-21,35,4), neck=(-2,0,-2), head=(0,0,-3),
                 arm_r=(88,0,2), forearm_r=(-3,0,0),
                 arm_l=(22,0,-16), forearm_l=(32,0,0))),
    (0.68, pose(pelvis=(5,10,-1), chest=(-6,15,0), neck=(0,0,0), head=(-4,0,2),
                 arm_r=(67,0,1), forearm_r=(10,0,0),
                 arm_l=(14,0,-10), forearm_l=(26,0,0))),
    (0.94, pose(pelvis=(3,2,0), chest=(4,6,0), head=(-2,0,0),
                 arm_r=(32,0,0), forearm_r=(29,0,0),
                 arm_l=(7,0,-7), forearm_l=(17,0,0))),
    (1.22, pose(pelvis=(0,0,0), chest=(0,0,0), neck=(0,0,0), head=(0,0,0),
                 arm_r=(0,0,0), forearm_r=(0,0,0),
                 arm_l=(0,0,0), forearm_l=(0,0,0)))
]

# A front hit throws one arm up across the body while the opposite arm lags wide.
# The chest/head recoil first; the heavy torso then overshoots and recovers.
HIT = [
    (0.00, pose()),
    (0.10, pose(root={"r":(0,0,0),"p":(0,0,3)},
                 pelvis=(10,0,0), belly=(8,0,0), chest=(42,0,0),
                 neck=(18,0,0), head=(34,0,0),
                 arm_r=(-28,0,112), forearm_r=(94,0,0),
                 arm_l=(18,0,-52), forearm_l=(40,0,0))),
    (0.24, pose(root={"r":(0,0,0),"p":(0,0,6)},
                 pelvis=(16,0,0), belly=(12,0,0), chest=(51,0,0),
                 neck=(22,0,0), head=(42,0,0),
                 arm_r=(-40,0,124), forearm_r=(105,0,0),
                 arm_l=(4,0,-62), forearm_l=(58,0,0))),
    (0.43, pose(root={"r":(0,0,0),"p":(0,0,3)},
                 pelvis=(-6,0,0), belly=(-5,0,0), chest=(-17,0,0),
                 neck=(-10,0,0), head=(-20,0,0),
                 arm_r=(14,0,70), forearm_r=(68,0,0),
                 arm_l=(-10,0,-28), forearm_l=(42,0,0))),
    (0.72, pose(root={"r":(0,0,0),"p":(0,0,1)},
                 pelvis=(4,0,0), chest=(13,0,0), neck=(7,0,0), head=(12,0,0),
                 arm_r=(6,0,34), forearm_r=(48,0,0),
                 arm_l=(2,0,-18), forearm_l=(27,0,0))),
    (1.08, pose(pelvis=(0,0,0), chest=(0,0,0), neck=(0,0,0), head=(0,0,0),
                 arm_r=(0,0,0), forearm_r=(0,0,0),
                 arm_l=(0,0,0), forearm_l=(0,0,0)))
]

# A heavy stagger, failed recovery, then a backward crash. Preview-only shin pivots
# let the knees buckle even though the production model has no knee bones.
DEATH = [
    (0.00, pose()),
    (0.14, pose(root={"r":(0,0,0),"p":(0,0,2)},
                 pelvis=(12,0,0), belly=(4,0,0), chest=(39,0,0), neck=(15,0,0), head=(30,0,0),
                 arm_r=(-20,0,108), forearm_r=(88,0,0),
                 arm_l=(30,0,-38), forearm_l=(48,0,0))),
    (0.38, pose(root={"r":(0,0,0),"p":(0,-1,5)},
                 pelvis=(20,0,0), belly=(8,0,0), chest=(48,0,0), neck=(20,0,0), head=(34,0,0),
                 arm_r=(-34,0,126), forearm_r=(102,0,0),
                 arm_l=(8,0,-70), forearm_l=(58,0,0),
                 leg_r=(28,0,8), shin_r=(82,0,0),
                 leg_l=(-10,0,-5), shin_l=(38,0,0))),
    (0.66, pose(root={"r":(42,0,0),"p":(0,-1,2)},
                 pelvis=(15,0,0), belly=(3,0,0), chest=(25,0,0), neck=(10,0,0), head=(20,0,0),
                 arm_r=(-28,0,92), forearm_r=(82,0,0),
                 arm_l=(-4,0,-50), forearm_l=(52,0,0),
                 leg_r=(34,0,5), shin_r=(78,0,0),
                 leg_l=(-18,0,-5), shin_l=(48,0,0))),
    (0.98, pose(root={"r":(86,0,0),"p":(0,4,0)},
                 pelvis=(0,0,0), belly=(0,0,0), chest=(8,0,0), neck=(2,0,0), head=(8,0,0),
                 arm_r=(-20,0,65), forearm_r=(76,0,0),
                 arm_l=(-12,0,-34), forearm_l=(56,0,0),
                 leg_r=(22,0,0), shin_r=(68,0,0),
                 leg_l=(-14,0,0), shin_l=(38,0,0))),
    (1.55, pose(root={"r":(88,0,0),"p":(0,4,0)},
                 pelvis=(0,0,0), belly=(0,0,0), chest=(3,0,0), neck=(0,0,0), head=(4,0,0),
                 arm_r=(-14,0,54), forearm_r=(68,0,0),
                 arm_l=(-8,0,-28), forearm_l=(48,0,0),
                 leg_r=(18,0,0), shin_r=(62,0,0),
                 leg_l=(-12,0,0), shin_l=(34,0,0)))
]

CLIPS = [
    ("attack_hulk_style", 1.22, ATTACK, False),
    ("hit_received_hulk_style", 1.08, HIT, False),
    ("death_explosion_hulk_style", 1.55, DEATH, True)
]

# Side-biased three-quarter view: the punch travels visibly toward screen-right,
# and the backward death fall reads as a horizontal collapse rather than foreshortening.
CAM = np.array([0.76, 0.13, -0.64], dtype=float)
CAM /= np.linalg.norm(CAM)
WORLD_UP = np.array([0,1,0], dtype=float)
VIEW_DIR = -CAM
RIGHT = np.cross(VIEW_DIR, WORLD_UP)
RIGHT /= np.linalg.norm(RIGHT)
UP = np.cross(RIGHT, VIEW_DIR)
UP /= np.linalg.norm(UP)
LIGHT = np.array([-0.45, 0.78, -0.45], dtype=float)
LIGHT /= np.linalg.norm(LIGHT)

def project(p, scale, center):
    x = float(np.dot(p, RIGHT))
    y = float(np.dot(p, UP))
    d = float(np.dot(p, CAM))
    return (center[0] + x*scale, center[1] - y*scale), d

# Every face polygon is ordered [top-left, bottom-left, bottom-right, top-right]
# as seen from outside. face_transform maps these four vertices to the stored
# UV rectangle in its original order, including intentionally reversed U/V.
FACES = {
    "north": ([(1,1,0),(1,0,0),(0,0,0),(0,1,0)], np.array([0,0,-1.0])),
    "south": ([(0,1,1),(0,0,1),(1,0,1),(1,1,1)], np.array([0,0,1.0])),
    "east":  ([(1,1,1),(1,0,1),(1,0,0),(1,1,0)], np.array([1.0,0,0])),
    "west":  ([(0,1,0),(0,0,0),(0,0,1),(0,1,1)], np.array([-1.0,0,0])),
    "up":    ([(0,1,0),(0,1,1),(1,1,1),(1,1,0)], np.array([0,1.0,0])),
    "down":  ([(0,0,1),(0,0,0),(1,0,0),(1,0,1)], np.array([0,-1.0,0]))
}

def background():
    im = Image.new("RGB", (W,H))
    pix = im.load()
    for y in range(H):
        u = y/max(1,H-1)
        c = tuple(int(BG_TOP[k]*(1-u)+BG_BOTTOM[k]*u) for k in range(3))
        for x in range(W):
            pix[x,y] = c
    return im.convert("RGBA")

def face_transform(poly, uv, dest_size):
    # Affine inverse map: polygon vertices are [TL, BL, BR, TR], matching Blockbench's UV rectangle.
    p0 = np.array(poly[0], dtype=float)
    axis_v = np.array(poly[1], dtype=float) - p0
    axis_u = np.array(poly[3], dtype=float) - p0
    det = axis_u[0]*axis_v[1] - axis_u[1]*axis_v[0]
    if abs(det) < 1e-5:
        return None
    u0,v0,u1,v1 = map(float, uv)
    du, dv = u1-u0, v1-v0
    # s is along p0->p3; t is along p0->p1.
    A = du*axis_v[1]/det
    B = -du*axis_v[0]/det
    D = -dv*axis_u[1]/det
    E = dv*axis_u[0]/det
    C = u0 - A*p0[0] - B*p0[1]
    F = v0 - D*p0[0] - E*p0[1]
    minx, miny = dest_size
    return (A,B,C+A*minx+B*miny,D,E,F+D*minx+E*miny)

def transformed_cube_faces(element, pose_data):
    x0,y0,z0 = element["from"]
    x1,y1,z1 = element["to"]
    corners = {
        (0,0,0): (x0,y0,z0), (1,0,0):(x1,y0,z0),
        (1,1,0):(x1,y1,z0), (0,1,0):(x0,y1,z0),
        (0,0,1):(x0,y0,z1), (1,0,1):(x1,y0,z1),
        (1,1,1):(x1,y1,z1), (0,1,1):(x0,y1,z1)
    }
    chain = get_chain(element)
    world = {key: apply_pose(value, chain, pose_data, element) for key,value in corners.items()}
    out=[]
    for face_name,(coords,normal0) in FACES.items():
        face_def = element.get("faces",{}).get(face_name,{})
        if not face_def or face_def.get("texture") is None:
            continue
        verts=[world[tuple(c)] for c in coords]
        normal=np.cross(verts[1]-verts[0], verts[3]-verts[0])
        nlen=np.linalg.norm(normal)
        if nlen < 1e-8:
            continue
        normal/=nlen
        if float(np.dot(normal,CAM)) <= 0:
            continue
        uv=face_def.get("uv",[0,0,16,16])
        out.append((verts, normal, uv, face_def, float(np.mean([np.dot(v,CAM) for v in verts]))))
    return out

def draw_face(canvas, verts, normal, uv, face_def, scale, center):
    pts_depth=[project(v,scale,center) for v in verts]
    pts=[p[0] for p in pts_depth]
    depths=[p[1] for p in pts_depth]
    xs=[p[0] for p in pts]; ys=[p[1] for p in pts]
    minx=max(0,int(math.floor(min(xs)))); miny=max(0,int(math.floor(min(ys))))
    maxx=min(W-1,int(math.ceil(max(xs)))); maxy=min(H-1,int(math.ceil(max(ys))))
    if maxx-minx < 1 or maxy-miny < 1:
        return
    box=(minx,miny,maxx+1,maxy+1)
    ww,hh=maxx-minx+1,maxy-miny+1
    mask=Image.new("L",(ww,hh),0)
    md=ImageDraw.Draw(mask)
    md.polygon([(p[0]-minx,p[1]-miny) for p in pts],fill=255)
    if TEX:
        affine=face_transform(pts,uv,(minx,miny))
        if affine:
            tile=TEX.transform((ww,hh),Image.Transform.AFFINE,affine,resample=Image.Resampling.NEAREST)
        else:
            tile=Image.new("RGBA",(ww,hh),(110,125,105,255))
    else:
        tile=Image.new("RGBA",(ww,hh),(110,125,105,255))
    brightness=0.58+0.42*max(0.0,float(np.dot(normal,LIGHT)))
    rgb=Image.new("RGBA",(ww,hh),(0,0,0,0))
    a=tile.getchannel("A")
    tile=ImageEnhance.Brightness(tile.convert("RGB")).enhance(brightness).convert("RGBA")
    tile.putalpha(a)
    tile.putalpha(ImageChops.multiply(tile.getchannel("A"), mask))
    canvas.alpha_composite(tile,(minx,miny))
    dr=ImageDraw.Draw(canvas)
    dr.line([(int(p[0]),int(p[1])) for p in pts+[pts[0]]],fill=(20,27,29,100),width=1)

def draw_scene(pose_data, scale, center, t=0.0, death=False, particles_seed=1337):
    canvas=background()
    # Ground shadow follows the body from the standing pose to the prone landing.
    shadow=Image.new("RGBA",(W,H),(0,0,0,0))
    sd=ImageDraw.Draw(shadow)
    prone=death and t>=0.90
    shadow_world=np.array([0,0,18 if prone else 0],dtype=float)
    (sx,sy),_=project(shadow_world,scale,center)
    rx=132 if prone else 76
    ry=16 if prone else 11
    sd.ellipse((sx-rx,sy-ry,sx+rx,sy+ry),fill=(0,0,0,88))
    shadow=shadow.filter(ImageFilter.GaussianBlur(11))
    canvas.alpha_composite(shadow)

    faces=[]
    for e in MODEL["elements"]:
        for verts,n,uv,fdef,depth in transformed_cube_faces(e,pose_data):
            faces.append((depth,verts,n,uv,fdef))
    faces.sort(key=lambda x:x[0])
    for _,verts,n,uv,fdef in faces:
        draw_face(canvas,verts,n,uv,fdef,scale,center)

    if death and t >= 0.98:
        elapsed=t-0.98
        burst_center=apply_pose([0,17,-1],["root","pelvis","belly"],pose_data)
        screen,_=project(burst_center,scale,center)
        fade=max(0.0,1.0-elapsed/0.48)
        if fade>0:
            # A brief pressure ring and muted dust puff sit behind the real flying
            # model fragments; no substitute cubes are drawn over the character.
            radius=8+elapsed*145
            dust=Image.new("RGBA",(W,H),(0,0,0,0))
            dd=ImageDraw.Draw(dust)
            dd.ellipse((screen[0]-radius,screen[1]-radius*0.38,
                        screen[0]+radius,screen[1]+radius*0.38),
                       outline=(170,181,154,int(155*fade)),width=4)
            for k in range(7):
                ox=(k-3)*17
                oy=((k%3)-1)*7
                rr=8+elapsed*28+(k%2)*5
                dd.ellipse((screen[0]+ox-rr,screen[1]+oy-rr*0.52,
                            screen[0]+ox+rr,screen[1]+oy+rr*0.52),
                           fill=(112,124,111,int(54*fade)))
            canvas.alpha_composite(dust.filter(ImageFilter.GaussianBlur(2.4)))
    return canvas.convert("RGB")

def strip_duplicate_local_palettes(path):
    # Pillow may write a redundant local palette on every frame. If each is
    # byte-identical to the global palette, remove it so all frames share one table.
    data=bytearray(path.read_bytes())
    if len(data)<13 or data[:3]!=b"GIF":
        raise RuntimeError(f"Not a GIF: {path}")
    screen_packed=data[10]
    if not (screen_packed & 0x80):
        raise RuntimeError(f"GIF has no global colour table: {path}")
    global_size=3*(2**((screen_packed & 0x07)+1))
    global_palette=bytes(data[13:13+global_size])
    i=13+global_size
    local_count=0
    while i<len(data):
        marker=data[i]
        if marker==0x3B:
            break
        if marker==0x21:
            i+=2
            while i<len(data):
                n=data[i]; i+=1
                if n==0:
                    break
                i+=n
            continue
        if marker!=0x2C:
            raise RuntimeError(f"Unexpected GIF block 0x{marker:02x} at {i}")
        if i+10>len(data):
            raise RuntimeError("Truncated GIF image descriptor")
        packed_index=i+9
        packed=data[packed_index]
        i+=10
        if packed & 0x80:
            local_size=3*(2**((packed & 0x07)+1))
            local_palette=bytes(data[i:i+local_size])
            if local_palette!=global_palette:
                raise RuntimeError(f"Frame-local palette differs from global table in {path}")
            data[packed_index]=packed & 0x7F
            del data[i:i+local_size]
            local_count+=1
        # LZW minimum code size followed by length-prefixed image-data subblocks.
        i+=1
        while i<len(data):
            n=data[i]; i+=1
            if n==0:
                break
            i+=n
    path.write_bytes(data)
    print(f"{path.name}: removed {local_count} duplicate local palettes")

def render_clip(name,duration,keys,death=False):
    count=int(round(duration*FPS))+1
    poses=[]
    frame_times=[]
    for i in range(count):
        t=duration*i/(count-1)
        p=dict(interp_pose(keys,t))
        if death:
            p["_explode_t"] = t
        poses.append(p)
        frame_times.append(t)
    # Find a fixed fit for the entire clip from transformed model corners.
    all_projected=[]
    for p in poses:
        for e in MODEL["elements"]:
            x0,y0,z0=e["from"]; x1,y1,z1=e["to"]
            for point in ((x0,y0,z0),(x1,y0,z0),(x0,y1,z0),(x1,y1,z0),
                          (x0,y0,z1),(x1,y0,z1),(x0,y1,z1),(x1,y1,z1)):
                q=apply_pose(point,get_chain(e),p,e)
                all_projected.append((float(np.dot(q,RIGHT)),float(np.dot(q,UP))))
    arr=np.array(all_projected)
    minx,miny=arr.min(axis=0); maxx,maxy=arr.max(axis=0)
    spanx=maxx-minx; spany=maxy-miny
    scale=min((W-104)/max(spanx,1),(H-110)/max(spany,1))
    scale=min(scale,10.5)
    center=(W/2-(minx+maxx)*0.5*scale, H*0.55+(miny+maxy)*0.5*scale)
    frames=[]
    for t,p in zip(frame_times,poses):
        frames.append(draw_scene(p,scale,center,t,death))
    path=OUT/f"{name}.gif"
    # Build one palette from a montage of every frame in this clip, then quantize
    # every frame against that same palette with dithering disabled.
    thumb_w,thumb_h=110,130
    cols=6
    rows=(len(frames)+cols-1)//cols
    montage=Image.new("RGB",(cols*thumb_w,rows*thumb_h),(24,28,30))
    for n,frame in enumerate(frames):
        thumb=frame.resize((thumb_w,thumb_h),Image.Resampling.LANCZOS)
        montage.paste(thumb,((n%cols)*thumb_w,(n//cols)*thumb_h))
    palette_ref=montage.quantize(colors=256,method=Image.Quantize.MEDIANCUT,
                                 dither=Image.Dither.NONE)
    pal_frames=[frame.quantize(palette=palette_ref,dither=Image.Dither.NONE)
                for frame in frames]
    save_args = dict(save_all=True, append_images=pal_frames[1:], duration=int(1000/FPS),
                     optimize=False, disposal=2)
    if name.startswith("walk"):
        save_args["loop"] = 0
    pal_frames[0].save(path, **save_args)
    strip_duplicate_local_palettes(path)
    return frames

def main():
    rendered=[]
    for name,duration,keys,death in CLIPS:
        frames=render_clip(name,duration,keys,death)
        rendered.append((name,frames))
        print(f"rendered {name}: {len(frames)} frames")
    # Contact sheet: beginning, anticipation, action/impact, settle/end.
    sheet=Image.new("RGB",(4*W,3*H),(24,30,32))
    for row,(name,frames) in enumerate(rendered):
        idxs=[0, max(0,int(len(frames)*0.28)), max(0,int(len(frames)*0.52)), len(frames)-1]
        for col,idx in enumerate(idxs):
            im=frames[idx].resize((W//2,H//2),Image.Resampling.LANCZOS)
            x=col*(W//2); y=row*(H//2)
            sheet.paste(im,(x,y))
        # annotate row label on all output via separate text strip
    # Better 4 columns × 3 rows, each sample half-size, plus a title strip.
    sheet=Image.new("RGB",(4*(W//2),3*(H//2)+60),(24,30,32))
    sd=ImageDraw.Draw(sheet)
    for row,(name,frames) in enumerate(rendered):
        if name.startswith("death"):
            idxs=[0, int((0.98/1.55)*(len(frames)-1)),
                  int((1.28/1.55)*(len(frames)-1)), len(frames)-1]
        else:
            idxs=[0, int(len(frames)*0.28), int(len(frames)*0.52), len(frames)-1]
        for col,idx in enumerate(idxs):
            im=frames[idx].resize((W//2,H//2),Image.Resampling.LANCZOS)
            sheet.paste(im,(col*(W//2),60+row*(H//2)))
        sd.text((12,8+row*18),name,fill=(224,229,222))
    sheet.save(OUT/"hulk_motion_contact_sheet.png")
    (OUT/"README.txt").write_text(
        "Preview-only Hulk-weighted Popper motion studies. Source model is unchanged.\\n"
        "Rig-only preview adjustments: forearm pivots moved to elbow line Y=20.5;\\n"
        "preview-only knee hinges added for lower legs during the fall.\\n"
        "These previews are software renders, not native Blockbench/BetterModel playback.\\n",
        encoding="utf-8")
    print("output:",OUT)

if __name__=="__main__":
    main()
