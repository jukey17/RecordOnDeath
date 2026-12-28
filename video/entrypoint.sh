#!/usr/bin/env bash
# Inside the image: "skins ..." runs skins.py, "render ..." runs render.py.
# RENDER_GPU (set by render.sh) lets Mesa use the graphics card in the container instead of the CPU.
set -euo pipefail
mode=${1-}
case $mode in
  skins) shift; exec python3 -I /opt/video/skins.py "$@" ;;
  render) shift ;;
  *) printf 'Usage: skins <options of skins.py> | render <options of render.py>\n' >&2; exit 2 ;;
esac
if [[ -n ${RENDER_GPU-} ]]; then
  unset LIBGL_ALWAYS_SOFTWARE GALLIUM_DRIVER
fi
exec python3 -I /opt/video/render.py "$@"
