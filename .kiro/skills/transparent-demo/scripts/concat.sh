#!/usr/bin/env bash
# Join a before recording and an after recording into one video, with a short title card between them.
#
#   concat.sh <feature> <before-name> <after-name> <out-name> [card text]
#
# Reads docs/demo/<feature>/<before-name>.mp4 and <after-name>.mp4 and writes docs/demo/<feature>/<out-name>.mp4:
# before + a 2-3 s title card + after. Neither recording is altered beyond concatenation (they are re-encoded once
# to a common format by the concat filter; no frame is cut, retimed or overlaid).
#
# The card only marks the cut. Its default text is exactly "AFTER FIX". Text containing digits or result words
# (fixed, works, passed, success, resolved) is rejected: the card never states or implies an outcome.
# Total length is reported and a warning is printed above DEMO_BUDGET_SECONDS (default 179, i.e. 2:59).
# DEMO_CARD_SECONDS sets the card length (default 2.5, allowed 2 to 3). A published out-name is never replaced
# unless DEMO_REPLACE=1.
set -euo pipefail
usage="usage: concat.sh <feature> <before-name> <after-name> <out-name> [card text]"
feature="${1:?$usage}"
before="${2:?$usage}"
after="${3:?$usage}"
out_name="${4:?$usage}"
card_text="${5:-AFTER FIX}"
budget="${DEMO_BUDGET_SECONDS:-179}"
card_seconds="${DEMO_CARD_SECONDS:-2.5}"
for nm in "$before" "$after" "$out_name"; do
  [[ "$nm" =~ ^[a-z0-9][a-z0-9-]*$ ]] || { echo "concat: names must be lower-case letters, digits and dashes: $nm" >&2; exit 2; }
done
if [[ "$card_text" =~ [0-9] ]] || [[ "$(printf '%s' "$card_text" | tr '[:upper:]' '[:lower:]')" =~ (fixed|works|working|passed|success|resolved) ]]; then
  echo "concat: card text must not contain digits or result words (fixed, works, passed, success, resolved); it only marks the cut" >&2
  exit 2
fi
[[ "$card_text" =~ ^[A-Za-z\ ]+$ ]] || { echo "concat: card text may contain only letters and spaces" >&2; exit 2; }
awk -v s="$card_seconds" 'BEGIN { exit !(s >= 2 && s <= 3) }' || { echo "concat: DEMO_CARD_SECONDS must be between 2 and 3" >&2; exit 2; }
for t in ffmpeg ffprobe; do
  command -v "$t" >/dev/null || { echo "concat: missing tool: $t" >&2; exit 2; }
done
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
repo="${DEMO_REPO_ROOT:-$(git -C "$here" rev-parse --show-toplevel 2>/dev/null)}" || { echo "concat: not inside a git repository" >&2; exit 2; }
dir="$repo/docs/demo/$feature"
[[ -f "$dir/$before.mp4" ]] || { echo "concat: missing $dir/$before.mp4" >&2; exit 2; }
[[ -f "$dir/$after.mp4" ]] || { echo "concat: missing $dir/$after.mp4" >&2; exit 2; }
if [[ "${DEMO_REPLACE:-0}" != 1 && -e "$dir/$out_name.mp4" ]]; then
  echo "concat: $dir/$out_name.mp4 is already published; set DEMO_REPLACE=1 to replace it" >&2
  exit 2
fi
min_seconds="${DEMO_MIN_SECONDS:-5}"
for nm in "$before" "$after"; do
  d="$(ffprobe -v error -show_entries format=duration -of csv=p=0 "$dir/$nm.mp4")"
  awk -v d="$d" -v m="$min_seconds" 'BEGIN { exit !(d >= m) }' || {
    echo "concat: $dir/$nm.mp4 is only ${d} s (minimum $min_seconds s); it looks like a refused or aborted recording. Not joining." >&2
    exit 2
  }
done
size="$(ffprobe -v error -select_streams v:0 -show_entries stream=width,height -of csv=s=x:p=0 "$dir/$before.mp4")"
w="${size%x*}"
h="${size#*x}"
fps=25
font=""
for f in /System/Library/Fonts/Helvetica.ttc /System/Library/Fonts/Supplemental/Arial.ttf /usr/share/fonts/truetype/dejavu/DejaVuSans.ttf; do
  [[ -f "$f" ]] && { font="$f"; break; }
done
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
printf '%s' "$card_text" > "$tmp/card.txt"
# Card: black frame with the text, rendered by ffmpeg's drawtext (needs a build with freetype).
if ffmpeg -hide_banner -filters 2>/dev/null | grep -q ' drawtext '; then
  ffmpeg -y -loglevel error -f lavfi -i "color=c=black:s=${w}x${h}:r=$fps:d=$card_seconds" \
    -vf "drawtext=textfile=$tmp/card.txt:${font:+fontfile=$font:}fontcolor=white:fontsize=$((h / 8)):x=(w-text_w)/2:y=(h-text_h)/2" \
    -pix_fmt yuv420p "$tmp/card.mp4"
elif command -v agg >/dev/null; then
  # This ffmpeg build has no drawtext: render the text with agg (a one-line cast), then loop that still frame.
  printf '{"version":2,"width":%d,"height":3}\n[0.0,"o","\\u001b[?25l\\r\\n %s"]\n[1.0,"o"," "]\n' $((${#card_text} + 2)) "$card_text" > "$tmp/card.cast"
  agg --font-size 40 --theme monokai "$tmp/card.cast" "$tmp/card.gif" > /dev/null 2>&1
  ffmpeg -y -loglevel error -i "$tmp/card.gif" -frames:v 1 "$tmp/card.png"
  ffmpeg -y -loglevel error -loop 1 -framerate $fps -t "$card_seconds" -i "$tmp/card.png" \
    -vf "scale=${w}:${h}:force_original_aspect_ratio=decrease,pad=${w}:${h}:(ow-iw)/2:(oh-ih)/2:color=black" \
    -pix_fmt yuv420p "$tmp/card.mp4"
else
  echo "concat: cannot render the title card: this ffmpeg has no drawtext filter and agg is not installed" >&2
  exit 2
fi
mkdir -p "$dir"
ffmpeg -y -loglevel error -i "$dir/$before.mp4" -i "$tmp/card.mp4" -i "$dir/$after.mp4" \
  -filter_complex "[0:v]scale=${w}:${h},setsar=1,fps=$fps,format=yuv420p[a];[1:v]scale=${w}:${h},setsar=1,fps=$fps,format=yuv420p[b];[2:v]scale=${w}:${h},setsar=1,fps=$fps,format=yuv420p[c];[a][b][c]concat=n=3:v=1:a=0[v]" \
  -map "[v]" -movflags +faststart -pix_fmt yuv420p "$dir/$out_name.mp4"
dur() { ffprobe -v error -show_entries format=duration -of csv=p=0 "$1"; }
total="$(dur "$dir/$out_name.mp4")"
echo "before: $(dur "$dir/$before.mp4") s, card: $(dur "$tmp/card.mp4") s, after: $(dur "$dir/$after.mp4") s"
echo "total: $total s (budget $budget s)"
if awk -v t="$total" -v b="$budget" 'BEGIN { exit !(t > b) }'; then
  echo "WARNING: total $total s is over the $budget s budget; shorten scenes or fast-forward real waits (disclosed)" >&2
fi
echo "wrote $dir/$out_name.mp4 (card text: \"$card_text\")"
