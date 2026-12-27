"""
Modo Cine: la Hilux pre-renderizada (Cycles, calidad foto) sobre el mismo fondo de la app, en video. El radio solo
reproduce el video (decodificador por hardware): casi no gasta CPU ni GPU.

Por cada modelo × paisaje × día/noche sale:
  intro.mp4   llegada tipo VW (misma curva, frenado y rebote que HiluxScene), cámara fija
  orbit.mp4   vuelta de cámara de 360° (misma que la de la app), empieza y termina en la vista inicial
  still.jpg   la vista inicial (el último cuadro de la llegada = el primero de la vuelta): lo que se ve en reposo

  blender -b --factory-startup --python-exit-code 1 -P render_cine.py -- <modelo.glb> <hdr> <scenery_dir> <name> <day|night> <out_dir> [test]

Con "test" renderiza solo unos cuadros sueltos (para revisar el look) en <out_dir>/test_*.jpg.
"""
import json
import math
import os
import shutil
import sys

import bpy
import numpy as np
from mathutils import Matrix, Vector

args = sys.argv[sys.argv.index("--") + 1:]
GLB, HDR, SDIR, NAME, TIME, OUT = args[:6]
TEST = len(args) > 6 and args[6] == "test"
NIGHT = TIME == "night"
meta = json.load(open(os.path.join(SDIR, NAME + ".json")))
os.makedirs(OUT, exist_ok=True)

RW, RH = 1280, 800
FPS = 24
FOCAL = 28.0
EYE = Vector((7.6, 0.9, 6.9)); TARGET = Vector((0.0, 0.2, 0.0))     # glTF (Y arriba), igual que la app
INTRO_SECONDS, SETTLE = 3.6, 1.4
P0X, P0Z, P1X, P1Z = -16.3, -14.8, -6.0, 0.0
BRAKE_DIP = 1.6
WHEEL_D = 0.77
ORBIT_SECONDS = 16.0
LAMPS = {"hilux_2021.glb": (2.50, 1.04, 0.60), "hilux_2026.glb": (2.42, 1.11, 0.69)}   # faro x, y, |z| (glTF), como la app

gl2b = lambda v: Vector((v[0], -v[2], v[1]))

# ---------------- escena ----------------
bpy.ops.wm.read_factory_settings(use_empty=True)
sc = bpy.context.scene
bpy.ops.import_scene.gltf(filepath=GLB)
objs = [o for o in sc.objects if o.type == "MESH"]
pts = [o.matrix_world @ Vector(c) for o in objs for c in o.bound_box]
mn = Vector((min(p.x for p in pts), min(p.y for p in pts), min(p.z for p in pts)))
mx = Vector((max(p.x for p in pts), max(p.y for p in pts), max(p.z for p in pts)))
center = (mn + mx) / 2
ground_z = mn.z - center.z

# rig con pivote en el piso: igual que la matriz raíz de la app (traslado, rumbo, cabeceo)
rig = bpy.data.objects.new("rig", None); sc.collection.objects.link(rig)
rig.location = (0, 0, ground_z)
rig.rotation_mode = "XYZ"
for o in [o for o in sc.objects if o.parent is None and o is not rig]:
    o.location -= center + Vector((0, 0, ground_z))
    o.parent = rig
wheels = [(o, o.matrix_basis.copy()) for o in sc.objects if o.name.split(".")[0] in ("wheel_FL", "wheel_FR", "wheel_RL", "wheel_RR")]
print("ruedas", [w[0].name for w in wheels], "suelo", ground_z)

cam_d = bpy.data.cameras.new("cam"); cam_d.lens = FOCAL; cam_d.sensor_fit = "VERTICAL"; cam_d.sensor_height = 24
cam_d.clip_start = 0.1; cam_d.clip_end = 200
cam = bpy.data.objects.new("cam", cam_d); sc.collection.objects.link(cam); sc.camera = cam

bpy.ops.mesh.primitive_plane_add(size=80, location=(0, 0, ground_z))
bpy.context.object.is_shadow_catcher = True

# mundo: el mismo HDRI que generó el fondo, girado para coincidir con la app
img = bpy.data.images.load(HDR)
w, h = img.size
px = np.empty(w * h * 4, np.float32); img.pixels.foreach_get(px)
rolled = np.roll(px.reshape(h, w, 4), int(round((0.6164 - meta["yaw0"]) * w)), axis=1)
env = bpy.data.images.new("env", w, h, float_buffer=True); env.pixels.foreach_set(rolled.ravel())
del px, rolled
world = bpy.data.worlds.new("w"); sc.world = world; world.use_nodes = True
nt = world.node_tree
tex = nt.nodes.new("ShaderNodeTexEnvironment"); tex.image = env
bg_node = nt.nodes["Background"]
if NIGHT:
    # noche americana, igual que la gradación del fondo en la app: oscuro, poco saturado y frío
    hsv = nt.nodes.new("ShaderNodeHueSaturation"); hsv.inputs["Saturation"].default_value = 0.45
    tint = nt.nodes.new("ShaderNodeMix"); tint.data_type = "RGBA"; tint.blend_type = "MULTIPLY"
    tint.inputs[0].default_value = 1.0; tint.inputs[7].default_value = (0.72, 0.86, 1.25, 1)
    nt.links.new(tex.outputs[0], hsv.inputs["Color"])
    nt.links.new(hsv.outputs[0], tint.inputs[6])
    nt.links.new(tint.outputs[2], bg_node.inputs[0])
    bg_node.inputs[1].default_value = 0.05
else:
    nt.links.new(tex.outputs[0], bg_node.inputs[0])


# luces del modelo (materiales Headlight / Taillight)
def set_emission(mat, color, strength):
    bsdf = next((n for n in mat.node_tree.nodes if n.type == "BSDF_PRINCIPLED"), None) if mat.use_nodes else None
    if bsdf is None: return
    col = bsdf.inputs.get("Emission Color") or bsdf.inputs.get("Emission")
    for l in list(col.links): mat.node_tree.links.remove(l)
    col.default_value = (*color, 1)
    bsdf.inputs["Emission Strength"].default_value = strength


heads, tails = [], []
for m in bpy.data.materials:
    base = m.name.split(".")[0]
    if base == "Headlight": heads.append(m)
    elif base == "Taillight":
        tails.append(m)
        bsdf = next((n for n in m.node_tree.nodes if n.type == "BSDF_PRINCIPLED"), None)
        if bsdf:   # mica roja rubí de la Hilux (#8F0B0B)
            for l in list(bsdf.inputs["Base Color"].links): m.node_tree.links.remove(l)
            bsdf.inputs["Base Color"].default_value = (0.275, 0.0034, 0.0034, 1)
            bsdf.inputs["Roughness"].default_value = 0.35
for m in heads: set_emission(m, (0.9, 0.95, 1.0), 25.0 if NIGHT else 3.0)
for m in tails: set_emission(m, (1.0, 0.007, 0.0), 7.0 if NIGHT else 1.2)
if NIGHT:   # los faros alumbran (la camioneta y lo que tenga delante)
    for side in (-1, 1):
        ld = bpy.data.lights.new(f"faro{side}", "SPOT"); ld.energy = 900; ld.spot_size = math.radians(55)
        ld.spot_blend = 0.6; ld.color = (1.0, 0.95, 0.88); ld.shadow_soft_size = 0.05
        lo = bpy.data.objects.new(f"faro{side}", ld); sc.collection.objects.link(lo); lo.parent = rig
        lamp = LAMPS.get(os.path.basename(GLB).replace("_lite", ""), (2.5, 1.04, 0.6))
        lo.location = gl2b((lamp[0] + 0.1, lamp[1], lamp[2] * side)) - center - Vector((0, 0, ground_z))
        lo.rotation_euler = (0, math.radians(90 + 8), 0)              # mira a +X, un poco hacia el piso

# ---------------- render ----------------
sc.render.engine = "CYCLES"
prefs = bpy.context.preferences.addons["cycles"].preferences
for kind in ("OPTIX", "CUDA"):
    try:
        prefs.compute_device_type = kind; prefs.get_devices()
        devs = [d for d in prefs.devices if d.type == kind]
        if devs:
            for d in prefs.devices: d.use = d.type == kind
            sc.cycles.device = "GPU"; print("GPU", kind, [d.name for d in devs]); break
    except Exception as e:
        print("sin", kind, e)
sc.cycles.samples = 40; sc.cycles.use_adaptive_sampling = True; sc.cycles.adaptive_threshold = 0.02
sc.cycles.use_denoising = True
try: sc.cycles.denoiser = "OPTIX"
except Exception: pass
sc.cycles.max_bounces = 6
sc.render.use_persistent_data = True
sc.render.film_transparent = True
sc.render.resolution_x, sc.render.resolution_y = RW, RH
sc.render.resolution_percentage = 100
sc.view_settings.view_transform = "Standard"
EXPO = 2.0 ** (math.log2(0.20 / meta["key"]) + meta.get("exposure", 0))
tmp_exr = os.path.join(OUT, "_frame.exr")
sc.render.filepath = tmp_exr
sc.render.image_settings.file_format = "OPEN_EXR"; sc.render.image_settings.color_mode = "RGBA"
sc.render.image_settings.color_depth = "16"

# ---------------- fondo (mismo encaje que PhotoBackdrop) ----------------
bgimg = bpy.data.images.load(os.path.join(SDIR, NAME + ".jpg"))
bw, bh = bgimg.size
b = np.empty(bw * bh * 4, np.float32); bgimg.pixels.foreach_get(b)
back_srgb = b.reshape(bh, bw, 4)[::-1, :, :3].copy(); del b
bpy.data.images.remove(bgimg)


def srgb_to_lin(c): return np.where(c <= 0.04045, c / 12.92, ((c + 0.055) / 1.055) ** 2.4)
def lin_to_srgb(c): return np.where(c <= 0.0031308, c * 12.92, 1.055 * np.power(np.maximum(c, 0), 1 / 2.4) - 0.055)


if NIGHT:   # misma gradación que la app de noche (brillo ×0.2, saturación ×0.45 con CLEAR, tinte frío)
    lum = back_srgb @ np.array([0.213, 0.715, 0.072], np.float32)
    sat = 1.05 * 0.45
    back_srgb = lum[..., None] + (back_srgb - lum[..., None]) * sat
    back_srgb = np.clip(back_srgb * 0.2 * np.array([0.72, 0.86, 1.25], np.float32), 0, 1)
back_lin = srgb_to_lin(back_srgb).astype(np.float32)
F = (RH / 2) / (12 / FOCAL)
S = F / meta["bg"]["fp"]
FP = meta["bg"]["fp"]
HOME_FWD = Vector((-7.6, 0, -6.9)).normalized(); HOME_RIGHT = Vector((-HOME_FWD.z, 0, HOME_FWD.x))
p0 = math.atan2(EYE.y - TARGET.y, math.hypot(EYE.x, EYE.z))
dy = F * (math.tan(p0) - math.tan(math.radians(meta["bg"]["pitchDeg"])))
ys = (np.arange(RH) + 0.5 - RH / 2 + dy) / S + meta["bg"]["r0"]
YI = np.clip(ys.astype(int), 0, bh - 1)


def background(eye_gl):
    f = TARGET - eye_gl
    yaw = math.atan2(f.x * HOME_RIGHT.x + f.z * HOME_RIGHT.z, f.x * HOME_FWD.x + f.z * HOME_FWD.z)
    cx = bw / 2 + yaw * FP
    xs = (np.arange(RW) + 0.5 - RW / 2) / S + cx
    XI = np.mod(xs.astype(int), bw)
    return back_lin[YI[:, None], XI[None, :]]


def blur(img, r):
    """Desenfoque barato (reducción + caja) para el halo de los faros."""
    k = 4
    small = img[: img.shape[0] // k * k, : img.shape[1] // k * k].reshape(img.shape[0] // k, k, img.shape[1] // k, k, 3).mean((1, 3))
    for _ in range(3):
        for ax in (0, 1):
            small = sum(np.roll(small, s, axis=ax) for s in range(-r, r + 1)) / (2 * r + 1)
    return np.repeat(np.repeat(small, k, 0), k, 1)


out_img = bpy.data.images.new("out", RW, RH, alpha=False)


def render_frame(eye_gl, path):
    cam.location = gl2b(eye_gl)
    cam.rotation_euler = (gl2b(TARGET) - gl2b(eye_gl)).to_track_quat("-Z", "Y").to_euler()
    bpy.ops.render.render(write_still=True)
    r = bpy.data.images.load(tmp_exr)
    c = np.empty(RW * RH * 4, np.float32); r.pixels.foreach_get(c); bpy.data.images.remove(r)
    c = c.reshape(RH, RW, 4)[::-1]
    car = c[..., :3] * EXPO                                   # lineal, alfa premultiplicado
    comp = car + background(eye_gl) * (1 - c[..., 3:4])       # el atrapa-sombras oscurece el fondo por alfa
    if NIGHT:                                                 # halo de los faros (lo que pasa de blanco)
        hot = np.maximum(comp - 1.0, 0)
        comp = comp + 0.3 * blur(hot, 4) + 0.1 * blur(hot, 14)
    disp = lin_to_srgb(np.clip(comp, 0, 1))
    o = np.ones((RH, RW, 4), np.float32); o[..., :3] = disp[::-1]
    out_img.pixels.foreach_set(o.ravel())
    out_img.filepath_raw = path; out_img.file_format = "JPEG"
    sc.render.image_settings.quality = 95
    out_img.save()


# ---------------- animación ----------------
def ease_out_quart(t): return 1 - (1 - t) ** 4
def smoothstep(a, b, x):
    t = min(max((x - a) / (b - a), 0), 1); return t * t * (3 - 2 * t)


def pose_intro(t, state):
    u = min(1.0, t / INTRO_SECONDS)
    bq = ease_out_quart(u); ib = 1 - bq
    px = ib * ib * P0X + 2 * ib * bq * P1X
    pz = ib * ib * P0Z + 2 * ib * bq * P1Z
    tx = 2 * ib * (P1X - P0X) + 2 * bq * (0 - P1X)
    tz = 2 * ib * (P1Z - P0Z) + 2 * bq * (0 - P1Z)
    yaw = math.degrees(math.atan2(-tz, tx)) if (tx or tz) else 0.0
    if state.get("last") is not None:
        lx, lz = state["last"]
        state["roll"] += math.hypot(px - lx, pz - lz) / (math.pi * WHEEL_D) * 360
    state["last"] = (px, pz)
    after = t - INTRO_SECONDS
    dip = -BRAKE_DIP * smoothstep(0.55, 1, u) if after < 0 else -BRAKE_DIP * math.exp(-after * 4) * math.cos(after * 9)
    rig.location = (px, -pz, ground_z)
    rig.rotation_euler = (0, -math.radians(dip), math.radians(yaw))
    for o, base in wheels:
        o.matrix_basis = base @ Matrix.Rotation(math.radians(state["roll"] % 360), 4, "Y")


def eye_orbit(p):
    th = 2 * math.pi * (1 - math.cos(math.pi * p)) / 2          # easeInOutSine, como la app
    r = math.hypot(EYE.x, EYE.z); phi0 = math.atan2(EYE.z, EYE.x)
    phi = phi0 - th                                               # primero pasa por delante de la camioneta
    return Vector((r * math.cos(phi), EYE.y, r * math.sin(phi)))


def encode(frames_dir, count, out_mp4):
    """JPGs → H.264 (MP4) con el editor de video de Blender. GOP corto: arranca y salta rápido."""
    vs = bpy.data.scenes.new("enc")
    vs.render.resolution_x, vs.render.resolution_y = RW, RH
    vs.render.resolution_percentage = 100
    vs.render.fps = FPS
    vs.frame_start, vs.frame_end = 1, count
    se = vs.sequence_editor_create()
    coll = se.strips if hasattr(se, "strips") else se.sequences
    files = [f"{i:04d}.jpg" for i in range(1, count + 1)]
    st = coll.new_image("f", os.path.join(frames_dir, files[0]), 1, 1)
    for f in files[1:]: st.elements.append(f)
    imf = vs.render.image_settings
    if hasattr(imf, "media_type"): imf.media_type = "VIDEO"
    imf.file_format = "FFMPEG"
    ff = vs.render.ffmpeg
    ff.format = "MPEG4"; ff.codec = "H264"
    ff.constant_rate_factor = "NONE"; ff.video_bitrate = 3500; ff.maxrate = 6000; ff.buffersize = 2000
    ff.gopsize = 12; ff.audio_codec = "NONE"
    try: ff.ffmpeg_preset = "BEST"
    except Exception: pass
    vs.render.use_sequencer = True
    vs.render.filepath = out_mp4
    bpy.ops.render.render(animation=True, scene=vs.name)
    # Blender agrega el rango de cuadros al nombre si no termina en .mp4 exacto
    if not os.path.exists(out_mp4):
        cand = [f for f in os.listdir(os.path.dirname(out_mp4)) if f.startswith(os.path.basename(out_mp4).replace(".mp4", "")) and f.endswith(".mp4")]
        if cand: os.replace(os.path.join(os.path.dirname(out_mp4), cand[0]), out_mp4)
    bpy.data.scenes.remove(vs)


import time
t0 = time.time()
state = {"roll": 0.0, "last": None}
intro_n = int((INTRO_SECONDS + SETTLE) * FPS)
orbit_n = int(ORBIT_SECONDS * FPS)

if TEST:
    for t in (1.2, 3.0):
        state = {"roll": 0.0, "last": None}
        for tt in np.arange(0, t + 1e-6, 1 / FPS): pose_intro(float(tt), state)
        render_frame(EYE, os.path.join(OUT, f"test_intro_{t:.1f}.jpg"))
    pose_intro(INTRO_SECONDS + SETTLE, {"roll": 0.0, "last": None})
    for p in (0.0, 0.3, 0.5):
        render_frame(eye_orbit(p), os.path.join(OUT, f"test_orbit_{p:.1f}.jpg"))
    print(f"TEST listo en {time.time() - t0:.0f}s")
else:
    fd = os.path.join(OUT, "_intro"); os.makedirs(fd, exist_ok=True)
    for i in range(intro_n):
        pose_intro(i / FPS, state)
        render_frame(EYE, os.path.join(fd, f"{i + 1:04d}.jpg"))
        if i % 24 == 0: print(f"intro {i}/{intro_n} {time.time() - t0:.0f}s", flush=True)
    shutil.copy(os.path.join(fd, f"{intro_n:04d}.jpg"), os.path.join(OUT, "still.jpg"))
    encode(fd, intro_n, os.path.join(OUT, "intro.mp4"))

    fo = os.path.join(OUT, "_orbit"); os.makedirs(fo, exist_ok=True)
    pose_intro(INTRO_SECONDS + SETTLE, {"roll": state["roll"], "last": None})
    for i in range(orbit_n):
        render_frame(eye_orbit(i / orbit_n), os.path.join(fo, f"{i + 1:04d}.jpg"))
        if i % 24 == 0: print(f"orbit {i}/{orbit_n} {time.time() - t0:.0f}s", flush=True)
    shutil.copy(os.path.join(OUT, "still.jpg"), os.path.join(fo, f"{orbit_n + 1:04d}.jpg"))   # termina donde empezó
    encode(fo, orbit_n + 1, os.path.join(OUT, "orbit.mp4"))
    shutil.rmtree(fd); shutil.rmtree(fo)
    print(f"CINE listo {OUT} en {time.time() - t0:.0f}s")
if os.path.exists(tmp_exr): os.remove(tmp_exr)
