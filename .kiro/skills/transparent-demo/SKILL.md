---
name: transparent-demo
description: Record a fully transparent terminal demo video of a real system (CLI, API, agent) with every command visible exactly as run, no credentials anywhere in the recording, and no fake, simplified or pre-written output; plus a companion markdown that explains what the video shows, quoted only from the real transcript. Organises demos per feature (one folder per spec, with a feature demo markdown of scenes). Uses asciinema, agg, ffmpeg, jq and a secret scan. Activate when asked to record, script, re-record or explain a demo, a feature demo, a before/after video, a screencast, or a GIF of the system in action, and when a feature's spec tasks are all complete.
---

# Transparent demo

A demo is evidence. A viewer must be able to trust that what they see is what happened. Three rules are
non-negotiable and are enforced by the bundled scripts, not by good intentions:

1. **Every command is visible exactly as it runs.** No hidden pipes, no `| tee` off screen, no helper that prints a
   different command than the one it executes, no `...` abbreviations of real arguments.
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

All three live in `.kiro/skills/transparent-demo/scripts/`.

- **`run.sh <plan>`** is the driver.
  - It reads a plan file. A `# ...` line is narration; every other line is a command.
  - It prints each command exactly as written, then `eval`s that same text, so the command on screen is the one that ran.
  - It shows the plan and its SHA-256 on screen before anything else.
  - It refuses, before running anything, any line that could print credentials or the environment: `env`, `set`,
    `export`, `printenv`, `export-credentials`, echoing `$AWS_*`, `curl -v/--trace`, `--debug`, xtrace.
  - It stops at the first failing command and shows its exit status.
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
   - Narration lines say what the next command does or where to look ("look at `report.verdict`"). They never say
     what the result is.
   - Commands are the real ones. Showing a part of real output is allowed only as a visible command on the same real
     data, for example a `jq` filter over the file the previous command wrote. That is selection, not simplification,
     because the viewer sees the filter. The full raw output must also appear at least once.
   - Wrap a script that echoes its own commands (rather than running them through the driver) only if it echoes the
     real command lines. If it prints reconstructed commands or abbreviations, show its source with `cat` first, or
     replace it with the plain commands.
   - Credentials come from the environment only. Use tools that sign without printing, such as
     `curl --aws-sigv4 ... --user "$AWS_ACCESS_KEY_ID:$AWS_SECRET_ACCESS_KEY"`. Keys appear as variable names; the
     shell expands them only inside the process and never echoes them.
2. **Dry run without the paid or remote parts,** if the plan allows it. `DEMO_REQUIRE_AWS=0 run.sh plan` checks the
   syntax and the refusal rules. A paid call needs the owner's approval first, as with any paid run.
3. **Load credentials outside the recording,** in the shell that will start it:

   ```bash
   eval "$(aws configure export-credentials --format env)"
   ```

4. **Record, scan, render, publish**, once:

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
- Editing the cast or transcript, trimming out a failed step, or splicing runs together.
- Showing a different command than the one executed, including friendlier aliases that hide flags or pipes.
- Credentials typed, echoed, exported or loaded on screen, and shell history or environment dumps.
