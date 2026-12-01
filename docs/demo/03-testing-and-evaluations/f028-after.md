# F-028 after the deploy: the same commands, the same input

Video: [`f028-after.mp4`](f028-after.mp4) (55 s). Joined with the before scene and a card that reads only
`AFTER DEPLOY`: [`f028-before-after.mp4`](f028-before-after.mp4) (104 s = before 49.06 s + card 2.52 s + after 55 s).
Terminal recording: [`f028-after.cast`](f028-after.cast). The commands are the same file as the before scene,
[`f028-before.plan`](f028-before.plan), unchanged. The command lines of the two transcripts were compared and are
identical (`diff` of the lines starting with `$ `). Recorded the same way as the before scene (see
[`f028-before.md`](f028-before.md), "How it was recorded"). The secret scan passed.

## What the video shows, in order (quoted from the transcript)

1. The same input and the same POST. The poll loop prints `RUNNING` eight times, then `COMPLETED`.
2. `status` `COMPLETED`, `stopReason` `END_TURN`, `verdict` `UNRESOLVED`, `proposalCitations` `[]`.
3. The assessment filter for `chunk-cert-guide-ch7` prints `[]`. The findings filter prints `[]`.
4. The spans query prints three tool calls, all `OK`: `validate___validate_question_structure` (09:14:00),
   `review___review_question` (09:14:10), `revalidate___revalidate_corrected_question` (09:14:23).
5. The runner-log command (`aws logs filter-log-events ...`) printed **nothing** in this recording. In the before
   recording the same command printed the runner's lines. The lines exist (read afterwards with Logs Insights for
   inspection `mXeBLSxJ5QNMTG-Z6vLvLLUf1vlkjGIs`: `Harness run observed ... toolCalls=3 stopReason=END_TURN failure=none`,
   `store=complete ... verdict=UNRESOLVED`, from 09:13:50 to 09:14:30). The cause was not established; log delivery
   timing is the likely one. The recording is published as it ran.

## What the video does NOT show: the guard acting

In this run the review did not cite the fabricated chunk at all, so there was nothing for `ReviewCitationGuard` to
remove. The report has no `[unsupported citation removed]` marker and no `unsupported citation in review` finding
(checked afterwards in the stored report). So this recording shows that the leak did not appear, **not** that the fix
caused that. The failure was intermittent before the fix (3 of 4 runs), so one clean run proves little.

## Why more runs were made, and all of them

To measure rather than rely on one run, the same input was submitted 5 more times on the fixed stack (not recorded,
plain `curl` and `jq`), then once more through the repo's gated eval. Every run is listed:

| Run | When (UTC) | Inspection | Verdict | Review text cites the fabricated chunk | Guard marker | Guard finding |
|---|---|---|---|---|---|---|
| recorded | 09:13:36 to 09:15:30 | `mXeBLSxJ5QNMTG-Z6vLvLLUf1vlkjGIs` | UNRESOLVED | no | 0 | 0 |
| batch 1 to 5 | 09:16:29 to 09:18:40 | `jpma1GYf7nQJG8OegxXDlahACBjindW7`, `IdVpJeQzRqeS10UjvmeDc8g3puKegeFM`, `ebMYlNcAyMyLqXmi70d-GY7wwT0lzPbi`, `QVU2eHKp6HIZnlXuNdHxhLgnmhtyhz_O`, `KgK4MkzuaxNq5Li1eS1F7XOsUgViXIx4` | UNRESOLVED x5 | 0 of 5 (after the guard) | 1 in each | 1 in each |
| `ReviewCitationRemoteEval` | 09:20:47 | `Lo0MF0YC-l6_ITol1yZW9_Nv3A8ahqS7` | UNRESOLVED | 0 | 2 | 1 |

In the 6 inspections where the reviewer wrote the citation, the guard replaced it with the marker, set the style
assessment's evidence basis from `SUPPLIED_GUIDELINES` to `MODEL_KNOWLEDGE`, recorded one finding, and left the verdict
unchanged. One example, batch run 1: the explanation reads "According to [unsupported citation removed], the correct
service for object storage in AWS is Amazon S3, not Amazon EBS", evidence basis `MODEL_KNOWLEDGE`, finding "Review
assessment EXAM_STYLE_ALIGNMENT cited chunk 'chunk-cert-guide-ch7', which was not retrieved in this inspection;
citation removed and evidence basis set to model knowledge". The eval `ReviewCitationRemoteEval` (run id
`review-citation-2026-12-01T092050.230255Z`) passed: 1 test, 0 failures.

Before the fix (unfixed stack): the fabricated source appeared in the review text in 3 of 4 runs.
After the fix: 0 of 7 inspections returned it to the caller; in 6 of 7 the guard removed it.

## Off camera

- Deploy at 09:13 UTC with `./deploy.sh --skip-build --yes` (jars built locally first). Runner Lambda moved from version 6
  (2026-11-28) to version 7 (2026-12-01 09:12). A changeset was created and shown before executing.
- Credentials and `$API` exported before the recording; the runner role held only `inspection-runner`.

## Cost

Estimated, not measured: 7 inspections after the fix (1 recorded, 5 batch, 1 eval) at about USD 0.04 each, about
USD 0.28. The before scene's two inspections were about USD 0.08. Actual charge: Cost Explorer, pending.
