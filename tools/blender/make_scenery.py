"""
Convierte un panorama HDRI (equirectangular, CC0 de Poly Haven) en los recursos del fondo realista:

  scenery/<name>.webp       fondo: panorama cilíndrico 360° visto con la cámara de la app (perspectiva vertical)
  scenery/<name>_ibl.bin    luz ambiente: cubemap 6x128x128 RGB float16 (sin el sol, normalizado) para reflejos
  scenery/<name>.json       datos: armónicos esféricos (irradiancia), dirección del sol, geometría del fondo

Uso (Blender sin ventana):
  blender -b --factory-startup --python-exit-code 1 -P make_scenery.py -- <hdr> <out_dir> <name> <yaw0> [exposicion]

yaw0: fracción (0..1) del ancho del HDRI que queda detrás de la camioneta en la vista inicial.
El sistema de coordenadas es el de la escena (HiluxScene): cámara inicial en (7.6, y, 6.9) mirando al origen, +Y arriba.
"""
import json
import math
import os
import sys

import bpy
import numpy as np

args = sys.argv[sys.argv.index("--") + 1:]
HDR, OUT, NAME, YAW0 = args[0], args[1], args[2], float(args[3])
EXPO = float(args[4]) if len(args) > 4 else 0.0

# ---- Geometría compartida con la app (PhotoBackdrop.kt) ----
BG_W = 5120                       # 360° de ancho
FP = BG_W / (2 * math.pi)         # px por radián (horizontal y focal vertical)
T_TOP, T_BOTTOM = 0.62, -0.70     # alcance vertical (tangente sobre el plano de la cámara)
BG_H = int(round((T_TOP - T_BOTTOM) * FP))
R0 = T_TOP * FP                   # fila del centro óptico
CAM_PITCH = math.radians(4.0)     # inclinación de la cámara inicial (mira 4° hacia abajo)
CUBE = 128

FWD = np.array([-7.6, 0.0, -6.9]); FWD /= np.linalg.norm(FWD)
RIGHT = np.array([-FWD[2], 0.0, FWD[0]])   # forward × up

os.makedirs(OUT, exist_ok=True)

# ---- HDRI a numpy (filas de arriba hacia abajo) ----
img = bpy.data.images.load(HDR)
w, h = img.size
px = np.empty(w * h * 4, dtype=np.float32)
img.pixels.foreach_get(px)
env = px.reshape(h, w, 4)[::-1, :, :3].copy()
env *= 2.0 ** EXPO
print("HDRI", w, h, "max", env.max())


def sample(src, u, v):
    """Bilineal: u en vueltas (envuelve), v en 0..1 de arriba a abajo."""
    H, W = src.shape[:2]
    x = (u % 1.0) * W - 0.5
    y = np.clip(v * H - 0.5, 0, H - 1.001)
    x0 = np.floor(x).astype(np.int64); y0 = np.floor(y).astype(np.int64)
    fx = (x - x0)[..., None]; fy = (y - y0)[..., None]
    x0 %= W; x1 = (x0 + 1) % W; y1 = np.minimum(y0 + 1, H - 1)
    a = src[y0, x0] * (1 - fx) + src[y0, x1] * fx
    b = src[y1, x0] * (1 - fx) + src[y1, x1] * fx
    return a * (1 - fy) + b * fy


def downsample(src, f):
    H, W = src.shape[:2]
    return src[:H - H % f, :W - W % f].reshape(H // f, f, W // f, f, 3).mean(axis=(1, 3))


def world_to_uv(d):
    """Dirección del mundo (…,3) -> (u, v) del HDRI."""
    rel = np.arctan2(d[..., 0] * RIGHT[0] + d[..., 2] * RIGHT[2], d[..., 0] * FWD[0] + d[..., 2] * FWD[2])
    elev = np.arcsin(np.clip(d[..., 1] / np.linalg.norm(d, axis=-1), -1, 1))
    return YAW0 + rel / (2 * math.pi), 0.5 - elev / math.pi


def uv_to_world(u, v):
    rel = (u - YAW0) * 2 * math.pi
    elev = (0.5 - v) * math.pi
    c = math.cos(elev)
    return FWD * c * math.cos(rel) + RIGHT * c * math.sin(rel) + np.array([0, math.sin(elev), 0])


lum = lambda c: 0.2126 * c[..., 0] + 0.7152 * c[..., 1] + 0.0722 * c[..., 2]

# ---- Sol: zona más brillante (en una versión reducida para que no gane un píxel suelto) ----
small = downsample(env, 8)                      # 512 x 256
L = lum(small)
sy, sx = np.unravel_index(np.argmax(L), L.shape)
sun_u = (sx + 0.5) / small.shape[1]; sun_v = (sy + 0.5) / small.shape[0]
sun_dir = uv_to_world(sun_u, sun_v)
sun_elev = math.degrees((0.5 - sun_v) * math.pi)
sky = small[: small.shape[0] // 2]
sky_med = float(np.median(lum(sky)))
sun_ratio = float(L.max() / max(sky_med, 1e-6))
print(f"sol u={sun_u:.3f} elev={sun_elev:.1f}° dir={sun_dir.round(3)} sol/cielo={sun_ratio:.0f}")

# ---- Fondo LDR ----
cols = np.arange(BG_W)
rows = np.arange(BG_H)
phi = (cols + 0.5 - BG_W / 2) / FP                      # yaw relativo, + a la derecha
t = (R0 - (rows + 0.5)) / FP                            # + arriba en el plano de la cámara
dh = math.cos(CAM_PITCH) + t * math.sin(CAM_PITCH)
dy = -math.sin(CAM_PITCH) + t * math.cos(CAM_PITCH)
elev = np.arctan2(dy, dh)
U = YAW0 + phi[None, :] / (2 * math.pi) + 0 * elev[:, None]
V = np.repeat((0.5 - elev / math.pi)[:, None], BG_W, axis=1)
src = env if w <= 4096 else downsample(env, w // 4096)
bg = sample(src, U, V)

# exposición: llave fotográfica sobre lo visible (sin el sol), curva ACES (Narkowicz) y sRGB
key = float(np.exp(np.mean(np.log(np.clip(lum(bg), 1e-4, None)))))
x = bg * (0.20 / key)
aces = np.clip((x * (2.51 * x + 0.03)) / (x * (2.43 * x + 0.59) + 0.14), 0, 1)
srgb = np.where(aces <= 0.0031308, aces * 12.92, 1.055 * np.power(aces, 1 / 2.4) - 0.055)
print("fondo", BG_W, BG_H, "llave", round(key, 4))

out = bpy.data.images.new(NAME + "_bg", BG_W, BG_H, alpha=False)
rgba = np.ones((BG_H, BG_W, 4), dtype=np.float32)
rgba[..., :3] = srgb[::-1]
out.pixels.foreach_set(rgba.ravel())
# WebP (la app lo lee igual que JPG y pesa ~35 % menos). Ya está en sRGB: se guarda sin transformación de color.
out.file_format = "WEBP"
out.filepath_raw = os.path.join(OUT, NAME + ".webp")
_sc = bpy.context.scene
_sc.view_settings.view_transform = "Standard"; _sc.view_settings.look = "None"
_sc.render.image_settings.file_format = "WEBP"; _sc.render.image_settings.quality = 82
out.save(filepath=out.filepath_raw, quality=82) if bpy.app.version >= (4, 0, 0) else out.save()

# ---- Cubemap de reflejos (sin sol) ----
env_s = downsample(env, max(1, w // 1024))              # 1024 x 512
lim = sky_med * 12.0                                     # recorta el sol: lo pone la luz direccional
env_c = np.minimum(env_s, lim)
g = (np.arange(CUBE) + 0.5) / CUBE * 2 - 1
U2, V2 = np.meshgrid(g, g)                               # u: columnas, v: filas (arriba = -1)
one = np.ones_like(U2)
faces_dir = [
    np.stack([one, -V2, -U2], -1), np.stack([-one, -V2, U2], -1),
    np.stack([U2, one, V2], -1), np.stack([U2, -one, -V2], -1),
    np.stack([U2, -V2, one], -1), np.stack([-U2, -V2, -one], -1),
]
faces = []
for d in faces_dir:
    u, v = world_to_uv(d)
    faces.append(sample(env_c, u, v))
cube = np.stack(faces)                                   # 6, N, N, 3

# normaliza: radiancia media del hemisferio superior = 1
up_mask = np.concatenate([d[..., 1:2] / np.linalg.norm(d, axis=-1, keepdims=True) for d in faces_dir]) > 0
norm = float(lum(cube.reshape(-1, CUBE, 3))[up_mask[..., 0]].mean())
cube /= norm
cube.astype(np.float16).tofile(os.path.join(OUT, NAME + "_ibl.bin"))

# ---- Armónicos esféricos (base de Filament: 1, y, z, x, xy, yz, 3z²-1, xz, x²-y²), irradiancia/π ----
lo = downsample(env_c / norm, 16)                        # 64 x 32
Hh, Ww = lo.shape[:2]
vv = (np.arange(Hh) + 0.5) / Hh; uu = (np.arange(Ww) + 0.5) / Ww
UU, VV = np.meshgrid(uu, vv)
el = (0.5 - VV) * math.pi
dirs = np.stack([uv_to_world(a, b) for a, b in zip(UU.ravel(), VV.ravel())])
dw = (math.pi / Hh) * (2 * math.pi / Ww) * np.cos(el.ravel())
rad = lo.reshape(-1, 3)
# normales de prueba (esfera de Fibonacci)
n = 400
k = np.arange(n) + 0.5
ph = np.arccos(1 - 2 * k / n); th = math.pi * (1 + 5 ** 0.5) * k
N = np.stack([np.cos(th) * np.sin(ph), np.cos(ph), np.sin(th) * np.sin(ph)], -1)
cosw = np.clip(N @ dirs.T, 0, None) * dw[None, :]
E = cosw @ rad / math.pi                                 # irradiancia / π (n, 3)
x_, y_, z_ = N[:, 0], N[:, 1], N[:, 2]
B = np.stack([np.ones(n), y_, z_, x_, x_ * y_, y_ * z_, 3 * z_ * z_ - 1, x_ * z_, x_ * x_ - y_ * y_], -1)
sh, *_ = np.linalg.lstsq(B, E, rcond=None)              # 9 x 3
fit_err = float(np.abs(B @ sh - E).mean() / E.mean())
print("SH error relativo", round(fit_err, 4), "E medio", E.mean(axis=0).round(3))

meta = {
    "name": NAME, "yaw0": YAW0, "exposure": EXPO, "key": key,
    "bg": {"width": BG_W, "height": BG_H, "fp": FP, "r0": R0, "pitchDeg": math.degrees(CAM_PITCH)},
    "sun": {"dir": [float(v) for v in sun_dir], "elevationDeg": sun_elev, "ratio": sun_ratio},
    "sh": [float(v) for v in sh.ravel()],
}
with open(os.path.join(OUT, NAME + ".json"), "w") as f:
    json.dump(meta, f, indent=1)
print("listo", NAME)
