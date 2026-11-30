# <Demo title>
<One or two sentences: what question this demo answers. No result here.>
- Video: [`<name>.mp4`](<name>.mp4), <duration from ffprobe> s ·
  cast: [`<name>.cast`](<name>.cast) (`asciinema play <name>.cast`)
- Plan: [`<name>.plan`](<name>.plan), SHA-256 `<sha256 of the plan>` (published here; not shown on screen by default)
- Recorded <date, time, timezone> against <system and version / stack revision>
- Secret scan: passed (`scan.sh`, <date>): no credential values, account id, key patterns, signatures, ARNs or API hosts
- Fast-forward: <none | step <n> (`<command>`) was fast-forwarded: real <duration, from the on-screen label>, played in about 1 s. The command ran for real; only the cast timings of that step were compressed (record.sh), and the video says so on screen>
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
# setup, before recording, off screen; the variables are never printed
eval "$(aws configure export-credentials --format env)"
export API="$(aws cloudformation describe-stacks --stack-name <stack> --query "Stacks[0].Outputs[?OutputKey=='<key>'].OutputValue" --output text)"
bash .kiro/skills/transparent-demo/scripts/record.sh <feature> <scene> [before|after]
```
