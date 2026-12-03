---
name: transparent-demo
description: Record a fully transparent terminal demo video of a real system (CLI, API, agent) with every command visible exactly as run, no credentials anywhere in the recording, and no fake, simplified or pre-written output; plus a companion markdown that explains what the video shows, quoted only from the real transcript. Organises demos per feature (one folder per spec, with a feature demo markdown of scenes). Uses asciinema, agg, ffmpeg, jq and a secret scan. Activate when asked to record, script, re-record or explain a demo, a feature demo, a before/after video, a screencast, or a GIF of the system in action, and when a feature's spec tasks are all complete.
---

# Transparent demo

A demo is evidence. A viewer must be able to trust that what they see is what happened. Three rules are
non-negotiable and are enforced by the bundled scripts, not by good intentions:

1. **Every command is visible exactly as it runs, and is a simple raw command.** No hidden pipes, no `| tee` off
   screen, no wrapper scripts or helpers, no `...` abbreviations of real arguments.
2. **No credentials in the recording.** Not in commands, output, environment dumps, headers, the cast metadata or the
   rendered video. Credentials are loaded before recording starts, and the artefacts are scanned before rendering.
3. **No fake data and no simplified fake output.** Everything on screen is real output of the command shown. Nothing
   states a result before the command that produced it has run. No pre-written result captions, no mock responses,
   no edited transcripts, no re-typed JSON, no cherry-picked re-runs.

If any rule cannot be met for a demo, say so and stop. Never work around it.

## Tools

| Tool | Version used | Role |
|---|---|---|
| `bash` | 5.2 | runs the plan through `scripts/run.sh` |
| `asciinema` | 3.2.1 | records the terminal (`rec --headless`), exports the plain transcript (`convert -f txt`) |
| `agg` | 1.9.0 | renders the cast to GIF |
| `ffmpeg` / `ffprobe` | 9.0 | GIF to MP4, duration |
| `jq` | 1.7 | showing and selecting fields of real JSON, on screen |
| `curl` | 8.7 | API calls; `--aws-sigv4` for SigV4 signing without printing keys |
| `aws` CLI | 2.x | loading credentials (before recording only), stack outputs, the account id for the scan |
| `shasum` | system | fingerprints of the plan and the artefacts |

Install on macOS: `brew install asciinema agg ffmpeg jq`. Check versions with `asciinema --version`, `agg --version`,
`ffmpeg -version`, `jq --version`, and update this table if they differ.

## Bundled scripts

All four live in `.kiro/skills/transparent-demo/scripts/`.

- **`run.sh <plan>`** is the driver.
  - A refusal (any rule below, or missing credentials) happens before any command runs, prints `demo-run: refusing ...`
    and exits with the distinct status **3**. `record.sh` treats status 3 as "nothing ran": it prints the refusal,
    renders and publishes nothing, and exits 3. `concat.sh` refuses any input shorter than `DEMO_MIN_SECONDS`
    (default 5 s), which catches refused or aborted clips.
  - It reads a plan file. A `# ...` line is narration (optional, at most one short line per step, never two in a
    row, up to 110 characters); every other line is a command; `@ff <command>` is a fast-forwarded command.
  - It prints each command exactly as written, then `eval`s that same text, so the command on screen is the one that ran. Commands are shown pasted, never typed: the whole line at once, a short pause, then it runs (typing animation looks generated).
  - The screen is lean: the plan and its SHA-256 are **not** shown by default (publish them next to the video;
    `DEMO_SHOW_PLAN=1` shows them). `DEMO_PAUSE` (default 1 s) is the pause after narration and commands.
  - It refuses, before running anything, any line that could print credentials or the environment: `env`, `set`,
    `export`, `printenv`, `export-credentials`, echoing `$AWS_*`, `curl -v/--trace`, `--debug`, xtrace.
  - It refuses wrapper scripts: a command word of `bash`, `sh`, `zsh`, `source`, `.` or `./x`, any argument ending in
    `.sh/.py/.js/.kt/.kts`, and `cat` of anything but a `.json`/`.txt` data file. The one exception is the deploy step.
  - It refuses a plan that uses an unset variable: every uppercase `$NAME` / `${NAME}` in a command must be set in
    the environment, or assigned by an earlier plan line (`ID=$(...)`). Nothing runs until all lines pass.
  - It stops at the first failing command and shows its exit status.
  - A `@ff` step is shown and run for real. A note says it is fast-forwarded, and afterwards the screen shows
    `(fast-forwarded: real 9m33s, shown in ~1 s)` with the measured duration. Non-printing markers bracket the step
    so `record.sh` can compress it. Nothing is hidden.
- **`scan.sh <file>...`** is the secret scan.
  - It searches for the literal values of the credentials in the current environment, the caller's account id,
    access-key patterns, SigV4 headers, signatures and tokens, private keys, ARNs, and API Gateway / Lambda URL hosts.
  - It prints only check names and counts, never the match. Exit status 1 means don't render and don't publish.
- **`record.sh <feature> <scene> [before|after]`** does the whole flow for one scene of one feature.
  - `<feature>` must be an existing spec folder, `.kiro/specs/<feature>/`; anything else is refused. The plan is
    read from `docs/demo/<feature>/<scene>.plan`, or from `<scene>-before.plan` / `<scene>-after.plan`.
  - For `after`, when a before plan exists, it checks before anything runs that both plans run **the same command
    lines**; only `#` narration may differ. That makes the comparison fair by construction. With no before plan,
    `after` is an **after-only** scene.
  - It runs from the repository root with repo-relative paths, so the recording shows no home directory.
  - It records with asciinema, exports the transcript and scans, all outside the repository in
    `${DEMO_OUT_ROOT:-$HOME/<repo>-demo}/<feature>/`. Only when the scan passes does it render the MP4, write the
    SHA-256s next to the transcript, and publish `.mp4` and `.cast` into `docs/demo/<feature>/` (plus `.sha256` with
    `DEMO_SHA=1`, `.gif` with `DEMO_GIF=1`). The
    transcript stays outside.
  - It reports the demo's real exit status. It never replaces a published scene unless `DEMO_REPLACE=1`.
  - **Fast-forward compression:** the events of each `@ff` step in the cast are rescaled so the step plays in about
    `DEMO_FF_SECONDS` (default 1) s. Nothing is removed or reordered; only the time gaps of that step shrink. This is
    the only edit ever made to a cast, and it is disclosed on screen (the label) and in the scene markdown. The plain
    transcript keeps the real-duration label.
- **`concat.sh <feature> <before-name> <after-name> <out-name> [card text]`** joins a before and an after recording
  into `docs/demo/<feature>/<out-name>.mp4`: before, a 2-3 s title card (default text exactly `AFTER FIX`), after.
  - It re-encodes to a common format and concatenates; it cuts, retimes and overlays nothing.
  - Card text with digits or result words (fixed, works, passed, success, resolved) is rejected: the card only
    marks the cut. Only letters and spaces are allowed.
  - It reports the total duration and warns above `DEMO_BUDGET_SECONDS` (default 179, i.e. 2:59).
  - It never replaces a published file unless `DEMO_REPLACE=1`.

## Pasted-commands mode (preferred for hackathon and publication demos)

The scripted mode (`run.sh` and `record.sh`) prints narration, a plan hash and fast-forward labels, and runs every
command at machine speed. A recording made that way looks generated. For anything a person will judge, record in a
**real interactive shell where each command is pasted whole**, like a person pasting from `RECORDING.md`. This is the
look of `docs/demo/07-wa-review-alerting-fix/`. The owner only sets the environment; the agent does the rest.

**What the owner does:** export credentials in the shell the session runs from, nothing more.

```bash
eval "$(aws configure export-credentials --format env)"
export AWS_REGION=eu-west-1
export API="$(aws cloudformation describe-stacks --stack-name exam-spector --query "Stacks[0].Outputs[?OutputKey=='ApiBaseUrl'].OutputValue" --output text)"
```

**What the agent does:**
1. **Writes `docs/demo/<feature>/RECORDING.md` first.** The commands in order, each in its own fenced block, big
   payloads in data files, the off-camera preparation, and what the recording does not show. The agent checks the
   commands against the refusal rules of `run.sh` (no `env`, `set`, `export`, `printenv`, no echoing `$AWS_*`, no
   `curl -v`, no wrapper scripts, no `cat` of helper source) even though `run.sh` is not used.
2. **Records in a real shell.** From the repository root, the agent starts `asciinema rec <name>.cast` under
   `expect`, with no idle-time limit (preinstalled on macOS; `tmux` also works). `expect` is outside the recording: it
   starts the recorder, waits for the shell prompt, **sends one whole command line at once** (a paste, never typed key
   by key), waits for the prompt to come back, pauses a second or two, and sends the next. At the end it sends `exit`.
   The recording shows only a prompt and the pasted commands with their real output. Credentials are in the
   environment before the recording starts and are never typed, echoed or exported on screen. A command that needs a
   real wait (a deploy, `aws cloudwatch wait`) waits for real. Nothing is fast-forwarded, and playback and rendering keep
   the recording's original idle durations, long waits included: do not pass `--idle-time-limit` to `asciinema rec`
   or `agg`. If a scene was recorded with a limit, its markdown says so and gives the real and the played duration.
3. **Does not disclose less because it looks natural.** The scene markdown says plainly that the commands were pasted
   into a real interactive shell by an automation, that nothing was typed or edited, and what ran off camera. A
   viewer must be able to tell what is real. If the owner prefers to paste the commands by hand, that is a valid
   alternative and the markdown says so instead.
4. **Checks it.** `.kiro/skills/transparent-demo/scripts/scan.sh` on the `.cast` (a failed scan means nothing is rendered or published; fix the
   plan and record again), the plain transcript with `asciinema convert -f txt` outside the repository, then `agg`
   and `ffmpeg` only if the scan passes, then two or three frames looked at by eye.
5. **Writes the scene markdown from the real transcript only.** Quote values exactly. If the run showed something
   unexpected, that is the result. Never re-run until it looks right and publish only that run: list every run.

**Before and after.** The same commands are pasted in both recordings. The agent compares the command lines of the two
casts (not the output) before joining them with `.kiro/skills/transparent-demo/scripts/concat.sh` and a card of letters only, such as `AFTER FIX`.

**Screenshots.** Frames extracted from the recording are fine. A screenshot of a browser or console is taken by the
owner and checked by hand for account ids, ARNs, API hostnames and the profile name, because `scan.sh` does not read
images.

**Still not allowed here:** a wrapper script that runs the commands, a command shown that is not the one executed,
pre-written results, editing a cast, and anything else in "What this skill does not allow" below.

## Feature demos (one per spec)

A feature demo is the default unit. When a feature (a spec under `.kiro/specs/<NN-feature>/`) is finished, Kiro
proposes and records its demo:

- **Folder:** `docs/demo/<NN-feature>/`, named exactly like the spec folder, for example
  `docs/demo/03-testing-and-evaluations/`.
- **`README.md`:** the feature demo markdown, from `templates/feature-demo.md`.
  - It says what the feature delivers, taken from the spec's requirements, with requirement numbers.
  - It has a table of **scenes**, each mapped to a requirement and labelled free or paid (with a labelled estimate).
  - A scene's status is "recorded" only when its files exist. Planned scenes stay "not recorded"; never describe one
    as if it had happened.
- **Keep the folder lean.** Publish only the scenes the feature demo actually shows. A run that isn't shown is listed
  as text (id and quoted outcome) in the scene or failure record, not kept as a video.
- **One scene = one plan = one recording:** `<scene>.plan`, `.mp4`, `.cast` (a `.sha256` only with `DEMO_SHA=1`; a `.gif` only with
  `DEMO_GIF=1`: GIFs are large and can be rebuilt from the cast with `agg`), and a scene markdown
  `<scene>.md` from `templates/demo.md`. Everything for a feature lives in its own folder, and plans are written and
  recorded there. Never record elsewhere and move the files in.
- **Three scene kinds:**
  - **single** (`<scene>.plan`): the feature working.
  - **before / after pair** (`<scene>-before.plan`, then `<scene>-after.plan`): a failure the feature found, recorded
    on the unfixed system and again after the fix is deployed, with the same commands. Record `before` before you
    change anything. The after plan is a copy of the before plan; change only the `#` narration, never a command.
  - **after-only** (`<scene>-after.plan` with no before plan): a fix or a change whose earlier state wasn't recorded.
    Its scene markdown says plainly that there is no before recording.
- **A pair is published as two videos plus a card:** record `before` and `after` separately, then
  `scripts/concat.sh <feature> <scene>-before <scene>-after <out-name>` makes one video: before, a title card
  (`AFTER FIX`), after. Publish the plan files and their SHA-256s next to the video, since the plan is not on screen.
- **The feature README shows each pair side by side:** a table of the same fields, each value quoted from its own
  transcript, with both inspection ids. It never claims an improvement the two transcripts don't show.
- **Choosing scenes:** read the spec's `requirements.md` and `tasks.md`, then pick 3–6 scenes that show the
  feature's behaviour working on the real system, plus any failure the feature found (before and after, if fixed). A
  scene shows behaviour; it doesn't re-explain the code.
- **Recording order:** free scenes first, recorded without asking. Paid scenes only after the owner approves the
  listed cost, one at a time, each run once.
- If a scene can't be made transparent (for example it would expose a secret, or the system can't be reached), leave
  it "not recorded" with the reason. Never substitute a mock.

## Workflow (one scene)

1. **Write the plan.** Copy `templates/plan.txt` to `docs/demo/<feature>/<scene>[-before|-after].plan`.
   - **Only simple raw commands on screen:** `curl` to the API, `aws ...` CLI calls, `jq` filters on real output,
     `cat` of a data file. No project `.sh` helpers, no formatting scripts, and no `cat` of a helper's source as a
     workaround. Wrapping a script is not allowed at all (`run.sh` refuses it).
   - **Big payloads live in a data file** (`.json` or `.txt`, never a script), shown with `cat <file>` or `jq . <file>`
     on screen BEFORE the command that sends it.
   - **Raw output:** an API call shows the real response body. A `jq` filter that selects fields is allowed only when
     the full body was shown at least once in the scene, or when the filter itself is visible. That is selection, not
     simplification.
   - Narration is optional: at most one short line per step, saying what the next command does or where to look. It
     never states a result.
   - Credentials and variables come from the environment only, by name: `$API`, `$AWS_ACCESS_KEY_ID` and so on.
     Use tools that sign without printing, such as
     `curl --aws-sigv4 ... --user "$AWS_ACCESS_KEY_ID:$AWS_SECRET_ACCESS_KEY"`. The shell expands them only inside the
     process and never echoes them.
   - **Fast-forward, disclosed:** start a line with `@ff ` to fast-forward it. Allowed only for a deploy and for
     waits: `@ff aws cloudwatch wait alarm-exists --alarm-names X --state-value ALARM`, or `@ff sleep N`. A deploy
     is the one place a script may appear, and its output goes to a file outside the repository, visibly, followed
     by a raw status check, because deploy output prints hosts and ARNs that the scan blocks:

     ```
     @ff ./deploy.sh --skip-build --yes > /tmp/demo-deploy.log 2>&1; echo "deploy exit $?"
     aws cloudformation describe-stacks --stack-name <stack> --query 'Stacks[0].StackStatus' --output text
     ```

     The command runs for real. The scene markdown says which steps were fast-forwarded and their real durations.
   - **Length budget:** keep scenes short and the total under the budget (default 2:59). Disclosed fast-forward is the
     only way to shorten real waits.
2. **Dry run without the paid or remote parts,** if the plan allows it. `DEMO_REQUIRE_AWS=0 run.sh plan` checks the
   syntax and the refusal rules (set the variables the plan uses to placeholders for a dry run). A paid call needs
   the owner's approval first, as with any paid run.
3. **Do all setup before recording, off screen,** in the shell that will start it. The owner runs this in their own
   shell. The variables are never printed, and the plan refers to them by name only:

   ```bash
   eval "$(aws configure export-credentials --format env)"
   export API="$(aws cloudformation describe-stacks --stack-name <stack> \
     --query "Stacks[0].Outputs[?OutputKey=='<ApiUrlOutputKey>'].OutputValue" --output text)"
   ```

   `run.sh` checks that every variable the plan references is set and refuses otherwise.

4. **Record, scan, render, publish**, once. **Prevent sleep while recording**: on macOS start the recorder as
   `caffeinate -dimsu bash .kiro/skills/transparent-demo/scripts/record.sh ...`, keep the lid open and the power
   connected. A laptop sleep or network stall can break a scene silently. A fast-forward label that shows a real
   duration far above the command's own (for example `sleep 10` labelled `real 15m21s`) means the run was disturbed:
   do not publish it, keep it out of the repository as an attempt, and redo the scene.

   ```bash
   bash .kiro/skills/transparent-demo/scripts/record.sh <feature> <scene> [before|after]
   ```

   If the scan fails, nothing is rendered or published. Fix the plan and record again; never edit the cast.
5. **Check it by eye.** Extract two or three frames, then delete them:

   ```bash
   ffmpeg -ss 8 -i <name>.mp4 -frames:v 1 f1.png
   ```

   Check that the commands are readable and nothing sensitive shows.
6. **Write the scene markdown** `docs/demo/<feature>/<name>.md` from `templates/demo.md`.
   - Every result it states must be quoted from the transcript `record.sh` printed the path of, and name the command
     that produced it.
   - If the run showed something unexpected, the markdown says so. That is the result.
7. **Update the feature README** (`docs/demo/<feature>/README.md`): the scene's status, and for a pair the
   side-by-side table. Keep the transcript outside the repository.

## Honesty rules for the companion markdown

- Say what the video shows, in order, with timestamps or step numbers. Don't add claims the video doesn't show.
- Quote values exactly: ids, verdicts, keys, counts. Copy them from the transcript, never from memory or from an
  earlier run.
- A demo that didn't go as expected is still the real demo. Never re-run until it "looks right" and publish only that
  run. If more runs were made, list them all, with their ids and outcomes.
- Label anything that isn't in the video (cost, background, the fix that comes later) as context, separate from what
  the video shows.
- Costs are labelled measured or estimated.

## What this skill does not allow

- Pre-written result captions, overlays or narration that assert an outcome.
- Mock servers, canned responses, stubbed output, or "simulated" runs presented as real.
- Editing the cast or transcript, trimming out a failed step, or splicing runs together. The only edit is the
  documented fast-forward compression of an `@ff` step, disclosed on screen and in the scene markdown; the only join
  is `concat.sh` (before + card + after).
- Wrapper scripts, formatting helpers, or `cat` of helper source on screen (a deploy step is the one exception).
- Fast-forwarding anything other than a deploy or a wait.
- A title card that states or implies a result.
- Showing a different command than the one executed, including friendlier aliases that hide flags or pipes.
- Credentials typed, echoed, exported or loaded on screen, and shell history or environment dumps.
