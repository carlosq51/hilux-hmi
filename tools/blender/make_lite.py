"""
Versión liviana de un modelo (calidad Media/Baja): menos triángulos con Decimate, mismos nombres de objetos
(wheel_*) y materiales (Paint, Headlight, Taillight), así la app la usa igual.

  blender -b --factory-startup --python-exit-code 1 -P make_lite.py -- <entrada.glb> <salida.glb> [triángulos]
"""
import sys

import bpy

args = sys.argv[sys.argv.index("--") + 1:]
SRC, DST = args[:2]
TARGET = int(args[2]) if len(args) > 2 else 60000

bpy.ops.wm.read_factory_settings(use_empty=True)
bpy.ops.import_scene.gltf(filepath=SRC)
meshes = [o for o in bpy.context.scene.objects if o.type == "MESH"]


def tris(o):
    return sum(len(p.vertices) - 2 for p in o.data.polygons)


total = sum(tris(o) for o in meshes)
ratio = min(1.0, TARGET / total)
print("triángulos", total, "→ objetivo", TARGET, "ratio", round(ratio, 3))
for o in meshes:
    t = tris(o)
    if t < 2000:          # piezas chicas (logos, luces): se dejan intactas, ahí se notaría
        continue
    m = o.modifiers.new("lite", "DECIMATE")
    m.decimate_type = "COLLAPSE"
    m.ratio = ratio
    m.use_collapse_triangulate = True
    # las ruedas se ven de cerca y giran: un poco más de detalle
    if o.name.startswith("wheel_"):
        m.ratio = min(1.0, ratio * 1.5)
bpy.ops.export_scene.gltf(filepath=DST, export_format="GLB", export_apply=True, use_selection=False,
                          export_image_format="AUTO", export_vertex_color="NONE")
bpy.ops.wm.read_factory_settings(use_empty=True)
bpy.ops.import_scene.gltf(filepath=DST)
print("resultado", sum(tris(o) for o in bpy.context.scene.objects if o.type == "MESH"))
