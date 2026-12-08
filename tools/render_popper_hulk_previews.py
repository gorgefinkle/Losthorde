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

# Hulk-weighted timing: anticipate, unleash a fast heavy action, then let the mass settle.
ATTACK = [
    (0.00, pose()),
    (0.18, pose(pelvis=(0, -5, -2), chest=(-14, -10, -5), head=(7, 0, 3),
                 arm_r=(-34, 8, -13), forearm_r=(72, 0, 0),
                 arm_l=(28, -4, -25), forearm_l=(38, 0, 0))),
    (0.34, pose(pelvis=(-7, 4, 2), chest=(-26, 9, 6), head=(12, 0, -3),
                 arm_r=(84, -5, 11), forearm_r=(5, 0, 0),
                 arm_l=(42, 0, -22), forearm_l=(46, 0, 0))),
    (0.48, pose(pelvis=(-4, 2, 1), chest=(-18, 5, 3), head=(6, 0, -2),
                 arm_r=(96, -8, 7), forearm_r=(-4, 0, 0),
                 arm_l=(30, 0, -16), forearm_l=(38, 0, 0))),
    (0.72, pose(pelvis=(5, -2, -1), chest=(7, -5, -3), head=(-5, 0, 2),
                 arm_r=(54, -3, 2), forearm_r=(18, 0, 0),
                 arm_l=(12, 0, -10), forearm_l=(28, 0, 0))),
    (1.02, pose(pelvis=(0,0,0), chest=(0,0,0), head=(0,0,0),
                 arm_r=(0,0,0), forearm_r=(0,0,0),
                 arm_l=(0,0,0), forearm_l=(0,0,0)))
]

HIT = [
    (0.00, pose()),
    (0.12, pose(pelvis=(4,0,0), chest=(29,0,0), neck=(12,0,0), head=(26,0,0),
                 arm_r=(-10,0,49), forearm_r=(54,0,0),
                 arm_l=(-10,0,-49), forearm_l=(54,0,0))),
    (0.26, pose(pelvis=(8,0,0), chest=(35,0,0), neck=(18,0,0), head=(32,0,0),
                 arm_r=(-18,0,63), forearm_r=(65,0,0),
                 arm_l=(-18,0,-63), forearm_l=(65,0,0))),
    (0.48, pose(pelvis=(-3,0,0), chest=(-12,0,0), neck=(-8,0,0), head=(-17,0,0),
                 arm_r=(7,0,34), forearm_r=(44,0,0),
                 arm_l=(7,0,-34), forearm_l=(44,0,0))),
    (0.72, pose(pelvis=(3,0,0), chest=(13,0,0), neck=(6,0,0), head=(10,0,0),
                 arm_r=(-5,0,24), forearm_r=(30,0,0),
                 arm_l=(-5,0,-24), forearm_l=(30,0,0))),
    (1.05, pose(pelvis=(0,0,0), chest=(0,0,0), neck=(0,0,0), head=(0,0,0),
                 arm_r=(0,0,0), forearm_r=(0,0,0),
                 arm_l=(0,0,0), forearm_l=(0,0,0)))
]

DEATH = [
    (0.00, pose()),
    (0.16, pose(pelvis=(5,0,0), chest=(24,0,0), neck=(15,0,0), head=(28,0,0),
                 arm_r=(-8,0,50), forearm_r=(48,0,0),
                 arm_l=(-8,0,-50), forearm_l=(48,0,0))),
    (0.34, pose(pelvis=(12,0,0), chest=(35,0,0), neck=(20,0,0), head=(36,0,0),
                 arm_r=(-18,0,65), forearm_r=(60,0,0),
                 arm_l=(-18,0,-65), forearm_l=(60,0,0),
                 leg_r=(25,0,0), shin_r=(58,0,0),
                 leg_l=(-14,0,0), shin_l=(26,0,0))),
    (0.58, pose(root=(48,0,0), pelvis=(8,0,0), chest=(18,0,0), neck=(8,0,0), head=(18,0,0),
                 arm_r=(-28,0,56), forearm_r=(48,0,0),
                 arm_l=(-28,0,-56), forearm_l=(48,0,0),
                 leg_r=(30,0,0), shin_r=(72,0,0),
                 leg_l=(-20,0,0), shin_l=(42,0,0))),
    (0.84, pose(root=(83,0,0), pelvis=(0,0,0), chest=(12,0,0), neck=(3,0,0), head=(9,0,0),
                 arm_r=(-24,0,48), forearm_r=(38,0,0),
                 arm_l=(-24,0,-48), forearm_l=(38,0,0),
                 leg_r=(24,0,0), shin_r=(62,0,0),
                 leg_l=(-16,0,0), shin_l=(36,0,0))),
    (1.32, pose(root=(86,0,0), pelvis=(0,0,0), chest=(4,0,0), neck=(0,0,0), head=(4,0,0),
                 arm_r=(-18,0,42), forearm_r=(32,0,0),
                 arm_l=(-18,0,-42), forearm_l=(32,0,0),
                 leg_r=(20,0,0), shin_r=(58,0,0),
                 leg_l=(-12,0,0), shin_l=(32,0,0)))
]

CLIPS = [
    ("attack_hulk_style", 1.02, ATTACK, False),
    ("hit_received_hulk_style", 1.05, HIT, False),
    ("death_explosion_hulk_style", 1.32, DEATH, True)
]

# Camera basis: three-quarter front angle, exposing enough depth to judge elbow flex direction.
CAM = np.array([0.31, 0.14, -0.94], dtype=float)
CAM /= np.linalg.norm(CAM)
RIGHT = np.cross(CAM, np.array([0,1,0], dtype=float))
RIGHT /= np.linalg.norm(RIGHT)
UP = np.cross(RIGHT, CAM)
UP /= np.linalg.norm(UP)
LIGHT = np.array([-0.45, 0.78, -0.45], dtype=float)
LIGHT /= np.linalg.norm(LIGHT)

def project(p, scale, center):
    x = float(np.dot(p, RIGHT))
    y = float(np.dot(p, UP))
    d = float(np.dot(p, CAM))
    return (center[0] + x*scale, center[1] - y*scale), d

FACES = {
    "north": ([(0,0,0),(0,1,0),(1,1,0),(1,0,0)], np.array([0,0,-1.0])),
    "south": ([(1,0,1),(1,1,1),(0,1,1),(0,0,1)], np.array([0,0,1.0])),
    "east":  ([(1,0,0),(1,1,0),(1,1,1),(1,0,1)], np.array([1.0,0,0])),
    "west":  ([(0,0,1),(0,1,1),(0,1,0),(0,0,0)], np.array([-1.0,0,0])),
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
    # Affine inverse map: screen-space parallelogram -> original texture UV rectangle.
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
    # Ground shadow anchors the mass and makes the final fall legible.
    shadow=Image.new("RGBA",(W,H),(0,0,0,0))
    sd=ImageDraw.Draw(shadow)
    sd.ellipse((145,430,315,462),fill=(0,0,0,85))
    shadow=shadow.filter(ImageFilter.GaussianBlur(13))
    canvas.alpha_composite(shadow)

    faces=[]
    for e in MODEL["elements"]:
        for verts,n,uv,fdef,depth in transformed_cube_faces(e,pose_data):
            faces.append((depth,verts,n,uv,fdef))
    faces.sort(key=lambda x:x[0])
    for _,verts,n,uv,fdef in faces:
        draw_face(canvas,verts,n,uv,fdef,scale,center)

    if death and t >= 0.84:
        rng=random.Random(particles_seed)
        elapsed=t-0.84
        burst_center=apply_pose([0,19,-1],["root"],pose_data)
        # Stable, restrained voxel debris: no animated colour cycling or oversized flashes.
        palette=[(91,112,83),(115,128,96),(75,86,78),(137,128,105),(58,73,66),(155,151,127)]
        for i in range(17):
            theta=(i/17.0)*math.tau + 0.21
            speed=5.0 + (i%4)*1.35
            vx=math.cos(theta)*speed*0.72
            vz=math.sin(theta)*speed*0.72
            vy=3.6 + (i%5)*1.25
            pos=np.array(burst_center)+np.array([vx*elapsed,vy*elapsed-5.5*elapsed*elapsed,vz*elapsed])
            # Small axis-aligned projected voxel; perspective depth gives a clean debris halo.
            s=0.42+(i%3)*0.12
            col=palette[i%len(palette)]
            screen,_=project(pos,scale,center)
            r=s*scale*0.62
            d=ImageDraw.Draw(canvas)
            d.rectangle((screen[0]-r,screen[1]-r,screen[0]+r,screen[1]+r),
                        fill=(*col,245),outline=(20,25,24,210),width=1)
        # One muted expanding dust ring at the impact; fades instead of flashing.
        alpha=max(0,int(90*(1.0-min(1.0,elapsed/0.42))))
        if alpha:
            screen,_=project(burst_center,scale,center)
            rad=12+elapsed*95
            dust=Image.new("RGBA",(W,H),(0,0,0,0))
            dd=ImageDraw.Draw(dust)
            dd.ellipse((screen[0]-rad,screen[1]-rad*0.42,screen[0]+rad,screen[1]+rad*0.42),
                       outline=(145,151,134,alpha),width=3)
            canvas.alpha_composite(dust.filter(ImageFilter.GaussianBlur(1.5)))
    return canvas.convert("RGB")

def render_clip(name,duration,keys,death=False):
    count=int(round(duration*FPS))+1
    poses=[]
    frame_times=[]
    for i in range(count):
        t=duration*i/(count-1)
        p=interp_pose(keys,t)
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
    save_args = dict(save_all=True, append_images=frames[1:], duration=int(1000/FPS),
                     optimize=False, disposal=2)
    if name.startswith("walk"):
        save_args["loop"] = 0
    frames[0].save(path, **save_args)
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
