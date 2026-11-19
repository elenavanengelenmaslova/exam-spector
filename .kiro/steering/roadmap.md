---
inclusion: always
---

# QuestionDoctor — Delivery Roadmap (Stages)

QuestionDoctor is built in three stages. Each stage is fully completed before the next begins,
following the incremental style of [MockNest Serverless](../../../mocknest-serverless-recovered) and
[Examspresso](../../../examspresso).

## Stage 1 — Serverless app + API (no pipelines)

**Goal:** a working, manually deployed serverless review service.

- Clean-architecture Kotlin multi-module app (domain / application / infra:aws:*)
- REST API: submit a `QuestionUnderReview` + optional `ExamContext`, get a `ReviewReport`
- All applicable review dimensions implemented with **Amazon Bedrock + structured review prompts**:
  factual correctness, clarity/ambiguity, answer & distractor quality, difficulty appropriateness,
  exam-style alignment, and (when supplied) learning-objective alignment and reference support
- Structured JSON output with independent per-dimension assessments and an `EvidenceBasis` on each
- **No CI/CD pipelines.** Deploy with AWS SAM from a developer machine (`sam build && sam deploy`).
- Security policies from `security-policies.md` apply from day one (least-privilege IAM, no secrets
  in the repo, scoped Bedrock access), even without pipelines.

Done when: the API can be deployed manually to AWS and returns well-formed, correctly-separated
assessments for both the "exam context supplied" and "no context" cases.

## Stage 2 — Pipelines + agent-based policies

**Goal:** automate delivery and deepen the evaluation.

- Add GitHub Actions CI/CD with OIDC deployment (reusable build + deploy workflows), matching the
  Examspresso / MockNest workflow layout under `.github/workflows/`
- Add agent-based evaluation policies (e.g. Koog strategy graphs) layered on top of the Stage-1
  structured prompts
- Add optional **examination-specific evaluation rules** — pluggable rule sets per target exam that
  refine difficulty and style assessment when an exam is recognised
- Coverage gate (Kover + Codecov) enforced in CI

Done when: merges to main build, test, and deploy automatically, and exam-specific rules can be
plugged in per exam.

## Stage 3 — Public repo + result display + quality badges

**Goal:** make the project public and presentable.

- Make the repository public
- Display the individual per-dimension assessments in a result view. The frontend stack is a **free
  choice** here — this is the themed "Kiroween" surface, so pick whatever best serves the design.
  React + TypeScript + Vite is a suggested default for Examspresso consistency, but not required; the
  only hard rule is it is **not Kotlin**. Scope (web UI vs. rich API/report rendering) confirmed at
  the start of Stage 3.
- Add README quality badges modelled on
  [MockNest Serverless](../../../mocknest-serverless/README.md), **except the OpenSSF badges**
  (OpenSSF Scorecard and OpenSSF Best Practices).

  > Interpretation of the "except hssf" instruction: the MockNest README carries OpenSSF Scorecard
  > and OpenSSF Best Practices badges; Stage 3 intentionally omits those two and keeps the rest.
  > Confirm this reading before implementing Stage 3 if "hssf" meant a different badge.

  Badges to include (adapt URLs to the QuestionDoctor repo):
  - GitHub release
  - Build status (GitHub Actions)
  - Codecov coverage
  - CodeQL
  - OpenAPI validity
  - Kotlin version
  - JVM version
  - License (MIT)

  Badges to omit at Stage 3: **OpenSSF Scorecard**, **OpenSSF Best Practices**.

Done when: the repo is public, assessments are displayed, and the README carries the agreed badge set.

## Open questions to resolve with the user

- Stage 3 "display the individual ..." — the original requirement was truncated. Confirm whether this
  is a web UI, a rendered report, or richer API output before building Stage 3.
- Confirm the "except hssf" badge interpretation above.
</text>
