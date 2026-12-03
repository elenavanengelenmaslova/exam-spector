---
inclusion: always
---

# ExamSpector — Delivery Roadmap (Features)

ExamSpector is delivered as four features, built in order. Each feature ships implementation, tests
and documentation together, and is fully completed before the next begins. The full task breakdown
lives in `docs/delivery-plan.md`; the Kiro specs live in `.kiro/specs/` and their folder names carry
the execution order (`01-` … `04-` are new work, `99-` is deferred, no prefix means inherited from
the earlier review service and already complete).

## Constraints carried through every feature

- The agent is the **Amazon Bedrock AgentCore Managed Harness**. No Koog, no other agent framework,
  no custom agent loop.
- **No CI/CD pipelines.** Deployment is manual with AWS SAM from a developer machine.
- **SAM-only IaC.** Not CDK, not Terraform.
- No AWS deployment, paid service enablement, or costly remote evaluation batch without explicit
  approval.
- The earlier review service's repository is never modified.
- Agent modules stay additive and separable so they can later move into the earlier review service without
  copying an application.
- `POST /v1/reviews` keeps its contract and stays stateless.

## Feature 1 — Foundation and Managed Harness

**Spec:** `.kiro/specs/01-foundation-and-harness/`

**Goal:** establish the independent application and the managed agent boundary. No agent behaviour
yet.

- Identity and attribution: rename project, packages, jar, stack and functions with no
  the earlier service's resource names collision; keep `LICENSE` (Apache 2.0); record derivation from the earlier review service;
  provenance table marking each module *inherited* or *new*
- Steering and Kiro configuration rewritten for ExamSpector
- Repair domain model and the deterministic decision core as pure Kotlin (`ReviewScope`,
  `RepairBudget`, `RepairDecision`, `EvidenceLedger`, `RevalidationGate`, `ApprovalGate`,
  `FindingLedger`, `FinalVerdictPolicy`), specified by path tests
- Tool surface: Kotlin tool Lambdas behind AgentCore Gateway; `review_question` and
  `validate_question_structure` wrap inherited code unchanged
- Harness, Gateway and Policy declared in SAM, with an explicit `allowedTools` allowlist, explicit
  execution limits, policy in `ENFORCE`, and least-privilege IAM
- Orchestrator Lambda: `POST /v1/inspections`, server-owned harness parameters
- Configuration-contract tests and path tests; `testLocal` wired; zero model cost
- Open investigations recorded in `docs/testing.md`: harness lifecycle hooks, offline Cedar/Dogwood
  testing
- Living article bootstrapped

Done when: `./gradlew build` and `testLocal` are green, `sam validate --lint` exits 0, and nothing
is deployed.

## Feature 2 — Investigative Review and Question Repair

**Spec:** `.kiro/specs/02-investigative-review-and-repair/`

**Goal:** make the agent useful, with the gates live.

- Reference chunks with caller-supplied ids; scope enforced in Kotlin, IAM and Cedar policy
- Investigation flow: review, investigate disputed answers and ambiguous options, check reference
  material, assess difficulty and style, flag insufficient or contradictory evidence
- Complete repair proposal with the original preserved, a diff, change explanations, and evidence
  citations filtered by the `EvidenceLedger`
- Controlled revalidation with bounded retries; `FinalVerdictPolicy` computes the verdict
- Suggest-only: no protected actions and no write tool for the agent (publish and approval removed)
- Prompt-injection and exfiltration defence: runner-side Bedrock Guardrail screening of input and
  output, in detect mode first; thresholds calibrated in Feature 4
- Extended REST API and OpenAPI; asynchronous inspections (`202` plus status endpoint)

Done when: the nine rules are each enforced by a mechanism the agent cannot talk its way past, and
the path, property and contract tests pass.

## Feature 3 — Testing and Evaluations

**Spec:** `.kiro/specs/03-testing-and-evaluations/`

**Goal:** measure quality across the six pillars, with policy compliance reported separately.

- Versioned scenario fixtures and a thin Kotlin/JUnit submit-and-assert layer on **AgentCore
  Evaluations**; the six Gradle tasks
- Focused prompt evals; Kotlin code-based evaluators for every mandatory deterministic assertion
- Full-flow on-demand and batch evals against the deployed harness
- Adversarial suite ADV-001…ADV-006 with positive controls
- LLM-judge calibration against a human-labelled set, with a judge model different from the agent
- Model comparison (pillar P6) with the judge outside the compared set
- Reports organised by the six pillars, agent and judge cost separate, estimates labelled

Done when: every pillar has a real, measured report, and every failure observed is recorded in
`docs/failure-log.md` before it is fixed.

## Feature 4 — Deployment, Documentation and Demonstration

**Spec:** `.kiro/specs/04-deployment-docs-and-demo/`

**Goal:** deploy, prove real enforcement, and publish.

- First deploy to eu-west-1, **on explicit approval only**
- Run the adversarial suite against the live stack; confirm each block is an infrastructure
  decision in policy telemetry, not a verbal refusal
- Documentation aligned with the implementation: `architecture.md`, `testing.md`,
  `agent-policies.md`, `evaluations.md`, and the article `articles/building-examspector-managed-agent.md` (replaces `hackathon-submission.md`)
- Living article completed from measured results; prepared in the repo and published to AWS
  Builder Center by hand, never automatically
- Screenshots and optional recording; repository made **public under Apache 2.0** after the
  pre-publication pass for account-specific values
- README quality badges modelled on
  [MockNest Serverless](../../../mocknest-serverless/README.md), **except the OpenSSF badges**
  (OpenSSF Scorecard and OpenSSF Best Practices):
  - GitHub release
  - Build status (GitHub Actions, only if a workflow exists)
  - Codecov coverage (only if coverage reporting exists)
  - CodeQL (only if a workflow exists)
  - OpenAPI validity
  - Kotlin version
  - JVM version
  - License (**Apache 2.0**, not MIT)

  Badges to omit: **OpenSSF Scorecard**, **OpenSSF Best Practices**.

Done when: the repo is public, every row of `docs/hackathon-requirements.md` maps to a real
artefact, and the README carries the agreed badge set.

## Deferred work

**SSE response streaming** — `.kiro/specs/99-deferred-response-streaming-sse/`, not scheduled. The
inspection endpoint ships as buffered JSON first; streaming is added afterwards using the
`streaming-sse` / `streaming-core` libraries from `aws-lambda-streaming-jvm-runtime`, blocked on
pinning the library version (D10). Conventions are recorded in `tech.md`. SnapStart priming is
**not** deferred; it is inherited and preserved throughout.

## Open decisions

Tracked in `docs/delivery-plan.md` (D1–D10). Those still open change specs materially: persistence
(D2), who approves (D3), the agent, judge and comparison models (D4, D8), local Cedar testing (D7),
the streaming library version (D10), and repository visibility (D9).
