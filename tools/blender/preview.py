"""Render de vista previa: blender -b out/hilux.blend -P preview.py -- salida.png [34|side|front|rear|low]"""
import math
import sys

import bpy
from mathutils import Vector

args = sys.argv[sys.argv.index("--") + 1:]
out = args[0]
view = args[1] if len(args) > 1 else "34"
scene = bpy.context.scene

cam_data = bpy.data.cameras.new("Cam")
cam = bpy.data.objects.new("Cam", cam_data)
scene.collection.objects.link(cam)
positions = {
    "34": ((6.2, -5.4, 2.6), 40),       # 3/4 delantero derecho (como en la app)
    "side": ((0.0, -11.0, 0.95), 50),   # lateral derecho, para comparar silueta
    "front": ((9.0, 0.0, 1.0), 50),
    "rear": ((-6.0, -5.0, 2.4), 40),
    "low": ((5.0, -4.2, 0.30), 32),     # bajo, para ver la parte inferior (como al girar en la app)
}
cam.location, cam_data.lens = positions[view]
if view == "side":
    cam_data.type = "ORTHO"
    cam_data.ortho_scale = 6.2
target = Vector((0.0, 0.0, 0.45 if view == "low" else 0.9))
direction = target - cam.location
cam.rotation_euler = direction.to_track_quat("-Z", "Y").to_euler()
scene.camera = cam

# Igual que la app (Filament): sin caras traseras en materiales de una cara
for m in bpy.data.materials:
    m.use_backface_culling = True

sun = bpy.data.objects.new("Sun", bpy.data.lights.new("Sun", "SUN"))
sun.data.energy = 4.0
sun.rotation_euler = (math.radians(50), 0, math.radians(30))
scene.collection.objects.link(sun)

world = bpy.data.worlds.new("World")
world.use_nodes = True
world.node_tree.nodes["Background"].inputs[0].default_value = (0.55, 0.58, 0.62, 1)
world.node_tree.nodes["Background"].inputs[1].default_value = 0.8
scene.world = world

bpy.ops.mesh.primitive_plane_add(size=30)
floor = bpy.context.active_object
mat = bpy.data.materials.new("Floor")
mat.use_nodes = True
mat.node_tree.nodes["Principled BSDF"].inputs["Base Color"].default_value = (0.03, 0.035, 0.04, 1)
floor.data.materials.append(mat)

for engine in ("BLENDER_EEVEE_NEXT", "BLENDER_EEVEE", "CYCLES"):
    try:
        scene.render.engine = engine
        break
    except TypeError:
        continue
scene.render.resolution_x = 1100
scene.render.resolution_y = 620
scene.render.filepath = out
bpy.ops.render.render(write_still=True)
