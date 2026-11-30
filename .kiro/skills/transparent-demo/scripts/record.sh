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
# Credentials and variables the plan uses ($API, ids) must already be in the environment; set them up before calling
# this, off screen, never inside the plan (run.sh refuses a plan that references an unset variable).
# Steps marked "@ff" in the plan are compressed in the cast to about DEMO_FF_SECONDS (default 1) s; see below.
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

# The deploy step and the alarm wait exist only in the after plan; every other command line must match.
commands_of() { grep -v -e '^[[:space:]]*#' -e '^[[:space:]]*$' -e '^@ff \./deploy\.sh ' -e '^@ff aws [a-z0-9-]* wait ' "$1" || true; }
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
if [[ "$status" == 3 ]]; then
  # run.sh refused the plan before running any command: there is nothing to render or publish.
  asciinema convert --overwrite -f txt "$cast" "$out/$name.refused.txt" >/dev/null 2>&1 || true
  echo "record: run.sh REFUSED the plan before running anything; nothing rendered, nothing published:" >&2
  grep 'demo-run:' "$out/$name.refused.txt" >&2 || true
  rm -f "$cast" "$out/$name.refused.txt"
  exit 3
fi
echo "== demo exit status: $status (a non-zero status is part of the real result; never hide it)"
# The ONLY edit ever made to a cast: the documented, on-screen-disclosed fast-forward compression.
#   run.sh brackets each "@ff" step with non-printing markers (OSC 777 demo-ff begin/end). The events between a begin
#   and its end marker are rescaled so that step plays in about DEMO_FF_SECONDS (default 1) s. Nothing is removed or
#   reordered, only the time gaps shrink. The step's real duration stays on screen and in the plain transcript.
ff_target="${DEMO_FF_SECONDS:-1}"
if grep -q 'demo-ff;begin' "$cast"; then
  jq -c -s --argjson target "$ff_target" '
    .[0] as $h | .[1:] as $ev | ($h.version // 2) as $ver | ($ev | length) as $n |
    [range(0; $n) as $i | if $ver >= 3 then $ev[$i][0] else ($ev[$i][0] - (if $i == 0 then 0 else $ev[$i - 1][0] end)) end] as $r |
    [range(0; $n) as $i | select($ev[$i][1] == "o" and ($ev[$i][2] | contains("]777;demo-ff;begin"))) | $i] as $bs |
    [range(0; $n) as $i | select($ev[$i][1] == "o" and ($ev[$i][2] | contains("]777;demo-ff;end"))) | $i] as $es |
    if ($bs | length) != ($es | length) then error("unbalanced fast-forward markers") else . end |
    (reduce range(0; $bs | length) as $k ($r;
      ($bs[$k]) as $b | ($es[$k]) as $e |
      ([.[$b + 1 : $e + 1][]] | add // 0) as $d |
      if $d > $target then reduce range($b + 1; $e + 1) as $i (.; .[$i] = .[$i] * ($target / $d)) else . end)) as $r2 |
    $h,
    (if $ver >= 3
     then [range(0; $n) as $i | [$r2[$i], $ev[$i][1], $ev[$i][2]]][]
     else [foreach range(0; $n) as $i (0; . + $r2[$i]; [., $ev[$i][1], $ev[$i][2]])][] end)
  ' "$cast" > "$cast.ff" && mv "$cast.ff" "$cast"
  echo "== fast-forward: compressed the marked step(s) in the cast to about ${ff_target} s each (disclosed on screen and in the scene markdown)"
fi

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
