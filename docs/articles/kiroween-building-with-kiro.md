# Building ExamSpector with Kiro

> **Status: living draft, started 2026-11-26.** This is the Kiroween write-up: how Kiro was used to
> build ExamSpector. It records only what actually happened in this repository. Sections marked
> _pending_ describe work that has not run yet; they are filled from real results, never in advance.
>
> **Submission plan.**
> 1. ExamSpector (this repository, with a plain demo frontend) is submitted first to the *Agents, your
>    rules: Bedrock Managed Agents build* hackathon. That write-up is
>    `docs/articles/building-examspector-managed-agent.md`.
> 2. Afterwards the whole application is copied into the earlier review service, where the
>    themed "costume" frontend variants are added for the Kiroween **Costume Contest** category.
>    The earlier review service's own Kiro setup notes (powers, Agent Toolkit, Memory) live in
>    the earlier service's own notes and are summarised, not repeated, here.
>
> **Honesty rule.** Describe only Kiro usage that happened. Do not claim a hook caught a bug, a spec
> drove a task, or a scan found an issue until it did. Never invent cost or performance numbers.

## 1. What was built

ExamSpector is a Kotlin/AWS managed agent on the **Amazon Bedrock AgentCore Managed Harness** that
investigates, repairs and revalidates multiple-choice exam questions under enforced rules. It is
derived from an earlier review service by the same author (Apache 2.0): the inherited seven-dimension reviewer became the agent's first
tool. It is deployed in eu-west-1 (stack `exam-spector`) and has run end to end.

## 2. Spec-driven development

Every feature was built from a Kiro spec (requirements → design → tasks) under `.kiro/specs/`. Folder
prefixes carry the execution order.

| Spec | Purpose | Tasks done |
|---|---|---|
| `01-foundation-and-harness` | Identity, decision core, tool surface, harness/Gateway/Policy in SAM | 13 / 13 |
| `02-investigative-review-and-repair` | Investigation, repair, revalidation, guardrail screening, async API | 14 / 14 |
| `03-testing-and-evaluations` | Six evaluation pillars on AgentCore Evaluations, code-based evaluators | 15 / 16 |
| `04-deployment-docs-and-demo` | Deploy, adversarial suite live, documentation, publication | 0 / 7 |
| `05-scenario-runner-and-demo` | Scenario runner and demo (dropped and removed 2026-12-01: the wrapper-script approach looked generated; demos are now pasted commands, see the `transparent-demo` skill) | 1 / 15 |
| `99-deferred-response-streaming-sse` | SSE streaming, deliberately deferred | 0 / 5 |

_Counts are top-level checklist items in each `tasks.md`, read 2026-11-26._

What the specs changed in practice (examples to expand, each verifiable in the spec history):

- Spec 01's design was corrected twice before code existed ("Correction A": per-inspection reference
  scope cannot be a Cedar policy, it is the store key plus `GetItem`-only access; "Correction B":
  inspections are asynchronous instead of raising the API Gateway timeout). See
  `building-examspector-managed-agent.md` section 4 ("Two corrections to the first design").
- Spec 03's task list was found, on execution, to have placed its eval code in three modules; the work
  was merged into one `software:eval` module before continuing.

## 3. Steering

Always-included steering in `.kiro/steering/`: `product.md`, `tech.md`, `structure.md`,
`security-policies.md`, `roadmap.md`, `testing-and-evals.md`. They encode the rules that stayed true
across every session without re-explaining the project, for example:

- the managed harness owns the agent loop, and **no custom agent loop** is ever written;
- **no AWS Marketplace models** (Nova Pro and gpt-oss only, after an availability check);
- least-privilege IAM, content-free logging, SAM-only IaC, `sam validate --lint` after every template change;
- the **failure documentation discipline**: an observed agent misbehaviour is logged in
  `docs/failure-log.md` *before* it is fixed, with run ids and cost, and never re-run until green.

That last rule is why `docs/failure-log.md` holds F-001 to F-007 with the failing runs as evidence.

Two repo skills in `.kiro/skills/` load on demand: `kotlin-conventions` and
`evals-and-judge-calibration`.

## 4. Hooks

Three hooks in `.kiro/hooks/`:

| Hook | Trigger | What it does |
|---|---|---|
| `security-review` | PostFileSave on the SAM template, Cedar policies, `src/main` Kotlin, scripts, Gradle and `samconfig` | Reviews the saved change for least-privilege IAM, content-free data handling and secrets; answers `ok` or names the offending line |
| `security-scan-advisor` | PostFileSave on the template and handler/API code | Decides whether a change touched the security surface and, if so, asks before any **paid** AWS Security Agent scan. It never scans on its own |
| `article-maintenance` | PostTaskExec | Updates the living article after a completed spec task, skipping doc-only tasks so it never recurses |

Real firings in this build (2026-11-25/26, F-006 fix):

- `security-review` reviewed each saved file of the fix (`Ports.kt`, `DynamoOriginalQuestionStore.kt`,
  both tool handlers) and answered `ok` for each.
- `security-scan-advisor` judged the tool-handler change security-relevant (the tools now take an
  agent-supplied `inspectionId` and read the inspection table) and asked for approval of a scan, which
  was deferred until the change set is complete and deployed.

_Pending: a firing where `security-review` flags a real problem, if one happens._

## 5. Custom agent and sub-agents

- **`security-architecture-reviewer`** (`.kiro/agents/`): a read-only reviewer for clean-architecture
  boundaries, the AgentCore agent boundary, least-privilege IAM, no persisted PII and no committed
  secrets. _Pending: the architecture review with Kiro (see §9)._
- **context-gatherer** was used before larger changes to map every file a change touches. For the
  F-006 fix it traced the tool schemas, handlers, store layout, IAM, Cedar policies, contract tests and
  evaluators in one pass, including a non-obvious coupling: `IamContractTest` asserts the review tool
  roles hold *no* table access, so the fix had to rewrite that contract, not extend it.

## 6. Powers and MCP

Installed powers: `aws-sam`, `aws-serverless-kiro-power`, `kotlin-sam-least-privilege` (our own,
built with `power-builder`), `power-builder`, `aws-security-agent`, and `postman` (installed, not used
for this project). MCP: `aws-docs` (AWS documentation) in the workspace config.

_Pending: which power contributed what, with a concrete example each._

## 7. Kiro's guardrails during the build

Kiro's built-in command guard blocked, and kept blocking, several actions during the build. Each block
was respected, not worked around; the user ran the command where it was legitimate.

- `aws cloudformation delete-stack` and the first `sam deploy` attempts were blocked; the user ran or
  permitted them.
- On 2026-11-25 the guard blocked recording a terminal session after loading AWS credentials into
  environment variables, because the recording could capture them. The raw-API demo
  (`scripts/demo-raw.sh`, since removed; it stays in git history) was then designed so credentials are loaded outside the recording and the
  printed commands show variable names only.

An honest counter-example from the same session: an earlier manual command used shell tracing
(`set -x`) to show a `curl` call, and the trace printed the expanded credentials into the chat. The
guard did not catch it. The lesson recorded here: never trace commands that expand secrets.

## 8. AWS Security Agent scan

_Pending._ Planned: one full code scan of the repository after the F-006/F-007 fix is complete and
deployed, so the scan matches what is live. To record here once it runs:

- scan id, type (full or diff), date, and what was in scope;
- every finding by severity, file and line, and whether it was a true or false positive;
- the fix for each accepted finding, the layer it landed in, and the verification diff scan;
- cost of each scan, labelled measured or estimated.

**Cost tracking for the scan.**

- *Baseline, measured 2026-11-26:* Cost Explorer shows no Security Agent or Continuum charges for
  Aug–Nov 2026 (no service matching "Security"), so any such charge that appears afterwards belongs to
  this scan.
- *Published pricing, read 2026-11-26 from [AWS Continuum pricing](https://aws.amazon.com/continuum/pricing/):*
  code vulnerability scanning has a monthly context fee of $200 per 1 million protected lines of code,
  plus an inference fee of $10 per Continuum inference unit (AWS's own examples assume about one unit
  per vulnerability processed). The free trial covers penetration testing only, not code scanning.
- *Estimate, not measured:* the repository has about 59,000 lines of source and config (excluding
  `build/` and `bin/`), so the context fee is about $12. The inference fee depends on how many
  vulnerabilities are processed and cannot be estimated in advance.
- *Measured:* _pending_, read from Cost Explorer (service and usage type) one to two days after the scan.
  Whether account credits apply to this service is _not verified_.

Setup note (2026-11-26): the power's MCP server first showed as "not connected" in Kiro. Started by
hand it initialised correctly after downloading its packages on first launch, which most likely timed
out Kiro's first connection; it needs a reconnect from the Kiro MCP panel.

## 9. Architecture review with Kiro

_Pending._ To be run with the `security-architecture-reviewer` agent (and the Well-Architected review
skill if used), with findings and resulting changes recorded here.

## 10. Lessons

_Pending, written from the sections above at the end._
