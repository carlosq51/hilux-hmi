"""
Convierte un modelo descargado de Sketchfab (glTF) al formato que usa la app.

Uso (desde la raíz del proyecto):
  "C:\\Program Files\\Blender Foundation\\Blender 5.3\\blender.exe" -b --factory-startup \
      -P tools/blender/convert_model.py -- <2021|2026> <salida.glb> [<salida.blend>]

Pasos: borra interior/chasis/placas, gira el modelo (frente hacia +X), lo escala al largo real,
separa las 4 ruedas (wheel_FL/FR/RL/RR con el origen en el eje), reduce triángulos, achica texturas
y renombra materiales para la app (Paint, Headlight, Taillight).

Modelos (CC-BY 4.0, ver CREDITS.md):
  2021: "Toyota Hilux Revo Prerunner 2021" por Asadawut.Kaewma
  2026: "TOYOTA HILUX 2026" por GARAGISTA
"""
import math
import os
import sys

import bmesh
import bpy
from mathutils import Matrix, Vector

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
SRC = os.path.join(ROOT, "tools", "blender", "source")

INTERIOR_2021 = {
    "plastic_int", "black_int", "black_matte_int", "seat_leather", "plastic_roof", "leather_int", "chrome_int",
    "chrome_matte_int", "black_int_2", "velvet_ground", "velvet_roof", "black_metallic_int", "seatbelt", "stitch_int",
    "ind_screen", "material", "ind_decal", "ind_1", "glass_dashboard", "Android_Auto", "Material_349",
    "plate_cover_titanium", "Material_361", "sticker_decal",
}
CONFIGS = {
    "2021": dict(
        src=os.path.join(SRC, "toyota_hilux_revo_prerunner_2021", "scene.gltf"),
        delete_mats=INTERIOR_2021,
        paint=["carpaint"],
        head=["light"],
        tail=["r_glass", "Material_363", "Material_362"],
        opaque_glass=["windows_glass"],
        tire_mats=["tire"],
        static_mats=["brakepump", "HILUX_EX_WHEEL_DRUM_BRAKE_MAT", "HILUX_EX_WHEEL_TYRE_SHADOW_MAT"],
        under=["black_0", "black_matt", "exhuast_revo"],   # chasis, resortes, escape: se ven al girar la camioneta
        length=5.33,
    ),
    "2026": dict(
        src=os.path.join(SRC, "toyota_hilux_2026", "scene.gltf"),
        delete_mats={"Black_interior", "plate", "W-rope", "Case", "bulp"},
        under=["frame", "Black_satin.002", "black_satin", "Black_underbody", "Silver_eh"],   # piso, chasis, cardán
        paint=["body_paint"],
        head=["front_light_emissive"],
        tail=["red_emissive", "glass_red"],
        opaque_glass=["glass_windows", "glass_tinted"],
        tire_mats=["tyre"],
        static_mats=["calipers", "rotors"],
        length=5.32,
    ),
}
TARGET_TRIS = 200_000   # el Mali-G31 del radio dibuja esto a 30+ fps; el celular, de sobra
MAX_TEX = 512

argv = sys.argv[sys.argv.index("--") + 1:]
cfg = CONFIGS[argv[0]]
OUT_GLB = argv[1]
OUT_BLEND = argv[2] if len(argv) > 2 else None

bpy.ops.wm.read_factory_settings(use_empty=True)
bpy.ops.import_scene.gltf(filepath=cfg["src"])
scene = bpy.context.scene


def meshes():
    return [o for o in scene.objects if o.type == "MESH"]


def mat_names(o):
    return [m.name for m in o.data.materials if m]


def bbox(o):
    """Caja en coordenadas de mundo a partir de los vértices (bound_box se actualiza tarde)."""
    mw = o.matrix_world
    pts = [mw @ v.co for v in o.data.vertices] or [mw.translation]
    lo = Vector((min(p[i] for p in pts) for i in range(3)))
    hi = Vector((max(p[i] for p in pts) for i in range(3)))
    return lo, hi


def select_only(objs, active=None):
    bpy.ops.object.select_all(action="DESELECT")
    for o in objs:
        o.select_set(True)
    bpy.context.view_layer.objects.active = active or (objs[0] if objs else None)


# 1. Aplanar jerarquía: cada malla con su propia geometría y transformación aplicada
select_only(meshes())
bpy.ops.object.make_single_user(object=True, obdata=True, material=False)
bpy.ops.object.parent_clear(type="CLEAR_KEEP_TRANSFORM")
for o in [o for o in scene.objects if o.type != "MESH"]:
    bpy.data.objects.remove(o, do_unlink=True)
select_only(meshes())
bpy.ops.object.transform_apply(location=True, rotation=True, scale=True)

# 2. Borrar interior, chasis, placas
removed = 0
for o in meshes():
    names = mat_names(o)
    if not names or names[0] in cfg["delete_mats"] or "plate" in o.name.lower() and "bash" not in o.name.lower():
        bpy.data.objects.remove(o, do_unlink=True)
        removed += 1
print("REMOVED", removed)

# 3. Frente (-Y en ambos modelos) hacia +X, suelo en z=0, largo real
rot = Matrix.Rotation(math.radians(90), 4, "Z")
for o in meshes():
    o.data.transform(rot)
lo = Vector((1e9,) * 3)
hi = Vector((-1e9,) * 3)
for o in meshes():
    a, b = bbox(o)
    lo = Vector((min(lo[i], a[i]) for i in range(3)))
    hi = Vector((max(hi[i], b[i]) for i in range(3)))
s = cfg["length"] / (hi.x - lo.x)
offset = Vector((-(lo.x + hi.x) / 2, -(lo.y + hi.y) / 2, -lo.z))
xf = Matrix.Scale(s, 4) @ Matrix.Translation(offset)
for o in meshes():
    o.data.transform(xf)
    o.data.update()
print("SCALE", round(s, 3))

# 4. Ruedas: centros a partir de las llantas
tires = [o for o in meshes() if any(n in cfg["tire_mats"] for n in mat_names(o))]
centers = []
for t in tires:
    a, b = bbox(t)
    c = (a + b) / 2
    if (b - a).z > 0.5 and not any((c - k).length < 0.3 for k in centers):
        centers.append(c)
assert len(centers) == 4, f"se esperaban 4 ruedas, hay {len(centers)}: {centers}"
radius = max((bbox(t)[1] - bbox(t)[0]).z for t in tires) / 2


def wheel_of(c):
    for i, k in enumerate(centers):
        if (Vector((c.x - k.x, 0, c.z - k.z))).length < radius * 0.6 and abs(c.y - k.y) < 0.35:
            return i
    return None


# Objetos que abarcan varias ruedas (aros/tuercas unidos): separar por piezas sueltas
for o in meshes():
    names = mat_names(o)
    if names and (names[0] in cfg["static_mats"] or names[0] in cfg["under"]):
        continue
    a, b = bbox(o)
    if (b - a).z < radius * 2.4 and ((b - a).x > radius * 3 or (b - a).y > 1.0) and a.z < radius * 2:
        if a.z > radius * 1.6:
            continue
        select_only([o])
        bpy.ops.object.mode_set(mode="EDIT")
        bpy.ops.mesh.select_all(action="SELECT")
        bpy.ops.mesh.separate(type="LOOSE")
        bpy.ops.object.mode_set(mode="OBJECT")

groups = [[] for _ in centers]
for o in meshes():
    names = mat_names(o)
    if names and (names[0] in cfg["static_mats"] or names[0] in cfg["under"]):
        continue
    a, b = bbox(o)
    size = b - a
    if max(size) > radius * 2.3:
        continue
    i = wheel_of((a + b) / 2)
    if i is not None:
        groups[i].append(o)

for i, k in enumerate(centers):
    front = k.x > 0
    left = k.y > 0
    name = "wheel_" + ("F" if front else "R") + ("L" if left else "R")
    parts = groups[i]
    select_only(parts, parts[0])
    bpy.ops.object.join()
    w = bpy.context.view_layer.objects.active
    w.name = name
    w.data.name = name
    w.data.transform(Matrix.Translation(-k))
    w.location = k
    print("WHEEL", name, len(parts), tuple(round(c, 3) for c in k))

# 5. Reducir triángulos (las ruedas conservan el doble de detalle)


def tri_count(o):
    o.data.calc_loop_triangles()
    return len(o.data.loop_triangles)


def weight(o):
    """Cuánto detalle conserva cada pieza: aros y llantas más, la parte de abajo menos."""
    if o.name.startswith("wheel_"):
        return 1.8
    names = mat_names(o)
    if names and names[0] in cfg["under"]:
        return 0.35
    return 1.0


counts = {o.name: tri_count(o) for o in meshes()}
total = sum(counts.values())


def kept(r):
    return sum(n if n < 400 else n * min(1.0, r * weight(o)) for o in meshes() for n in [counts[o.name]])


lo_r, hi_r = 0.0, 1.0
for _ in range(30):   # buscar la proporción que deja ~TARGET_TRIS
    mid = (lo_r + hi_r) / 2
    lo_r, hi_r = (mid, hi_r) if kept(mid) < TARGET_TRIS else (lo_r, mid)
ratio = hi_r
for o in meshes():
    n = counts[o.name]
    if n < 400:
        continue
    r = min(1.0, ratio * weight(o))
    if r >= 0.98:
        continue
    mod = o.modifiers.new("Decimate", "DECIMATE")
    mod.ratio = max(r, 400 / n)
    select_only([o])
    bpy.ops.object.modifier_apply(modifier=mod.name)
print("TRIS_BEFORE", total, "TRIS_AFTER", sum(tri_count(o) for o in meshes()))

# Carrocería en un solo objeto: menos llamadas de dibujo en la GPU del radio (una por material)
body_parts = [o for o in meshes() if not o.name.startswith("wheel_")]
select_only(body_parts, body_parts[0])
bpy.ops.object.join()
bpy.context.view_layer.objects.active.name = "Body"
for o in meshes():   # colores por vértice y UV extra: no se usan e inflan el archivo
    for a in list(o.data.color_attributes):
        o.data.color_attributes.remove(a)
    while len(o.data.uv_layers) > 1:
        o.data.uv_layers.remove(o.data.uv_layers[-1])

# 6. Materiales para la app


def principled(m):
    if not m.use_nodes:
        return None
    return next((n for n in m.node_tree.nodes if n.type == "BSDF_PRINCIPLED"), None)


def unify(names, new_name):
    """Renombra el primer material encontrado y reemplaza los demás por ese."""
    mats = [bpy.data.materials.get(n) for n in names]
    mats = [m for m in mats if m]
    if not mats:
        print("WARN sin material para", new_name)
        return None
    keep = mats[0]
    keep.name = new_name
    for o in meshes():
        for slot in o.material_slots:
            if slot.material in mats[1:]:
                slot.material = keep
    return keep


paint = unify(cfg["paint"], "Paint")
if paint:
    b = principled(paint)
    # Sin texturas de color/metal/rugosidad: la del 2021 era gris metalizado y dejaba el blanco "plomo"
    for key in ("Base Color", "Metallic", "Roughness"):
        for link in list(b.inputs[key].links):
            paint.node_tree.links.remove(link)
    b.inputs["Base Color"].default_value = (0.86, 0.87, 0.86, 1.0)          # blanco (Super White)
    for key in ("Coat Weight", "Clearcoat"):
        if key in b.inputs:
            b.inputs[key].default_value = 1.0                                # barniz
    b.inputs["Metallic"].default_value = 0.0
    b.inputs["Roughness"].default_value = 0.22
unify(cfg["head"], "Headlight")
tail = unify(cfg["tail"], "Taillight")
if tail:
    # Luz trasera roja y opaca como en una camioneta real (en el 2021 era vidrio casi transparente y metálico:
    # reflejaba el estudio y no se veía roja). La app la enciende con emisión roja.
    b = principled(tail)
    for key in ("Base Color", "Metallic", "Roughness", "Alpha", "Emission Color"):
        if key in b.inputs:
            for link in list(b.inputs[key].links):
                tail.node_tree.links.remove(link)
    b.inputs["Base Color"].default_value = (0.55, 0.0, 0.0, 1.0)
    b.inputs["Metallic"].default_value = 0.0
    b.inputs["Roughness"].default_value = 0.25
    b.inputs["Alpha"].default_value = 1.0
    for key in ("Transmission Weight", "Transmission"):
        if key in b.inputs:
            b.inputs[key].default_value = 0.0
    if "Emission Color" in b.inputs:
        b.inputs["Emission Color"].default_value = (1.0, 0.0, 0.0, 1.0)
    if hasattr(tail, "blend_method"):
        tail.blend_method = "OPAQUE"
    if hasattr(tail, "surface_render_method"):
        tail.surface_render_method = "DITHERED"

# Sombras horneadas (occlusion): usan el segundo mapa UV, que se borra arriba; desalineadas oscurecen
# la pintura ("blanco plomo"). Se quitan de todos los materiales.
for m in bpy.data.materials:
    if not m.use_nodes:
        continue
    for n in list(m.node_tree.nodes):
        if n.type == "GROUP" and n.node_tree and "gltf" in n.node_tree.name.lower():
            m.node_tree.nodes.remove(n)

# Vidrios laterales opacos y oscuros (sin interior detrás)
for n in cfg["opaque_glass"]:
    m = bpy.data.materials.get(n)
    if not m:
        continue
    b = principled(m)
    if b:
        for key in ("Alpha", "Base Color"):
            for link in list(b.inputs[key].links):
                m.node_tree.links.remove(link)
        b.inputs["Alpha"].default_value = 1.0
        b.inputs["Base Color"].default_value = (0.015, 0.018, 0.022, 1.0)
        b.inputs["Roughness"].default_value = 0.05
        b.inputs["Metallic"].default_value = 0.2
    if hasattr(m, "surface_render_method"):
        m.surface_render_method = "DITHERED"
    if hasattr(m, "blend_method"):
        m.blend_method = "OPAQUE"

# Materiales y texturas que ya no usa nadie
used = {s.material for o in meshes() for s in o.material_slots if s.material}
for m in list(bpy.data.materials):
    if m not in used:
        bpy.data.materials.remove(m)
for img in list(bpy.data.images):
    if img.users == 0:
        bpy.data.images.remove(img)
        continue
    w, h = img.size
    if max(w, h) > MAX_TEX:
        k = MAX_TEX / max(w, h)
        img.scale(max(1, int(w * k)), max(1, int(h * k)))
        img.pack()

print("MATERIALS", sorted(m.name for m in used))
if OUT_BLEND:
    bpy.ops.wm.save_as_mainfile(filepath=OUT_BLEND)
bpy.ops.export_scene.gltf(filepath=OUT_GLB, export_format="GLB", export_apply=True, use_selection=False,
                          export_image_format="AUTO", export_vertex_color="NONE")
print("EXPORTED", OUT_GLB, os.path.getsize(OUT_GLB))
