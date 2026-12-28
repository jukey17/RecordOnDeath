#!/usr/bin/env bash
# Render every replay below a directory that has no video yet.
# Usage: render.sh <replays> <videos> [options of render.py]
# The skins are downloaded first, to <videos>/.skins. The replays are then opened in a container without network.
# RENDER_IMAGE (default record-on-death-video), RENDER_CPUS (default 2) and RENDER_MEMORY (default 8g) can be set.
# RENDER_GPU=/dev/dri/renderD128 draws with that graphics card instead of the CPU.
# Exit codes: 0 every replay rendered (or nothing to do), 1 a replay failed, 2 usage error.
set -euo pipefail

if [[ $# -lt 2 || $1 == -* || $2 == -* ]]; then
  printf 'Usage: render.sh <replays> <videos> [options of render.py]\n' >&2
  exit 2
fi
if [[ ! -d $1 || ! -d $2 || ! -w $2 ]]; then
  printf 'Both must be directories, and the second one writable: %s %s\n' "$1" "$2" >&2
  exit 2
fi
replays=$(cd -- "$1" && pwd) videos=$(cd -- "$2" && pwd)
shift 2
image=${RENDER_IMAGE:-record-on-death-video}
cpus=${RENDER_CPUS:-2} memory=${RENDER_MEMORY:-8g}
gpu=()
if [[ -n ${RENDER_GPU-} ]]; then
  # The group of the node, usually "render", may use it. Nothing but a render node is passed on to the container.
  if [[ ! $RENDER_GPU =~ ^/dev/dri/renderD[0-9]+$ ]] || ! gpu_group=$(stat -c %g -- "$RENDER_GPU"); then
    printf 'RENDER_GPU must be the render node of a graphics card, such as /dev/dri/renderD128: %s\n' "$RENDER_GPU" >&2
    exit 2
  fi
  gpu=(--device "$RENDER_GPU" --group-add "$gpu_group" -e "RENDER_GPU=$RENDER_GPU")
fi
container=record-on-death-video-$$-$RANDOM
# Called by the EXIT trap.
# shellcheck disable=SC2317,SC2329
cleanup() { docker rm -f "$container" >/dev/null 2>&1 || true; }
trap cleanup EXIT
# bash runs traps only between commands, so docker runs in the background and wait is interrupted.
child=''
trap '[[ -z $child ]] || kill "$child" 2>/dev/null; exit 130' INT TERM HUP
run() {
  docker run --rm --name "$container" --init --platform linux/amd64 --read-only --tmpfs /tmp:rw,exec,size=1g \
    --cap-drop ALL --security-opt no-new-privileges --pids-limit 512 --user "$(id -u):$(id -g)" -e HOME=/tmp \
    -v "$replays:/replays:ro" "$@" &
  child=$!
  wait "$child"
}
mkdir -p -- "$videos/.skins"
run -v "$videos/.skins:/skins" "$image" skins --replays /replays --skins /skins \
  || printf 'render.sh: some skins were not saved; those players have the default skins\n' >&2
rc=0
run --network none --cpus "$cpus" --cpu-shares 128 --memory "$memory" --memory-swap "$memory" -e LP_NUM_THREADS="$cpus" \
  ${gpu[@]+"${gpu[@]}"} \
  -v "$videos:/videos" "$image" render --replays /replays --videos /videos --skins /videos/.skins \
  "$@" || rc=$?
exit "$rc"
