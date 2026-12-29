"""
Empaqueta los cuadros de render_cine.py para la app (modo Cine):
  - recorta cada clip al rectángulo que ocupa la camioneta (unión de todos sus cuadros, con su sombra),
  - arma cada cuadro como "alfa apilado": color premultiplicado arriba, alfa (gris) abajo, y lo codifica en H.264 (MP4),
  - las poses de reposo quedan como PNG con transparencia,
  - escribe cine.json con el rectángulo de cada clip en la imagen de 1280x800 (la app lo ubica en pantalla).

Uso (desde la raíz del proyecto):
  blender -b --factory-startup --python-exit-code 1 -P tools/blender/pack_cine.py -- <carpeta_cuadros> <carpeta_assets>
  (carpeta_cuadros: tools/blender/out/cine, con subcarpetas <clip>_<day|night>)
"""
import glob
import json
import os
import shutil
import sys

import bpy
import numpy as np

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
args = sys.argv[sys.argv.index("--") + 1:]
SRC = os.path.abspath(os.path.join(ROOT, args[0]))
DST = os.path.abspath(os.path.join(ROOT, args[1]))
FPS = 30
W, H = 1280, 800
PAD = 8
CLEAN = 8 / 255
os.makedirs(DST, exist_ok=True)


def load(path):
    """PNG -> array (alto, ancho, 4) en 0..1, fila 0 arriba."""
    im = bpy.data.images.load(path)
    im.colorspace_settings.name = "Non-Color"         # tal cual el archivo, sin conversiones
    w, h = im.size
    a = np.empty(w * h * 4, np.float32)
    im.pixels.foreach_get(a)
    bpy.data.images.remove(im)
    a = a.reshape(h, w, 4)[::-1].copy()
    a[..., 3][a[..., 3] < CLEAN] = 0                 # ruido suelto del piso-sombra (Cycles): fuera
    return a


def save(arr, path, alpha):
    h, w = arr.shape[:2]
    im = bpy.data.images.new("tmp", w, h, alpha=alpha, float_buffer=False)
    im.colorspace_settings.name = "Non-Color"
    if arr.shape[2] == 3:
        arr = np.concatenate([arr, np.ones((h, w, 1), np.float32)], 2)
    im.pixels.foreach_set(np.ascontiguousarray(arr[::-1]).ravel())
    im.filepath_raw = path
    im.file_format = "PNG"
    im.save()
    bpy.data.images.remove(im)


def crop_rect(files):
    x0, y0, x1, y1 = W, H, 0, 0
    for f in files:
        m = load(f)[..., 3] > 0
        xs = np.nonzero(m.sum(0) >= 4)[0]            # columnas/filas con algo de verdad (no un pixel suelto)
        ys = np.nonzero(m.sum(1) >= 4)[0]
        if len(xs) and len(ys):
            x0, x1 = min(x0, xs.min()), max(x1, xs.max())
            y0, y1 = min(y0, ys.min()), max(y1, ys.max())
    x0, y0 = max(0, x0 - PAD), max(0, y0 - PAD)
    x1, y1 = min(W, x1 + PAD + 1), min(H, y1 + PAD + 1)
    # múltiplos de 16 (el decodificador de video trabaja en bloques de 16)
    w = min(W, -(-(x1 - x0) // 16) * 16)
    h = min(H, -(-(y1 - y0) // 16) * 16)
    x0 = min(x0, W - w)
    y0 = min(y0, H - h)
    return int(x0), int(y0), int(w), int(h)


def encode(frames_dir, n, w, h, out):
    sc = bpy.data.scenes.new("enc")
    sc.render.resolution_x, sc.render.resolution_y = w, h
    sc.render.resolution_percentage = 100
    sc.render.fps = FPS
    sc.frame_start, sc.frame_end = 1, n
    sc.view_settings.view_transform = "Standard"
    sc.view_settings.look = "None"
    se = sc.sequence_editor_create()
    names = [f"s_{i:04d}.png" for i in range(n)]
    strips = se.strips if hasattr(se, "strips") else se.sequences
    strip = strips.new_image("s", os.path.join(frames_dir, names[0]), channel=1, frame_start=1)
    for nm in names[1:]:
        strip.elements.append(nm)
    strip.colorspace_settings.name = "Non-Color"
    s = sc.render.image_settings
    if hasattr(s, "media_type"):
        s.media_type = "VIDEO"
    s.file_format = "FFMPEG"
    ff = sc.render.ffmpeg
    ff.format = "MPEG4"
    ff.codec = "H264"
    ff.constant_rate_factor = "HIGH"
    ff.ffmpeg_preset = "BEST"
    ff.gopsize = FPS
    ff.audio_codec = "NONE"
    sc.render.filepath = out
    bpy.ops.render.render(animation=True, scene=sc.name)
    bpy.data.scenes.remove(sc)


manifest = {"render": [W, H], "fps": FPS, "clips": {}}
tmp = os.path.join(SRC, "_stack")
for clip_dir in sorted(glob.glob(os.path.join(SRC, "*_*"))):
    name = os.path.basename(clip_dir)
    if name.startswith("_"):
        continue
    files = sorted(glob.glob(os.path.join(clip_dir, "cuadro_*.png")))
    if not files:
        continue
    x, y, w, h = crop_rect(files)
    print("PACK", name, len(files), "cuadros, recorte", x, y, w, h, flush=True)
    if name.startswith("rest_"):
        a = load(files[0])[y:y + h, x:x + w]
        save(a, os.path.join(DST, name + ".png"), alpha=True)
        manifest["clips"][name] = {"file": name + ".png", "rect": [x, y, w, h]}
        continue
    shutil.rmtree(tmp, ignore_errors=True)
    os.makedirs(tmp)
    for i, f in enumerate(files):
        a = load(f)[y:y + h, x:x + w]
        # color premultiplicado (rgb·alfa): la compresión ya no mete el negro del fondo como halo en el borde
        stack = np.concatenate([a[..., :3] * a[..., 3:4], np.repeat(a[..., 3:4], 3, 2)], 0)
        save(stack, os.path.join(tmp, f"s_{i:04d}.png"), alpha=False)
    out = os.path.join(DST, name + ".mp4")
    encode(tmp, len(files), w, h * 2, out)
    manifest["clips"][name] = {"file": name + ".mp4", "rect": [x, y, w, h], "seconds": (len(files) - 1) / FPS}
    print("PACK listo", name, os.path.getsize(out) // 1024, "KB", flush=True)
shutil.rmtree(tmp, ignore_errors=True)
with open(os.path.join(DST, "cine.json"), "w", encoding="utf-8") as fh:
    json.dump(manifest, fh, indent=1)
print("PACK manifiesto", len(manifest["clips"]), "clips")
