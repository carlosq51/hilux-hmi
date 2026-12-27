#!/usr/bin/env bash
# Renderiza todos los videos del modo Cine (se puede cortar y retomar: salta los que ya existen).
#   render_cine_all.sh <carpeta_hdr> <carpeta_salida>
set -u
B="/c/Program Files/Blender Foundation/Blender 5.3/blender.exe"
HERE="$(cd "$(dirname "$0")" && pwd -W)"
REPO="$HERE/../.."
HDR="$1"; OUT="$2"
declare -A SRC=([desert]=nowhere_road [valley]=flower_road [puna]=golden_gate_hills [jungle]=lush_dirt_path [hills]=hochsal_field)
for time in day night; do
  for model in 2021 2026; do
    for land in valley desert puna jungle hills; do
      dir="$OUT/${model}_${land}_${time}"
      [ -f "$dir/orbit.mp4" ] && continue
      echo "=== $model $land $time $(date +%T)"
      "$B" -b --factory-startup --python-exit-code 1 -P "$HERE/render_cine.py" -- \
        "$REPO/hmi/src/main/assets/models/hilux_$model.glb" "$HDR/${SRC[$land]}.hdr" \
        "$REPO/hmi/src/main/assets/scenery" "$land" "$time" "$dir" 2>&1 | grep -E "intro 0/|orbit 0/|CINE|Error|Traceback"
    done
  done
done
echo "=== TODO LISTO $(date +%T)"
