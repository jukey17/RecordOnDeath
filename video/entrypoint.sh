#!/usr/bin/env bash
# Inside the image: "skins ..." runs skins.py, "render ..." runs render.py with an X server.
set -euo pipefail
mode=${1-}
case $mode in
  skins) shift; exec python3 -I /opt/video/skins.py "$@" ;;
  render) shift ;;
  *) printf 'Usage: skins <options of skins.py> | render <options of render.py>\n' >&2; exit 2 ;;
esac
# Started directly: xvfb-run waits for a SIGUSR1 that never arrives in a container. The size of this screen
# does not limit the video, which Flashback renders off screen.
xvfb_log=$(mktemp)
display=99
Xvfb ":$display" -screen 0 1280x720x24 -nolisten tcp >"$xvfb_log" 2>&1 &
xvfb=$!
trap 'kill "$xvfb" 2>/dev/null || true' EXIT
for _ in $(seq 100); do
  [[ -S /tmp/.X11-unix/X$display ]] && break
  kill -0 "$xvfb" 2>/dev/null || { cat "$xvfb_log" >&2; exit 6; }
  sleep 0.1
done
[[ -S /tmp/.X11-unix/X$display ]] || { printf 'Xvfb did not start\n' >&2; exit 6; }
export DISPLAY=:$display
rc=0
python3 -I /opt/video/render.py "$@" || rc=$?
exit "$rc"
