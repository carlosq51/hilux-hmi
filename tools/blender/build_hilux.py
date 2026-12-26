"""
Toyota Hilux doble cabina (8ª gen, frente 2021) para el HMI, generada por código.

Uso (desde la raíz del proyecto):
  "C:\\Program Files\\Blender Foundation\\Blender 5.3\\blender.exe" -b --factory-startup -P tools/blender/build_hilux.py -- <salida.glb> [<salida.blend>]

Medidas tomadas de vistas de referencia (5.33 m de largo, 3.085 m entre ejes, 1.815 m de alto).
La carrocería se construye por secciones transversales (loft) y se suaviza con Subdivision Surface.

Convenciones que usa la app (no cambiar sin tocar HiluxScene.kt):
  - Metros, ruedas en z = 0, frente hacia +X (glTF: +X, arriba +Y).
  - Ruedas: objetos wheel_FL, wheel_FR, wheel_RL, wheel_RR con el origen en el eje.
  - Materiales: Paint, Glass, Trim, Chrome, Tire, Rim, Headlight (emisivo), Taillight (emisivo).
Presupuesto: < 80k triángulos (Mali-G31 + 2 GB de RAM).
"""
import math
import sys

import bmesh
import bpy
from mathutils import Vector

argv = sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else []
OUT_GLB = argv[0] if argv else "hilux.glb"
OUT_BLEND = argv[1] if len(argv) > 1 else None

bpy.ops.wm.read_factory_settings(use_empty=True)
scene = bpy.context.scene


# ============================== Materiales ==============================
def material(name, color, rough=0.5, metal=0.0, emission=None, coat=0.0):
    m = bpy.data.materials.new(name)
    m.use_nodes = True
    b = m.node_tree.nodes.get("Principled BSDF")
    b.inputs["Base Color"].default_value = (*color, 1.0)
    b.inputs["Roughness"].default_value = rough
    b.inputs["Metallic"].default_value = metal
    for key in ("Coat Weight", "Clearcoat"):
        if key in b.inputs:
            b.inputs[key].default_value = coat
            break
    if emission is not None:
        for key in ("Emission Color", "Emission"):
            if key in b.inputs:
                b.inputs[key].default_value = (*emission, 1.0)
                break
        b.inputs["Emission Strength"].default_value = 0.0  # la app los enciende
    return m


PAINT = material("Paint", (0.90, 0.905, 0.90), rough=0.22, coat=1.0)      # Super White II
GLASS = material("Glass", (0.012, 0.016, 0.02), rough=0.04, metal=0.3)    # vidrio oscuro opaco (no hay interior)
TRIM = material("Trim", (0.02, 0.02, 0.022), rough=0.45)                  # negro piano / plásticos
CHROME = material("Chrome", (0.85, 0.86, 0.88), rough=0.08, metal=1.0)
TIRE = material("Tire", (0.02, 0.02, 0.022), rough=0.9)
RIM = material("Rim", (0.70, 0.72, 0.75), rough=0.24, metal=1.0)           # aros plateados (aleación SRV)
HEAD = material("Headlight", (0.85, 0.9, 1.0), rough=0.05, emission=(0.85, 0.92, 1.0))
TAIL = material("Taillight", (0.30, 0.0, 0.0), rough=0.1, emission=(1.0, 0.04, 0.02))
MATS = [PAINT, GLASS, TRIM, CHROME, TIRE, RIM, HEAD, TAIL]
I_PAINT, I_GLASS, I_TRIM, I_CHROME = 0, 1, 2, 3


# ============================== Utilidades ==============================
def finish(name, bm, mats, smooth=True, recalc=True, subsurf=0):
    if recalc:
        bmesh.ops.recalc_face_normals(bm, faces=bm.faces[:])
    me = bpy.data.meshes.new(name)
    bm.to_mesh(me)
    bm.free()
    for m in mats:
        me.materials.append(m)
    if smooth:
        for p in me.polygons:
            p.use_smooth = True
    obj = bpy.data.objects.new(name, me)
    scene.collection.objects.link(obj)
    if subsurf:
        mod = obj.modifiers.new("Subsurf", "SUBSURF")
        mod.levels = subsurf
        mod.render_levels = subsurf
    return obj


def loft(name, xs, section, mats, mat_fn=None, closed=True, caps=True, subsurf=0, recalc=True):
    """Une secciones (lista de (y, z)) tomadas en cada x. xs debe ir de adelante (+x) hacia atrás."""
    bm = bmesh.new()
    rings = [[bm.verts.new((x, y, z)) for (y, z) in section(x)] for x in xs]
    n = len(rings[0])
    for i in range(len(rings) - 1):
        for j in range(n if closed else n - 1):
            j2 = (j + 1) % n
            f = bm.faces.new((rings[i][j], rings[i][j2], rings[i + 1][j2], rings[i + 1][j]))
            if mat_fn:
                f.material_index = mat_fn(f.calc_center_median())
    if caps:
        for ring, rev in ((rings[0], True), (rings[-1], False)):
            try:
                f = bm.faces.new(list(reversed(ring)) if rev else ring)
                if mat_fn:
                    f.material_index = mat_fn(f.calc_center_median())
            except ValueError:
                pass
    return finish(name, bm, mats, recalc=recalc, subsurf=subsurf)


def prism(name, pts, depth_vec, mat, smooth=False):
    """Polígono 3D extruido (para faros, parrilla, molduras)."""
    bm = bmesh.new()
    d = Vector(depth_vec)
    a = [bm.verts.new(p) for p in pts]
    b = [bm.verts.new(Vector(p) + d) for p in pts]
    bm.faces.new(a)
    bm.faces.new(list(reversed(b)))
    for i in range(len(pts)):
        j = (i + 1) % len(pts)
        bm.faces.new((a[i], b[i], b[j], a[j]))
    return finish(name, bm, [mat], smooth=smooth)


def box(name, x0, x1, y0, y1, z0, z1, mat, bevel=0.0):
    bm = bmesh.new()
    bmesh.ops.create_cube(bm, size=1.0)
    for v in bm.verts:
        v.co = (x0 + (v.co.x + 0.5) * (x1 - x0), y0 + (v.co.y + 0.5) * (y1 - y0), z0 + (v.co.z + 0.5) * (z1 - z0))
    obj = finish(name, bm, [mat], smooth=False)
    if bevel:
        mod = obj.modifiers.new("Bevel", "BEVEL")
        mod.width = bevel
        mod.segments = 2
    return obj


def both_sides(fn):
    """Llama fn(sign, sufijo) para el lado izquierdo (+y) y derecho (-y)."""
    fn(1, "_L")
    fn(-1, "_R")


def lathe(bm, profile, segs, y_sign=1):
    """Gira un perfil [(radio, y)] alrededor del eje Y (para llantas y aros)."""
    verts = [bm.verts.new((r, y * y_sign, 0.0)) for r, y in profile]
    edges = [bm.edges.new((verts[i], verts[i + 1])) for i in range(len(verts) - 1)]
    bmesh.ops.spin(bm, geom=verts + edges, cent=(0, 0, 0), axis=(0, 1, 0), angle=math.radians(360), steps=segs,
                   use_merge=True)


def interp(table, x, smooth=True):
    """Interpolación en una tabla [(x, valor)] ordenada por x ascendente (suavizada o lineal)."""
    if x <= table[0][0]:
        return table[0][1]
    for (x0, v0), (x1, v1) in zip(table, table[1:]):
        if x <= x1:
            t = (x - x0) / (x1 - x0)
            if smooth:
                t = t * t * (3 - 2 * t)
            return v0 + (v1 - v0) * t
    return table[-1][1]


def frange(a, b, step):
    n = int(round(abs(b - a) / step))
    return [a + (b - a) * i / n for i in range(n + 1)]


# ============================== Medidas ==============================
FRONT = 2.625            # cara frontal de la carrocería
REAR = -2.60             # cara trasera (portalón)
FRONT_AXLE = 1.735
REAR_AXLE = FRONT_AXLE - 3.085
WHEEL_R = 0.386          # 265/60R18
TRACK = 0.775            # medio ancho de vía
BELT = 1.29              # línea de cintura (base de ventanas)
CAB_BACK = -0.88         # fin de la cabina
BED_RAIL = 1.37          # altura de la baranda de la tolva

# Línea superior de la carrocería baja (x → z): cofre que sube hacia el parabrisas, cintura, tolva.
TOP = [(REAR, BED_RAIL - 0.01), (CAB_BACK - 0.02, BED_RAIL), (CAB_BACK + 0.06, BELT), (1.20, BELT + 0.025),
       (1.45, 1.36), (2.15, 1.30), (FRONT, 1.215)]
# Parte inferior (x → z): estribo, y defensas más altas en los extremos.
BOTTOM = [(REAR, 0.58), (-2.40, 0.47), (-2.0, 0.44), (2.15, 0.44), (2.45, 0.50), (FRONT, 0.60)]
# Medio ancho (x → y)
WIDTH = [(REAR, 0.885), (-2.45, 0.905), (-1.6, 0.915), (1.0, 0.915), (2.05, 0.905), (2.45, 0.875), (FRONT, 0.80)]
# Abombado del cofre (x → z extra en el centro)
CROWN = [(1.40, 0.0), (1.60, 0.035), (2.40, 0.04), (FRONT, 0.02)]


def flare(x):
    """Guardafangos abultados sobre las ruedas."""
    f = 0.0
    for ax in (FRONT_AXLE, REAR_AXLE):
        d = (x - ax) / 0.66
        if abs(d) < 1:
            f = max(f, 0.032 * (1 - d * d) ** 1.5)
    return f


def body_section(x):
    zb, zt, w = interp(BOTTOM, x), interp(TOP, x), interp(WIDTH, x)
    crown = interp(CROWN, x) if x > 1.4 else 0.0
    h = zt - zb
    fl = flare(x)
    # Puntos densos en los quiebres para que la subdivisión no los redondee de más.
    right = [
        (-(w - 0.06), zb), (-(w - 0.025), zb + 0.006), (-(w - 0.004 + fl * 0.6), zb + 0.04), (-(w + fl), zb + 0.10),
        (-(w + 0.006 + fl), zb + 0.30 * h), (-(w + 0.006 + fl * 0.7), zb + 0.55 * h),
        (-(w + 0.002), zt - 0.075), (-(w - 0.004), zt - 0.045),                       # línea de carácter
        (-(w - 0.03), zt - 0.012), (-(w - 0.06), zt - 0.002), (-(w - 0.09), zt + crown * 0.3),
        (-(w * 0.55), zt + crown * 0.85),
    ]
    top = [(0.0, zt + crown)]
    left = [(-y, z) for (y, z) in reversed(right)]
    bottom = [(w * 0.5, zb - 0.004), (0.0, zb - 0.006), (-w * 0.5, zb - 0.004)]
    return right + top + left + bottom


# ============================== Carrocería ==============================
# Secciones extra muy juntas en los extremos: mantienen el frente y el portalón rectos tras subdividir.
BODY_XS = [FRONT, FRONT - 0.008, FRONT - 0.025] + frange(FRONT - 0.05, REAR + 0.05, 0.045) + [REAR + 0.025, REAR + 0.008, REAR]
body = loft("Body", BODY_XS, body_section, [PAINT], subsurf=1)

# Cabina (vidrios, techo y pilares): perfil lateral superior x → z
# Parabrisas recto: de la base (1.44, 1.33, bajo el cofre) al techo (0.58, 1.80). Interpolación lineal.
ROOF = [(CAB_BACK, BELT + 0.02), (CAB_BACK + 0.025, 1.68), (CAB_BACK + 0.10, 1.785), (-0.45, 1.815), (0.40, 1.82),
        (0.52, 1.81), (0.60, 1.79), (1.44, BELT + 0.04)]
GH_X0, GH_X1 = 1.44, CAB_BACK


def roof_z(x):
    return interp(ROOF, x, smooth=False)


def greenhouse_section(x):
    zt = max(roof_z(x), BELT + 0.03)
    h = zt - BELT
    wb, wt = 0.825, 0.66      # caída de los costados (tumblehome)
    right = [(-wb, BELT), (-(wb - 0.03), BELT + 0.35 * h), (-(wb - 0.08), BELT + 0.75 * h),
             (-(wt + 0.03), zt - 0.035), (-wt, zt - 0.005), (-0.35, zt + 0.012)]
    left = [(-y, z) for (y, z) in reversed(right)]
    return right + [(0.0, zt + 0.015)] + left


def greenhouse_mat(c):
    x, y, z = c
    zt = roof_z(x)
    side = abs(y) > 0.70
    if z > zt - 0.05 and x < 0.56:
        return I_PAINT                       # techo
    if x < CAB_BACK + 0.14 and side:
        return I_PAINT                       # pilar C
    if -0.02 < x < 0.10 and side:
        return I_TRIM                        # pilar B negro
    if x > 0.50 and abs(y) > 0.62 and z > zt - 0.08:
        return I_PAINT                       # pilar A: franja diagonal junto al parabrisas
    if z < BELT + 0.035:
        return I_TRIM                        # moldura inferior de ventanas
    return I_GLASS


gh = loft("Cabin", frange(GH_X0, GH_X1, 0.035), greenhouse_section, [PAINT, GLASS, TRIM],
          mat_fn=greenhouse_mat, closed=False, caps=False, recalc=False)
# vidrio trasero de la cabina
bm = bmesh.new()
ring = [bm.verts.new((CAB_BACK - 0.002, y, z)) for (y, z) in greenhouse_section(CAB_BACK)]
bm.faces.new(ring)
finish("RearWindow", bm, [GLASS], smooth=False)

# Huecos de rueda y tolva (booleanas aplicadas antes de exportar)
cutters = []
for i, ax in enumerate((FRONT_AXLE, REAR_AXLE)):
    bm = bmesh.new()
    res = bmesh.ops.create_cone(bm, cap_ends=True, segments=48, radius1=0.47, radius2=0.47, depth=2.4)
    for v in res["verts"]:
        x, y, z = v.co
        v.co = (x + ax, z, -y + WHEEL_R + 0.03)
    c = finish(f"WellCut{i}", bm, [TRIM], smooth=False)
    cutters.append(c)
bed = box("BedCut", REAR + 0.06, CAB_BACK - 0.06, -0.80, 0.80, 0.92, 1.6, TRIM)
cutters.append(bed)
for c in cutters:
    mod = body.modifiers.new("Cut_" + c.name, "BOOLEAN")
    mod.operation = "DIFFERENCE"
    mod.object = c
box("BedFloor", REAR + 0.06, CAB_BACK - 0.06, -0.80, 0.80, 0.92, 0.94, TRIM)


# Labios negros de los arcos de rueda
def arch_lip(ax, sign, suffix):
    bm = bmesh.new()
    segs = 28
    rings = []
    w = interp(WIDTH, ax)
    for i in range(segs + 1):
        t = math.radians(-12 + (180 + 24) * i / segs)
        c, s = math.cos(t), math.sin(t)
        quad = []
        for r, yy in ((0.47, w - 0.05), (0.50, w - 0.01), (0.50, w + 0.022), (0.47, w + 0.012)):
            quad.append(bm.verts.new((ax + r * c, sign * yy, WHEEL_R + 0.03 + r * s)))
        rings.append(quad)
    for i in range(segs):
        a, b = rings[i], rings[i + 1]
        for k in range(4):
            k2 = (k + 1) % 4
            bm.faces.new((a[k], b[k], b[k2], a[k2]))
    finish("ArchLip" + suffix + f"{ax:.1f}", bm, [TRIM])


for ax in (FRONT_AXLE, REAR_AXLE):
    both_sides(lambda s, suf, ax=ax: arch_lip(ax, s, suf))

# ============================== Frente ==============================
FX = FRONT + 0.015
# Parrilla trapezoidal grande (marco cromado + interior negro)
grille_outer = [(FX, -0.64, 1.115), (FX, 0.64, 1.115), (FX, 0.70, 0.98), (FX - 0.02, 0.47, 0.60),
                (FX - 0.02, -0.47, 0.60), (FX, -0.70, 0.98)]
grille_inner = [(FX + 0.004, -0.58, 1.08), (FX + 0.004, 0.58, 1.08), (FX + 0.004, 0.63, 0.97),
                (FX - 0.015, 0.43, 0.64), (FX - 0.015, -0.43, 0.64), (FX + 0.004, -0.63, 0.97)]
prism("GrilleFrame", grille_outer, (0.035, 0, 0), CHROME)
prism("GrilleMesh", grille_inner, (0.04, 0, 0), TRIM)
for k, z in enumerate((0.72, 0.80, 0.88, 0.96, 1.03)):
    half = 0.44 + (z - 0.64) * 0.45
    box(f"GrilleSlat{k}", FX + 0.04, FX + 0.05, -half, half, z, z + 0.018, RIM)
box("GrilleBar", FX + 0.05, FX + 0.062, -0.55, 0.55, 0.995, 1.03, CHROME, bevel=0.005)


# Faros: carcasa negra delgada que nace en la esquina de la parrilla y se estira sobre el guardafango,
# reflector cromado adentro, tira LED arriba y dos proyectores.
def headlight(sign, suffix):
    s = sign
    housing = [(FRONT + 0.012, s * 0.62, 1.122), (FRONT - 0.01, s * 0.78, 1.178), (FRONT - 0.16, s * 0.878, 1.205),
               (FRONT - 0.30, s * 0.897, 1.198), (FRONT - 0.28, s * 0.902, 1.15), (FRONT - 0.10, s * 0.865, 1.065),
               (FRONT + 0.012, s * 0.70, 1.03)]
    prism("HeadHousing" + suffix, housing, (0.03, 0, 0), TRIM)
    reflector = [(FRONT + 0.034, s * 0.645, 1.11), (FRONT + 0.012, s * 0.78, 1.162), (FRONT - 0.15, s * 0.873, 1.19),
                 (FRONT - 0.255, s * 0.893, 1.185), (FRONT - 0.10, s * 0.858, 1.08), (FRONT + 0.034, s * 0.705, 1.045)]
    prism("HeadReflector" + suffix, reflector, (0.008, 0, 0), CHROME)
    led = [(FRONT + 0.046, s * 0.65, 1.108), (FRONT + 0.024, s * 0.78, 1.158), (FRONT - 0.14, s * 0.872, 1.185),
           (FRONT - 0.14, s * 0.874, 1.172), (FRONT + 0.024, s * 0.785, 1.143), (FRONT + 0.046, s * 0.655, 1.096)]
    prism("HeadLED" + suffix, led, (0.004, 0, 0), HEAD)
    for k, yc in enumerate((0.70, 0.775)):
        bm = bmesh.new()
        res = bmesh.ops.create_cone(bm, cap_ends=True, segments=16, radius1=0.026, radius2=0.022, depth=0.012)
        for v in res["verts"]:
            x, y, z = v.co
            v.co = (FRONT + 0.046 - 0.012 * k + z, s * yc + x, 1.088 + 0.006 * k + y)
        finish(f"HeadProjector{k}" + suffix, bm, [HEAD], smooth=True)
    # nieblineros verticales en las esquinas de la defensa
    prism("FogInsert" + suffix, [(FRONT + 0.012, s * 0.66, 0.63), (FRONT + 0.012, s * 0.73, 0.63),
                                 (FRONT + 0.005, s * 0.78, 0.92), (FRONT + 0.012, s * 0.73, 0.92)], (0.025, 0, 0), TRIM)
    box("FogLamp" + suffix, FRONT + 0.03, FRONT + 0.042, *sorted((s * 0.67, s * 0.72)), 0.65, 0.70, CHROME)


both_sides(headlight)
box("LowerIntake", FRONT - 0.02, FRONT + 0.03, -0.42, 0.42, 0.50, 0.57, TRIM, bevel=0.01)
box("SkidPlate", FRONT - 0.25, FRONT - 0.02, -0.40, 0.40, 0.40, 0.46, RIM)

# ============================== Atrás ==============================
def taillight(sign, suffix):
    s = sign
    lens = [(REAR - 0.005, s * 0.70, 0.86), (REAR - 0.005, s * 0.70, 1.30), (REAR + 0.06, s * 0.89, 1.30),
            (REAR + 0.10, s * 0.905, 1.12), (REAR + 0.05, s * 0.89, 0.86)]
    prism("Taillight" + suffix, lens, (-0.03, 0, 0), TAIL)
    box("TailChrome" + suffix, REAR - 0.04, REAR - 0.03, *sorted((s * 0.72, s * 0.80)), 1.04, 1.06, CHROME)


both_sides(taillight)
box("RearBumper", REAR - 0.12, REAR + 0.06, -0.89, 0.89, 0.46, 0.64, CHROME, bevel=0.03)
box("RearStep", REAR - 0.13, REAR - 0.04, -0.40, 0.40, 0.57, 0.645, TRIM)
box("TailgateHandle", REAR - 0.02, REAR, -0.13, 0.13, 1.17, 1.21, CHROME, bevel=0.005)
box("BedRailCap", REAR + 0.02, CAB_BACK - 0.02, -0.92, 0.92, BED_RAIL - 0.005, BED_RAIL + 0.012, TRIM)

# ============================== Costados ==============================
def side_details(sign, suffix):
    s = sign
    w = interp(WIDTH, 0.5)
    # estribo negro
    box("Step" + suffix, -0.80, 1.28, *sorted((s * 0.80, s * 0.99)), 0.38, 0.43, TRIM, bevel=0.012)
    # espejo con cubierta cromada
    prism("MirrorArm" + suffix, [(1.33, s * 0.83, 1.32), (1.20, s * 0.83, 1.32), (1.24, s * 0.95, 1.36),
                                 (1.32, s * 0.95, 1.36)], (0, 0, 0.05), TRIM)
    box("Mirror" + suffix, 1.17, 1.33, *sorted((s * 0.94, s * 1.08)), 1.33, 1.47, CHROME, bevel=0.025)
    # manijas cromadas
    for x in (0.80, -0.30):
        box(f"Handle{x}" + suffix, x - 0.09, x + 0.09, *sorted((s * (w + 0.004), s * (w + 0.02))), 1.13, 1.16, CHROME,
            bevel=0.006)
    # juntas de puertas (líneas oscuras finas)
    for x in (1.33, 0.12, CAB_BACK + 0.04):
        box(f"DoorGap{x:.2f}" + suffix, x - 0.0025, x + 0.0025, *sorted((s * (w - 0.01), s * (w + 0.0075))), 0.50,
            BELT - 0.01, TRIM)
    box("MudFlap" + suffix, REAR_AXLE - 0.52, REAR_AXLE - 0.50, *sorted((s * 0.80, s * 0.90)), 0.18, 0.55, TRIM)


both_sides(side_details)

# Antena en el techo
bm = bmesh.new()
res = bmesh.ops.create_cone(bm, cap_ends=True, segments=8, radius1=0.006, radius2=0.003, depth=0.42)
for v in res["verts"]:
    x, y, z = v.co
    v.co = (x + 0.30 + z * 0.35, y + 0.45, z * 0.94 + 1.82 + 0.20)
finish("Antenna", bm, [TRIM], smooth=False)


# ============================== Ruedas ==============================
def wheel(name, x, side):
    sg = 1 if side > 0 else -1
    bm = bmesh.new()
    # llanta: perfil redondeado girado
    tire_profile = [(0.25, -0.12), (0.30, -0.132), (0.355, -0.13), (0.378, -0.115), (WHEEL_R, -0.085),
                    (WHEEL_R + 0.002, 0.0), (WHEEL_R, 0.085), (0.378, 0.115), (0.355, 0.13), (0.30, 0.132),
                    (0.25, 0.12)]
    lathe(bm, tire_profile, 48)
    tire = finish(name + "_tire", bm, [TIRE])
    # aro: barril + labio exterior + fondo hundido (oscuro) para que resalten los rayos
    bm = bmesh.new()
    rim_profile = [(0.235, -0.10), (0.24, 0.095), (0.248, 0.112), (0.236, 0.118), (0.226, 0.105), (0.22, 0.0),
                   (0.0, -0.02)]
    lathe(bm, rim_profile, 40, y_sign=sg)
    rim = finish(name + "_rim", bm, [TIRE])   # interior del barril en negro: hace de "hueco" entre rayos
    bm = bmesh.new()
    lathe(bm, [(0.248, 0.112), (0.236, 0.119), (0.226, 0.106)], 40, y_sign=sg)
    parts = [tire, rim, finish(name + "_lip", bm, [RIM])]
    # cubo central
    bm = bmesh.new()
    lathe(bm, [(0.0, 0.10), (0.06, 0.098), (0.085, 0.085), (0.09, 0.03)], 24, y_sign=sg)
    parts.append(finish(name + "_hub", bm, [RIM]))
    # 6 rayos dobles (como el aro de 18" de la SRV), en relieve desde el cubo hasta el labio
    for k in range(6):
        for off in (-0.10, 0.10):
            a = math.radians(k * 60) + off
            pts = []
            for r, half, yy in ((0.08, 0.02, 0.095), (0.228, 0.015, 0.108)):
                for sgn_t in (1, -1):
                    ang = a + sgn_t * half / r
                    pts.append((r * math.cos(ang), sg * yy, r * math.sin(ang)))
            pts = [pts[0], pts[2], pts[3], pts[1]]
            parts.append(prism(f"{name}_spoke{k}{off}", pts, (0, -sg * 0.05, 0), RIM, smooth=False))
    # disco de freno y caliper detrás de los rayos
    bm = bmesh.new()
    lathe(bm, [(0.09, 0.02), (0.175, 0.02), (0.175, 0.045), (0.09, 0.045)], 32, y_sign=sg)
    parts.append(finish(name + "_disc", bm, [TRIM]))   # acero oscuro: deja ver los rayos
    cal = box(name + "_caliper", -0.06, 0.06, *sorted((sg * 0.008, sg * 0.05)), 0.13, 0.19, TRIM, bevel=0.01)
    parts.append(cal)
    bm = bmesh.new()
    lathe(bm, [(0.0, 0.106), (0.045, 0.104), (0.05, 0.097)], 24, y_sign=sg)
    parts.append(finish(name + "_cap", bm, [CHROME]))

    for o in bpy.context.selected_objects:
        o.select_set(False)
    for p in parts:
        p.select_set(True)
    bpy.context.view_layer.objects.active = parts[0]
    bpy.ops.object.join()
    obj = bpy.context.view_layer.objects.active
    obj.name = name
    obj.data.name = name
    obj.location = (x, side * TRACK, WHEEL_R)
    return obj


wheel("wheel_FL", FRONT_AXLE, 1)
wheel("wheel_FR", FRONT_AXLE, -1)
wheel("wheel_RL", REAR_AXLE, 1)
wheel("wheel_RR", REAR_AXLE, -1)

# ============================== Aplicar y exportar ==============================
for o in bpy.context.selected_objects:
    o.select_set(False)
bpy.context.view_layer.objects.active = body
body.select_set(True)
for mod in list(body.modifiers):
    bpy.ops.object.modifier_apply(modifier=mod.name)
for c in cutters:
    bpy.data.objects.remove(c, do_unlink=True)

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
