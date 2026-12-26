"""Sonido de la entrada: motor diésel real (grabación CC0) que se acerca y frena + chime de bienvenida.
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
# siseo corto del freno justo antes de parar
hiss = lowpass(rng.standard_normal(len(t)), 3000) * np.exp(-((t - INTRO + 0.25) / 0.18) ** 2) * 0.05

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
mix = np.tanh(mix * 1.3) / np.tanh(1.3)                 # compresión suave
mix *= 0.85 / np.max(np.abs(mix))
mix *= np.clip((TOTAL - t) / 0.05, 0, 1)

out = sys.argv[1]
with wave.open(out, "wb") as w:
    w.setnchannels(1); w.setsampwidth(2); w.setframerate(SR)
    w.writeframes((mix * 32767).astype(np.int16).tobytes())
print("ok", out, len(mix) / SR, "s")
