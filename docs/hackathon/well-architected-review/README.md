# Well-Architected review of ExamSpector (hackathon: "ask for feedback, then take it")

Brief from the hackathon: run the **Well-Architected Review skill from the Agent Toolkit for AWS** inside a
coding agent, pick at least one recommendation, implement it for real, and prove the before and after.

**Status: review done, fix deployed and proven, write-up drafted.** The chosen fix (the High finding F-01, no
alerting) is implemented in the SAM template (commit `2fd3b41`, 183 lines, no application code) and recorded before and
after. Submission write-up: [04-submission-writeup.md](https://github.com/elenavanengelenmaslova/exam-spector/blob/wa-review-alerting-fix/docs/hackathon/well-architected-review/04-submission-writeup.md). Video (42.24 s):
[`alerting-before-after.mp4`](https://github.com/elenavanengelenmaslova/exam-spector/blob/wa-review-alerting-fix/docs/demo/07-wa-review-alerting-fix/alerting-before-after.mp4). Spec:
[`.kiro/specs/07-wa-review-alerting-fix/`](https://github.com/elenavanengelenmaslova/exam-spector/blob/wa-review-alerting-fix/.kiro/specs/07-wa-review-alerting-fix/requirements.md).

**Owner TODO:** fill `VIDEO_URL` in the write-up; fill the install-command TODO in
[01-process.md](https://github.com/elenavanengelenmaslova/exam-spector/blob/wa-review-alerting-fix/docs/hackathon/well-architected-review/01-process.md).

## Read in this order

| # | File | What it is |
|---|---|---|
| 1 | [01-process.md](https://github.com/elenavanengelenmaslova/exam-spector/blob/wa-review-alerting-fix/docs/hackathon/well-architected-review/01-process.md) | How the review was run: Kiro, the skill, the prompt, each gated step, deviations |
| 2 | [02-wa-review-report.md](https://github.com/elenavanengelenmaslova/exam-spector/blob/wa-review-alerting-fix/docs/hackathon/well-architected-review/02-wa-review-report.md) | The full report: 261 best practices, 57 questions, scorecard, findings, plan |
| 3 | [03-fix-candidates.md](https://github.com/elenavanengelenmaslova/exam-spector/blob/wa-review-alerting-fix/docs/hackathon/well-architected-review/03-fix-candidates.md) | Candidate fixes, the recommended one, the before/after proof and a video outline |
| 4 | [04-submission-writeup.md](https://github.com/elenavanengelenmaslova/exam-spector/blob/wa-review-alerting-fix/docs/hackathon/well-architected-review/04-submission-writeup.md) | The submission write-up: what was built, the recommendation, the fix, before and after |
| - | [measure.sh](https://github.com/elenavanengelenmaslova/exam-spector/blob/wa-review-alerting-fix/docs/hackathon/well-architected-review/measure.sh) | Read-only script that counts the findings in the repo. Run before and after |
| - | [evidence/before-measure.txt](https://github.com/elenavanengelenmaslova/exam-spector/blob/wa-review-alerting-fix/docs/hackathon/well-architected-review/evidence/before-measure.txt) | The recorded "before" output |

## The result in one paragraph

ExamSpector scores about 3 of 5. Security and testing are strong: default-deny agent policy, least-privilege
roles, customer-managed key, 24 h TTL, content-free logging, 234 test files with contract tests. The review
found the weak side is operations. It found **no alarms of any kind** (High), and one path where an async
run can die without ever recording a result, so a caller would poll an inspection that stays `RUNNING`
until it expires (Medium, found by reading the code, to be reproduced in the demo). Other findings are
low or medium: no tracing, no safe deployment, no dependency scanning, no budget.

| Pillar | Score | Note |
|---|---|---|
| Cloud Foundations | 2.8 | Mostly account level, `Cannot Determine` from the repo |
| Operational excellence | 2.8 | No alarms, dashboards, metrics or tracing |
| Security | 3.8 | Strong core; one function and log group off the repo's own rules |
| Reliability | 3.3 | No alerting; no terminal-state guarantee |
| Performance efficiency | 3.8 | Good compute and data choices; no runtime metrics |
| Cost optimization | 3.6 | No budget or tags |
| Sustainability | 4.3 | arm64, serverless, TTL |

Scores use a stated formula (see the report) and exclude `Not Applicable` and `Cannot Determine`.

## Submission checklist (what the hackathon asks for)

| Required | Where it comes from | State |
|---|---|---|
| Short write-up: what you built, the recommendation, why, what changed | [04-submission-writeup.md](https://github.com/elenavanengelenmaslova/exam-spector/blob/wa-review-alerting-fix/docs/hackathon/well-architected-review/04-submission-writeup.md) | Drafted; video URL pending |
| Video of 3 minutes or less showing before and after (ours: as short as the content allows, recorded with the `transparent-demo` skill) | [`alerting-before-after.mp4`](https://github.com/elenavanengelenmaslova/exam-spector/blob/wa-review-alerting-fix/docs/demo/07-wa-review-alerting-fix/alerting-before-after.mp4), 42.24 s | Recorded; upload and URL pending |
| Link to the project or relevant code | This repository, commits `3c77c57` to `2fd3b41` | [Repo](https://github.com/elenavanengelenmaslova/exam-spector/tree/wa-review-alerting-fix) |
| "Run the skill, not a lookalike" | Skill copy in `.kiro/skills/aws-well-architected-review/`, prompt and steps in [01-process.md](https://github.com/elenavanengelenmaslova/exam-spector/blob/wa-review-alerting-fix/docs/hackathon/well-architected-review/01-process.md) | Done; fill the install-command TODO |

### Write-up skeleton (superseded by 04-submission-writeup.md; the old F-02 plan below was not the fix chosen)

- **What I built.** ExamSpector: an agent on the Amazon Bedrock AgentCore Managed Harness that investigates,
  repairs and revalidates multiple-choice exam questions. Kotlin owns the tools, the policy and the final
  verdict; the harness owns the loop. (Derived from the earlier review service; inherited and new parts are marked in the repo.)
- **The recommendation the skill surfaced.** Candidate A: REL11-BP03 and OPS06-BP02, in the report as F-02.
- **Why I chose it.** It is the one finding that breaks this product's own promise (a failure is never
  silent), and it can be proven without spending money.
- **What I changed.** *(fill in: policy, conditional writes, SAM destination and alarms, tests.)*
- **Before and after.** *(fill in from `evidence/before-measure.txt` and the after run.)*
- **What the review found that I did not fix.** The other eleven findings, ranked in the report.

### Scoring criteria mapping

| Criterion (25% each) | How this entry addresses it |
|---|---|
| Technical innovation | Fix is a pure Kotlin policy in the repo's deterministic decision core, found by running the skill on a managed-agent workload |
| Craft and execution | Tests first, contract tests for IAM and SAM, no new service, retries kept off on purpose, reproducible `measure.sh` |
| Usefulness and impact | Removes a silent failure path for every caller of `POST /v1/inspections`; adds the first alarms |
| Creativity and storytelling | One sentence story: "the review found the one place my agent could fail without telling anyone" |

## Kiroween

The review ran inside Kiro and drove a Kiro skill; the repo's specs, hooks and steering will carry the
fix. Add a short note to `docs/articles/kiroween-building-with-kiro.md` once the fix lands.

## Honest limits of this review

- Repository only: no AWS API calls, so nothing is verified live. Account-level items are `Cannot Determine`.
- F-02 is established by reading code and IaC. It is not reproduced yet.
- The framework index changed shape against the skill's reference; this was handled structurally and is
  disclosed in the report. Scores come from a formula written in the report, not from the skill.
- A scripted check found 9 best practices missing from the first pass; they were added. The statuses are
  judgments from evidence and should be challenged where the evidence line is thin.
