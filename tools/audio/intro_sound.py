"""Sonido de la entrada: motor diésel real (grabación CC0) que se acerca derrapando y frena + chime de bienvenida.
Sincronizado con la animación: llegada en 3.6 s con frenado easeOutQuart."""
import os, sys, wave
import numpy as np

# Grabación del motor (CC0): https://bigsoundbank.com/big-diesel-engine-s0967.html → tools/audio/source/0967.wav
RECORDING = sys.argv[2] if len(sys.argv) > 2 else os.path.join(os.path.dirname(__file__), "source", "0967.wav")

SR = 44100
INTRO = 3.6
TOTAL = 6.2
t = np.arange(int(SR * TOTAL)) / SR
rng = np.random.default_rng(7)

def lowpass(x, fc):
    """Filtro de un polo, fc puede variar en el tiempo (array)."""
    fc = np.broadcast_to(np.asarray(fc, dtype=float), x.shape)
    a = np.exp(-2 * np.pi * fc / SR)
    y = np.empty_like(x); acc = 0.0
    for i in range(len(x)):
        acc = (1 - a[i]) * x[i] + a[i] * acc
        y[i] = acc
    return y

# --- movimiento (igual que la app) ---
u = np.clip(t / INTRO, 0, 1)
b = 1 - (1 - u) ** 4                       # posición normalizada
speed = 4 * (1 - u) ** 3 * (t < INTRO)     # derivada: rápido al inicio, 0 al llegar
dist = 22 * (1 - b) + 2.5                  # metros a la cámara

# --- motor: grabación real de un diésel 4 cilindros en ralentí (BigSoundBank #0967, CC0) ---
# Se reproduce acelerada al inicio (más rpm) y vuelve a su velocidad normal al frenar, como al soltar el acelerador.
def load_wav(path):
    with wave.open(path) as w:
        sr = w.getframerate()
        x = np.frombuffer(w.readframes(w.getnframes()), np.int16).astype(float) / 32768
    return x, sr

rec, rec_sr = load_wav(RECORDING)
rec = rec[int(2.0 * rec_sr):int(46.0 * rec_sr)]          # solo el ralentí estable (sin arranque ni apagado)
rec -= np.mean(rec)
rec /= np.sqrt(np.mean(rec ** 2)) * 4                     # nivel parejo
ratio = 1.0 + 0.65 * speed / 4 + 0.12 * np.exp(-((t - INTRO - 0.05) / 0.12) ** 2)   # acelerón al asentar
pos = np.cumsum(ratio) * rec_sr / SR + 1.5 * rec_sr      # posición de lectura (en muestras de la grabación)
i0 = np.floor(pos).astype(int) % (len(rec) - 1)
frac = pos - np.floor(pos)
eng = rec[i0] * (1 - frac) + rec[i0 + 1] * frac
# de lejos más apagado (el aire y la distancia se comen los agudos)
eng = lowpass(lowpass(eng, 500 + 7000 / (1 + dist / 3)), 9000)

# --- llantas rodando ---
tire = lowpass(lowpass(rng.standard_normal(len(t)), 300 + 500 * speed / 4), 600) * (speed / 4) ** 0.8 * 0.5

# --- volumen por distancia ---
gain = 1 / (1 + dist / 3.0)
gain /= gain.max()
fade = np.clip((TOTAL - 0.4 - t) / 1.6, 0, 1) ** 1.5    # el motor se pierde al final
fade_in = np.clip(t / 0.5, 0, 1)
duck = 1 - 0.55 * np.clip((t - INTRO) / 0.5, 0, 1)      # baja para dejar oír el chime
car = (eng + tire) * gain * fade * fade_in * duck

# --- golpe de suspensión al detenerse ---
ts = t - INTRO
thump = np.where(ts > 0, np.sin(2 * np.pi * 55 * ts) * np.exp(-ts * 14), 0) * 0.55
thump += np.where(ts > 0, lowpass(rng.standard_normal(len(t)), 300) * np.exp(-ts * 25), 0) * 0.5
# --- chirrido de llantas: grabaciones reales (BigSoundBank #2368-2370, CC0) en UNA sola pista sincronizada ---
# Sigue a la animación: entra derrapando de lado (fuerte y se apaga en ~1.2 s) y vuelve al frenar (el coletazo de
# 1.8 a 3.6 s), bajando de tono a medida que las llantas pierden velocidad; se corta limpio al detenerse.
def load_skid(n, a, b):
    with wave.open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "source", f"{n}.wav")) as w:
        rsr = w.getframerate(); ch = w.getnchannels()
        x = np.frombuffer(w.readframes(w.getnframes()), np.int16).astype(float) / 32768
    if ch > 1: x = x.reshape(-1, ch).mean(axis=1)
    x = x[int(a * rsr):int(b * rsr)]
    if rsr != SR:                                          # antialias + remuestreo
        fc = 0.45 * min(1.0, SR / rsr); k = np.arange(-64, 65)
        h = np.sinc(2 * fc * k) * np.hanning(len(k)); h /= h.sum()
        x = np.convolve(x, h, mode="same")
        x = np.interp(np.arange(int(len(x) * SR / rsr)) * rsr / SR, np.arange(len(x)), x)
    return x / np.sqrt(np.mean(x ** 2))                    # mismo nivel en cada tramo

def xfade(a, b, over=0.25):
    n = int(over * SR); w = np.linspace(0, np.pi / 2, n)
    return np.concatenate([a[:-n], a[-n:] * np.cos(w) + b[:n] * np.sin(w), b[n:]])

bed = xfade(xfade(load_skid(2368, 0.15, 1.55), load_skid(2370, 0.30, 1.60)), load_skid(2369, 0.40, 1.80))
uu = np.clip(t / INTRO, 0, 1)
ss = lambda a, b_, x: np.clip((x - a) / (b_ - a), 0, 1) ** 2 * (3 - 2 * np.clip((x - a) / (b_ - a), 0, 1))
entry = 1 - ss(0.0, 0.35, uu)
brake_slide = np.sin(np.pi * ss(0.5, 1.0, uu))
slip = np.maximum(0.8 * entry, brake_slide) * (t < INTRO)
slip = lowpass(slip, 12.0)                                 # sin saltos de volumen
rate = 1.0 - 0.18 * ss(0.5, 1.0, uu)                       # baja de tono al frenar
rpos = np.cumsum(rate)
rpos = np.clip(rpos, 0, len(bed) - 2)
j = rpos.astype(int); fr = rpos - j
screech = bed[j] * (1 - fr) + bed[j + 1] * fr
screech = screech - lowpass(screech, 160)                  # sin retumbo de viento
screech = lowpass(lowpass(screech, 8000), 8000)            # sin aspereza
screech *= slip * np.clip(t / 0.04, 0, 1)
# roce grave de la goma contra el asfalto mientras frena
scrub = lowpass(lowpass(rng.standard_normal(len(t)), 260), 260) * brake_slide * (t < INTRO)
hiss = screech * 0.26 + scrub * 0.9

# --- chime de bienvenida (tres notas ascendentes, campana suave) ---
chime = np.zeros_like(t)
for start, freq in [(3.85, 659.25), (4.05, 830.61), (4.25, 987.77), (4.25, 1318.5)]:
    tc = t - start
    m = tc > 0
    env = np.where(m, (1 - np.exp(-tc * 120)) * np.exp(-tc * 2.2), 0)
    tone = np.sin(2 * np.pi * freq * tc) + 0.3 * np.sin(2 * np.pi * freq * 2.01 * tc) * np.exp(-tc * 3) \
        + 0.12 * np.sin(2 * np.pi * freq * 3.0 * tc) * np.exp(-tc * 5)
    chime += env * tone * (0.6 if freq < 1300 else 0.25)
# reverberación simple (ecos que se apagan)
rev = chime.copy()
for d, g in [(0.061, 0.35), (0.097, 0.28), (0.143, 0.2), (0.211, 0.14)]:
    n = int(d * SR)
    rev[n:] += chime[:-n] * g
chime = rev * 0.55

mix = car * 0.85 + thump + hiss + chime
mix = np.tanh(mix * 0.9) / np.tanh(0.9)                 # compresión muy suave (sin distorsión)
mix *= 0.85 / np.max(np.abs(mix))
mix *= np.clip((TOTAL - t) / 0.05, 0, 1)

out = sys.argv[1]
with wave.open(out, "wb") as w:
    w.setnchannels(1); w.setsampwidth(2); w.setframerate(SR)
    w.writeframes((mix * 32767).astype(np.int16).tobytes())
print("ok", out, len(mix) / SR, "s")
