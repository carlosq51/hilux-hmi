# Créditos

## Modelos 3D (CC BY 4.0)

Los modelos de `hmi/src/main/assets/models/` son versiones reducidas (sin interior, pintura blanca, menos
triángulos, ruedas separadas) hechas con `tools/blender/convert_model.py` a partir de:

- **hilux_2021.glb**: "Toyota Hilux Revo Prerunner 2021"
  (https://sketchfab.com/3d-models/toyota-hilux-revo-prerunner-2021-04ae6d8e07e84f55a9e1d7e3261be171)
  por Asadawut.Kaewma (https://sketchfab.com/Asadawut.Kaewma),
  licencia CC-BY-4.0 (http://creativecommons.org/licenses/by/4.0/).
- **hilux_2026.glb**: "TOYOTA HILUX 2026"
  (https://sketchfab.com/3d-models/toyota-hilux-2026-61916ef235504a2c8945ed1c2bf8c12b)
  por GARAGISTA (https://sketchfab.com/-garagista1753d1),
  licencia CC-BY-4.0 (http://creativecommons.org/licenses/by/4.0/).
- **cine/*.mp4, cine/rest_*.png** (modo Cine): renders del modelo "TOYOTA HILUX 2026" de GARAGISTA (arriba),
  hechos con Blender/Cycles (tools/blender/render_cine.py); obra derivada bajo la misma licencia CC-BY-4.0.
  Luz de día: HDRI "Golden Gate Hills" de Poly Haven (CC0).

Toyota, Hilux y sus logotipos son marcas de Toyota Motor Corporation. Este es un proyecto personal sin
relación con Toyota.

## Datos

- Clima: Open-Meteo (https://open-meteo.com), CC BY 4.0.

## Paisajes

Fondos y luz ambiente de la escena, generados con `tools/blender/make_scenery.py` desde HDRIs de [Poly Haven](https://polyhaven.com) (CC0):

- Costa: "Nowhere Road" por Dario Barresi y Jarod Guest
- Valle andino: "Flower Road" por Greg Zaal
- Puna: "Golden Gate Hills" por Dimitrios Savva y Jarod Guest
- Selva: "Lush Dirt Path" por Alexander Scholten
- Campo: "Hochsal Field" por Adrian Kubasa

## Sonido

- Motor de la entrada: "Big diesel engine" (#0967) por Joseph Sardin, [BigSoundBank](https://bigsoundbank.com/big-diesel-engine-s0967.html), CC0. Procesado con `tools/audio/intro_sound.py` (cambio de rpm, distancia, chime sintetizado).
- Acelerón de la vuelta de cámara: "Truck engine, small accelerations" (#1146) por Joseph Sardin, [BigSoundBank](https://bigsoundbank.com/truck-engine-small-accelerations-s1146.html), CC0. Recortado con `tools/audio/fx_sounds.py`.
- Derrapes (entrada, frenada y trompo): "Screeching Tires" #1, #2 y #3 (#2368, #2369, #2370) por Dorian Clair, [BigSoundBank](https://bigsoundbank.com/screeching-tires-1-s2368.html), CC0. Limpiados y encadenados con `tools/audio/fx_sounds.py` (trompo) y `tools/audio/intro_sound.py` (entrada y frenada, dentro de intro.wav).
- Bocina del saludo, relé de los faros y truenos: sintetizados con `tools/audio/fx_sounds.py`.
