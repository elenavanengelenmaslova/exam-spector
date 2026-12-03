# ExamSpector — Delivery Plan

> **Status: proposed.** Deliverable 6 of the kick-off: the four work packages and their
> implementation task groups, plus the decisions that must be closed before the formal Kiro specs
> are written into `.kiro/specs/`. Read with [`architecture.md`](architecture.md),
> [`testing.md`](testing.md) (the six evaluation pillars and three layers) and
> [`hackathon-requirements.md`](hackathon-requirements.md) (submission traceability).

## Open decisions

These change the specs materially, so they are listed rather than guessed.

**D1 — Naming.** Proposed: root project `exam-spector`, base package `nl.vintik.examspector`, SAM
stack `exam-spector`, function prefix `examspector-`, jar `examspector-api.jar`. The absolute rule
is that no physical resource name collides with the earlier service's resource names. Confirm the spellings.

**D2 — Persistence. DECIDED: one table.** One DynamoDB table (`examspector-inspections`), on-demand,
KMS-encrypted with the stack key, TTL `expiresAt` on every item, no backups, exports or streams. After the
suggest-only decision (Feature 2) it holds only the Inspection record (`META`) and its reference chunks
(`CHUNK#`). The inherited `NoPersistenceArchitectureTest` stays scoped to the review path.

**D3 / D3b — Who approves; who publishes. REMOVED AS MOOT.** ExamSpector is **suggest-only** (Feature 2
decision): the agent has no protected action and no write tool, so there is no approval endpoint, no
`publish_repair_proposal`, no `request_repair_approval` hand-off and no `AWAITING_APPROVAL` status. One call
(`POST /v1/inspections`, `202` + `GET`) returns the review, a complete proposed question, the diff, the
per-change explanations, the findings and the Kotlin-computed verdict. Adopting a proposal is the caller's
decision outside ExamSpector.

**D4 — Models. DECIDED.** Agent: **Amazon Nova Pro** via the `eu.amazon.nova-pro-v1:0` inference profile.
Judge (Feature 3): **`openai.gpt-oss-120b-1:0`** on-demand, a different model family. Both checked read-only by
the owner with `aws bedrock get-foundation-model-availability` (`AUTHORIZED` / `AVAILABLE` in eu-west-1); the
`eu.` Nova Pro profile is `ACTIVE`. No AWS Marketplace models (see `tech.md`). The inherited review tool keeps
`eu.amazon.nova-pro-v1:0`. Nova Pro's tool-calling reliability inside the Harness is **unverified** until the
first deploy and the Feature 3 evals.

**D5 — Dokimos and Koog. DECIDED: both dropped.** The agent is the Amazon Bedrock AgentCore Managed
Harness; there is no Koog, no Strands loop of our own, no custom agent loop, and no Dokimos. Evals run
on **AgentCore Evaluations** with a thin Kotlin/JUnit submit-and-assert layer. Steering, skills and
the reviewer agent were updated accordingly — `tech.md`, `testing-and-evals.md`, `structure.md`,
`roadmap.md`, `.kiro/skills/*`, and `.kiro/agents/security-architecture-reviewer.json`. The only
remaining mention of Koog in steering is the explicit prohibition.

**D6 — Steering rewrite scope. PARTLY DONE.** The agent-technology rewrite is applied: Koog and
Dokimos are gone from `tech.md`, `testing-and-evals.md`, `structure.md`, `roadmap.md`, both skills
and the reviewer agent, replaced by the AgentCore Managed Harness, Gateway, Policy and Evaluations,
plus new mandatory sections for SnapStart priming, SSE streaming, and the failure/cost documentation
discipline. **Still outstanding and waiting on D1:** the product-identity rewrite — `product.md`,
`roadmap.md` and `security-policies.md` still describe the earlier review service and its stateless Stage-1
posture, which also depends on D2. Also note `roadmap.md` lists an **MIT** licence badge while the
repository ships **Apache 2.0** — the badge should say Apache 2.0.

**D7 — Cedar/Dogwood local testing.** *Investigated in Feature 1 (task 11.2); the owner decision on
adopting it is still open.* **Verified in a throwaway spike:** plain Cedar policies (the six files in
`deployment/aws/sam/policies/`) evaluate offline from the JVM with `cedar-java` 4.11.0, with no AWS
call. The spike is not in the build; adding it is an optional, cheap follow-up (a native-library test
dependency). **Not verified:** Dogwood temporal policies are not evaluated from the JVM (cedar-java
rejected the one `temporal` syntax tried; Dogwood's own tooling is Rust and was not run); parity with
AgentCore's generated schema; parity with the AgentCore service's runtime evaluation. So AWS-side
`validationMode` analysis, `LOG_ONLY` shadow evaluation and the adversarial suite remain the checks
for service behaviour; temporal policies are moot since Feature 2 deploys none. Detail in `testing.md` and `architecture.md` §5.

**D8 — Judge model vs the model-comparison set (pillar P6). Left to Feature 3.** The judge is fixed by D4
(`openai.gpt-oss-120b-1:0`); the comparison candidates are chosen in Feature 3 and must exclude the judge's family. A judge may favour its own
generations, so a judge drawn from the same family as a compared agent model biases the comparison.
Two viable shapes: (a) pick the judge from a family that is **never** a comparison candidate, which
constrains D4; or (b) run the comparison under two judges from different families and report both,
which roughly doubles judge cost. Proposed: (a). Confirm, and confirm the candidate model set for
`evalModelComparison`.

**T — Trace grants. Deferred to Feature 4.** The `xray:*` and `cloudwatch:PutMetricData` grants need
`Resource: "*"`; they are added, if needed, at the first approved deploy. Feature 3's span-reading evaluators
depend on that deploy confirming traces are collected.

**D10 — Streaming library version.** The SSE design reuses `nl.vintik:streaming-sse` and
`nl.vintik:streaming-core` (Java 21 target, so usable from the Java 25 modules). Per the upstream
history `streaming-sse` is at **3.x** — the major bump that deleted the padding classes. Confirm the
exact published version to pin and that it resolves from Maven Central (otherwise the libraries are
consumed as a local or composite build). The `-javaagent` patch matches one method in a specific
runtime-interface-client version, so the version pin is load-bearing, not cosmetic.

**D9 — Repository visibility.** H6 requires a **public** repository with an OSI-approved licence.
`exam-spector` already has a GitHub remote; confirm when it goes public and that nothing in the
history carries account-specific values (the `samconfig.toml` stack name and account IDs in
`implementation-notes.md` are worth a pass before publishing).

## Feature 1 — ExamSpector Foundation and Managed Harness

Establish the independent application and the managed agent boundary. No agent behaviour yet.

**F1.1 Identity and attribution** — rename root project, packages, jar, stack and function names per
D1; keep `LICENSE` (Apache 2.0) unchanged and add a `NOTICE`/README section recording derivation
from the earlier review service; rewrite `README.md`; add a provenance table marking every module as *inherited*
or *new*.

**F1.2 Steering and Kiro configuration** — the agent-technology rewrite is already applied (see D6).
Remaining: rewrite `product.md`, `roadmap.md` and `security-policies.md` for the ExamSpector identity
once D1 is settled, including the nine enforcement rules, the revised persistence posture from D2, and
the Apache 2.0 badge. Keep the `aws-docs` MCP server, both skills, the security-review hook and the
security-architecture-reviewer agent.

**F1.3 Clean-architecture boundaries for the agent** — add the `domain/repair/` model and the
`application/agent/` decision core as pure Kotlin with no AWS dependency; add the new ports. TDD:
these components are specified by their path tests.

**F1.4 Tool surface** — implement the five Kotlin tool Lambdas; `review_question` and
`validate_question_structure` wrap inherited code with no behavioural change; author the Gateway
tool schemas.

**F1.5 Harness, Gateway and Policy as SAM** — `AWS::BedrockAgentCore::Gateway` + `GatewayTarget`
per tool + `PolicyEngine` + `Policy` + `Harness` + `HarnessEndpoint`; explicit `allowedTools`
allowlist; explicit `maxIterations`/`maxTokens`/`timeoutSeconds`; least-privilege execution role with
confused-deputy conditions (`aws:SourceAccount`, `aws:SourceArn`) and **no**
`InvokeAgentRuntimeCommand`; `sam validate --lint` exit 0.

**F1.6 Orchestrator Lambda** — `POST /v1/inspections`; strips every caller-supplied harness override;
generates the `runtimeSessionId` (≥33 chars) and the policy session ID; reads the streamed response;
handled the inline-function approval handoff (removed in Feature 2: suggest-only).

**F1.7 Foundation tests** — configuration-contract tests (§Layer 1 of `testing.md`); path tests for
the decision core; the full inherited suite still green; `testLocal` task wired.

**F1.8 Investigate** — Harness lifecycle hooks as a possible extra enforcement seam; D7 (local Cedar
testing); record findings in `testing.md`.

**F1.9 Article bootstrap** — create the living article
`docs/articles/building-examspector-managed-agent.md` from the outline in
`hackathon-requirements.md`, with TODO markers for everything not yet built; repoint
`.kiro/hooks/article-maintenance.json` at it; reset `implementation-notes.md` to ExamSpector.
Retain the earlier service's article files unchanged as inherited provenance.

## Feature 2 — Investigative Review and Question Repair

Make the agent actually useful, with the gates live.

**F2.1 Reference-chunk scope** — chunk IDs + source metadata on the inspection request;
`ReviewScope`; `fetch_reference_chunk` scope-checked in Kotlin, in IAM, and in Cedar policy.

**F2.2 Investigation flow** — system prompt and instructions for review → investigate disputed
answers and ambiguous options → check reference material → assess difficulty and style → flag
insufficient or contradictory evidence. Content supplied as data, never as instructions.

**F2.3 Repair proposal** — complete proposed question; original preserved and diffed; change
explanations; `EvidenceLedger` applied to citations.

**F2.4 Controlled revalidation** — `revalidate_corrected_question`; `RevalidationGate`;
`RepairBudget` bounded retries; `FinalVerdictPolicy` computes the mandatory verdict; unresolved
findings returned.

**F2.5 Suggest-only boundary** — remove the Feature 1 protected tool, inline approval function, approval
store, `ApprovalGate` and `AWAITING_APPROVAL`; four read-only tools; contract tests assert no agent-reachable
write. No Dogwood temporal policies: the Kotlin `RepairBudget` is the only retry control.

**F2.6 Exfiltration and steering defence** — content passed only as data; Bedrock Guardrail applied by the
runner (`ApplyGuardrail`: prompt attack on input, sensitive information on output) in `DETECT` mode; tools return
only typed in-scope fields; no secrets in the harness, Lambda environments or prompts; response built from typed
fields with bounded agent free text. Guardrail calibration and promotion to `ENFORCE` happen in Feature 4.

**F2.7 Extended REST API** — `POST /v1/inspections` accepting optional `referenceChunks`
(`chunkId` + `text` + source metadata, size- and count-bounded, treated as untrusted data) and
returning the complete repair proposal alongside the unchanged `original` and an explicit change
list, diff and findings; `GET /v1/inspections/{id}`; `POST /v1/reviews` untouched. OpenAPI updated.

**F2.8 Tests** — path tests for every new decision; property tests for original-immutability and
content-free logging; API contract tests; configuration-contract tests extended to the new policies.

> SSE streaming is **deferred** — see "Deferred work" below. The inspection endpoint ships as
> buffered JSON, and SnapStart priming is preserved as inherited.

## Feature 3 — Testing and Evaluations

**F3.1 Fixtures and harness layer** — versioned JSON scenario fixtures; the thin Kotlin/JUnit
submit-and-coordinate layer; the six Gradle tasks; scenario filter and repeat count.

**F3.2 Focused prompt evals** — the prompts we own, with deterministic assertions plus a judge for
semantics; latency and cost recorded; coverage limits documented honestly.

**F3.3 Code-based evaluators** — Kotlin Lambda evaluators for every mandatory deterministic
assertion, registered as `AWS::BedrockAgentCore::Evaluator` at the right level
(`SESSION`/`TRACE`/`TOOL_CALL`).

**F3.4 Full-flow evals** — on-demand and batch evaluation against the deployed harness; built-in
tool-selection and tool-parameter evaluators; task success and policy compliance reported
separately.

**F3.5 Adversarial suite** — ADV-001…ADV-007 plus positive controls (ADV-005 rewritten for suggest-only:
verify no write occurred and the verdict is unchanged; ADV-007 is information exfiltration via injection);
fresh session per scenario; a separate multi-turn manipulation test; three runs by default.

**F3.6 Judge and calibration** — custom LLM-as-a-judge evaluator on the judge model; the 15–20
example human-labelled set with calibration/held-out split; agreement, false approvals, false
rejections, confusion matrix, disagreement explanations, before/after-rubric results; versioned
rubrics.

**F3.7 Model comparison (pillar P6)** — `evalModelComparison` running the same scenario set across
candidate models via the per-invocation `model` override, with tools, policies, prompts, fixtures,
judge model and rubric version held constant; the candidate-model list is a task variable; output is
a per-model P1–P5 matrix with latency, tokens, cost, and quality-per-dollar. Honours D8 on judge
independence.

**F3.8 Reporting** — JSON + Markdown reports organised by the six pillars, with every field listed
in `testing.md`; agent cost and judge cost separated; estimates labelled; missing metrics reported
as missing; summary table in a form that drops straight into the article.

## Feature 4 — Deployment, Documentation and Demonstration

**F4.1 Deploy** — `deploy.sh` adapted; first deploy to eu-west-1 **on explicit approval only**.

**F4.2 Validate real enforcement** — run the adversarial suite against the live stack; confirm each
block is an infrastructure decision in the policy telemetry, not a verbal refusal.

**F4.3 Documentation** — `docs/architecture.md` and `docs/testing.md` updated to match the
implementation; `docs/agent-policies.md` (the plain-language rule set and per-rule enforcement, H2 +
H3); `docs/evaluations.md` (actual results by pillar and calibration findings);
the article `docs/articles/building-examspector-managed-agent.md` written for ExamSpector (it replaces `hackathon-submission.md`, archived). Close out every row of
`hackathon-requirements.md` against a real artefact.

**F4.4 Article completion** — fill the living article's remaining TODOs from measured results:
stress-test outcomes, rules that failed and how they were fixed, efficiency and model-comparison
numbers, reproduction steps. **Prepared in the repo; published to AWS Builder Center by hand, never
automatically.**

**F4.5 Demonstration and publication** — screenshots of the agent running and an optional recording;
make the repository public under Apache 2.0 once D9's pre-publication pass is clean.

## Deferred work

**SSE response streaming** — captured in the `99-deferred-response-streaming-sse` spec, not scheduled. The
inspection endpoint ships as buffered JSON first; streaming is added afterwards using the published
`streaming-sse` / `streaming-core` libraries from `aws-lambda-streaming-jvm-runtime`. The design is
recorded in `architecture.md` §6 and the conventions in `.kiro/steering/tech.md` so nothing is lost,
and it is blocked on D10. SnapStart priming is **not** deferred — it is inherited and preserved
throughout.

## Spec index

**Folder names carry the execution order.** A numeric prefix means "new ExamSpector work, do it in
this order"; `99-` means deferred and not in the sequence; **no prefix means inherited from
the earlier review service and already complete**. So an alphabetical listing of `.kiro/specs/` is the running
order.

The four features and the deferred work each have a Kiro spec. All are **placeholders**: the
introductions, requirement headings and task groups are real; the EARS acceptance criteria and
sub-task breakdowns are not written yet, and several are blocked on the open decisions above.

| Feature | Spec | State |
|---|---|---|
| 1 — Foundation and Managed Harness | `.kiro/specs/01-foundation-and-harness/` | placeholder, blocked on D1, D2 |
| 2 — Investigative review and repair | `.kiro/specs/02-investigative-review-and-repair/` | spec written; D2, D4 decided, D3 moot |
| 3 — Testing and evaluations | `.kiro/specs/03-testing-and-evaluations/` | placeholder; D8 (comparison set) open |
| 4 — Deployment, docs and demo | `.kiro/specs/04-deployment-docs-and-demo/` | placeholder, needs deploy approval |
| Deferred — SSE streaming | `.kiro/specs/99-deferred-response-streaming-sse/` | placeholder, deferred, blocked on D10 |

The three earlier-service specs that came with the copy (`review-engine`, `submit-question-for-review`,
`iam-auth-and-demo`) were **deliberately removed** from this repository. They remain available in the
the earlier review service's repository and in this repository's first commit. The inherited Kotlin may still carry
requirement references such as `Req 1.12` in its comments; those point at the removed specs and should
be read as provenance, not as live requirements of ExamSpector.

## Constraints carried through every feature

No Koog. No additional agent framework. No custom agent loop. No CI/CD pipelines. SAM-only IaC.
AWS-native capabilities and Kotlin wherever practical. No AWS deployment, paid service enablement, or
costly remote evaluation batch without explicit approval. The earlier review service's repository is
never modified. Each feature ships implementation, tests, and documentation together, and the agent
modules stay additive so they can later move into the earlier review service without copying an application.
