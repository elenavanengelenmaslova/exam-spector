#!/usr/bin/env bash
# Record one transparent demo scene for a feature, scan it, render it, then publish it into the feature's demo folder.
#
#   record.sh <feature> <scene> [before|after]
#
# <feature> must be the name of a spec folder: .kiro/specs/<feature>/. The demo folder is docs/demo/<feature>/, and the
# plan is read from it:
#   docs/demo/<feature>/<scene>.plan           single scene
#   docs/demo/<feature>/<scene>-before.plan    "before" half of a before/after pair
#   docs/demo/<feature>/<scene>-after.plan     "after" half; or an after-only scene when no before plan exists
# For "after" with a before plan, the two plans must run the same command lines (only '#' narration may differ), so
# before and after are a fair comparison. This is checked before anything runs.
#
# Recording, transcript and secret scan happen OUTSIDE the repository, in ${DEMO_OUT_ROOT:-$HOME/<repo>-demo}/<feature>/.
# Only when the scan passes are <name>.mp4 and .cast copied into docs/demo/<feature>/ (plus <name>.sha256 with DEMO_SHA=1, <name>.gif when
# DEMO_GIF=1; GIFs are large and can be rebuilt from the cast with agg). The plain transcript <name>.txt stays
# outside, for quoting. Published files are never replaced unless DEMO_REPLACE=1.
# Credentials must already be in the environment; load them before calling this, never inside the plan.
set -euo pipefail

usage="usage: record.sh <feature> <scene> [before|after]"
feature="${1:?$usage}"
scene="${2:?$usage}"
phase="${3:-}"

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
repo="$(git -C "$here" rev-parse --show-toplevel 2>/dev/null)" || { echo "record: not inside a git repository" >&2; exit 2; }
repo="$(cd "$repo" && pwd -P)"
cd "$repo"
driver="${here#"$repo"/}/run.sh"

if [[ ! -d ".kiro/specs/$feature" ]]; then
  echo "record: no spec folder .kiro/specs/$feature; the demo folder must be named after a feature spec. Specs:" >&2
  ls .kiro/specs >&2
  exit 2
fi
[[ "$scene" =~ ^[a-z0-9][a-z0-9-]*$ ]] || { echo "record: scene must be lower-case letters, digits and dashes" >&2; exit 2; }
case "$phase" in
  "") name="$scene" ;;
  before | after) name="$scene-$phase" ;;
  *) echo "$usage" >&2; exit 2 ;;
esac

dir="docs/demo/$feature"
plan="$dir/$name.plan"
[[ -f "$plan" ]] || { echo "record: write the plan first: $plan" >&2; exit 2; }

commands_of() { grep -v -e '^[[:space:]]*#' -e '^[[:space:]]*$' "$1" || true; }
if [[ "$phase" == after && -f "$dir/$scene-before.plan" ]]; then
  if ! diff <(commands_of "$dir/$scene-before.plan") <(commands_of "$plan") >/dev/null; then
    echo "record: $plan does not run the same commands as $dir/$scene-before.plan (only '#' narration may differ):" >&2
    diff <(commands_of "$dir/$scene-before.plan") <(commands_of "$plan") >&2 || true
    exit 2
  fi
  echo "record: after plan runs the same commands as the before plan"
fi

for t in asciinema agg ffmpeg ffprobe jq shasum; do
  command -v "$t" >/dev/null || { echo "record: missing tool: $t" >&2; exit 2; }
done

out="${DEMO_OUT_ROOT:-$HOME/$(basename "$repo")-demo}/$feature"
mkdir -p "$out"
out="$(cd "$out" && pwd -P)"
[[ "$out/" != "$repo/"* ]] || { echo "record: output root is inside the repository; set DEMO_OUT_ROOT outside it" >&2; exit 2; }

if [[ "${DEMO_REPLACE:-0}" != 1 ]]; then
  for e in mp4 cast; do
    [[ ! -e "$dir/$name.$e" ]] || { echo "record: $dir/$name.$e is already published; set DEMO_REPLACE=1 to replace it, and list the replaced run in the scene markdown" >&2; exit 2; }
  done
fi

cast="$out/$name.cast"
# Run from the repository root with repo-relative paths, so the cast header shows no home directory.
asciinema rec --headless --window-size "${DEMO_SIZE:-120x40}" --idle-time-limit 3 --overwrite --quiet \
  --command "bash $driver $plan" "$cast"
status="$(tail -n 1 "$cast" | jq -r 'if .[1] == "x" then .[2] else "unknown" end' 2>/dev/null || echo unknown)"
echo "== demo exit status: $status (a non-zero status is part of the real result; never hide it)"

asciinema convert --overwrite -f txt "$cast" "$out/$name.txt" >/dev/null

echo "== secret scan"
"$here/scan.sh" "$cast" "$out/$name.txt"

# agg renders the cast; the GIF is only an intermediate for the MP4 and stays outside the repository.
agg --font-size "${DEMO_FONT_SIZE:-20}" --theme monokai --idle-time-limit 3 "$cast" "$out/$name.gif" >/dev/null 2>&1
ffmpeg -y -loglevel error -i "$out/$name.gif" -movflags +faststart -pix_fmt yuv420p \
  -vf "scale=trunc(iw/2)*2:trunc(ih/2)*2" "$out/$name.mp4"

published=("$name.mp4" "$name.cast")
[[ "${DEMO_GIF:-0}" == 1 ]] && published+=("$name.gif")
# Fingerprints are always written next to the transcript; they are published only with DEMO_SHA=1.
(cd "$out" && shasum -a 256 "${published[@]}") > "$out/$name.sha256"
shasum -a 256 "$plan" >> "$out/$name.sha256"
[[ "${DEMO_SHA:-0}" == 1 ]] && published+=("$name.sha256")

for f in "${published[@]}"; do cp "$out/$f" "$dir/"; done

echo "== published to $dir/"
ls -la "$dir/$name".*
echo "duration: $(ffprobe -v error -show_entries format=duration -of csv=p=0 "$out/$name.mp4") s"
echo "transcript (quote from it, keep it outside the repo): $out/$name.txt"
echo "next: write $dir/$name.md from the skill's templates/demo.md, and update $dir/README.md"
