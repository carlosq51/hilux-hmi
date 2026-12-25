"""
Genera una Toyota Hilux doble cabina (2016) low-poly, blanca, para el HMI.

Uso (desde la raíz del proyecto):
  "C:\\Program Files\\Blender Foundation\\Blender 5.3\\blender.exe" -b -P tools/blender/build_hilux.py -- <salida.glb> [<salida.blend>]

Convenciones que usa la app (no cambiar sin tocar HiluxScene.kt):
  - Unidades en metros, ruedas tocando el suelo (z = 0), frente hacia +X (glTF: +X, arriba +Y).
  - Ruedas: objetos wheel_FL, wheel_FR, wheel_RL, wheel_RR con el origen en el eje (giran sobre Y de Blender).
  - Materiales: Paint, Glass, Trim, Chrome, Tire, Rim, Headlight (emisivo), Taillight (emisivo).
Presupuesto: < 30k triángulos (Mali-G31 + 2 GB de RAM).
"""
import math
import sys

import bmesh
import bpy

argv = sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else []
OUT_GLB = argv[0] if argv else "hilux.glb"
OUT_BLEND = argv[1] if len(argv) > 1 else None

# ---------------- Escena limpia ----------------
bpy.ops.wm.read_factory_settings(use_empty=True)
scene = bpy.context.scene
scene.unit_settings.system = "METRIC"

# ---------------- Materiales ----------------
def material(name, color, rough=0.5, metal=0.0, emission=None, strength=0.0, coat=0.0, alpha=1.0):
    m = bpy.data.materials.new(name)
    m.use_nodes = True
    bsdf = m.node_tree.nodes.get("Principled BSDF")
    bsdf.inputs["Base Color"].default_value = (*color, 1.0)
    bsdf.inputs["Roughness"].default_value = rough
    bsdf.inputs["Metallic"].default_value = metal
    for key in ("Coat Weight", "Clearcoat"):
        if key in bsdf.inputs:
            bsdf.inputs[key].default_value = coat
            break
    if emission is not None:
        for key in ("Emission Color", "Emission"):
            if key in bsdf.inputs:
                bsdf.inputs[key].default_value = (*emission, 1.0)
                break
        bsdf.inputs["Emission Strength"].default_value = strength
    if alpha < 1.0:
        bsdf.inputs["Alpha"].default_value = alpha
        if hasattr(m, "surface_render_method"):
            m.surface_render_method = "BLENDED"
        elif hasattr(m, "blend_method"):
            m.blend_method = "BLEND"
    return m

PAINT = material("Paint", (0.93, 0.93, 0.92), rough=0.22, coat=1.0)        # Blanco Super White
GLASS = material("Glass", (0.02, 0.03, 0.04), rough=0.05, metal=0.2, alpha=0.85)
TRIM = material("Trim", (0.025, 0.025, 0.028), rough=0.6)                   # plásticos negros
CHROME = material("Chrome", (0.8, 0.8, 0.82), rough=0.12, metal=1.0)
TIRE = material("Tire", (0.018, 0.018, 0.02), rough=0.85)
RIM = material("Rim", (0.55, 0.56, 0.58), rough=0.3, metal=1.0)
HEAD = material("Headlight", (0.9, 0.95, 1.0), rough=0.1, emission=(0.85, 0.92, 1.0), strength=0.0)
TAIL = material("Taillight", (0.35, 0.0, 0.0), rough=0.15, emission=(1.0, 0.05, 0.03), strength=0.0)

# ---------------- Utilidades de malla ----------------
def new_object(name, bm, mat, smooth_angle=None, bevel=None):
    me = bpy.data.meshes.new(name)
    bmesh.ops.recalc_face_normals(bm, faces=bm.faces[:])
    bm.to_mesh(me)
    bm.free()
    obj = bpy.data.objects.new(name, me)
    scene.collection.objects.link(obj)
    me.materials.append(mat)
    if bevel:
        mod = obj.modifiers.new("Bevel", "BEVEL")
        mod.width = bevel
        mod.segments = 3
        mod.limit_method = "ANGLE"
        mod.angle_limit = math.radians(30)
    if smooth_angle is not None:
        bpy.context.view_layer.objects.active = obj
        for o in bpy.context.selected_objects:
            o.select_set(False)
        obj.select_set(True)
        try:
            bpy.ops.object.shade_smooth_by_angle(angle=math.radians(smooth_angle))
        except Exception:
            for p in me.polygons:
                p.use_smooth = True
    return obj


def profile_extrude(name, pts_xz, half_w, mat, y0=None, **kw):
    """Extruye un perfil lateral (lista de (x, z) en sentido antihorario) a lo ancho en Y."""
    bm = bmesh.new()
    ya, yb = (-half_w, half_w) if y0 is None else y0
    a = [bm.verts.new((x, ya, z)) for x, z in pts_xz]
    b = [bm.verts.new((x, yb, z)) for x, z in pts_xz]
    bm.faces.new(list(reversed(a)))
    bm.faces.new(b)
    n = len(pts_xz)
    for i in range(n):
        j = (i + 1) % n
        bm.faces.new((a[i], a[j], b[j], b[i]))
    return new_object(name, bm, mat, **kw)


def box(name, x0, x1, y0, y1, z0, z1, mat, **kw):
    bm = bmesh.new()
    bmesh.ops.create_cube(bm, size=1.0)
    for v in bm.verts:
        v.co.x = x0 + (v.co.x + 0.5) * (x1 - x0)
        v.co.y = y0 + (v.co.y + 0.5) * (y1 - y0)
        v.co.z = z0 + (v.co.z + 0.5) * (z1 - z0)
    return new_object(name, bm, mat, **kw)


def mirrored_box(name, x0, x1, y0, y1, z0, z1, mat, **kw):
    box(name + "_L", x0, x1, y0, y1, z0, z1, mat, **kw)
    box(name + "_R", x0, x1, -y1, -y0, z0, z1, mat, **kw)


def cylinder_bm(bm, r, depth, segs, y_offset=0.0):
    """Cilindro con el eje en Y, centrado en el origen (+ desplazamiento en Y)."""
    res = bmesh.ops.create_cone(bm, cap_ends=True, segments=segs, radius1=r, radius2=r, depth=depth)
    for v in res["verts"]:
        x, y, z = v.co
        v.co = (x, z + y_offset, -y)  # Z -> Y
    return res


def fender_flare(name, cx, side, r_in=0.455, r_out=0.53, y_in=0.86, y_out=0.95, z_axle=0.385):
    """Arco negro sobre la rueda (media dona plana), sin booleanas."""
    bm = bmesh.new()
    segs = 18
    sgn = 1 if side > 0 else -1
    rings = []
    for i in range(segs + 1):
        t = math.radians(8 + (180 - 16) * i / segs)
        c, s = math.cos(t), math.sin(t)
        quad = [
            (cx + r_in * c, sgn * y_in, z_axle + r_in * s),
            (cx + r_out * c, sgn * y_in, z_axle + r_out * s),
            (cx + r_out * c, sgn * y_out, z_axle + r_out * s),
            (cx + r_in * c, sgn * y_out, z_axle + r_in * s),
        ]
        rings.append([bm.verts.new(p) for p in quad])
    for i in range(segs):
        a, b = rings[i], rings[i + 1]
        for k in range(4):
            k2 = (k + 1) % 4
            bm.faces.new((a[k], b[k], b[k2], a[k2]))
    bm.faces.new(rings[0])
    bm.faces.new(list(reversed(rings[-1])))
    return new_object(name, bm, TRIM, smooth_angle=50)


# ---------------- Dimensiones (Hilux doble cabina 2016) ----------------
L2 = 2.665                # medio largo (5.33 m)
HALF_W = 0.90             # medio ancho de carrocería (1.80 m sin espejos)
FRONT_AXLE = 1.76
REAR_AXLE = FRONT_AXLE - 3.085
WHEEL_R = 0.385           # 265/65R17
TRACK_Y = 0.775

# ---------------- Carrocería ----------------
body = profile_extrude("Body", [
    (2.55, 0.50), (L2, 0.62), (L2 + 0.02, 0.95), (2.56, 1.10), (1.62, 1.20),
    (-2.62, 1.20), (-L2 - 0.01, 1.16), (-L2, 0.62), (-2.55, 0.50),
], HALF_W, PAINT, smooth_angle=35, bevel=0.035)

# Huecos de rueda: booleana con cilindros (se aplica al exportar)
for i, ax in enumerate((FRONT_AXLE, REAR_AXLE)):
    bm = bmesh.new()
    cylinder_bm(bm, 0.455, 2.2, 32)
    cutter = new_object(f"WheelCut{i}", bm, TRIM)
    cutter.location = (ax, 0.0, WHEEL_R)
    mod = body.modifiers.new(f"Well{i}", "BOOLEAN")
    mod.operation = "DIFFERENCE"
    mod.object = cutter
    cutter.hide_set(True)
    cutter.hide_render = True

# Caja (tolva) hueca
bed_cut = box("BedCut", -2.56, -0.74, -0.80, 0.80, 0.86, 1.4, TRIM)
mod = body.modifiers.new("Bed", "BOOLEAN")
mod.operation = "DIFFERENCE"
mod.object = bed_cut
bed_cut.hide_set(True)
bed_cut.hide_render = True
box("BedLiner", -2.56, -0.74, -0.80, 0.80, 0.86, 0.88, TRIM)

# Cabina: vidrios + techo + pilares
profile_extrude("Greenhouse", [(1.60, 1.20), (0.84, 1.75), (-0.44, 1.78), (-0.60, 1.20)], 0.81, GLASS, smooth_angle=20)
profile_extrude("Roof", [(0.95, 1.71), (0.84, 1.785), (-0.44, 1.815), (-0.53, 1.71)], 0.80, PAINT, smooth_angle=30, bevel=0.02)
mirrored_box("PillarB", 0.20, 0.30, 0.795, 0.815, 1.20, 1.77, PAINT)
mirrored_box("PillarC", -0.60, -0.42, 0.79, 0.815, 1.20, 1.77, PAINT)
profile_extrude("PillarA_L", [(1.60, 1.20), (1.52, 1.20), (0.80, 1.74), (0.86, 1.75)], 0, PAINT, y0=(0.78, 0.82))
profile_extrude("PillarA_R", [(1.60, 1.20), (1.52, 1.20), (0.80, 1.74), (0.86, 1.75)], 0, PAINT, y0=(-0.82, -0.78))

# Frente
box("Grille", L2 - 0.03, L2 + 0.035, -0.52, 0.52, 0.74, 1.04, TRIM, bevel=0.01)
for z in (0.82, 0.93):
    box(f"GrilleBar{z}", L2 + 0.03, L2 + 0.045, -0.50, 0.50, z, z + 0.035, CHROME, bevel=0.005)
mirrored_box("Headlight", L2 - 0.12, L2 + 0.03, 0.54, 0.84, 0.94, 1.05, HEAD, bevel=0.01)
box("FrontBumper", L2 - 0.10, L2 + 0.07, -0.90, 0.90, 0.48, 0.70, TRIM, smooth_angle=40, bevel=0.03)
mirrored_box("Foglamp", L2 + 0.065, L2 + 0.075, 0.62, 0.76, 0.56, 0.62, CHROME)

# Atrás
mirrored_box("Taillight", -L2 - 0.03, -L2 + 0.02, 0.70, 0.87, 0.84, 1.13, TAIL, bevel=0.008)
box("RearBumper", -L2 - 0.10, -L2 + 0.05, -0.88, 0.88, 0.50, 0.66, CHROME, bevel=0.02)
box("TailgateHandle", -L2 - 0.02, -L2, -0.12, 0.12, 1.06, 1.10, CHROME)

# Lados: espejos, estribos, manijas, arcos
mirrored_box("Mirror", 1.32, 1.50, 0.90, 1.06, 1.26, 1.40, PAINT, bevel=0.02)
mirrored_box("Step", -0.95, 1.30, 0.86, 0.98, 0.44, 0.49, CHROME, bevel=0.01)
for x in (0.95, -0.05):
    mirrored_box(f"Handle{x}", x - 0.08, x + 0.08, 0.90, 0.915, 1.06, 1.09, CHROME)
for ax in (FRONT_AXLE, REAR_AXLE):
    for side in (1, -1):
        fender_flare(f"Flare{ax:.1f}{side}", ax, side)

# ---------------- Ruedas (un objeto por rueda, origen en el eje) ----------------
def wheel(name, x, side):
    parts = []
    sgn = 1 if side > 0 else -1
    bm = bmesh.new(); cylinder_bm(bm, WHEEL_R, 0.265, 40)
    parts.append(new_object(name + "_tire", bm, TIRE, smooth_angle=40, bevel=0.03))
    bm = bmesh.new(); cylinder_bm(bm, 0.235, 0.20, 32, y_offset=sgn * 0.04)
    parts.append(new_object(name + "_rim", bm, RIM, smooth_angle=40))
    bm = bmesh.new(); cylinder_bm(bm, 0.065, 0.05, 16, y_offset=sgn * 0.14)
    parts.append(new_object(name + "_hub", bm, CHROME, smooth_angle=40))
    for k in range(6):  # rayos: hacen visible el giro
        a = math.radians(k * 60)
        bm = bmesh.new()
        bmesh.ops.create_cube(bm, size=1.0)
        for v in bm.verts:
            rx, ry, rz = v.co.x * 0.20 + 0.12, v.co.y * 0.035 + sgn * 0.135, v.co.z * 0.05
            v.co = (rx * math.cos(a) - rz * math.sin(a), ry, rx * math.sin(a) + rz * math.cos(a))
        parts.append(new_object(f"{name}_spoke{k}", bm, CHROME))
    for o in bpy.context.selected_objects:
        o.select_set(False)
    for p in parts:
        p.select_set(True)
    bpy.context.view_layer.objects.active = parts[0]
    bpy.ops.object.join()
    obj = bpy.context.view_layer.objects.active
    obj.name = name
    obj.data.name = name
    obj.location = (x, side * TRACK_Y, WHEEL_R)
    return obj

wheel("wheel_FL", FRONT_AXLE, 1)
wheel("wheel_FR", FRONT_AXLE, -1)
wheel("wheel_RL", REAR_AXLE, 1)
wheel("wheel_RR", REAR_AXLE, -1)

# ---------------- Limpieza y exportación ----------------
bpy.context.view_layer.objects.active = body
for o in bpy.context.selected_objects:
    o.select_set(False)
body.select_set(True)
for mod in list(body.modifiers):
    bpy.ops.object.modifier_apply(modifier=mod.name)
for name in ("WheelCut0", "WheelCut1", "BedCut"):
    bpy.data.objects.remove(bpy.data.objects[name], do_unlink=True)

tris = 0
deps = bpy.context.evaluated_depsgraph_get()
for o in scene.objects:
    if o.type == "MESH":
        me = o.evaluated_get(deps).to_mesh()
        me.calc_loop_triangles()
        tris += len(me.loop_triangles)
        o.evaluated_get(deps).to_mesh_clear()
print(f"HILUX_TRIANGLES={tris}")

if OUT_BLEND:
    bpy.ops.wm.save_as_mainfile(filepath=OUT_BLEND)

bpy.ops.export_scene.gltf(filepath=OUT_GLB, export_format="GLB", export_apply=True, use_selection=False)
print(f"HILUX_EXPORTED={OUT_GLB}")
