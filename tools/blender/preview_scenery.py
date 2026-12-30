"""
Vista previa (solo para revisar en el PC): la Hilux sobre el fondo generado por make_scenery.py, con la misma
cámara que la app (HiluxScene) y el mismo encaje del fondo (PhotoBackdrop). Render Cycles con atrapa-sombras.

  blender -b --factory-startup -P preview_scenery.py -- <modelo.glb> <hdr> <scenery_dir> <name> <out.png>
"""
import json
import math
import os
import sys

import bpy
import numpy as np
from mathutils import Vector

GLB, HDR, SDIR, NAME, OUT = sys.argv[sys.argv.index("--") + 1:][:5]
meta = json.load(open(os.path.join(SDIR, NAME + ".json")))
RW, RH = 960, 600
FOCAL = 28.0
EYE = Vector((7.6, 0.9, 6.9)); TARGET = Vector((0.0, 0.2, 0.0))   # glTF (Y arriba)

bpy.ops.wm.read_factory_settings(use_empty=True)
sc = bpy.context.scene
bpy.ops.import_scene.gltf(filepath=GLB)
objs = [o for o in sc.objects if o.type == "MESH"]
pts = [o.matrix_world @ Vector(c) for o in objs for c in o.bound_box]
mn = Vector((min(p.x for p in pts), min(p.y for p in pts), min(p.z for p in pts)))
mx = Vector((max(p.x for p in pts), max(p.y for p in pts), max(p.z for p in pts)))
center = (mn + mx) / 2
roots = [o for o in sc.objects if o.parent is None]
for o in roots:
    o.location -= center
ground_z = mn.z - center.z
print("caja", (mx - mn), "suelo", ground_z)

gl2b = lambda v: Vector((v.x, -v.z, v.y))
cam_d = bpy.data.cameras.new("cam"); cam_d.lens = FOCAL; cam_d.sensor_fit = "VERTICAL"; cam_d.sensor_height = 24
cam = bpy.data.objects.new("cam", cam_d); sc.collection.objects.link(cam); sc.camera = cam
cam.location = gl2b(EYE)
cam.rotation_euler = (gl2b(TARGET) - gl2b(EYE)).to_track_quat("-Z", "Y").to_euler()

# piso atrapa-sombras
bpy.ops.mesh.primitive_plane_add(size=60, location=(0, 0, ground_z))
bpy.context.object.is_shadow_catcher = True

# mundo: HDRI girado para coincidir con la app (u de la vista inicial = yaw0)
img = bpy.data.images.load(HDR)
w, h = img.size
px = np.empty(w * h * 4, np.float32); img.pixels.foreach_get(px)
shift = int(round((0.6164 - meta["yaw0"]) * w))
rolled = np.roll(px.reshape(h, w, 4), shift, axis=1)
img2 = bpy.data.images.new("env", w, h, float_buffer=True); img2.pixels.foreach_set(rolled.ravel())
world = bpy.data.worlds.new("w"); sc.world = world; world.use_nodes = True
nt = world.node_tree
tex = nt.nodes.new("ShaderNodeTexEnvironment"); tex.image = img2
nt.links.new(tex.outputs[0], nt.nodes["Background"].inputs[0])

sc.render.engine = "CYCLES"; sc.cycles.samples = 48; sc.cycles.use_denoising = True
sc.render.film_transparent = True
sc.render.resolution_x, sc.render.resolution_y = RW, RH
sc.view_settings.view_transform = "Standard"; sc.view_settings.exposure = math.log2(0.20 / meta["key"]) + math.log2(2.0 ** meta.get("exposure", 0))
tmp = OUT + ".car.png"
sc.render.filepath = tmp; sc.render.image_settings.file_format = "PNG"; sc.render.image_settings.color_mode = "RGBA"
bpy.ops.render.render(write_still=True)

# fondo con el mismo encaje que la app
bg = bpy.data.images.load(os.path.join(SDIR, NAME + ".webp"))
bw, bh = bg.size
b = np.empty(bw * bh * 4, np.float32); bg.pixels.foreach_get(b); b = b.reshape(bh, bw, 4)[::-1]
F = (RH / 2) / math.tan(math.atan(12 / FOCAL))
s = F / meta["bg"]["fp"]
pitch = math.atan2(EYE.y - TARGET.y, math.hypot(EYE.x - TARGET.x, EYE.z - TARGET.z))
dy = F * (math.tan(pitch) - math.tan(math.radians(meta["bg"]["pitchDeg"])))
xs = (np.arange(RW) + 0.5 - RW / 2) / s + bw / 2
ys = (np.arange(RH) + 0.5 - RH / 2 + dy) / s + meta["bg"]["r0"]
XI = np.clip(xs.astype(int), 0, bw - 1); YI = np.clip(ys.astype(int), 0, bh - 1)
back = b[YI[:, None], XI[None, :], :3]
car = bpy.data.images.load(tmp); c = np.empty(RW * RH * 4, np.float32); car.pixels.foreach_get(c)
c = c.reshape(RH, RW, 4)[::-1]
a = c[..., 3:4]
comp = c[..., :3] * a + back * (1 - a)       # el atrapa-sombras oscurece vía alfa
outi = bpy.data.images.new("comp", RW, RH)
o = np.ones((RH, RW, 4), np.float32); o[..., :3] = np.clip(comp, 0, 1)[::-1]
outi.pixels.foreach_set(o.ravel()); outi.filepath_raw = OUT; outi.file_format = "PNG"; outi.save()
os.remove(tmp)
print("preview", OUT, "pitch", math.degrees(pitch))
