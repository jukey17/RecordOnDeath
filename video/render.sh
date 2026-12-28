#!/usr/bin/env bash
# Render every replay below a directory that has no video yet.
# Usage: render.sh <replays> <videos> [options of render.py]
# The skins are downloaded first, to <videos>/.skins. The replays are then opened in a container without network.
# RENDER_IMAGE (default record-on-death-video), RENDER_CPUS (default 2, or 1 on a machine with 1) and
# RENDER_MEMORY (default 8g) can be set.
# RENDER_GPU=1 draws with a graphics card of AMD or Intel instead of the CPU; a render node such as /dev/dri/renderD128
# chooses one of several.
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
memory=${RENDER_MEMORY:-8g} cpus=${RENDER_CPUS-}
if [[ -z $cpus ]]; then
  # Docker refuses more than the machine has.
  cores=$(docker info --format '{{.NCPU}}') || exit 2
  cpus=$((cores == 1 ? 1 : 2))
fi
# Whether the graphics card of a render node has a driver that the Mesa in the image can use.
# RENDER_ROOT replaces / for tests.
supported() {
  local driver
  driver=$(readlink "${RENDER_ROOT-}/sys/class/drm/${1##*/}/device/driver") || return 1
  case ${driver##*/} in
    amdgpu | radeon | i915 | xe) return 0 ;;
    *) return 1 ;;
  esac
}
# Prints the render node to use for RENDER_GPU.
find_gpu() {
  local dev=${RENDER_ROOT-}/dev/dri node
  if [[ $1 != 1 ]]; then
    # Nothing but a render node is passed on to the container.
    if [[ $1 != "$dev"/* || ! ${1#"$dev"/} =~ ^renderD[0-9]+$ || ! -e $1 ]]; then
      printf 'RENDER_GPU must be 1 or an existing render node, such as /dev/dri/renderD128: %s\n' "$1" >&2
      return 1
    fi
    supported "$1" && { printf '%s\n' "$1"; return 0; }
    printf 'Not a graphics card of AMD or Intel with a working driver: %s\n' "$1" >&2
    return 1
  fi
  for node in "$dev"/renderD*; do
    [[ -e $node ]] && supported "$node" && { printf '%s\n' "$node"; return 0; }
  done
  printf 'No graphics card of AMD or Intel with a working driver in %s. Unset RENDER_GPU to draw on the CPU.\n' "$dev" >&2
  return 1
}
gpu=()
if [[ -n ${RENDER_GPU-} ]]; then
  # The group of the node, usually "render", may use it.
  node=$(find_gpu "$RENDER_GPU") && group=$(stat -c %g -- "$node") || exit 2
  printf 'render.sh: drawing with %s\n' "$node"
  gpu=(--device "$node" --group-add "$group" -e "RENDER_GPU=$node")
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
