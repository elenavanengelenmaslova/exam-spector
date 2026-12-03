# Well-Architected Review: ExamSpector

> **Classification: CONFIDENTIAL** — This report contains sensitive infrastructure details and unremediated security findings. Restrict distribution to authorized personnel. Do not post to broadly visible channels or ticketing systems without explicit approval.
>
> *Publication note for the hackathon: this report is produced for the public hackathon repository. Resource names come from the repo's own SAM template. No account ids, ARNs with account ids or secret values appear. Re-check before publishing.*

> **Provenance.** Produced by the **Well-Architected Review skill from the Agent Toolkit for AWS** (`.kiro/skills/aws-well-architected-review/`), activated inside **Kiro** with the prompt recorded in [01-process.md](01-process.md). Mode: **full review**. Nothing in the workload was changed before or during the review (the "before" state).


## Coverage Audit
- BPs evaluated: **261 / 261** (manifest best-practice total)
- Framework version source: live documentation via ACQUIRE_CORPUS
- Corpus provenance: `https://docs.aws.amazon.com/wellarchitected/latest/framework/toc-contents.json` · retrieved `2026-11-29T21:05:32Z` · Retrieval method: `https_toc_index`
- Areas: 7 (Cloud Foundations + 6 pillars) · Questions: 57 · Best practices: 261
- Per area (BPs / questions): Cloud Foundations 45/7, Operational excellence 28/7, Security 52/11, Reliability 63/13, Performance efficiency 26/5, Cost optimization 33/10, Sustainability 14/4
- Status distribution: 72 Implemented, 72 Partially Implemented, 30 Not Implemented, 45 Not Applicable, 42 Cannot Determine
- Mechanical check: the assessment set was compared to the frozen manifest by script. The first pass was missing 9 best practices (all of FND06 and FND07); they were added before this report was written.

**Deviation from the skill reference (disclosed).** The skill's `phase-live-inventory.md` assumes pillars sit under an "Appendix" node of the TOC index. The live index (retrieved above) has no Appendix: pillars are under **"Cloud Workloads"** and there is an additional **"Cloud Foundations"** area (FND01-FND07, 45 BPs). Pillars and questions were therefore discovered structurally (a question is any node whose children are BP nodes), as the reference recommends. The manifest validated: every area has BPs, BP ids are unique and canonical, every BP maps to a question.

**Scope.** Declared scope: this repository only (SAM template, Kotlin source, tests, docs, scripts). No AWS API calls were made, so nothing is "Verified live". Account-level items (organization, root user, CloudTrail, Config, GuardDuty) are `Cannot Determine`, never `Not Implemented`.


## Executive Summary
- **Date**: 2026-11-29
- **Workload**: ExamSpector (Kotlin/JVM managed agent on Amazon Bedrock AgentCore Harness; derived from an earlier review service by the same author)
- **Business Criticality**: Standard (hackathon-stage, suggest-only tool, ephemeral data with 24 h TTL; single Region accepted)
- **Lens Applied**: General (no lens applied; a Generative AI lens was not part of this run)
- **Packages Analyzed**: `deployment/aws/sam/template.yaml` (2,719 lines), `software/**` (main and test), `scripts/`, `docs/`, `.kiro/` steering, hooks and skills, `build.gradle.kts`, `deploy.sh`
- **Questions Assessed**: 57/57
- **Findings (BP level)**: 0 Critical, 2 High, 24 Medium, 76 Low. These roll up into **12 consolidated findings** (F-01 to F-12), one High.
- **Overall Maturity**: **3 of 5**. A mature security and testing core for a serverless AI workload (default-deny agent policy, least-privilege roles, CMK, TTL, content-free logging, 234 test files and contract tests). The weak side is **operations**: there is nothing that tells an operator when it breaks, and no guarantee that a run which dies reaches a terminal state.

**Calibration note.** This is a well-built workload on the security and testing side. The review does not manufacture Critical findings. The one High is the absence of alerting, backed by a mechanical check of the only IaC file. Many items are `Cannot Determine` because they live at account level.


## Architecture Overview

```plantuml
@startuml
skinparam componentStyle rectangle
actor "Caller (SigV4 / IAM)" as C
cloud "eu-west-1" {
  [API Gateway REST\nAWS_IAM, throttle 10/20] as APIGW
  [ReviewFunction\nPOST /v1/reviews (stateless)] as REV
  [InspectionApiFunction\nPOST/GET /v1/inspections] as API
  [InspectionRunnerFunction\nasync Event, timeout 300s, retries 0] as RUN
  database "DynamoDB examspector-inspections\nCMK, TTL expiresAt, no PITR" as DDB
  [AgentCore Harness + Endpoint\nNova Pro, 20 iterations, 240 s] as HAR
  [AgentCore Gateway (AWS_IAM)\n+ Policy Engine ENFORCE (Cedar)] as GW
  [4 tool Lambdas\nreview / validate / fetch / revalidate] as TOOLS
  [Bedrock Guardrail\nApplyGuardrail, DETECT] as GR
  [Bedrock Nova Pro\nConverse] as BR
  [13 code-based evaluator Lambdas\n(AgentCore Evaluations)] as EVAL
  [KMS CMK (rotation)] as KMS
}
C --> APIGW
APIGW --> REV
APIGW --> API
REV --> BR
API --> DDB : create / read
API ..> RUN : InvokeFunction (Event)
RUN --> DDB : load / update status
RUN --> GR
RUN --> HAR : InvokeHarness
HAR --> GW : tool calls
GW --> TOOLS
TOOLS --> DDB : GetItem
TOOLS --> BR
EVAL ..> HAR : span review (offline evals)
KMS ..> DDB
note bottom of RUN
  No OnFailure destination, no DLQ.
  No alarm on any of these components.
end note
@enduml
```

**Data flow.** A caller signs `POST /v1/inspections`. The API Lambda validates, stores the inspection (`ACCEPTED`) and invokes the runner asynchronously, returning `202`. The runner marks `RUNNING`, calls the harness, which can only reach four tools through the Gateway under a default-deny Cedar policy. The runner computes the verdict in Kotlin, stores the report (`COMPLETED`) or `FAILED`, and the caller polls `GET`. `POST /v1/reviews` is the stateless inherited review.

**Trust boundaries.** Caller to API Gateway (IAM). Runner to harness (IAM, server-owned parameters). Harness to tools (Gateway, policy engine). Tools to DynamoDB (`GetItem` only for fetch). Submitted content is untrusted data end to end.


## Pillar Scorecard
| Pillar | Score (1-5) | Questions Assessed | Key Strength | Key Gap |
|---|---|---|---|---|
| Cloud Foundations | 2.8 (CD: 26, NA: 8) | 7/7 | Customer-managed KMS key with rotation and scoped use (FND05-BP11) | Most items are account/org level and `Cannot Determine` from the repo |
| Operational excellence | 2.8 (CD: 3, NA: 1) | 7/7 | Failure log with root cause, fix layer and re-run evidence (OPS07-BP01/02); 234 test files incl. contract tests | No alarms, dashboards, metrics or tracing (OPS06-BP01, OPS02-BP02, OPS01-BP04); no safe deployment strategy |
| Security | 3.8 (CD: 6, NA: 6) | 11/11 | Default-deny Cedar policy in ENFORCE, per-tool least-privilege roles, CMK, TTL, content-free logging | No vulnerability scanning; one function and log group off the repo's own standard; no alerting on denials |
| Reliability | 3.3 (CD: 5, NA: 14) | 13/13 | Bounded retries, kill switches, async 202 design around the 29 s limit, cross-Region inference profile | No alerting; no terminal-state guarantee if the runner dies; no state-transition guard |
| Performance efficiency | 3.8 (CD: 0, NA: 8) | 5/5 | arm64 + SnapStart; DynamoDB key access only; P4/P6 eval pillars | No runtime performance metrics or alarms; memory not right-sized |
| Cost optimization | 3.6 (CD: 1, NA: 6) | 10/10 | Pay-per-use, TTL, throttling, `ExpensiveModelEnabled` gate, cost recorded per run | No budget or anomaly detection; no tags |
| Sustainability | 4.3 (CD: 1, NA: 2) | 4/4 | arm64, serverless elasticity, TTL and deterministic checks before model calls | No usage-efficiency or impact view |

Scoring method (stated so it can be challenged): `score = 1 + 4 x (Implemented + 0.5 x Partial) / (Implemented + Partial + Not Implemented)`; `Not Applicable` and `Cannot Determine` are excluded from the denominator and shown beside the score. Cloud Foundations is dominated by `Cannot Determine`, so its score rests on few items. Denominators for questions come from the frozen manifest.


## Per-Question Assessment
| ID | Question | Status | Risk Level | Key Evidence |
|---|---|---|---|---|
| FND01 | Multi-account environment (Cloud Foundations) | Cannot Determine | Not Applicable | FND01-BP01: Account and organization structure is not defined in the repo; one stack `exam-spector` (samconfig.toml) [NOS] |
| FND02 | Identity and access management (Cloud Foundations) | Partially Implemented | Low | FND02-BP05: Per-function roles scoped to named resources (T:315-360, T:1139-1192), asserted by IamContractTest; exception: `ReviewFunction` uses a SAM-generated role (T:177-215) that carries the managed basic-execution policy with `logs:*` on `*` [Code/IaC] (+7 Cannot Determine) |
| FND03 | Central observability management (Cloud Foundations) | Cannot Determine | Not Applicable | FND03-BP01: No organization observability standard in repo [NOS] |
| FND04 | Resource and inventory management (Cloud Foundations) | Partially Implemented | Low | FND04-BP01: Exhaustive grep of the only IaC (template.yaml) finds 0 `Tags:` blocks and no Globals tags [Code/IaC] (+2 Cannot Determine) |
| FND05 | Security and compliance (Cloud Foundations) | Partially Implemented | Medium | FND05-BP08: No vulnerability scanning of dependencies or Lambda code (0 matches for dependabot/renovate/trivy/owasp; no Inspector in IaC) [Code/IaC] (+7 Cannot Determine) |
| FND06 | Cloud financial management (Cloud Foundations) | Partially Implemented | Low | FND06-BP02: Attribution is not standardized: 0 tags in the IaC (see COST02-BP01) [Code/IaC] (+3 Cannot Determine) |
| FND07 | Networking and connectivity (Cloud Foundations) | Not Applicable | Not Applicable | FND07-BP01: No VPC or hybrid connectivity; public AWS service endpoints with IAM [Code/IaC] |
| OPS01 | Observe from multiple perspectives (Operational excellence) | Partially Implemented | Medium | OPS01-BP01: Content-free structured logs on every handler (InspectionRunner.kt logs ids/status/counts); 0 custom metrics: no EMF/PutMetricData in production code [Code/IaC] |
| OPS02 | Derive essential insights (Operational excellence) | Partially Implemented | Medium | OPS02-BP02: 0 `AWS::CloudWatch::Dashboard` in the only IaC [Code/IaC] (+1 Cannot Determine) |
| OPS03 | Adopt change flow processes with quality gates (Operational excellence) | Partially Implemented | Medium | OPS03-BP01: Scripted build+deploy (deploy.sh, samconfig.toml) but no pipeline: no `.github/`, tech.md says none in Stage 1 [Code/IaC] |
| OPS04 | Mitigate deployment risks (Operational excellence) | Partially Implemented | Medium | OPS04-BP01: All 22 functions use `AutoPublishAlias: live` but 0 `DeploymentPreference`: alias shifts all-at-once, including the tool Lambdas behind the Gateway [Code/IaC] |
| OPS05 | Establish workload supportability for production (Operational excellence) | Partially Implemented | Low | OPS05-BP01: No runbook in code, config or docs (grep: 0 matches); docs/failure-log.md is a post-mortem record, not a runbook [Docs] (+1 Cannot Determine) |
| OPS06 | Create an effective event response (Operational excellence) | Not Implemented | High | OPS06-BP01: 0 `AWS::CloudWatch::Alarm` and 0 `AWS::SNS` in the only IaC. FAILED inspections, runner errors, throttles, 5xx, Bedrock errors and policy denials raise no alert; docs/failure-log.md shows agent failures are routine [Code/IaC] (+1 Cannot Determine) |
| OPS07 | Learn and evolve from events (Operational excellence) | Implemented | Not Applicable | OPS07-BP01: docs/failure-log.md: dated entries with run id, root cause, fix layer, re-run evidence and cost (mandated by testing-and-evals steering) [Docs] |
| SEC01 | Securely operate your workload (Security) | Partially Implemented | Low | SEC01-BP03: Advisory security hooks (.kiro/hooks/security-review.json, security-scan-advisor.json) and CVE `because()` notes; no feed [Code/IaC] (+1 Cannot Determine) |
| SEC02 | Identity management (Security) | Implemented | Not Applicable | SEC02-BP01: Principals and roles enumerated; harness role named in Cedar policies (policies/*.cedar); one role per function [Code/IaC] (+1 Cannot Determine) |
| SEC03 | Permissions management (Security) | Partially Implemented | Low | SEC03-BP01: Scoped per-function roles, GetItem-only fetch tool, model ARNs scoped; exceptions: `ReviewFunction` default role (`logs:*` on `*` via managed policy) and documented X-Ray/PutMetricData `*` (T:1108-1123) [Code/IaC] (+1 Cannot Determine) |
| SEC04 | Detection (Security) | Partially Implemented | Medium | SEC04-BP01: 21 of 22 log groups are explicit, retained and KMS-encrypted; `ReviewFunctionLogGroup` has no KMS key (T:217-222) contradicting security-policies.md; API Gateway has no access or execution logging (0 `AccessLogSetting`, no `LoggingLevel` T:123-126) [Code/IaC] |
| SEC05 | Protecting networks (Security) | Partially Implemented | Low | SEC05-BP03: 0 `WebACL`/WAF resources; API Gateway IAM-auth only; app-level size validation and Guardrail prompt-attack detection exist [Code/IaC] |
| SEC06 | Protecting compute (Security) | Partially Implemented | Medium | SEC06-BP01: No dependency or code vulnerability scanning: 0 matches for dependabot/renovate/trivy/owasp; no Inspector in IaC; versions pinned by hand [Code/IaC] |
| SEC07 | Data classification (Security) | Partially Implemented | Low | SEC07-BP03: Guardrail sensitive-information filters and SecretShapeDetector, but screening runs in DETECT (T:57-63) [Code/IaC] |
| SEC08 | Protecting data at rest (Security) | Partially Implemented | Low | SEC08-BP02: DynamoDB SSE with CMK (T:292-296); all log groups use the CMK except `ReviewFunctionLogGroup` (T:217-222) [Code/IaC] |
| SEC09 | Protecting data in transit (Security) | Implemented | Not Applicable | SEC09-BP01: API Gateway default execute-api endpoint with AWS-managed TLS; no certificates to manage [Code/IaC] |
| SEC10 | Incident response (Security) | Partially Implemented | Low | SEC10-BP03: No security IR playbooks (grep: 0 matches) [Docs] (+2 Cannot Determine) |
| SEC11 | Application security (Security) | Partially Implemented | Medium | SEC11-BP03: Adversarial suite, contract tests, advisory security hooks; no SAST/DAST/dependency scan in an automated pipeline [Code/IaC] (+1 Cannot Determine) |
| REL01 | Manage service quotas and constraints (Reliability) | Partially Implemented | Low | REL01-BP04: 0 alarms, so no quota/throttle monitoring [Code/IaC] (+2 Cannot Determine) |
| REL02 | Plan your network topology (Reliability) | Implemented | Not Applicable | REL02-BP01: Regional API Gateway endpoint (T:118-119), managed multi-AZ [Code/IaC] |
| REL03 | Design your workload service architecture (Reliability) | Implemented | Not Applicable | REL03-BP01: Separate API, runner, four tool Lambdas, evaluators [Code/IaC] |
| REL04 | Design interactions in a distributed system to prevent failures (Reliability) | Partially Implemented | Medium | REL04-BP04: Create is idempotent-once (`attribute_not_exists`, DynamoRepairStore.kt:~44) but state updates only check `attribute_exists` (updateMeta): a second delivery of the at-least-once Event could re-run the harness and overwrite a COMPLETED result [Code/IaC] |
| REL05 | Design interactions in a distributed system to mitigate or withstand failures (Reliability) | Partially Implemented | Low | REL05-BP01: Kill switch returns a marked feature-unavailable result (InspectionRunner.kt run order step 1); screening failure becomes a finding not a failure [Code/IaC] |
| REL06 | Monitor workload resources (Reliability) | Partially Implemented | High | REL06-BP03: 0 alarms or notifications (see OPS06-BP01) [Code/IaC] (+1 Cannot Determine) |
| REL07 | Design your workload to adapt to changes in demand (Reliability) | Partially Implemented | Low | REL07-BP04: No load-test tooling in repo (grep: 0 real matches) [Code/IaC] |
| REL08 | Implement change (Reliability) | Partially Implemented | Medium | REL08-BP05: Scripted but human-triggered; no pipeline (see OPS03-BP04) [Code/IaC] |
| REL09 | Back up data (Reliability) | Not Applicable | Not Applicable | REL09-BP01: Inspection data is ephemeral by design: TTL, PITR off (T:301-305) [Docs] |
| REL10 | Use fault isolation to protect your workload (Reliability) | Partially Implemented | Low | REL10-BP03: Per-tool functions and roles isolate faults; 0 reserved concurrency so runner, API and 13 evaluator functions share the account pool [Code/IaC] |
| REL11 | Design your workload to withstand component failures (Reliability) | Partially Implemented | Medium | REL11-BP01: Failures recorded as FAILED with a fixed reason (InspectionRunner.kt), but nothing detects a run that never reports [Code/IaC] (+1 Cannot Determine) |
| REL12 | Test reliability (Reliability) | Partially Implemented | Low | REL12-BP01: No failure-investigation playbooks (grep: 0 matches) [Docs] |
| REL13 | Plan for Disaster Recovery (DR) (Reliability) | Partially Implemented | Low | REL13-BP01: No RTO/RPO stated (grep over docs and README: 0 matches) [Docs] (+1 Cannot Determine) |
| PERF01 | Validate workload performance requirements (Performance efficiency) | Partially Implemented | Low | PERF01-BP01: Limits chosen explicitly (T:7-35) but no latency/throughput requirement; template notes the repair budget is 'chosen, not measured' (T:35) [Code/IaC] |
| PERF02 | Compute and hardware (Performance efficiency) | Partially Implemented | Low | PERF02-BP02: Only default Lambda metrics and AgentCore metrics [Code/IaC] |
| PERF03 | Data management (Performance efficiency) | Partially Implemented | Low | PERF03-BP03: Default DynamoDB metrics only [Code/IaC] |
| PERF04 | Networking and content delivery (Performance efficiency) | Implemented | Not Applicable | PERF04-BP01: Serverless endpoints, no network tuning [Code/IaC] |
| PERF05 | Monitor, test, and improve workload performance (Performance efficiency) | Partially Implemented | Low | PERF05-BP01: Run logs record tool calls and stop reason; no runtime performance monitoring [Code/IaC] |
| COST01 | Practice cloud financial management (Cost optimization) | Partially Implemented | Medium | COST01-BP01: 0 `AWS::Budgets` resources; agent loop can spend up to 20 iterations per inspection [Code/IaC] |
| COST02 | Monitor cost and usage (Cost optimization) | Partially Implemented | Medium | COST02-BP03: No proactive cost monitoring or anomaly detection in IaC [Code/IaC] |
| COST03 | Manage the lifecycle of resources (Cost optimization) | Partially Implemented | Low | COST03-BP01: SAM template is the inventory; no tags [Code/IaC] |
| COST04 | Plan for data transfer (Cost optimization) | Not Applicable | Not Applicable | COST04-BP01: Small payloads, no NAT/VPC [Code/IaC] |
| COST05 | Evaluate cost when selecting services (Cost optimization) | Partially Implemented | Low | COST05-BP01: Cost recorded per run, no per-request cost requirement [Docs] |
| COST06 | Select the correct resource type, size, and number (Cost optimization) | Partially Implemented | Low | COST06-BP01: Prices configurable in eval cost model; no pre-deploy model for production [Code/IaC] |
| COST07 | Select the best pricing model (Cost optimization) | Partially Implemented | Low | COST07-BP02: Region chosen for model availability and data location, not cost [Docs] |
| COST08 | Manage demand and supply resources (Cost optimization) | Implemented | Not Applicable | COST08-BP01: No demand data in repo [NOS] (+1 Cannot Determine) |
| COST09 | Optimize over time (Cost optimization) | Partially Implemented | Low | COST09-BP01: Evals re-run only on prompt/model/policy change (testing-and-evals steering); no scheduled workload review [Docs] |
| COST10 | Automate operations (Cost optimization) | Partially Implemented | Low | COST10-BP01: deploy.sh automates deployment; no scheduled operations automation [Code/IaC] |
| SUS01 | Measure and monitor sustainability (Sustainability) | Partially Implemented | Low | SUS01-BP01: On-demand serverless; no efficiency metrics [Code/IaC] (+1 Cannot Determine) |
| SUS02 | Optimize resource provisioning (Sustainability) | Partially Implemented | Low | SUS02-BP03: Uniform 1024 MB for all functions (T:106) [Code/IaC] |
| SUS03 | Enhance workload efficiency (Sustainability) | Implemented | Not Applicable | SUS03-BP01: SnapStart and tiered compilation reduce startup compute [Code/IaC] |
| SUS04 | Optimize data and processing (Sustainability) | Implemented | Not Applicable | SUS04-BP01: TTL, content-free logs, harness memory disabled (T:1374-1375) [Code/IaC] |

Question status rolls up its best practices: all assessable Implemented gives Implemented, all Not Implemented gives Not Implemented, otherwise Partially Implemented. Risk is the highest risk among its BPs.


## Full BP Ledger (MANDATORY)
| BP ID | Pillar | Status | Risk Level | Evidence | Recommendation |
|---|---|---|---|---|---|
| FND01-BP01 | Cloud Foundations | Cannot Determine |  | Account and organization structure is not defined in the repo; one stack `exam-spector` (samconfig.toml) [NOS] | Interview: which account(s)/OU hold this stack? |
| FND01-BP02 | Cloud Foundations | Cannot Determine |  | Account and organization structure is not defined in the repo; one stack `exam-spector` (samconfig.toml) [NOS] | Interview: which account(s)/OU hold this stack? |
| FND01-BP03 | Cloud Foundations | Cannot Determine |  | Account and organization structure is not defined in the repo; one stack `exam-spector` (samconfig.toml) [NOS] | Interview: which account(s)/OU hold this stack? |
| FND01-BP04 | Cloud Foundations | Cannot Determine |  | Account and organization structure is not defined in the repo; one stack `exam-spector` (samconfig.toml) [NOS] | Interview: which account(s)/OU hold this stack? |
| FND02-BP01 | Cloud Foundations | Cannot Determine |  | Root user and alternate contacts are account settings, not in IaC [NOS] | Verify root MFA and alternate contacts in the account |
| FND02-BP02 | Cloud Foundations | Cannot Determine |  | Human sign-in mechanism not in repo; deploy uses developer shell credentials (tech.md Deployment) [NOS] | Confirm Identity Center/MFA for the deploying human |
| FND02-BP03 | Cloud Foundations | Cannot Determine |  | No identity provider configuration in repo [NOS] | Confirm centralized IdP for human access |
| FND02-BP04 | Cloud Foundations | Cannot Determine |  | No lifecycle-based access controls in repo [NOS] | Interview |
| FND02-BP05 | Cloud Foundations | Partially Implemented | Low | Per-function roles scoped to named resources (T:315-360, T:1139-1192), asserted by IamContractTest; exception: `ReviewFunction` uses a SAM-generated role (T:177-215) that carries the managed basic-execution policy with `logs:*` on `*` [Code/IaC] | Give `ReviewFunction` an explicit scoped role like the other 21 functions |
| FND02-BP06 | Cloud Foundations | Cannot Determine |  | No SCPs/permission boundaries in repo [NOS] | Check Organizations SCPs |
| FND02-BP07 | Cloud Foundations | Cannot Determine |  | No data perimeter (VPC endpoint policies, aws:PrincipalOrgID) in repo [NOS] | Interview |
| FND02-BP08 | Cloud Foundations | Partially Implemented | Low | Machine identities are temporary (Lambda roles, SigV4 via `aws configure export-credentials`, scripts/post-deploy-test.sh); KMS rotation on (T:234); human credential rotation not observable [Code/IaC] | Confirm human credential hygiene |
| FND02-BP09 | Cloud Foundations | Cannot Determine |  | No periodic permission review process in repo [NOS] | Use IAM Access Analyzer unused-access findings |
| FND02-BP10 | Cloud Foundations | Not Applicable |  | No external workloads federate into this workload; callers use SigV4 with their own IAM principals [Docs] |  |
| FND03-BP01 | Cloud Foundations | Cannot Determine |  | No organization observability standard in repo [NOS] | Interview |
| FND03-BP02 | Cloud Foundations | Cannot Determine |  | No cross-account observability (OAM) in repo; single account [NOS] | Interview |
| FND03-BP03 | Cloud Foundations | Cannot Determine |  | No centralized event monitoring (EventBridge/Security Hub) in repo [NOS] | Interview |
| FND04-BP01 | Cloud Foundations | Not Implemented | Low | Exhaustive grep of the only IaC (template.yaml) finds 0 `Tags:` blocks and no Globals tags [Code/IaC] | Add `Tags` in `Globals`/stack-level (project, owner, environment) |
| FND04-BP02 | Cloud Foundations | Cannot Determine |  | No inventory/dependency view in repo; SAM template is the inventory [NOS] | Interview |
| FND04-BP03 | Cloud Foundations | Partially Implemented | Low | Shared patterns exist inside the repo (shared evaluator jar, steering, skills) but no shared organizational repository [Docs] | None needed at this scale |
| FND04-BP04 | Cloud Foundations | Partially Implemented | Low | AWS patches the managed `java25` runtime (T:102); library updates are manual, pinned in build.gradle.kts constraints with `because()`; 0 dependency-update tooling [Code/IaC] | Add Dependabot/Renovate |
| FND04-BP05 | Cloud Foundations | Cannot Determine |  | No quota management in repo [NOS] | Check Service Quotas for Lambda concurrency and Bedrock/AgentCore |
| FND04-BP06 | Cloud Foundations | Not Applicable |  | Inspection data is deliberately ephemeral: TTL, no PITR/backups by design (T:301-305, security-policies.md) [Docs] |  |
| FND04-BP07 | Cloud Foundations | Not Applicable |  | Single-Region by design for standard criticality; ephemeral data [Docs] |  |
| FND04-BP08 | Cloud Foundations | Not Implemented | Low | No fault-injection or resilience tooling in repo (grep for FIS/chaos/fault injection: 0 matches) [Code/IaC] | Consider AWS FIS experiment on the runner later |
| FND05-BP01 | Cloud Foundations | Partially Implemented | Low | Proactive controls run locally: `sam validate --lint`, contract tests on IAM/policy/limits (IamContractTest etc.); no cfn-guard/CI gate [Code/IaC] | Run cfn-guard in a pipeline |
| FND05-BP02 | Cloud Foundations | Cannot Determine |  | Emergency access mechanism not in repo [NOS] | Interview |
| FND05-BP03 | Cloud Foundations | Cannot Determine |  | CloudTrail not in this IaC (account level) [NOS] | Verify a multi-Region trail exists |
| FND05-BP04 | Cloud Foundations | Partially Implemented | Low | Standard log destinations: explicit log group per function with retention and CMK (T:308-313 etc.); API Gateway access logs absent [Code/IaC] | Add API access log group |
| FND05-BP05 | Cloud Foundations | Cannot Determine |  | No AWS Config inventory in repo (0 `AWS::Config`) [NOS] | Interview |
| FND05-BP06 | Cloud Foundations | Cannot Determine |  | No automated remediation in repo [NOS] | Interview |
| FND05-BP07 | Cloud Foundations | Cannot Determine |  | GuardDuty not in repo; Bedrock Guardrail prompt-attack screening exists in DETECT mode (T:57-63, T:1208-1247) but is application-level [Code/IaC] | Verify GuardDuty is enabled |
| FND05-BP08 | Cloud Foundations | Partially Implemented | Medium | No vulnerability scanning of dependencies or Lambda code (0 matches for dependabot/renovate/trivy/owasp; no Inspector in IaC) [Code/IaC] | Enable Inspector Lambda code scanning and dependency PRs |
| FND05-BP09 | Cloud Foundations | Cannot Determine |  | No security investigation tooling in repo [NOS] | Interview |
| FND05-BP10 | Cloud Foundations | Cannot Determine |  | No forensic capability in repo [NOS] | Interview |
| FND05-BP11 | Cloud Foundations | Implemented |  | CMK with rotation (T:230-273); DynamoDB and log groups use it; policy conditions `kms:ViaService`/`kms:CallerAccount` [Code/IaC] |  |
| FND06-BP01 | Cloud Foundations | Cannot Determine |  | Cost and usage report configuration is account level, not in this IaC [NOS] | Verify CUR/Cost Explorer are enabled |
| FND06-BP02 | Cloud Foundations | Partially Implemented | Low | Attribution is not standardized: 0 tags in the IaC (see COST02-BP01) [Code/IaC] | Stack-level tags |
| FND06-BP03 | Cloud Foundations | Cannot Determine |  | Billing and cost management tooling is account level; no budget in this IaC (see COST01-BP01) [NOS] | Verify account-level budgets |
| FND06-BP04 | Cloud Foundations | Not Applicable |  | No third-party licensing; Apache 2.0 and open-source dependencies [Docs] |  |
| FND06-BP05 | Cloud Foundations | Cannot Determine |  | No organizational optimization metrics in repo [NOS] |  |
| FND06-BP06 | Cloud Foundations | Not Applicable |  | On-demand serverless at demo scale; commitment discounts are not material [Docs] |  |
| FND07-BP01 | Cloud Foundations | Not Applicable |  | No VPC or hybrid connectivity; public AWS service endpoints with IAM [Code/IaC] |  |
| FND07-BP02 | Cloud Foundations | Not Applicable |  | No centralized network protection needed without a VPC (see SEC05-BP03 for WAF) [Code/IaC] |  |
| FND07-BP03 | Cloud Foundations | Not Applicable |  | No custom DNS; default execute-api endpoint [Code/IaC] |  |
| OPS01-BP01 | Operational excellence | Partially Implemented | Medium | Content-free structured logs on every handler (InspectionRunner.kt logs ids/status/counts); 0 custom metrics: no EMF/PutMetricData in production code [Code/IaC] | Emit EMF metrics: inspections by status/verdict, run duration, stop reason |
| OPS01-BP02 | Operational excellence | Not Applicable |  | No end-user UI; callers are API clients [Docs] |  |
| OPS01-BP03 | Operational excellence | Partially Implemented | Low | AgentCore Harness/Gateway emit traces (X-Ray grants T:1108-1114, metrics grant T:1115-1123) used by the eval span collector; Lambda calls to Bedrock/DynamoDB not instrumented [Code/IaC] | Enable Lambda active tracing |
| OPS01-BP04 | Operational excellence | Partially Implemented | Medium | Harness traces exist (T:1108); 0 `Tracing:`/`TracingEnabled` on any Lambda or the API stage (T:101-127) [Code/IaC] | Add `Tracing: Active` in Globals and `TracingEnabled: true` on the API |
| OPS02-BP01 | Operational excellence | Partially Implemented | Low | Quality KPIs are defined offline as six eval pillars (docs/testing.md) but no runtime KPI is emitted [Docs] | Publish verdict mix and failure rate |
| OPS02-BP02 | Operational excellence | Not Implemented | Medium | 0 `AWS::CloudWatch::Dashboard` in the only IaC [Code/IaC] | Add an operational dashboard |
| OPS02-BP03 | Operational excellence | Partially Implemented | Low | Metric analysis happens offline in eval reports (docs/evaluations.md); none for production [Docs] |  |
| OPS02-BP04 | Operational excellence | Partially Implemented | Low | Logs Insights is used by the eval span collector (CloudWatchSpanCollector.kt); no saved operational queries [Code/IaC] |  |
| OPS02-BP05 | Operational excellence | Partially Implemented | Low | Traces are analysed by evaluators over `aws/spans` (docs/testing.md); no routine review [Docs] |  |
| OPS02-BP06 | Operational excellence | Cannot Determine |  | No AI assistant for observability in repo [NOS] |  |
| OPS03-BP01 | Operational excellence | Partially Implemented | Medium | Scripted build+deploy (deploy.sh, samconfig.toml) but no pipeline: no `.github/`, tech.md says none in Stage 1 [Code/IaC] | GitHub Actions with OIDC (tech.md Stage 2) |
| OPS03-BP02 | Operational excellence | Implemented |  | 234 test files: unit, property (jqwik), architecture and configuration-contract tests; Kover 80% gate (build.gradle.kts); `testLocal` task; `sam validate --lint` rule [Code/IaC] |  |
| OPS03-BP03 | Operational excellence | Partially Implemented | Low | Kover coverage, architecture tests, kotlin-conventions skill; no linter/static analysis configured; 512 build outputs (`bin/`) are tracked in git [Code/IaC] | Untrack `bin/`, add detekt/ktlint |
| OPS03-BP04 | Operational excellence | Partially Implemented | Medium | deploy.sh automates build and deploy but is human-triggered with `confirm_changeset = true` (samconfig.toml) [Code/IaC] | Pipeline with approval step |
| OPS03-BP05 | Operational excellence | Partially Implemented | Low | Managed runtime patched by AWS; dependency updates manual [Code/IaC] | Dependabot/Renovate |
| OPS04-BP01 | Operational excellence | Not Implemented | Medium | All 22 functions use `AutoPublishAlias: live` but 0 `DeploymentPreference`: alias shifts all-at-once, including the tool Lambdas behind the Gateway [Code/IaC] | Add `DeploymentPreference: Canary10Percent5Minutes` with alarms |
| OPS04-BP02 | Operational excellence | Partially Implemented | Medium | Pre-deploy tests and a manual post-deploy smoke test (scripts/post-deploy-test.sh); no automated rollback because there are no alarms [Code/IaC] | Alarm-driven rollback |
| OPS04-BP03 | Operational excellence | Partially Implemented | Low | Model ids are server-owned parameters (T:20-35), harness endpoint pins `TargetVersion` (T:1412-1418); new model versions go through evals (P6) [Code/IaC] |  |
| OPS05-BP01 | Operational excellence | Not Implemented | Low | No runbook in code, config or docs (grep: 0 matches); docs/failure-log.md is a post-mortem record, not a runbook [Docs] | Write a runbook: stuck inspection, kill switch, rollback |
| OPS05-BP02 | Operational excellence | Not Implemented | Low | No incident playbook (grep: 0 matches) [Docs] | Playbooks for FAILED spikes and policy denials |
| OPS05-BP03 | Operational excellence | Cannot Determine |  | Support plan is an account setting [NOS] |  |
| OPS05-BP04 | Operational excellence | Partially Implemented | Low | Kill switches (T:46-56), explicit execution limits (T:7-28) and smoke test exist; no readiness checklist [Code/IaC] |  |
| OPS06-BP01 | Operational excellence | Not Implemented | High | 0 `AWS::CloudWatch::Alarm` and 0 `AWS::SNS` in the only IaC. FAILED inspections, runner errors, throttles, 5xx, Bedrock errors and policy denials raise no alert; docs/failure-log.md shows agent failures are routine [Code/IaC] | Alarms on runner/API errors and FAILED inspections, SNS topic with CMK |
| OPS06-BP02 | Operational excellence | Not Implemented | Medium | No `OnFailure`/DLQ on the runner (T:1467-1468 sets only `MaximumRetryAttempts: 0`); the kill switch is manual [Code/IaC] | Failure destination that marks the inspection FAILED |
| OPS06-BP03 | Operational excellence | Cannot Determine |  | No escalation paths in repo [NOS] |  |
| OPS07-BP01 | Operational excellence | Implemented |  | docs/failure-log.md: dated entries with run id, root cause, fix layer, re-run evidence and cost (mandated by testing-and-evals steering) [Docs] |  |
| OPS07-BP02 | Operational excellence | Implemented |  | Each failure becomes a path test, contract test or eval scenario (failure-log.md, docs/testing.md) [Docs] |  |
| OPS07-BP03 | Operational excellence | Implemented |  | docs/architecture.md, agent-policies.md, testing.md, evaluations.md, steering and skills; `docs/adr/` is empty [Docs] |  |
| SEC01-BP01 | Security | Cannot Determine |  | Account separation is outside the repo [NOS] |  |
| SEC01-BP02 | Security | Implemented |  | Nine rules mapped to enforcing mechanisms (docs/agent-policies.md, hackathon-requirements.md) [Docs] |  |
| SEC01-BP03 | Security | Partially Implemented | Low | Advisory security hooks (.kiro/hooks/security-review.json, security-scan-advisor.json) and CVE `because()` notes; no feed [Code/IaC] |  |
| SEC01-BP04 | Security | Implemented |  | Fully managed services: Lambda, DynamoDB, API Gateway, AgentCore; no instances [Code/IaC] |  |
| SEC01-BP05 | Security | Partially Implemented | Low | Controls declared in SAM and asserted by contract tests; no organization-level automation [Code/IaC] |  |
| SEC01-BP06 | Security | Partially Implemented | Low | Adversarial suite ADV-001..007 and the nine rules act as a threat catalogue; no formal threat-model document found [Docs] | Run a threat model review with the AWS Security Agent power |
| SEC01-BP07 | Security | Implemented |  | Adopts new services: AgentCore Policy in ENFORCE (T:659-675), Guardrails (T:1208), AgentCore Evaluations (T:1495+) [Code/IaC] |  |
| SEC02-BP01 | Security | Implemented |  | Principals and roles enumerated; harness role named in Cedar policies (policies/*.cedar); one role per function [Code/IaC] |  |
| SEC02-BP02 | Security | Implemented |  | Lambda execution roles, SigV4 on the API (T:121), no access keys in repo [Code/IaC] |  |
| SEC02-BP03 | Security | Implemented |  | No secrets are needed by the stack; SecretShapeDetector and a secret scan script (transparent-demo skill) guard output [Code/IaC] |  |
| SEC02-BP04 | Security | Cannot Determine |  | Human identity provider not in repo [NOS] |  |
| SEC02-BP05 | Security | Implemented |  | No long-lived machine credentials; KMS rotation enabled (T:234) [Code/IaC] |  |
| SEC03-BP01 | Security | Partially Implemented | Low | Scoped per-function roles, GetItem-only fetch tool, model ARNs scoped; exceptions: `ReviewFunction` default role (`logs:*` on `*` via managed policy) and documented X-Ray/PutMetricData `*` (T:1108-1123) [Code/IaC] | Explicit role for ReviewFunction |
| SEC03-BP02 | Security | Cannot Determine |  | No central permission management in repo [NOS] |  |
| SEC03-BP03 | Security | Partially Implemented | Low | No public resource policies; KMS DynamoDB statement uses `Principal: AWS "*"` fenced by `kms:ViaService` + `kms:CallerAccount` (T:262-273); no Access Analyzer in IaC [Code/IaC] | Enable IAM Access Analyzer |
| SEC03-BP04 | Security | Not Applicable |  | No resource sharing within an organization [Docs] |  |
| SEC03-BP05 | Security | Not Applicable |  | No third-party resource sharing [Docs] |  |
| SEC04-BP01 | Security | Partially Implemented | Medium | 21 of 22 log groups are explicit, retained and KMS-encrypted; `ReviewFunctionLogGroup` has no KMS key (T:217-222) contradicting security-policies.md; API Gateway has no access or execution logging (0 `AccessLogSetting`, no `LoggingLevel` T:123-126) [Code/IaC] | Add KMS to the log group; add API access logs |
| SEC04-BP02 | Security | Not Implemented | Medium | No alarms on denied tool calls, guardrail findings, 4xx/5xx or auth failures (0 alarms) [Code/IaC] | Metric filters + alarms on policy denial and finding counts |
| SEC05-BP01 | Security | Not Applicable |  | Serverless, no VPC by design; isolation is IAM and resource policies [Code/IaC] |  |
| SEC05-BP02 | Security | Implemented |  | `AWS_IAM` authorizer (T:121); tool Lambdas invokable only by the Gateway with SourceArn conditions (T:379-388); Cedar policy default-deny, forbid-wins [Code/IaC] |  |
| SEC05-BP03 | Security | Not Implemented | Low | 0 `WebACL`/WAF resources; API Gateway IAM-auth only; app-level size validation and Guardrail prompt-attack detection exist [Code/IaC] | Optional WAF rate rule if the API is ever exposed beyond IAM callers |
| SEC05-BP04 | Security | Not Applicable |  | No VPC/network protections to automate [Code/IaC] |  |
| SEC06-BP01 | Security | Not Implemented | Medium | No dependency or code vulnerability scanning: 0 matches for dependabot/renovate/trivy/owasp; no Inspector in IaC; versions pinned by hand [Code/IaC] | Dependabot plus Inspector Lambda standard scanning |
| SEC06-BP02 | Security | Not Applicable |  | Managed Lambda runtime, no images or AMIs [Code/IaC] |  |
| SEC06-BP03 | Security | Implemented |  | No SSH/shell: Lambda only; the agent has no shell, file or web tools (AllowedTools, T:1366-1372) [Code/IaC] |  |
| SEC06-BP04 | Security | Partially Implemented | Low | Gradle wrapper pinned; no Lambda code signing (0 `CodeSigningConfig`) or dependency checksum verification [Code/IaC] | Gradle dependency verification |
| SEC06-BP05 | Security | Partially Implemented | Low | Runtime patched by AWS; no automated compute protection beyond that [Code/IaC] |  |
| SEC07-BP01 | Security | Implemented |  | security-policies.md Data Handling: submitted content is caller data, content-free logging, TTL [Docs] |  |
| SEC07-BP02 | Security | Implemented |  | CMK for table and logs; spans log groups KMS-encrypted with short retention (architecture.md) [Docs] |  |
| SEC07-BP03 | Security | Partially Implemented | Low | Guardrail sensitive-information filters and SecretShapeDetector, but screening runs in DETECT (T:57-63) [Code/IaC] | Promote to ENFORCE after calibration (already planned) |
| SEC07-BP04 | Security | Implemented |  | `expiresAt` TTL on every item (T:301-303), retention 24h max 168h (T:70-77), log retention parameter [Code/IaC] |  |
| SEC08-BP01 | Security | Implemented |  | CMK with rotation and scoped key policy (T:230-273); roles use `kms:ViaService` [Code/IaC] |  |
| SEC08-BP02 | Security | Partially Implemented | Low | DynamoDB SSE with CMK (T:292-296); all log groups use the CMK except `ReviewFunctionLogGroup` (T:217-222) [Code/IaC] | Add `KmsKeyId` to that log group |
| SEC08-BP03 | Security | Implemented |  | Encryption is declarative in SAM; no manual path [Code/IaC] |  |
| SEC08-BP04 | Security | Implemented |  | Tool roles hold `GetItem` only; key use fenced by `ViaService` (T:340-348); no Query/Scan [Code/IaC] |  |
| SEC09-BP01 | Security | Implemented |  | API Gateway default execute-api endpoint with AWS-managed TLS; no certificates to manage [Code/IaC] |  |
| SEC09-BP02 | Security | Implemented |  | execute-api is HTTPS only; SDK calls use TLS [Code/IaC] |  |
| SEC09-BP03 | Security | Implemented |  | SigV4 callers; Gateway `AuthorizerType: AWS_IAM` (T:673); confused-deputy conditions on roles [Code/IaC] |  |
| SEC10-BP01 | Security | Cannot Determine |  | Incident contacts not in repo [NOS] |  |
| SEC10-BP02 | Security | Cannot Determine |  | No incident management plan in repo [NOS] |  |
| SEC10-BP03 | Security | Not Implemented | Low | No security IR playbooks (grep: 0 matches) [Docs] | Playbook: guardrail finding, policy denial burst |
| SEC10-BP04 | Security | Partially Implemented | Low | Adversarial scenarios simulate attacks on the live stack (docs/evaluations.md); no IR drill [Docs] |  |
| SEC10-BP05 | Security | Implemented |  | failure-log.md enforces learn-from-failure with fix layers [Docs] |  |
| SEC11-BP01 | Security | Cannot Determine |  | Training/ownership not observable [NOS] |  |
| SEC11-BP02 | Security | Implemented |  | kotlin-conventions skill, input validators with size bounds, content-free logging tests [Code/IaC] |  |
| SEC11-BP03 | Security | Partially Implemented | Medium | Adversarial suite, contract tests, advisory security hooks; no SAST/DAST/dependency scan in an automated pipeline [Code/IaC] | Pipeline stage with scans |
| SEC11-BP04 | Security | Partially Implemented | Low | Adversarial eval suite is a form of testing; no independent penetration test [Docs] |  |
| SEC11-BP05 | Security | Partially Implemented | Low | PR merges exist in git history and a reviewer agent is defined (.kiro/agents/security-architecture-reviewer.json); single-owner repo [Code/IaC] |  |
| SEC11-BP06 | Security | Not Implemented | Low | build.gradle.kts resolves directly from `mavenCentral()`; no private package repository [Code/IaC] | CodeArtifact if multi-team |
| SEC11-BP07 | Security | Implemented |  | Deployment scripted via SAM CLI (deploy.sh), no console changes [Code/IaC] |  |
| SEC11-BP08 | Security | Not Applicable |  | No pipeline exists to assess (see OPS03-BP01) [Code/IaC] |  |
| REL01-BP01 | Reliability | Cannot Determine |  | No quota inventory in repo [NOS] |  |
| REL01-BP02 | Reliability | Not Applicable |  | Single account and Region [Docs] |  |
| REL01-BP03 | Reliability | Implemented |  | The 29 s API Gateway limit is designed around with `202` + status endpoint (T:1424-1428, security-policies Correction B) [Code/IaC] |  |
| REL01-BP04 | Reliability | Not Implemented | Low | 0 alarms, so no quota/throttle monitoring [Code/IaC] | Alarm on Lambda Throttles and API 429 |
| REL01-BP05 | Reliability | Not Applicable |  | No quota automation required at this scale [Docs] |  |
| REL01-BP06 | Reliability | Cannot Determine |  | No quota headroom data [NOS] |  |
| REL02-BP01 | Reliability | Implemented |  | Regional API Gateway endpoint (T:118-119), managed multi-AZ [Code/IaC] |  |
| REL02-BP02 | Reliability | Not Applicable |  | No private network connectivity [Code/IaC] |  |
| REL03-BP01 | Reliability | Implemented |  | Separate API, runner, four tool Lambdas, evaluators [Code/IaC] |  |
| REL03-BP02 | Reliability | Implemented |  | Modules by capability: domain, application, tools, store, orchestrator, eval [Docs] |  |
| REL03-BP03 | Reliability | Implemented |  | OpenAPI contract (docs/api/openapi.yaml) and tool schemas asserted by ToolWireContractTest [Code/IaC] |  |
| REL04-BP01 | Reliability | Implemented |  | Async Event invocation and eventual status polling documented (architecture.md) [Docs] |  |
| REL04-BP02 | Reliability | Implemented |  | API -> async runner -> Gateway tools; each decoupled [Code/IaC] |  |
| REL04-BP03 | Reliability | Not Applicable |  | Constant-work pattern is not relevant to this request/response workload [Docs] |  |
| REL04-BP04 | Reliability | Partially Implemented | Medium | Create is idempotent-once (`attribute_not_exists`, DynamoRepairStore.kt:~44) but state updates only check `attribute_exists` (updateMeta): a second delivery of the at-least-once Event could re-run the harness and overwrite a COMPLETED result [Code/IaC] | Conditional writes that only allow ACCEPTED->RUNNING->terminal |
| REL05-BP01 | Reliability | Partially Implemented | Low | Kill switch returns a marked feature-unavailable result (InspectionRunner.kt run order step 1); screening failure becomes a finding not a failure [Code/IaC] |  |
| REL05-BP02 | Reliability | Implemented |  | API throttling 10 rps / burst 20 on `/*` (T:78-91, T:123-127), async `202` [Code/IaC] |  |
| REL05-BP03 | Reliability | Implemented |  | Review retries bounded (REVIEW_MAX_RETRIES default 1, Environment.kt:39); Lambda async retries 0 (T:1467-1468); `RepairBudget` [Code/IaC] |  |
| REL05-BP04 | Reliability | Partially Implemented | Low | `EventInvokeConfig` sets only retries; `MaximumEventAgeInSeconds` stays at the 6 h default, so a throttled event could run long after the caller gave up (T:1467-1468) [Code/IaC] | Set `MaximumEventAgeInSeconds` to about 600 |
| REL05-BP05 | Reliability | Partially Implemented | Low | Lambda timeouts are explicit (T:107, T:1429, T:1462) and harness timeout 240 s (T:19-23); AWS SDK clients use default timeouts (no config in adapters) [Code/IaC] |  |
| REL05-BP06 | Reliability | Implemented |  | Stateless Lambdas; state in DynamoDB [Code/IaC] |  |
| REL05-BP07 | Reliability | Implemented |  | Kill switches `AI_REVIEW_ENABLED`, `EXPENSIVE_MODEL_ENABLED` (T:46-56) and `ScreeningMode` [Code/IaC] |  |
| REL06-BP01 | Reliability | Partially Implemented | Medium | Logs on every function and AgentCore metrics/traces; no Lambda/API/DynamoDB health monitoring configured [Code/IaC] | See finding F-01 |
| REL06-BP02 | Reliability | Not Implemented | Medium | No custom metrics in production code (grep for EMF/PutMetricData finds only eval/test code) [Code/IaC] | Emit EMF metrics |
| REL06-BP03 | Reliability | Not Implemented | High | 0 alarms or notifications (see OPS06-BP01) [Code/IaC] | See finding F-01 |
| REL06-BP04 | Reliability | Not Implemented | Medium | No automated alarm responses (0 alarms) [Code/IaC] |  |
| REL06-BP05 | Reliability | Partially Implemented | Low | Logs are structured and queryable; no routine analysis [Code/IaC] |  |
| REL06-BP06 | Reliability | Cannot Determine |  | No periodic monitoring review in repo [NOS] |  |
| REL06-BP07 | Reliability | Partially Implemented | Medium | Harness traces only; Lambdas and API not traced (see OPS01-BP04) [Code/IaC] | Enable active tracing |
| REL07-BP01 | Reliability | Implemented |  | Lambda, API Gateway and DynamoDB on-demand scale automatically (T:286) [Code/IaC] |  |
| REL07-BP02 | Reliability | Implemented |  | Managed services replace impaired capacity [Code/IaC] |  |
| REL07-BP03 | Reliability | Implemented |  | On-demand scaling [Code/IaC] |  |
| REL07-BP04 | Reliability | Not Implemented | Low | No load-test tooling in repo (grep: 0 real matches) [Code/IaC] | Small k6/Artillery run before sharing widely |
| REL08-BP01 | Reliability | Partially Implemented | Low | Deployment documented in tech.md and scripted in deploy.sh; no formal runbook [Docs] |  |
| REL08-BP02 | Reliability | Partially Implemented | Low | Manual smoke test and on-demand remote evals; not wired into deployment [Code/IaC] |  |
| REL08-BP03 | Reliability | Not Implemented | Low | No fault-injection or resilience test in deployment (0 matches) [Code/IaC] |  |
| REL08-BP04 | Reliability | Implemented |  | Versioned Lambdas with `AutoPublishAlias`, SAM redeploy [Code/IaC] |  |
| REL08-BP05 | Reliability | Partially Implemented | Medium | Scripted but human-triggered; no pipeline (see OPS03-BP04) [Code/IaC] |  |
| REL09-BP01 | Reliability | Not Applicable |  | Inspection data is ephemeral by design: TTL, PITR off (T:301-305) [Docs] |  |
| REL09-BP02 | Reliability | Not Applicable |  | No backups by design [Docs] |  |
| REL09-BP03 | Reliability | Not Applicable |  | No backups by design [Docs] |  |
| REL09-BP04 | Reliability | Not Applicable |  | No backups by design [Docs] |  |
| REL09-BP05 | Reliability | Not Applicable |  | No backups by design [Docs] |  |
| REL10-BP01 | Reliability | Implemented |  | Lambda, DynamoDB, API Gateway are multi-AZ; single Region accepted for standard criticality [Code/IaC] |  |
| REL10-BP02 | Reliability | Not Applicable |  | No single-location components [Code/IaC] |  |
| REL10-BP03 | Reliability | Partially Implemented | Low | Per-tool functions and roles isolate faults; 0 reserved concurrency so runner, API and 13 evaluator functions share the account pool [Code/IaC] | Reserved concurrency for the runner |
| REL11-BP01 | Reliability | Partially Implemented | Medium | Failures recorded as FAILED with a fixed reason (InspectionRunner.kt), but nothing detects a run that never reports [Code/IaC] | See finding F-02 |
| REL11-BP02 | Reliability | Implemented |  | `eu.` cross-Region inference profile routes model calls across EU Regions (T:20-35) [Code/IaC] |  |
| REL11-BP03 | Reliability | Partially Implemented | Medium | Bounded retries and FAILED recording exist, but a runner that dies before recording leaves the inspection ACCEPTED/RUNNING until TTL: no `OnFailure` destination (0), and `GET` has no staleness rule (it does not read `createdAt`, InspectionApiHandler.kt `read`/DynamoRepairStore.kt `snapshot`) [Code/IaC] | See finding F-02 |
| REL11-BP04 | Reliability | Not Applicable |  | No control-plane-dependent recovery path [Code/IaC] |  |
| REL11-BP05 | Reliability | Not Applicable |  | Not a capacity-constrained or multi-AZ-managed workload [Code/IaC] |  |
| REL11-BP06 | Reliability | Not Implemented | Medium | No notifications when availability is impacted (0 alarms/SNS) [Code/IaC] | See finding F-01 |
| REL11-BP07 | Reliability | Cannot Determine |  | No stated availability target or SLO [NOS] | Define a target with the owner |
| REL12-BP01 | Reliability | Not Implemented | Low | No failure-investigation playbooks (grep: 0 matches) [Docs] |  |
| REL12-BP02 | Reliability | Implemented |  | failure-log.md [Docs] |  |
| REL12-BP03 | Reliability | Not Implemented | Low | No scalability/performance test (see REL07-BP04) [Code/IaC] |  |
| REL12-BP04 | Reliability | Not Implemented | Low | No chaos engineering (0 matches) [Code/IaC] |  |
| REL12-BP05 | Reliability | Partially Implemented | Low | Adversarial runs against the live stack resemble game days but are not scheduled [Docs] |  |
| REL13-BP01 | Reliability | Not Implemented | Low | No RTO/RPO stated (grep over docs and README: 0 matches) [Docs] | State RTO/RPO; likely hours/24 h for a suggest-only tool |
| REL13-BP02 | Reliability | Partially Implemented | Low | Redeploy from SAM (deploy.sh) is the de-facto strategy but is not declared [Code/IaC] |  |
| REL13-BP03 | Reliability | Cannot Determine |  | Depends on the RTO/RPO decision [NOS] |  |
| REL13-BP04 | Reliability | Not Applicable |  | No DR site [Docs] |  |
| REL13-BP05 | Reliability | Not Applicable |  | No DR automation needed for ephemeral data [Docs] |  |
| PERF01-BP01 | Performance efficiency | Partially Implemented | Low | Limits chosen explicitly (T:7-35) but no latency/throughput requirement; template notes the repair budget is 'chosen, not measured' (T:35) [Code/IaC] |  |
| PERF01-BP02 | Performance efficiency | Implemented |  | Trade-offs recorded: model choice, `TieredStopAtLevel=1`, token budgets (docs/testing.md, template comments) [Docs] |  |
| PERF01-BP03 | Performance efficiency | Partially Implemented | Low | Efficiency KPIs live in eval pillar P4 (offline); none at runtime [Docs] |  |
| PERF01-BP04 | Performance efficiency | Not Implemented | Low | No latency or degradation alarms (0 alarms) [Code/IaC] |  |
| PERF02-BP01 | Performance efficiency | Implemented |  | Lambda arm64 java25 with SnapStart (T:101-110, T:184-186); AgentCore Harness [Code/IaC] |  |
| PERF02-BP02 | Performance efficiency | Partially Implemented | Low | Only default Lambda metrics and AgentCore metrics [Code/IaC] |  |
| PERF02-BP03 | Performance efficiency | Partially Implemented | Low | `MemorySize: 1024` for every function including 13 evaluators (T:106), not measured [Code/IaC] | Power Tuning on runner and review |
| PERF02-BP04 | Performance efficiency | Implemented |  | Automatic scaling [Code/IaC] |  |
| PERF02-BP05 | Performance efficiency | Not Applicable |  | No accelerator workload [Code/IaC] |  |
| PERF03-BP01 | Performance efficiency | Implemented |  | DynamoDB for key lookups by inspection id [Code/IaC] |  |
| PERF03-BP02 | Performance efficiency | Implemented |  | On-demand, TTL, single table [Code/IaC] |  |
| PERF03-BP03 | Performance efficiency | Partially Implemented | Low | Default DynamoDB metrics only [Code/IaC] |  |
| PERF03-BP04 | Performance efficiency | Implemented |  | Access limited to GetItem/PutItem/UpdateItem/BatchWriteItem by IAM; no Scan/Query [Code/IaC] |  |
| PERF03-BP05 | Performance efficiency | Not Applicable |  | Single-key reads; caching would add no value [Docs] |  |
| PERF04-BP01 | Performance efficiency | Not Applicable |  | Serverless endpoints, no network tuning [Code/IaC] |  |
| PERF04-BP02 | Performance efficiency | Not Applicable |  | Not applicable to this architecture [Code/IaC] |  |
| PERF04-BP03 | Performance efficiency | Not Applicable |  | No hybrid connectivity [Code/IaC] |  |
| PERF04-BP04 | Performance efficiency | Not Applicable |  | API Gateway is managed [Code/IaC] |  |
| PERF04-BP05 | Performance efficiency | Not Applicable |  | Not applicable [Code/IaC] |  |
| PERF04-BP06 | Performance efficiency | Implemented |  | eu-west-1 with `eu.` inference profile, documented availability check (architecture.md §4) [Docs] |  |
| PERF04-BP07 | Performance efficiency | Not Applicable |  | Not applicable [Code/IaC] |  |
| PERF05-BP01 | Performance efficiency | Partially Implemented | Low | Run logs record tool calls and stop reason; no runtime performance monitoring [Code/IaC] |  |
| PERF05-BP02 | Performance efficiency | Implemented |  | Eval pillar P4 efficiency and P6 model comparison (MT-001A/B) [Docs] |  |
| PERF05-BP03 | Performance efficiency | Not Implemented | Low | No automated performance remediation (0 alarms) [Code/IaC] |  |
| PERF05-BP04 | Performance efficiency | Implemented |  | Kotlin 2.3.20, java25, AWS SDK 1.9.38, harness endpoint tracks current version (T:1412-1418) [Code/IaC] |  |
| PERF05-BP05 | Performance efficiency | Partially Implemented | Low | Evals are re-run on prompt/model changes, not at a fixed interval [Docs] |  |
| COST01-BP01 | Cost optimization | Not Implemented | Medium | 0 `AWS::Budgets` resources; agent loop can spend up to 20 iterations per inspection [Code/IaC] | Budget with alert on Bedrock/AgentCore |
| COST01-BP02 | Cost optimization | Partially Implemented | Low | Per-run cost recorded in docs with measured/estimated labels; no target [Docs] |  |
| COST01-BP03 | Cost optimization | Not Applicable |  | Single project, no portfolio lifecycle [Docs] |  |
| COST01-BP04 | Cost optimization | Implemented |  | Adopts current AgentCore resources; tech.md mandates reading current docs [Docs] |  |
| COST02-BP01 | Cost optimization | Not Implemented | Low | 0 `Tags:` in IaC (exhaustive) [Code/IaC] | Stack-level tags |
| COST02-BP02 | Cost optimization | Partially Implemented | Low | EvalCost.kt splits agent and judge cost offline; no runtime per-inspection cost [Code/IaC] |  |
| COST02-BP03 | Cost optimization | Not Implemented | Medium | No proactive cost monitoring or anomaly detection in IaC [Code/IaC] | Cost Anomaly Detection + budget |
| COST03-BP01 | Cost optimization | Partially Implemented | Low | SAM template is the inventory; no tags [Code/IaC] |  |
| COST03-BP02 | Cost optimization | Implemented |  | TTL, log retention, IaC deletion [Code/IaC] |  |
| COST03-BP03 | Cost optimization | Implemented |  | TTL <= 168 h (T:70-77), log retention parameter (T:66-69) [Code/IaC] |  |
| COST04-BP01 | Cost optimization | Not Applicable |  | Small payloads, no NAT/VPC [Code/IaC] |  |
| COST04-BP02 | Cost optimization | Not Applicable |  | Not material [Code/IaC] |  |
| COST04-BP03 | Cost optimization | Not Applicable |  | Not material [Code/IaC] |  |
| COST05-BP01 | Cost optimization | Partially Implemented | Low | Cost recorded per run, no per-request cost requirement [Docs] |  |
| COST05-BP02 | Cost optimization | Implemented |  | docs/evaluations.md breaks cost down by phase [Docs] |  |
| COST05-BP03 | Cost optimization | Partially Implemented | Low | No TCO; pay-per-use positioning (product.md) [Docs] |  |
| COST05-BP04 | Cost optimization | Implemented |  | Apache 2.0, no Marketplace models (tech.md rule) [Docs] |  |
| COST05-BP05 | Cost optimization | Implemented |  | Model selection recorded, `ExpensiveModelEnabled` gate (T:50-56) [Code/IaC] |  |
| COST05-BP06 | Cost optimization | Partially Implemented | Low | Cost reviewed when evals run; not continuous [Docs] |  |
| COST06-BP01 | Cost optimization | Partially Implemented | Low | Prices configurable in eval cost model; no pre-deploy model for production [Code/IaC] |  |
| COST06-BP02 | Cost optimization | Partially Implemented | Low | Token limits chosen with evidence; Lambda memory not measured (T:106) [Code/IaC] |  |
| COST06-BP03 | Cost optimization | Not Applicable |  | Not applicable to Lambda memory at this scale [Code/IaC] |  |
| COST06-BP04 | Cost optimization | Implemented |  | One shared evaluator jar, one KMS key, one table [Code/IaC] |  |
| COST07-BP01 | Cost optimization | Implemented |  | `PAY_PER_REQUEST` (T:286) and Lambda on-demand fit spiky, low volume [Code/IaC] |  |
| COST07-BP02 | Cost optimization | Partially Implemented | Low | Region chosen for model availability and data location, not cost [Docs] |  |
| COST07-BP03 | Cost optimization | Not Applicable |  | No third-party agreements [Docs] |  |
| COST08-BP01 | Cost optimization | Cannot Determine |  | No demand data in repo [NOS] |  |
| COST08-BP02 | Cost optimization | Implemented |  | API throttling (T:78-91), async queue, harness limits [Code/IaC] |  |
| COST08-BP03 | Cost optimization | Implemented |  | Everything provisioned on demand [Code/IaC] |  |
| COST09-BP01 | Cost optimization | Partially Implemented | Low | Evals re-run only on prompt/model/policy change (testing-and-evals steering); no scheduled workload review [Docs] |  |
| COST09-BP02 | Cost optimization | Partially Implemented | Low | Continuous cost notes in failure-log; no routine optimization [Docs] |  |
| COST10-BP01 | Cost optimization | Partially Implemented | Low | deploy.sh automates deployment; no scheduled operations automation [Code/IaC] |  |
| COST10-BP02 | Cost optimization | Implemented |  | Built with Kiro skills, hooks and specs; product itself is AI-assisted [Docs] |  |
| SUS01-BP01 | Sustainability | Partially Implemented | Low | On-demand serverless; no efficiency metrics [Code/IaC] |  |
| SUS01-BP02 | Sustainability | Not Implemented | Low | 0 dashboards, so no usage/impact view [Code/IaC] |  |
| SUS01-BP03 | Sustainability | Cannot Determine |  | Region chosen for data and model availability; sustainability criteria not stated [NOS] |  |
| SUS02-BP01 | Sustainability | Implemented |  | Fully elastic services [Code/IaC] |  |
| SUS02-BP02 | Sustainability | Implemented |  | No persistent dev environments; evals run on demand and gated [Docs] |  |
| SUS02-BP03 | Sustainability | Partially Implemented | Low | Uniform 1024 MB for all functions (T:106) [Code/IaC] |  |
| SUS02-BP04 | Sustainability | Not Applicable |  | No steady baseload [Docs] |  |
| SUS03-BP01 | Sustainability | Implemented |  | SnapStart and tiered compilation reduce startup compute [Code/IaC] |  |
| SUS03-BP02 | Sustainability | Implemented |  | Async runner and throttling smooth peaks [Code/IaC] |  |
| SUS03-BP03 | Sustainability | Implemented |  | Deterministic Kotlin checks run before any model call (structural validation first) [Docs] |  |
| SUS03-BP04 | Sustainability | Implemented |  | arm64 Graviton (T:103-104) [Code/IaC] |  |
| SUS04-BP01 | Sustainability | Implemented |  | TTL, content-free logs, harness memory disabled (T:1374-1375) [Code/IaC] |  |
| SUS04-BP02 | Sustainability | Not Applicable |  | Small JSON payloads [Code/IaC] |  |
| SUS04-BP03 | Sustainability | Implemented |  | Minimal footprint: one table, managed services [Code/IaC] |  |

Row count check: 261 rows, equal to the manifest total. Evidence tags: `[Code/IaC]` observed in code or IaC, `[Docs]` observed in repo documentation, `[NOS]` not observed within declared scope. `T:nnn` means `deployment/aws/sam/template.yaml:nnn`.


## Critical and High Risk Findings

No Critical findings.

### F-01 (High) — Nothing alerts an operator when the workload fails
- **Pillars / BPs**: Operational excellence, Reliability, Security. OPS06-BP01 and REL06-BP03 (High), plus REL11-BP06, OPS02-BP02, REL06-BP02, SEC04-BP02, REL06-BP04 (Medium).
- **Evidence** [Code/IaC]: an exhaustive search of `deployment/aws/sam/template.yaml`, the only IaC, finds **0** `AWS::CloudWatch::Alarm`, **0** `AWS::CloudWatch::Dashboard`, **0** `AWS::SNS::*`, and no custom metrics (EMF or `PutMetricData`) in production code. The runner is invoked with `MaximumRetryAttempts: 0` (T:1467-1468) and records failures as `FAILED` in DynamoDB, so a failing run is a quiet data change. `docs/failure-log.md` shows agent failures are a normal, recurring event for this workload.
- **Impact x Likelihood**: Moderate x High = **High**. A caller waits on a poll, an operator finds out from the caller.
- **Recommendation**: publish EMF metrics (inspections by terminal status, verdict, failure reason, stop reason, duration), add alarms on runner errors/throttles, API 5xx/429, `FAILED` count and policy denials, send them to an SNS topic encrypted with the stack CMK, and add one dashboard.
- **Effort**: Medium (about 1 day). **Services**: CloudWatch alarms/dashboard, SNS, KMS.

## Medium Risk Findings

### F-02 — An inspection can stay `ACCEPTED`/`RUNNING` until its TTL if the runner dies
- **BPs**: REL11-BP03 (Partially), OPS06-BP02 (Not Implemented), REL04-BP04 (Partially), REL05-BP04 (Partially).
- **Evidence** [Code/IaC]: the runner is an async Event target with retries disabled and **no failure destination or DLQ** (T:1467-1468 sets only `MaximumRetryAttempts: 0`; 0 matches for `OnFailure`/`DeadLetter`/`DestinationConfig`). `InspectionRunner.run` records `FAILED` only when the handler code is reached and `store.fail` succeeds. If initialization fails (`HarnessConfig.fromEnvironment` is designed to fail the SnapStart init, T:1480 comment), the function is killed (timeout 300 s, out of memory), or the failure write itself fails, nothing records a terminal state. `GET /v1/inspections/{id}` (`InspectionApiHandler.read`) reports whatever status is stored, and `DynamoRepairStore.snapshot` does not even read `createdAt`, so there is no staleness rule. Separately, `updateMeta` only requires `attribute_exists`, so an at-least-once duplicate delivery could re-run the harness and overwrite a `COMPLETED` item.
- **Status of the claim**: established by reading the code and IaC; **not yet reproduced** on a deployed stack. The demo plan in [03-fix-candidates.md](03-fix-candidates.md) reproduces it before changing anything.
- **Impact x Likelihood**: Moderate x Medium = **Medium**. The caller polls forever and the product promise "a failure is recorded, never silently lost" is broken for this path.
- **Recommendation**: make "every inspection reaches a terminal state" a deterministic rule in the Kotlin decision core (a pure staleness policy: non-terminal and older than runner timeout plus margin means `FAILED`), enforce transitions with conditional writes, add an `OnFailure` destination and `MaximumEventAgeInSeconds`, and alarm on it (ties to F-01).
- **Effort**: Medium. **Services**: Lambda destinations, DynamoDB conditional writes.

### F-03 — No distributed tracing and no API access logs
OPS01-BP04, REL06-BP07 (Partially), SEC04-BP01 (Partially). Harness traces exist (T:1108-1116) but 0 Lambdas set `Tracing: Active` and the API stage has no `TracingEnabled`, `AccessLogSetting` or execution logging (T:114-127). Moderate x Medium. Fix: `Tracing: Active` in `Globals`, API tracing and an access log group with the CMK. Effort: Low.

### F-04 — Deployment is manual and all-at-once
OPS03-BP01, OPS03-BP04, OPS04-BP01 (Not Implemented), OPS04-BP02, REL08-BP05. All 22 functions use `AutoPublishAlias: live` but there is 0 `DeploymentPreference`, and no pipeline (`.github/` absent; Stage 1 decision in tech.md). A bad version reaches the tool Lambdas behind the Gateway immediately. Moderate x Medium. Fix: `DeploymentPreference` canary plus alarms (needs F-01), then a pipeline with OIDC. Effort: Medium.

### F-05 — No dependency or code vulnerability scanning
SEC06-BP01 (Not Implemented), FND05-BP08, SEC11-BP03. 0 matches for dependabot, renovate, trivy, OWASP or Inspector; versions are pinned by hand with `because()` notes (build.gradle.kts). Moderate x Medium. Fix: Dependabot plus Inspector Lambda scanning. Effort: Low.

### F-06 — No budget or cost anomaly monitoring on a pay-per-token agent
COST01-BP01, COST02-BP03 (Not Implemented). 0 `AWS::Budgets`. An inspection can use up to 20 harness iterations (T:8-12); throttling is 10 rps (T:77-88). Moderate x Medium. Fix: a monthly budget with alert and Cost Anomaly Detection. Effort: Low.

## Low Risk Findings

| ID | Pillar | Title | Recommendation |
|---|---|---|---|
| F-07 | Security | `ReviewFunction` and its log group diverge from the repo's own rules: SAM-generated role with managed basic-execution policy (`logs:*` on `*`, T:177-215) and no KMS key on `ReviewFunctionLogGroup` (T:217-222), while the 21 other functions have explicit roles and CMK log groups (FND02-BP05, SEC03-BP01, SEC08-BP02) | Explicit scoped role and `KmsKeyId` |
| F-08 | Ops / Reliability / Security | No runbooks or playbooks (OPS05-BP01/02, SEC10-BP03, REL12-BP01) | Short runbook: stuck inspection, kill switch, rollback |
| F-09 | Cost / Foundations | No resource tags (COST02-BP01, FND04-BP01, FND06-BP02) | Stack-level tags |
| F-10 | Ops | Repo hygiene: 512 tracked `bin/` build outputs, 11 `.jqwik-database` files and a `.pyc` are committed (OPS03-BP03) | Untrack and add to `.gitignore` |
| F-11 | Reliability | No reserved concurrency (REL10-BP03); async `MaximumEventAgeInSeconds` left at the 6 h default (REL05-BP04) | Reserve runner concurrency; set age to about 10 min |
| F-12 | Reliability | No load, chaos or RTO/RPO statement (REL07-BP04, REL12-BP03/04, REL13-BP01) | State RTO/RPO; small load test later |

The full list of Medium and Low BP rows is in the ledger. Medium BP rows: 24. Low BP rows: 76.


## Cross-Pillar Trade-offs
- **Security vs Reliability (F-02).** Disabling retries is a deliberate safety control: no silent re-run against a paid model (security-policies.md). The price is that one lost invocation is final. The resolution keeps retries off and makes failure *visible and terminal* instead (a failure destination plus a staleness rule), which satisfies both.
- **Security vs Operations (F-01, F-03).** X-Ray and `PutMetricData` need `Resource: "*"`, which the repo's least-privilege rule forbids. The repo already documents a scoped exception (T:1108-1124, architecture.md "Trace readiness decision"). Lambda active tracing adds the same class of grant through an AWS managed policy; accept it as documented exceptions rather than skipping tracing.
- **Cost vs Reliability.** Reserving concurrency (F-11) protects the runner but takes capacity from the shared pool; at this scale the cost is zero, the benefit is isolation.
- **Content-free logging vs Observability.** Metrics must carry only ids, statuses and counts. EMF dimensions must never include question text; the existing content-free logging tests should extend to the metrics path.


## Prioritize Improvements — Eisenhower Matrix

| Quadrant | Action | Findings |
|----------|--------|----------|
| **Do First** (High Importance, Low Effort) | Implement immediately | F-03 (tracing, API logs), F-07 (role and log group), F-09 (tags), F-10 (repo hygiene) |
| **Plan** (High Importance, High Effort) | Schedule, break into phases | **F-01 (alerting)**, **F-02 (terminal-state guarantee)**, F-04 (safe deploys, pipeline), F-05 (scanning) |
| **Delegate** (Low Importance, Low Effort) | Batch and assign | F-06 (budget), F-08 (runbook), F-11 (concurrency, event age) |
| **Defer** (Low Importance, High Effort) | Revisit next iteration | F-12 (load and chaos testing, RTO/RPO) |

### Solution Characteristics
- **Simple over complex**: F-02 can be solved with one pure Kotlin policy, one conditional-write change and three SAM properties, with no new service.
- **Two-way door**: every change is additive and reversible by redeploy; nothing removes an existing control.
- **Pattern-based**: "deterministic decision core + configuration-contract test" is already this repo's pattern, so the fix extends it.

## Prioritized Remediation Plan

### Quick Wins (< 1 week) — "Do First"
| Finding | Action | SMART Goal | Owner Suggestion | Effort |
|---|---|---|---|---|
| F-03 | `Tracing: Active` in Globals, API tracing, access log group (CMK) | By end of next deploy, 100% of functions traced and API access logs present; checked by a contract test | Repo owner | 0.5 day |
| F-07 | Explicit role and CMK log group for `ReviewFunction` | IamContractTest finds 0 SAM-generated roles | Repo owner | 0.5 day |
| F-09 | Stack-level tags | 100% of taggable resources carry `project` and `owner` | Repo owner | 1 hour |
| F-10 | Untrack `bin/`, `.jqwik-database`, `.pyc` | `git ls-files | grep -c /bin/` equals 0 | Repo owner | 1 hour |

### Foundation (1-4 weeks) — "Plan"
| Finding | Action | Phases | Effort | Dependencies |
|---|---|---|---|---|
| F-02 | Terminal-state guarantee (staleness policy, conditional writes, failure destination, event age) | 1 policy and tests; 2 store and handler; 3 SAM and contract test | 2 days | none |
| F-01 | EMF metrics, alarms, SNS with CMK, dashboard | 1 metrics; 2 alarms; 3 dashboard | 1-2 days | F-02 supplies the first alarm |
| F-04 | Canary deployment preference with alarm rollback | 1 alarms; 2 `DeploymentPreference` | 1 day | F-01 |
| F-05 | Dependabot and Inspector scanning | 1 config; 2 triage | 0.5 day | none |

### Strategic (1-3 months)
GitHub Actions with OIDC, sam validate, testLocal, cfn-guard and scans gating a canary deploy (tech.md Stage 2).

### Delegate
| Finding | Action | Owner Suggestion | Effort |
|---|---|---|---|
| F-06 | Monthly budget and Cost Anomaly Detection | Account owner | 1 hour |
| F-08 | Three-page runbook | Repo owner | 2 hours |
| F-11 | Reserved concurrency for runner; `MaximumEventAgeInSeconds` | Repo owner | 1 hour |

### Deferred — Revisit Next Iteration
F-12: load and resilience tests and an RTO/RPO statement. Justification: standard criticality, ephemeral data, single owner; revisit before wider release.

## Next Steps
1. Choose the hackathon fix (recommended: **F-02**, with its alarm from **F-01**). See [03-fix-candidates.md](03-fix-candidates.md).
2. Capture the "before" evidence exactly as listed there, before editing.
3. Quick wins F-03, F-07, F-09, F-10 can follow the same week.
4. Add the Budget (F-06) in the AWS console or SAM.
5. Re-run this skill after the fix to show the changed rows.

Would you like me to:
- Deep-dive into a specific pillar with expanded analysis?
- Generate IaC templates to remediate a specific finding?
- Create a migration plan for a specific architectural change?
- Compare your workload against a specific WA Lens in detail?
- Generate automated checks (Config rules, custom metrics) for ongoing compliance?
- Produce a WA Tool import for tracking in the AWS console?
