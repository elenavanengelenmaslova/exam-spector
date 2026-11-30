# How the review was run (process and provenance)

This page records, in order, how the Well-Architected review of ExamSpector was produced, so a judge can
tell it is the real Agent Toolkit skill running inside Kiro and not a look-alike review.

## 1. The tools

| Item | What it is here |
|---|---|
| Coding agent | **Kiro** (the IDE agent), working in this repository |
| Skill | **Well-Architected Review**, from the **Agent Toolkit for AWS** (skill name `aws-well-architected-review`) |
| Skill location | Installed user-level at `~/.kiro/skills/aws-well-architected-review/` (it carries the toolkit's `.aws-skill-metadata`, version `v2`). A copy was placed in the project at `.kiro/skills/aws-well-architected-review/` so the repository shows exactly which skill version ran. |
| Not used | The separate *AWS Well-Architected Agent* product. This is the skill. |

### Install (as documented by AWS)

The toolkit's quick start offers these routes. Use the one you actually ran:

```bash
# skills for Kiro and other agents
npx skills add aws/agent-toolkit-for-aws/skills

# or the AWS CLI wizard (AWS CLI 2.35.0 or later)
aws configure agent-toolkit
```

Source: [Agent Toolkit for AWS, Getting started](https://docs.aws.amazon.com/agent-toolkit/latest/userguide/quick-start.html).

> **TODO (owner):** write here the exact install command you ran and on which date. This review
> found the skill already present in `~/.kiro/skills/` and cannot know which route installed it.

## 2. The prompt

The hackathon says to be explicit, because some agents run their own general review that only looks like
the skill. The wording to use, and to show in the video, is:

> Use the Well-Architected Review skill of Agent Toolkit to review this project.

In this session the request was a **full review** of the repository. Kiro **activated the skill by name**
(`aws-well-architected-review`) and then followed the skill's own gated steps. The skill text is in
`.kiro/skills/aws-well-architected-review/SKILL.md` and `references/`.

> **Recommended for the video:** start a fresh Kiro chat and paste the exact prompt above, so the skill
> activation is visible on screen.

## 3. What the skill did, step by step

| Step | Skill rule | What happened |
|---|---|---|
| Security first | Read `security-considerations.md` before touching the workload | Done. Scratch files went to a private temp directory (`mktemp`, mode 700) and were deleted at the end. Nothing was uploaded anywhere. |
| 1 Scope | Workload, packages, criticality | Workload ExamSpector; whole repository; criticality **standard**. Mode **full**. |
| 2-3 Discovery | Infrastructure and application architecture, PlantUML diagram | SAM template (22 functions, 24 IAM roles, DynamoDB, KMS, API Gateway, AgentCore Gateway, Policy engine, Harness, Guardrail, 13 evaluators), Kotlin source (API handler, runner, store, tools), docs, scripts, `.kiro` steering/hooks/skills. Diagram is in the report. |
| 4 Corpus gate | Build and validate the live question and best-practice inventory before assessing | Fetched `toc-contents.json` over HTTPS from `docs.aws.amazon.com`. **Manifest valid: 7 areas, 57 questions, 261 best practices.** |
| 5 Evaluate | Every best practice gets exactly one of five statuses with evidence | 261 of 261 assessed. A scripted comparison against the manifest caught 9 missing best practices on the first pass; they were added. |
| 6 Risk | Impact x likelihood matrix | 0 Critical, 2 High, 24 Medium, 76 Low at best-practice level; 12 consolidated findings. |
| 7 Report | Exact report template, inline | [02-wa-review-report.md](02-wa-review-report.md) |

### Deviations from the skill, disclosed

1. **The live framework changed shape.** The skill's reference assumes pillars sit under an "Appendix"
   node. The live index has them under "Cloud Workloads" and adds a "Cloud Foundations" area (45 best
   practices). The skill says to discover structure from the tree, so that is what was done, and the
   first parser run failed on the old assumption before being corrected. This is worth reporting back to
   the toolkit maintainers.
2. **Repository-only evidence.** No AWS API was called, so nothing carries the "Verified live" tag.
   Account-level items are `Cannot Determine`.
3. **Documentation access.** The AWS MCP documentation reader was not used; the skill's HTTPS fallback
   (`docs.aws.amazon.com` only) was.

## 4. Nothing was changed

The review did not edit any application code, SAM template or configuration. The only additions are:

- `.kiro/skills/aws-well-architected-review/` (a copy of the skill)
- `docs/hackathon/well-architected-review/` (these documents, `measure.sh`, and the baseline evidence)

`evidence/before-measure.txt` is the "before" state, measured by `measure.sh` against commit
`3c77c57` plus the uncommitted work that was already in the tree.

## 5. How this fits the two events

- **This hackathon (review, fix, prove before and after):** [03-fix-candidates.md](03-fix-candidates.md)
  proposes the change and the proof.
- **Kiroween:** the review ran inside Kiro, drove a Kiro skill, and the fix will be built with Kiro specs,
  hooks and steering already in `.kiro/`. See also `docs/articles/kiroween-building-with-kiro.md`.
