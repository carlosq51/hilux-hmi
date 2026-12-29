"""
Modo Cine (Hilux 2026): renderiza en Cycles las animaciones que la app hace en 3D en vivo, con la misma
cámara y la misma matemática que HiluxScene.kt, para reproducirlas como video (fondo transparente + sombra).

Uso (desde la raíz del proyecto):
  blender -b --factory-startup --python-exit-code 1 -P tools/blender/render_cine.py -- \
      <clip> <day|night> <carpeta_salida> [--frames 0,40,120] [--samples 48] [--fps 30] [--hdri archivo.hdr]

Clips: intro, showcase, donut, hop, salute, rest.
Salida: PNG RGBA 1280x800 por cuadro (cuadro_0000.png ...). Luego tools/blender/pack_cine.py recorta y arma el
video con alfa apilado.

Convenciones (deben coincidir con HiluxScene.kt; si cambian allá, cambiar acá):
  - glTF (y arriba) -> Blender (z arriba): C(x, y, z) = (x, -z, y).
  - La raíz de la camioneta se arma igual que updateRoot(); las ruedas giran como updateWheels().
"""
import math
import os
import sys

import bpy
from mathutils import Matrix, Vector

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
args = sys.argv[sys.argv.index("--") + 1:]
CLIP, VARIANT, OUT = args[0], args[1], os.path.abspath(os.path.join(ROOT, args[2]))
opts = {args[i][2:]: args[i + 1] for i in range(3, len(args) - 1, 2) if args[i].startswith("--")}
FPS = int(opts.get("fps", 30))
SAMPLES = int(opts.get("samples", 48))
HDRI = opts.get("hdri", os.path.join(ROOT, "tools", "blender", "source", "hdri", "golden_gate_hills.hdr"))
NIGHT = VARIANT == "night"

# ---------------- Constantes de HiluxScene.kt ----------------
FOCAL_MM = 28.0
EYE = (7.6, 0.9, 6.9)
TARGET = (0.0, 0.2, 0.0)
DRIFT_DEG = 13.0
INTRO_SECONDS = 3.6
P0X, P0Z, P1X, P1Z = -16.3, -14.8, -6.0, 0.0
BRAKE_DIP = 1.6
WHEEL_DIAMETER = 0.77
TRICKS = {"showcase": 18.0, "donut": 4.2, "hop": 2.4, "salute": 2.6}
INTRO_TAIL = 1.2          # rebote de la nariz tras detenerse (e^-4a: a los 1.2 s ya no se nota)

C = Matrix(((1, 0, 0, 0), (0, 0, -1, 0), (0, 1, 0, 0), (0, 0, 0, 1)))   # glTF -> Blender
CI = C.inverted()


def g2b(v):
    return Vector((v[0], -v[2], v[1]))


def smoothstep(a, b, x):
    t = min(1.0, max(0.0, (x - a) / (b - a)))
    return t * t * (3 - 2 * t)


def ease_out_quart(t):
    return 1 - (1 - t) ** 4


def ease_in_out_sine(x):
    return (1 - math.cos(math.pi * x)) / 2


def T(x, y, z):
    return Matrix.Translation((x, y, z))


def R(deg, axis):
    return Matrix.Rotation(math.radians(deg), 4, axis)


# ---------------- Escena ----------------
bpy.ops.wm.read_factory_settings(use_empty=True)
scene = bpy.context.scene
bpy.ops.import_scene.gltf(filepath=os.path.join(ROOT, "hmi", "src", "main", "assets", "models", "hilux_2026.glb"))
for o in list(scene.objects):
    if o.type in ("CAMERA", "LIGHT"):
        bpy.data.objects.remove(o)
meshes = [o for o in scene.objects if o.type == "MESH"]

# caja del asset en glTF (Filament: asset.boundingBox)
pts = [o.matrix_world @ Vector(c) for o in meshes for c in o.bound_box]
lo = Vector((min(p.x for p in pts), min(p.y for p in pts), min(p.z for p in pts)))
hi = Vector((max(p.x for p in pts), max(p.y for p in pts), max(p.z for p in pts)))
cb = (lo + hi) / 2
center = (cb.x, cb.z, -cb.y)                  # Blender -> glTF
half_y = (hi.z - lo.z) / 2
ground_y = -half_y
wheels = {o.name: o for o in meshes if o.name.startswith("wheel_")}
wheel_base = {n: o.matrix_world.copy() for n, o in wheels.items()}
front_axle = (wheels["wheel_FL"].location.x + wheels["wheel_FR"].location.x) / 2 - center[0]
print("CINE centro", center, "halfY", half_y, "eje delantero", front_axle)

rig = bpy.data.objects.new("Rig", None)
scene.collection.objects.link(rig)
for o in meshes:
    if o.parent is None:
        mw = o.matrix_world.copy()
        o.parent = rig
        o.matrix_parent_inverse = Matrix.Identity(4)
        o.matrix_basis = mw

# ---------------- Animación (igual que updateRoot / updateTrick) ----------------
def intro_state(t):
    """Posición, rumbo, cabeceo y vueltas de rueda en el segundo t de la llegada."""
    def at(tt):
        u = min(1.0, tt / INTRO_SECONDS)
        b = ease_out_quart(u)
        ib = 1 - b
        return ib * ib * P0X + 2 * ib * b * P1X, ib * ib * P0Z + 2 * ib * b * P1Z, u, b, ib
    px, pz, u, b, ib = at(t)
    tx = 2 * ib * (P1X - P0X) + 2 * b * (0 - P1X)
    tz = 2 * ib * (P1Z - P0Z) + 2 * b * (0 - P1Z)
    brake = smoothstep(0.5, 1, u)
    entry = 1 - smoothstep(0, 0.35, u)
    drift = DRIFT_DEG * (math.sin(math.pi * brake) + 1.4 * entry)
    yaw = math.degrees(math.atan2(-tz, tx)) + drift if (tx or tz) else 0.0
    after = t - INTRO_SECONDS
    dip = -BRAKE_DIP * smoothstep(0.55, 1, u) if after < 0 else -BRAKE_DIP * math.exp(-after * 4) * math.cos(after * 9)
    # vueltas de rueda: integra lo recorrido (la app suma cuadro a cuadro)
    roll, lx, lz, n = 0.0, P0X, P0Z, 400
    for i in range(1, n + 1):
        x, z, *_ = at(min(t, INTRO_SECONDS) * i / n)
        roll += math.hypot(x - lx, z - lz)
        lx, lz = x, z
    roll = roll / (math.pi * WHEEL_DIAMETER) * 360
    return dict(px=px, pz=pz, yaw=yaw, dip=dip, roll=roll)


REST = intro_state(INTRO_SECONDS + 30)


def trick_state(name, t):
    p = min(1.0, max(0.0, t / TRICKS[name]))
    s = dict(tYaw=0.0, tDonut=0.0, tPitch=0.0, tLift=0.0, boost=0.0)
    pi = math.pi
    if name == "showcase":
        s["tYaw"] = 360 * ease_in_out_sine(p)
    elif name == "donut":
        s["tDonut"] = 360 * ease_in_out_sine(p)
        s["tPitch"] = 0.8 * math.sin(pi * p)
    elif name == "hop":
        air = 0.42
        if p < air:
            q = p / air
            s["tLift"] = 0.38 * math.sin(pi * q)
            s["tPitch"] = 3 * math.sin(pi * q) - 2 * q
        else:
            a = (p - air) * TRICKS[name]
            s["tLift"] = -0.06 * math.exp(-a * 6) * math.cos(a * 16)
            s["tPitch"] = -2.5 * math.exp(-a * 5) * math.cos(a * 11)
    elif name == "salute":
        f = int(p * 4)
        s["boost"] = 1.5 if (p < 0.62 and f % 2 == 0) else 0.0
        s["tPitch"] = -1.2 * math.sin(4 * pi * p) * math.sin(pi * p)
    return s


def root_matrix(px, pz, yaw, donut, pitch, lift):
    m = T(px, 0, pz) @ T(0, ground_y + lift, 0) @ R(yaw, "Y")
    if donut:
        m = m @ T(front_axle, 0, 0) @ R(donut, "Y") @ T(-front_axle, 0, 0)
    m = m @ R(pitch, "Z") @ T(0, -ground_y, 0) @ T(-center[0], -center[1], -center[2])
    return m


def state_at(t):
    """Estado completo del cuadro en el segundo t del clip."""
    if CLIP == "intro":
        i = intro_state(t)
        return dict(m=root_matrix(i["px"], i["pz"], i["yaw"], 0, i["dip"], 0), roll=i["roll"], boost=0.0)
    if CLIP == "rest":
        return dict(m=root_matrix(0, 0, REST["yaw"], 0, 0, 0), roll=REST["roll"], boost=0.0)
    s = trick_state(CLIP, t)
    return dict(m=root_matrix(0, 0, REST["yaw"] + s["tYaw"], s["tDonut"], s["tPitch"], s["tLift"]),
                roll=REST["roll"], boost=s["boost"])


def apply(st):
    rig.matrix_world = C @ st["m"] @ CI
    spin = C @ R(-st["roll"], "Z") @ CI
    for n, o in wheels.items():
        o.matrix_basis = wheel_base[n] @ spin


# ---------------- Cámara (Filament: lente en mm sobre sensor de 24 mm de alto) ----------------
cam = bpy.data.objects.new("Cam", bpy.data.cameras.new("Cam"))
scene.collection.objects.link(cam)
cam.data.lens = FOCAL_MM
cam.data.sensor_fit = "VERTICAL"
cam.data.sensor_height = 24.0
cam.data.clip_start, cam.data.clip_end = 0.1, 200
cam.location = g2b(EYE)
cam.rotation_euler = (g2b(TARGET) - cam.location).to_track_quat("-Z", "Y").to_euler()
scene.camera = cam
scene.render.resolution_x, scene.render.resolution_y = 1280, 800

# ---------------- Luz ----------------
world = bpy.data.worlds.new("World")
world.use_nodes = True
nt = world.node_tree
bg = nt.nodes["Background"]
env = nt.nodes.new("ShaderNodeTexEnvironment")
env.image = bpy.data.images.load(HDRI)
coord = nt.nodes.new("ShaderNodeTexCoord")
nt.links.new(coord.outputs["Generated"], env.inputs["Vector"])
if NIGHT:
    # el mismo entorno, muy oscuro y frío: la pintura conserva reflejos suaves (de noche lo protagonizan los faros)
    tint = nt.nodes.new("ShaderNodeMix")
    tint.data_type = "RGBA"
    tint.blend_type = "MULTIPLY"
    tint.inputs["Factor"].default_value = 1.0
    tint.inputs["B"].default_value = (0.35, 0.45, 0.8, 1)
    nt.links.new(env.outputs["Color"], tint.inputs["A"])
    nt.links.new(tint.outputs["Result"], bg.inputs[0])
    bg.inputs[1].default_value = 0.12
else:
    nt.links.new(env.outputs["Color"], bg.inputs[0])
    bg.inputs[1].default_value = 0.9
scene.world = world

sun_dir_g = Vector((0.35, 0.8, 0.45)).normalized()                 # igual que sunDir de la app
sun = bpy.data.objects.new("Sun", bpy.data.lights.new("Sun", "SUN"))
scene.collection.objects.link(sun)
sun.rotation_euler = (-g2b(sun_dir_g)).to_track_quat("-Z", "Y").to_euler()
sun.data.angle = math.radians(1.5)
if NIGHT:
    sun.data.energy = 0.35
    sun.data.color = (0.6, 0.7, 1.0)
else:
    sun.data.energy = 3.2
    sun.data.color = (1.0, 0.95, 0.86)

# piso que solo recibe sombra
bpy.ops.mesh.primitive_plane_add(size=80, location=(0, 0, ground_y))   # la app deja el piso en -halfY
floor = bpy.context.active_object
floor.is_shadow_catcher = True

# ---------------- Faros y stops ----------------
def emissive(mat_name, color, strength):
    m = bpy.data.materials.get(mat_name)
    if not m or not m.use_nodes:
        return
    for n in m.node_tree.nodes:
        if n.type == "BSDF_PRINCIPLED":
            n.inputs["Emission Color"].default_value = (*color, 1)
            n.inputs["Emission Strength"].default_value = strength
            for l in list(m.node_tree.links):          # textura emisiva del glTF: se reemplaza por color plano
                if l.to_socket == n.inputs["Emission Color"]:
                    m.node_tree.links.remove(l)


light_level = 1.0 if NIGHT else 0.28
# los haces sobre el piso los dibuja la app encima del video (igual que en 3D en vivo)


def set_lights(boost):
    h = light_level + boost
    emissive("Headlight", (0.9, 0.95, 1.0), 14.0 * h)
    r = 0.9 + 1.6 * light_level
    emissive("Taillight", (1.0, 0.007, 0.0), 1.2 * r)


# ---------------- Render ----------------
scene.render.engine = "CYCLES"
prefs = bpy.context.preferences.addons["cycles"].preferences
for kind in ("OPTIX", "CUDA"):
    try:
        prefs.compute_device_type = kind
        prefs.get_devices()
        for d in prefs.devices:
            d.use = d.type == kind
        scene.cycles.device = "GPU"
        print("CINE dispositivo", kind)
        break
    except Exception as e:      # noqa: BLE001
        print("sin", kind, e)
scene.cycles.samples = SAMPLES
scene.cycles.use_denoising = True
scene.cycles.max_bounces = 6
scene.render.film_transparent = True
scene.view_settings.view_transform = "AgX"
scene.view_settings.look = "AgX - Medium High Contrast"
scene.render.image_settings.file_format = "PNG"
scene.render.image_settings.color_mode = "RGBA"
scene.render.image_settings.color_depth = "8"

duration = {"intro": INTRO_SECONDS + INTRO_TAIL, "rest": 0.0}.get(CLIP, TRICKS.get(CLIP, 0.0))
count = max(1, int(round(duration * FPS)) + 1)
frames = [int(f) for f in opts["frames"].split(",")] if "frames" in opts else list(range(count))
os.makedirs(OUT, exist_ok=True)

# Solo se renderiza la zona que ocupa la camioneta en el clip (unión de todos sus cuadros, con margen para la
# sombra): la imagen sigue siendo de 1280x800, transparente fuera. Mucho más rápido que el cuadro entero.
from bpy_extras.object_utils import world_to_camera_view  # noqa: E402

corners = [Vector(c) for c in ((lo.x, lo.y, lo.z), (hi.x, hi.y, hi.z))]
box = [Vector((x, y, z)) for x in (lo.x, hi.x) for y in (lo.y, hi.y) for z in (lo.z, hi.z)]
u0, v0, u1, v1 = 1.0, 1.0, 0.0, 0.0
for f in range(0, count, 2):
    rig.matrix_world = C @ state_at(f / FPS)["m"] @ CI
    bpy.context.view_layer.update()
    for p in box:
        q = world_to_camera_view(scene, cam, rig.matrix_world @ p)
        u0, u1 = min(u0, q.x), max(u1, q.x)
        v0, v1 = min(v0, q.y), max(v1, q.y)
mx, my = 0.06, 0.08
scene.render.use_border = True
scene.render.use_crop_to_border = False
scene.render.border_min_x, scene.render.border_max_x = max(0.0, u0 - mx), min(1.0, u1 + mx)
scene.render.border_min_y, scene.render.border_max_y = max(0.0, v0 - my), min(1.0, v1 + my / 2)
scene.render.use_persistent_data = True
print("CINE zona", [round(v, 3) for v in (scene.render.border_min_x, scene.render.border_max_x,
                                          scene.render.border_min_y, scene.render.border_max_y)])
for f in frames:
    path = os.path.join(OUT, f"cuadro_{f:04d}.png")
    if os.path.exists(path) and "frames" not in opts:
        continue                                # permite retomar un render cortado
    st = state_at(f / FPS)
    apply(st)
    set_lights(st["boost"])
    bpy.context.view_layer.update()
    scene.render.filepath = path
    bpy.ops.render.render(write_still=True)
    print(f"CINE cuadro {f + 1}/{count}", flush=True)
print("CINE listo", CLIP, VARIANT, len(frames))
