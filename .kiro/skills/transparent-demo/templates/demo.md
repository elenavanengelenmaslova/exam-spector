# <Demo title>

<One or two sentences: what question this demo answers. No result here.>

- Video: [`<name>.mp4`](<name>.mp4), <duration from ffprobe> s · GIF: [`<name>.gif`](<name>.gif) ·
  cast: [`<name>.cast`](<name>.cast) (`asciinema play <name>.cast`)
- Plan: [`<name>.plan`](<name>.plan). It and its SHA-256 are shown on screen at the start.
- Recorded <date, time, timezone> against <system and version / stack revision>
- Secret scan: passed (`scan.sh`, <date>): no credential values, account id, key patterns, signatures, ARNs or API hosts

## What the video shows

Every value below is quoted from the transcript (`<name>.txt`), and each one names the command that printed it.

1. <Step>: `<command as shown>`. <What appears on screen; quote the exact values.>
2. ...

## Scene kind

<single | before (the fix is not deployed yet) | after (paired with `<scene>-before.md`; same commands, checked by
record.sh) | after-only (there is no before recording)>

## Result

<What actually happened, quoted. If it differs from what was expected, say so plainly; that is the result.>

## All runs

| When | Id | Outcome | Notes |
|---|---|---|---|
| <time> | `<id>` | <quoted outcome> | <this recording / earlier run / unrecorded> |

## Context (not shown in the video)

- Why it matters: <rule, finding id>
- Cost: <figure>, measured or estimated
- What comes next: <fix, after-recording>

## How to reproduce

```bash
eval "$(aws configure export-credentials --format env)"   # before recording; never on screen
bash .kiro/skills/transparent-demo/scripts/record.sh <name>.plan <name> "$HOME/<demo-out-dir>"
```
