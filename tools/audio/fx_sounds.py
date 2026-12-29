"""Efectos de las animaciones del HMI → hmi/src/main/assets/sounds/*.wav (mono, 22 050 Hz, 16 bit: livianos para SoundPool).

  rev.wav      dos acelerones reales de un motor diésel (grabación CC0) al empezar la vuelta de cámara
  salute.wav   saludo: dos toques cortos de bocina + clic del relé, sincronizados con los destellos de faros
  lights.wav   clic del relé al encenderse los faros al anochecer
  thunder_near.wav / thunder_far.wav   trueno (cercano con chasquido / lejano, solo retumbo)
  skid.wav     derrape real (grabación CC0) en la entrada y la frenada
  skid_long.wav  derrape largo para el trompo (dos grabaciones encadenadas)

Uso: python fx_sounds.py [carpeta_salida] [grabación_acelerones.wav]
"""
import os, sys, wave
import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = sys.argv[1] if len(sys.argv) > 1 else os.path.join(HERE, "..", "..", "hmi", "src", "main", "assets", "sounds")
# Grabación del motor (CC0): https://bigsoundbank.com/big-diesel-engine-s0967.html
# Acelerones reales (CC0): https://bigsoundbank.com/truck-engine-small-accelerations-s1146.html
ACCEL = sys.argv[2] if len(sys.argv) > 2 else os.path.join(HERE, "source", "1146.wav")
SR = 22050
rng = np.random.default_rng(11)


def lowpass(x, fc):
    """Filtro de un polo; fc puede variar en el tiempo."""
    fc = np.broadcast_to(np.asarray(fc, dtype=float), x.shape)
    a = np.exp(-2 * np.pi * fc / SR)
    y = np.empty_like(x); acc = 0.0
    for i in range(len(x)):
        acc = (1 - a[i]) * x[i] + a[i] * acc
        y[i] = acc
    return y


def highpass(x, fc):
    return x - lowpass(x, fc)


def resonator(x, f, q):
    """Pasa banda de 2 polos (resonancia de una carcasa, un relé, una bocina)."""
    w = 2 * np.pi * f / SR
    r = np.exp(-w / (2 * q))
    b1, b2 = 2 * r * np.cos(w), -r * r
    y = np.zeros_like(x); y1 = y2 = 0.0
    g = 1 - r
    for i in range(len(x)):
        v = g * x[i] + b1 * y1 + b2 * y2
        y2, y1 = y1, v
        y[i] = v
    return y


def save(name, x, peak=0.85):
    x = x - np.mean(x)
    x = x / (np.max(np.abs(x)) + 1e-9) * peak
    fade = min(len(x), int(0.01 * SR))
    x[-fade:] *= np.linspace(1, 0, fade)
    with wave.open(os.path.join(OUT, name), "wb") as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(SR)
        w.writeframes((np.clip(x, -1, 1) * 32767).astype(np.int16).tobytes())
    print(name, f"{len(x) / SR:.2f}s")


def secs(d):
    return np.arange(int(SR * d)) / SR


# ---------------- clic de relé (faros, intermitentes) ----------------
def relay_click(on=True):
    t = secs(0.09)
    burst = rng.standard_normal(len(t)) * np.exp(-t / 0.0025)              # golpe del contacto
    body = resonator(burst, 2600 if on else 2100, 6) * 6 + resonator(burst, 900, 4) * 3
    return highpass(body + 0.3 * burst, 300)


def place(total, events):
    out = np.zeros(int(SR * total))
    for at, clip, gain in events:
        i = int(at * SR)
        n = min(len(clip), len(out) - i)
        out[i:i + n] += clip[:n] * gain
    return out


# ---------------- bocina (toque corto, dos tonos como las Toyota) ----------------
def horn_tap(d=0.11):
    t = secs(d)
    env = np.clip(t / 0.008, 0, 1) * np.clip((d - t) / 0.03, 0, 1)
    x = np.zeros_like(t)
    for f in (415, 500):                                                       # bocinas baja y alta
        ph = 2 * np.pi * f * t * (1 + 0.004 * np.sin(2 * np.pi * 31 * t))
        saw = 2 * ((ph / (2 * np.pi)) % 1) - 1
        x += saw
    x = np.tanh(2.2 * x)                                                       # diafragma saturado
    x = resonator(x, 1150, 3) * 4 + resonator(x, 2400, 4) * 2 + lowpass(x, 1800) * 0.5
    return x * env


# ---------------- trueno ----------------
def thunder(near):
    d = 6.5 if near else 7.5
    t = secs(d)
    noise = rng.standard_normal(len(t))
    brown = np.cumsum(noise); brown = highpass(brown / np.max(np.abs(brown)), 18)
    # retumbo: varias ondas que se superponen al llegar el sonido desde distintos tramos del rayo
    swell = np.zeros_like(t)
    for _ in range(9 if near else 6):
        c = rng.uniform(0.15, 2.8 if near else 3.6)
        w = rng.uniform(0.25, 0.9)
        swell += rng.uniform(0.4, 1.0) * np.exp(-((t - c) / w) ** 2)
    tail = np.exp(-np.maximum(t - 1.0, 0) / (1.6 if near else 2.2))
    rumble = lowpass(lowpass(brown, 140 if near else 90), 220 if near else 140) * (0.5 + swell) * tail
    rumble *= np.clip(t / (0.04 if near else 0.6), 0, 1)
    x = rumble / (np.max(np.abs(rumble)) + 1e-9)
    if near:                                                                   # chasquido inicial
        crack = noise * np.exp(-t / 0.09) * (1 + 0.6 * np.sin(2 * np.pi * 7 * t))
        crack = lowpass(crack, 3500) + 0.4 * lowpass(noise * np.exp(-t / 0.4), 900)
        x = x + 0.55 * crack / (np.max(np.abs(crack)) + 1e-9)
    return x


# ---------------- acelerón del motor real ----------------
def rev():
    """Dos acelerones cortos en neutro, de una grabación real (BigSoundBank #1146, CC0), con el ralentí alrededor."""
    with wave.open(ACCEL) as w:
        rsr = w.getframerate(); ch = w.getnchannels()
        rec = np.frombuffer(w.readframes(w.getnframes()), np.int16).astype(float) / 32768
    if ch > 1: rec = rec.reshape(-1, ch).mean(axis=1)
    seg = rec[int(2.5 * rsr):int(5.7 * rsr)]
    # antialias (sinc con ventana) y remuestreo a SR
    fc = 0.45 * SR / rsr
    n = np.arange(-64, 65)
    h = np.sinc(2 * fc * n) * np.hanning(len(n)); h /= h.sum()
    seg = np.convolve(seg, h, mode="same")
    tt = np.arange(int(len(seg) * SR / rsr)) * rsr / SR
    x = np.interp(tt, np.arange(len(seg)), seg)
    t = np.arange(len(x)) / SR
    d = len(x) / SR
    return x * np.clip(t / 0.35, 0, 1) * np.clip((d - t) / 0.9, 0, 1) ** 1.2


# ---------------- chirrido de llantas (grabaciones reales) ----------------
# BigSoundBank, Dorian CLAIR, CC0: "Screeching Tires" #1 a #3
#   https://bigsoundbank.com/screeching-tires-1-s2368.html  (…-2-s2369, …-3-s2370)  → tools/audio/source/23xx.wav
SKID_SR = 44100          # el chirrido vive entre 1.5 y 9 kHz: a 22 kHz perdía el brillo


def load_rec(path, sr_out):
    with wave.open(path) as w:
        rsr = w.getframerate(); ch = w.getnchannels()
        rec = np.frombuffer(w.readframes(w.getnframes()), np.int16).astype(float) / 32768
    if ch > 1: rec = rec.reshape(-1, ch).mean(axis=1)
    if rsr != sr_out:
        fc = 0.45 * min(1.0, sr_out / rsr)
        n = np.arange(-64, 65)
        h = np.sinc(2 * fc * n) * np.hanning(len(n)); h /= h.sum()
        rec = np.convolve(rec, h, mode="same")
        tt = np.arange(int(len(rec) * sr_out / rsr)) * rsr / sr_out
        rec = np.interp(tt, np.arange(len(rec)), rec)
    return rec


def onepole(x, fc, sr):
    a = np.exp(-2 * np.pi * fc / sr)
    y = np.empty_like(x); acc = 0.0
    for i in range(len(x)):
        acc = (1 - a) * x[i] + a * acc
        y[i] = acc
    return y


def polish(x, sr, fade_in=0.02, fade_out=0.45):
    """Limpieza de estudio: sin retumbo de viento (<140 Hz), sin aspereza (>10 kHz), compresión suave y fundidos."""
    x = x - onepole(x, 140, sr)
    x = onepole(onepole(x, 10000, sr), 10000, sr)
    x = x / (np.max(np.abs(x)) + 1e-9)
    x = np.tanh(1.8 * x) / np.tanh(1.8)                       # compresión suave: más cuerpo, sin picos
    t = np.arange(len(x)) / sr
    d = len(x) / sr
    return x * np.clip(t / fade_in, 0, 1) * np.clip((d - t) / fade_out, 0, 1) ** 1.6


def crossfade(a, b, sr, over):
    n = int(over * sr)
    w = np.linspace(0, np.pi / 2, n)
    mid = a[-n:] * np.cos(w) + b[:n] * np.sin(w)                # potencia constante
    return np.concatenate([a[:-n], mid, b[n:]])


def rec(n, start, end):
    x = load_rec(os.path.join(HERE, "source", f"{n}.wav"), SKID_SR)
    return x[int(start * SKID_SR):int(end * SKID_SR)]


def skid():
    """Derrape corto (entrada y frenada): un derrape real de 4 llantas con su caída natural."""
    return polish(rec(2368, 0.04, 2.15), SKID_SR, fade_out=0.6)


def skid_long():
    """Trompo (4.2 s): dos derrapes reales encadenados con fundido, para que el chirrido no se corte."""
    a = rec(2369, 0.05, 1.95)
    b = rec(2370, 0.12, 1.75)
    c = rec(2368, 0.10, 2.15)
    x = crossfade(crossfade(a, b, SKID_SR, 0.3), c, SKID_SR, 0.35)
    return polish(x, SKID_SR, fade_out=0.8)


def save_hq(name, x, sr, peak=0.85):
    x = x - np.mean(x)
    x = x / (np.max(np.abs(x)) + 1e-9) * peak
    with wave.open(os.path.join(OUT, name), "wb") as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(sr)
        w.writeframes((np.clip(x, -1, 1) * 32767).astype(np.int16).tobytes())
    print(name, f"{len(x) / sr:.2f}s")


os.makedirs(OUT, exist_ok=True)
save("lights.wav", place(0.25, [(0.0, relay_click(True), 1.0), (0.03, relay_click(False), 0.35)]), 0.6)
# saludo (2.6 s en la app): destellos en 0–0.65 s y 1.3–1.61 s
save("salute.wav", place(2.2, [
    (0.0, relay_click(True), 0.5), (0.02, horn_tap(), 1.0),
    (0.65, relay_click(False), 0.45),
    (1.3, relay_click(True), 0.5), (1.32, horn_tap(), 1.0),
    (1.61, relay_click(False), 0.45),
]), 0.8)
save("thunder_near.wav", thunder(True), 0.9)
save("thunder_far.wav", thunder(False), 0.7)
save("rev.wav", rev(), 0.8)
save_hq("skid.wav", skid(), SKID_SR, 0.8)
save_hq("skid_long.wav", skid_long(), SKID_SR, 0.8)
