# Well-Architected Review: ExamSpector (re-review after the F-01 fix)

> **Classification: CONFIDENTIAL.** This report contains infrastructure detail and unremediated findings. No account ids, ARNs or secret values appear. Re-check before publishing.

> **Provenance.** Second run of the **Well-Architected Review skill from the Agent Toolkit for AWS** (`.kiro/skills/aws-well-architected-review/`) inside **Kiro**, after finding **F-01** (no alerting) from [02-wa-review-report.md](02-wa-review-report.md) was fixed and deployed. The "before" report is left unchanged. Mode: **full review**. Evidence tags: `[Code/IaC]`, `[Docs]`, `[NOS]` as before, plus **`[Verified live]`** for read-only AWS CLI calls (describe/list/get only, profile `default`, eu-west-1) against the deployed stack `exam-spector` and the account. Nothing was changed in the account or the repo while producing this report.

## Coverage Audit
- BPs evaluated: **261 / 261** (manifest best-practice total). Ledger row count equals the manifest.
- Framework version source: live documentation via ACQUIRE_CORPUS. Corpus provenance: `https://docs.aws.amazon.com/wellarchitected/latest/framework/toc-contents.json`, retrieved `2026-11-30` over HTTPS (retrieval method `https_toc_index`).
- Manifest check (done by script on the live index): **261 best practices, 57 questions**, per-area counts identical to the first run: Cloud Foundations 45, Operational excellence 28, Security 52, Reliability 63, Performance efficiency 26, Cost optimization 33, Sustainability 14. IDs are canonical and unique. Same shape deviation as before: pillars sit under "Cloud Workloads", plus a "Cloud Foundations" area, so structure was discovered from the tree.
- Status distribution after: **72 Implemented, 86 Partially Implemented, 24 Not Implemented, 45 Not Applicable, 34 Cannot Determine.** Before: 72 / 72 / 30 / 45 / 42.

**How this re-review was done (disclosed).** This is a targeted re-assessment, not 261 independent from-scratch judgments. Every row was re-checked against the current repository state and the live account, using `measure.sh` counts, the template diff (`3c77c57` to `HEAD`: **+183 lines, additions only, no `src/main` Kotlin changed by the F-01 work**) and live calls. Rows with no relevant change carry their first-run status and text. The **23 rows whose status or risk changed** and the rows whose evidence was updated are marked in the ledger and listed in "What changed". The before-run statistics (72/72/30/45/42 and the pillar scores) were re-derived from the before report by script before comparing, so the comparison is like for like.

**Live account access resolved some `Cannot Determine` rows.** Last time no AWS call was made, so account-level items could not be judged. This time they could, and several turned out to be gaps. That is why Cloud Foundations goes **down**, not up. It is new information, not a regression.

## Executive Summary
- **Date**: 2026-11-30
- **Workload**: ExamSpector (Kotlin/JVM managed agent on Amazon Bedrock AgentCore Harness; derived from an earlier review service by the same author)
- **Business Criticality**: Standard (hackathon-stage, suggest-only, ephemeral data, 24 h TTL, single Region accepted)
- **Lens Applied**: General
- **Packages Analyzed**: `deployment/aws/sam/template.yaml` (2,902 lines, was 2,719), `software/**`, `docs/`, `scripts/`, `.kiro/`; plus the deployed stack and account, read-only
- **Questions Assessed**: 57/57
- **Findings (BP level)**: before 0 Critical, 2 High, 24 Medium, 76 Low. **After 0 Critical, 0 High, 21 Medium, 89 Low.**
- **Overall Maturity**: **3 of 5, trending to 3.5 on operations.** The fix did what it set out to do: the High finding is gone and **Operational excellence rises from 2.8 to 3.2, Reliability from 3.3 to 3.5**.

**What F-01 achieved, verified live.** Four alarms exist and are `OK`. A metric filter turns the runner's `store=fail` log line into a `FailedInspections` metric, so a handled failure that leaves Lambda `Errors` at 0 now moves a metric. The alarm history shows the failed-inspections alarm going `OK` to `ALARM` and back several times, and each action `Successfully executed`. A dashboard, a KMS-encrypted topic and a scoped key-policy statement exist.

**What the live check found that the first review could not see** (details under "Residual and new findings"):
1. **The demo fault policy is still attached to the runner role right now.** A deny on `InvokeHarness` and `InvokeAgentRuntime` is present, and `fault.sh status` prints `ON`. Until it is removed, every inspection will fail. This is the spec's own "fault policy confirmed absent" done-criterion, and it is not met at the time of this review.
2. **The alert topic has no subscriber.** Alarms publish successfully, but nobody receives the message.
3. **The account has no audit or threat-detection baseline in eu-west-1:** no CloudTrail trail, no GuardDuty detector, no Config recorder, no Access Analyzer, Inspector Lambda scanning off, Security Hub off, no Organizations.
4. A monthly budget and a Cost Anomaly Detection monitor **do** exist in the account (not in the template), which softens F-06.

**Calibration note.** Alerting is fixed for the signals it targets. It is not "done": the alerts reach a topic with no listener, and denials and Bedrock errors have no alarm. The review does not manufacture Critical findings and does not claim more than it checked.

## Architecture Overview
Unchanged from the first run except for the observability additions.

```plantuml
@startuml
skinparam componentStyle rectangle
actor "Caller (SigV4 / IAM)" as C
cloud "eu-west-1" {
  [API Gateway REST prod\nAWS_IAM, throttle 10/20] as APIGW
  [ReviewFunction\nPOST /v1/reviews (stateless)] as REV
  [InspectionApiFunction] as API
  [InspectionRunnerFunction\nasync Event, 300 s, retries 0] as RUN
  database "DynamoDB\nCMK, TTL, no PITR" as DDB
  [AgentCore Harness + Gateway\nPolicy engine ENFORCE] as HAR
  [4 tool Lambdas] as TOOLS
  [Bedrock Guardrail DETECT] as GR
  [KMS CMK (rotation)] as KMS
  [NEW: 3 metric filters on runner log group] as MF
  [NEW: 4 CloudWatch alarms\n+ operations dashboard] as AL
  [NEW: SNS examspector-alerts (CMK)\n0 subscriptions] as SNS
}
C --> APIGW
APIGW --> REV
APIGW --> API
API --> DDB
API ..> RUN : Event
RUN --> DDB
RUN --> GR
RUN --> HAR
HAR --> TOOLS
RUN --> MF : store=fail / complete / feature-unavailable
MF --> AL
APIGW --> AL : 5XXError
RUN --> AL : Errors, Throttles
AL --> SNS : ALARM and OK
KMS ..> SNS
note bottom of RUN
  Still: no OnFailure destination, no DLQ,
  no tracing, no API access log.
end note
@enduml
```

**Data flow** is unchanged. The new path: the runner logs a content-free `store=fail inspectionId=<id> reason=<REASON>` line, the filter counts it, the alarm evaluates a 60 s sum with `TreatMissingData: notBreaching`, and ALARM and OK both publish to the encrypted topic. **Trust boundaries** are unchanged. The new key-policy statement lets only `cloudwatch.amazonaws.com` use the key, fenced by `aws:SourceAccount` and an `aws:SourceArn` pattern limited to alarms named `examspector-*` (T:285-297).

## Pillar Scorecard
Score = `1 + 4 x (Implemented + 0.5 x Partial) / (Implemented + Partial + Not Implemented)`; Not Applicable and Cannot Determine are excluded and shown beside the score.

| Pillar | Before | After | Change | Key Strength | Key Gap |
|---|---|---|---|---|---|
| Cloud Foundations | 2.8 (CD: 26, NA: 8) | 2.3 (CD: 18, NA: 8) | -0.5 | Customer-managed KMS key with rotation, verified live; root MFA on, no root keys | No CloudTrail trail, Config, GuardDuty or Access Analyzer in the account |
| Operational excellence | 2.8 (CD: 3, NA: 1) | 3.2 (CD: 3, NA: 1) | +0.4 | Four alarms, three metrics, a topic and a dashboard now live; failure log; 239 test files | Alarm topic has no subscriber; no tracing; no safe deployment |
| Security | 3.8 (CD: 6, NA: 6) | 3.9 (CD: 6, NA: 6) | +0.1 | Default-deny Cedar policy in ENFORCE, per-tool roles, CMK on table, logs and topic | `ReviewFunction` off the repo standard; no scanning; no GuardDuty |
| Reliability | 3.3 (CD: 5, NA: 14) | 3.5 (CD: 5, NA: 14) | +0.2 | Bounded retries, kill switches, 202 design, alarms on runner and API | No terminal-state guarantee for a dead runner (F-02); no subscriber |
| Performance efficiency | 3.8 (CD: 0, NA: 8) | 3.8 (CD: 0, NA: 8) | 0.0 | arm64 + SnapStart; key access only | No latency alarms or runtime performance metrics |
| Cost optimization | 3.6 (CD: 1, NA: 6) | 3.8 (CD: 1, NA: 6) | +0.2 | Pay-per-use, TTL, model gate; a monthly budget and an anomaly monitor exist in the account | Neither is declared in IaC; no tags |
| Sustainability | 4.3 (CD: 1, NA: 2) | 4.3 (CD: 1, NA: 2) | 0.0 | arm64, serverless, TTL | No usage-efficiency view |

Why Cloud Foundations fell: 8 of its 26 `Cannot Determine` rows became judgeable with live access, and every one of them was a gap or a partial. Not a regression.

## Per-Question Assessment
All 57 questions. Rollup rule as before. `(was ...)` marks a change from the first run.

| ID | Question | Status | Risk Level | Key Evidence |
|---|---|---|---|---|
| FND01 | Multi-account environment (Cloud Foundations) | Not Implemented (was Cannot Determine) | Low (was Not Applicable) | FND01-BP01: AWS Organizations is not in use for this account (`AWSOrganizationsNotInUseException`) [Verified live]; one standalone account hosts the stack. Acceptable for a standard-criticality single-owner demo **(changed)** |
| FND02 | Identity and access management (Cloud Foundations) | Partially Implemented | Low | FND02-BP01: Root user has MFA enabled and no root access keys exist [Verified live]; alternate contacts were not checked (also changed: FND02-BP09) (evidence updated) |
| FND03 | Central observability management (Cloud Foundations) | Not Implemented (was Cannot Determine) | Low (was Not Applicable) | FND03-BP03: Security Hub is not enabled in eu-west-1 (`InvalidAccessException` on `DescribeHub`) [Verified live] **(changed)** |
| FND04 | Resource and inventory management (Cloud Foundations) | Partially Implemented | Low | FND04-BP01: Exhaustive grep of the only IaC (template.yaml) finds 0 `Tags:` blocks and no Globals tags [Code/IaC] (+2 Cannot Determine) |
| FND05 | Security and compliance (Cloud Foundations) | Partially Implemented | Medium | FND05-BP03: `describe-trails` returns 0 trails [Verified live]; only the 90-day CloudTrail event history exists, so API activity is not retained or validated (also changed: FND05-BP05, FND05-BP07, FND05-BP08) (evidence updated) |
| FND06 | Cloud financial management (Cloud Foundations) | Partially Implemented | Low | FND06-BP03: A monthly budget and an anomaly monitor exist [Verified live]; no tags to attribute cost (0 stack tags [Verified live]) [Code/IaC] (evidence updated) |
| FND07 | Networking and connectivity (Cloud Foundations) | Not Applicable | Not Applicable | FND07-BP01: No VPC or hybrid connectivity; public AWS service endpoints with IAM [Code/IaC] |
| OPS01 | Observe from multiple perspectives (Operational excellence) | Partially Implemented | Medium | OPS01-BP01: Content-free structured logs plus three metrics derived from them [Verified live]; no EMF or metrics for duration and verdict [Code/IaC] (evidence updated) |
| OPS02 | Derive essential insights (Operational excellence) | Partially Implemented | Low (was Medium) | OPS02-BP01: Offline KPIs (six eval pillars, docs/testing.md) plus a runtime failure/complete count and an operations dashboard [Verified live]; no verdict mix or latency KPI [Docs] (also changed: OPS02-BP02) **(changed)** |
| OPS03 | Adopt change flow processes with quality gates (Operational excellence) | Partially Implemented | Medium | OPS03-BP01: Scripted build+deploy (deploy.sh, samconfig.toml) but no pipeline: no `.github/`, tech.md says none in Stage 1 [Code/IaC] |
| OPS04 | Mitigate deployment risks (Operational excellence) | Partially Implemented | Medium | OPS04-BP01: All 22 functions use `AutoPublishAlias: live` but 0 `DeploymentPreference`: alias shifts all-at-once, including the tool Lambdas behind the Gateway [Code/IaC] |
| OPS05 | Establish workload supportability for production (Operational excellence) | Partially Implemented | Low | OPS05-BP01: docs/operations.md is a runbook for the four alarms: meaning, first action with content-free commands, rollback, how to remove the demo fault [Docs]. It does not yet cover the kill switches or a stuck inspection procedure, and its status line still says "not yet verified on a deployed stack", which is now out of date (also changed: OPS05-BP02) (evidence updated) |
| OPS06 | Create an effective event response (Operational excellence) | Partially Implemented (was Not Implemented) | Medium (was High) | OPS06-BP01: Four alarms exist and are `OK`, each with ALARM and OK actions and a runbook pointer in its description (T:1280-1366; `describe-alarms` returned 4) [Verified live]. The `FailedInspections` alarm closes the handled-failure blind spot. Gaps: the `examspector-alerts` topic has 0 subscriptions [Verified live], so a human is not reached; no alert on policy denials, guardrail findings or Bedrock errors [Code/IaC] **(changed)** |
| OPS07 | Learn and evolve from events (Operational excellence) | Implemented | Not Applicable | OPS07-BP01: docs/failure-log.md: dated entries with run id, root cause, fix layer, re-run evidence and cost (mandated by testing-and-evals steering) [Docs] |
| SEC01 | Securely operate your workload (Security) | Partially Implemented | Low | SEC01-BP03: Advisory security hooks (.kiro/hooks/security-review.json, security-scan-advisor.json) and CVE `because()` notes; no feed [Code/IaC] (+1 Cannot Determine) |
| SEC02 | Identity management (Security) | Implemented | Not Applicable | SEC02-BP01: Principals and roles enumerated; harness role named in Cedar policies (policies/*.cedar); one role per function [Code/IaC] (+1 Cannot Determine) |
| SEC03 | Permissions management (Security) | Partially Implemented | Low | SEC03-BP01: Scoped per-function roles, GetItem-only fetch tool, model ARNs scoped [Code/IaC]. `ReviewFunction` still runs on a SAM-generated role carrying the managed `AWSLambdaBasicExecutionRole` [Verified live]; X-Ray/PutMetricData `*` documented (T:1108-1123) (also changed: SEC03-BP03) (evidence updated) |
| SEC04 | Detection (Security) | Partially Implemented | Medium | SEC04-BP01: 21 of 22 log groups are KMS-encrypted; `/aws/lambda/examspector-review` has no KMS key [Verified live]. Stage `prod` has no access log settings, no execution logging and tracing off [Verified live] [Code/IaC] (also changed: SEC04-BP02) (evidence updated) |
| SEC05 | Protecting networks (Security) | Partially Implemented | Low | SEC05-BP03: 0 `WebACL`/WAF resources; API Gateway IAM-auth only; app-level size validation and Guardrail prompt-attack detection exist [Code/IaC] |
| SEC06 | Protecting compute (Security) | Partially Implemented | Medium | SEC06-BP01: No dependency or code vulnerability scanning in the repo [Code/IaC]; Inspector Lambda scanning is `DISABLED` [Verified live] (evidence updated) |
| SEC07 | Data classification (Security) | Partially Implemented | Low | SEC07-BP04: `expiresAt` TTL is `ENABLED` and PITR is `DISABLED` on the table [Verified live]; retention 24 h, max 168 h (T:70-77) (evidence updated) |
| SEC08 | Protecting data at rest (Security) | Partially Implemented | Low | SEC08-BP02: DynamoDB SSE with the CMK [Verified live]; SNS topic encrypted with the CMK [Verified live]; all log groups use the CMK except `/aws/lambda/examspector-review` [Verified live] (evidence updated) |
| SEC09 | Protecting data in transit (Security) | Implemented | Not Applicable | SEC09-BP01: API Gateway default execute-api endpoint with AWS-managed TLS; no certificates to manage [Code/IaC] |
| SEC10 | Incident response (Security) | Partially Implemented | Low | SEC10-BP03: No security IR playbooks (grep: 0 matches) [Docs] (+2 Cannot Determine) |
| SEC11 | Application security (Security) | Partially Implemented | Medium | SEC11-BP03: Adversarial suite, contract tests, advisory security hooks; no SAST/DAST/dependency scan in an automated pipeline [Code/IaC] (+1 Cannot Determine) |
| REL01 | Manage service quotas and constraints (Reliability) | Partially Implemented | Low | REL01-BP04: Alarm on runner `Throttles` exists and is `OK` [Verified live]; no alarm on API 429 or account concurrency [Code/IaC] (evidence updated) |
| REL02 | Plan your network topology (Reliability) | Implemented | Not Applicable | REL02-BP01: Regional API Gateway endpoint (T:118-119), managed multi-AZ [Code/IaC] |
| REL03 | Design your workload service architecture (Reliability) | Implemented | Not Applicable | REL03-BP01: Separate API, runner, four tool Lambdas, evaluators [Code/IaC] |
| REL04 | Design interactions in a distributed system to prevent failures (Reliability) | Partially Implemented | Medium | REL04-BP04: Create is idempotent-once (`attribute_not_exists`, DynamoRepairStore.kt:~44) but state updates only check `attribute_exists` (updateMeta): a second delivery of the at-least-once Event could re-run the harness and overwrite a COMPLETED result [Code/IaC] |
| REL05 | Design interactions in a distributed system to mitigate or withstand failures (Reliability) | Partially Implemented | Low | REL05-BP01: Kill switch returns a marked feature-unavailable result (InspectionRunner.kt run order step 1); screening failure becomes a finding not a failure [Code/IaC] |
| REL06 | Monitor workload resources (Reliability) | Partially Implemented | Medium (was High) | REL06-BP01: Logs on every function, AgentCore metrics, plus alarms on runner Errors/Throttles, API 5XX and failed inspections [Verified live]. No DynamoDB or latency alarms [Code/IaC] (also changed: REL06-BP02, REL06-BP03, REL06-BP04) **(changed)** |
| REL07 | Design your workload to adapt to changes in demand (Reliability) | Partially Implemented | Low | REL07-BP04: No load-test tooling in repo (grep: 0 real matches) [Code/IaC] |
| REL08 | Implement change (Reliability) | Partially Implemented | Medium | REL08-BP05: Scripted but human-triggered; no pipeline (see OPS03-BP04) [Code/IaC] |
| REL09 | Back up data (Reliability) | Not Applicable | Not Applicable | REL09-BP01: Inspection data is ephemeral by design: TTL, PITR off (T:301-305) [Docs] |
| REL10 | Use fault isolation to protect your workload (Reliability) | Partially Implemented | Low | REL10-BP03: Per-tool functions and roles isolate faults; 0 reserved concurrency so runner, API and 13 evaluator functions share the account pool [Code/IaC] |
| REL11 | Design your workload to withstand component failures (Reliability) | Partially Implemented | Medium | REL11-BP06: Alarms cover the runner and API availability signals and publish to a topic [Verified live]; the topic has no subscriber [Verified live] [Code/IaC] (evidence updated) |
| REL12 | Test reliability (Reliability) | Partially Implemented | Low | REL12-BP01: docs/operations.md gives steps to investigate a FAILED spike by reason enum, runner errors and throttles [Docs] (evidence updated) |
| REL13 | Plan for Disaster Recovery (DR) (Reliability) | Partially Implemented | Low | REL13-BP01: No RTO/RPO stated (grep over docs and README: 0 matches) [Docs] (+1 Cannot Determine) |
| PERF01 | Validate workload performance requirements (Performance efficiency) | Partially Implemented | Low | PERF01-BP01: Limits chosen explicitly (T:7-35) but no latency/throughput requirement; template notes the repair budget is 'chosen, not measured' (T:35) [Code/IaC] |
| PERF02 | Compute and hardware (Performance efficiency) | Partially Implemented | Low | PERF02-BP02: Only default Lambda metrics and AgentCore metrics [Code/IaC] |
| PERF03 | Data management (Performance efficiency) | Partially Implemented | Low | PERF03-BP03: Default DynamoDB metrics only [Code/IaC] |
| PERF04 | Networking and content delivery (Performance efficiency) | Implemented | Not Applicable | PERF04-BP01: Serverless endpoints, no network tuning [Code/IaC] |
| PERF05 | Monitor, test, and improve workload performance (Performance efficiency) | Partially Implemented | Low | PERF05-BP01: Run logs record tool calls and stop reason; no runtime performance monitoring [Code/IaC] |
| COST01 | Practice cloud financial management (Cost optimization) | Partially Implemented | Low (was Medium) | COST01-BP01: One monthly COST budget exists in the account [Verified live] (not in IaC; thresholds and alert targets not inspected). The agent loop is still bounded by 20 iterations (T:8-12) [Code/IaC] **(changed)** |
| COST02 | Monitor cost and usage (Cost optimization) | Partially Implemented | Low (was Medium) | COST02-BP03: One Cost Anomaly Detection monitor exists in the account [Verified live] (not in IaC; subscription not inspected) [Code/IaC] **(changed)** |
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

## Full BP Ledger (MANDATORY)
One row per best practice (261). The last column shows what changed since the first run. `T:nnn` means `deployment/aws/sam/template.yaml:nnn`.

| BP ID | Pillar | Status | Risk Level | Evidence | Recommendation | vs before |
|---|---|---|---|---|---|---|
| FND01-BP01 | Cloud Foundations | Not Implemented | Low | AWS Organizations is not in use for this account (`AWSOrganizationsNotInUseException`) [Verified live]; one standalone account hosts the stack. Acceptable for a standard-criticality single-owner demo | Use Organizations before any shared or production use | Cannot Determine → Not Implemented / Low |
| FND01-BP02 | Cloud Foundations | Cannot Determine |  | Account and organization structure is not defined in the repo; one stack `exam-spector` (samconfig.toml) [NOS] | Interview: which account(s)/OU hold this stack? |  |
| FND01-BP03 | Cloud Foundations | Cannot Determine |  | Account and organization structure is not defined in the repo; one stack `exam-spector` (samconfig.toml) [NOS] | Interview: which account(s)/OU hold this stack? |  |
| FND01-BP04 | Cloud Foundations | Cannot Determine |  | Account and organization structure is not defined in the repo; one stack `exam-spector` (samconfig.toml) [NOS] | Interview: which account(s)/OU hold this stack? |  |
| FND02-BP01 | Cloud Foundations | Partially Implemented | Low | Root user has MFA enabled and no root access keys exist [Verified live]; alternate contacts were not checked | Confirm alternate contacts | Cannot Determine → Partially Implemented / Low |
| FND02-BP02 | Cloud Foundations | Cannot Determine |  | Human sign-in mechanism not in repo; deploy uses developer shell credentials (tech.md Deployment) [NOS] | Confirm Identity Center/MFA for the deploying human |  |
| FND02-BP03 | Cloud Foundations | Cannot Determine |  | No identity provider configuration in repo [NOS] | Confirm centralized IdP for human access |  |
| FND02-BP04 | Cloud Foundations | Cannot Determine |  | No lifecycle-based access controls in repo [NOS] | Interview |  |
| FND02-BP05 | Cloud Foundations | Partially Implemented | Low | Per-function roles scoped to named resources (T:315-360, T:1139-1192), asserted by IamContractTest; exception: `ReviewFunction` uses a SAM-generated role (T:177-215) that carries the managed basic-execution policy with `logs:*` on `*` [Code/IaC] | Give `ReviewFunction` an explicit scoped role like the other 21 functions |  |
| FND02-BP06 | Cloud Foundations | Cannot Determine |  | No SCPs/permission boundaries in repo [NOS] | Check Organizations SCPs |  |
| FND02-BP07 | Cloud Foundations | Cannot Determine |  | No data perimeter (VPC endpoint policies, aws:PrincipalOrgID) in repo [NOS] | Interview |  |
| FND02-BP08 | Cloud Foundations | Partially Implemented | Low | Machine identities are temporary (Lambda roles, SigV4 via `aws configure export-credentials`, scripts/post-deploy-test.sh); KMS rotation on (T:234); human credential rotation not observable [Code/IaC] | Confirm human credential hygiene |  |
| FND02-BP09 | Cloud Foundations | Not Implemented | Low | No IAM Access Analyzer analyzer in eu-west-1 [Verified live] | Enable Access Analyzer (external and unused access) | Cannot Determine → Not Implemented / Low |
| FND02-BP10 | Cloud Foundations | Not Applicable |  | No external workloads federate into this workload; callers use SigV4 with their own IAM principals [Docs] |  |  |
| FND03-BP01 | Cloud Foundations | Cannot Determine |  | No organization observability standard in repo [NOS] | Interview |  |
| FND03-BP02 | Cloud Foundations | Cannot Determine |  | No cross-account observability (OAM) in repo; single account [NOS] | Interview |  |
| FND03-BP03 | Cloud Foundations | Not Implemented | Low | Security Hub is not enabled in eu-west-1 (`InvalidAccessException` on `DescribeHub`) [Verified live] | Optional for a demo; enable for shared use | Cannot Determine → Not Implemented / Low |
| FND04-BP01 | Cloud Foundations | Not Implemented | Low | Exhaustive grep of the only IaC (template.yaml) finds 0 `Tags:` blocks and no Globals tags [Code/IaC] Live: stack has 0 tags [Verified live]; | Add `Tags` in `Globals`/stack-level (project, owner, environment) | evidence updated |
| FND04-BP02 | Cloud Foundations | Cannot Determine |  | No inventory/dependency view in repo; SAM template is the inventory [NOS] | Interview |  |
| FND04-BP03 | Cloud Foundations | Partially Implemented | Low | Shared patterns exist inside the repo (shared evaluator jar, steering, skills) but no shared organizational repository [Docs] | None needed at this scale |  |
| FND04-BP04 | Cloud Foundations | Partially Implemented | Low | AWS patches the managed `java25` runtime (T:102); library updates are manual, pinned in build.gradle.kts constraints with `because()`; 0 dependency-update tooling [Code/IaC] | Add Dependabot/Renovate |  |
| FND04-BP05 | Cloud Foundations | Cannot Determine |  | No quota management in repo [NOS] | Check Service Quotas for Lambda concurrency and Bedrock/AgentCore |  |
| FND04-BP06 | Cloud Foundations | Not Applicable |  | Inspection data is deliberately ephemeral: TTL, no PITR/backups by design (T:301-305, security-policies.md) [Docs] |  |  |
| FND04-BP07 | Cloud Foundations | Not Applicable |  | Single-Region by design for standard criticality; ephemeral data [Docs] |  |  |
| FND04-BP08 | Cloud Foundations | Not Implemented | Low | No fault-injection or resilience tooling in repo (grep for FIS/chaos/fault injection: 0 matches) [Code/IaC] | Consider AWS FIS experiment on the runner later |  |
| FND05-BP01 | Cloud Foundations | Partially Implemented | Low | Proactive controls run locally: `sam validate --lint`, contract tests on IAM/policy/limits (IamContractTest etc.); no cfn-guard/CI gate [Code/IaC] | Run cfn-guard in a pipeline |  |
| FND05-BP02 | Cloud Foundations | Cannot Determine |  | Emergency access mechanism not in repo [NOS] | Interview |  |
| FND05-BP03 | Cloud Foundations | Not Implemented | Medium | `describe-trails` returns 0 trails [Verified live]; only the 90-day CloudTrail event history exists, so API activity is not retained or validated | Create a multi-Region trail with log-file validation and a CMK | Cannot Determine → Not Implemented / Medium |
| FND05-BP04 | Cloud Foundations | Partially Implemented | Low | Standard log destinations: explicit log group per function with retention and CMK (T:308-313 etc.); API Gateway access logs absent [Code/IaC] | Add API access log group |  |
| FND05-BP05 | Cloud Foundations | Not Implemented | Low | No AWS Config recorder in eu-west-1 [Verified live] | Enable Config if an auditable inventory is needed | Cannot Determine → Not Implemented / Low |
| FND05-BP06 | Cloud Foundations | Cannot Determine |  | No automated remediation in repo [NOS] | Interview |  |
| FND05-BP07 | Cloud Foundations | Not Implemented | Medium | GuardDuty has 0 detectors in eu-west-1 [Verified live]. Application-level screening (Bedrock Guardrail, DETECT) exists but is not account threat detection | Enable GuardDuty (low cost at this scale) | Cannot Determine → Not Implemented / Medium |
| FND05-BP08 | Cloud Foundations | Partially Implemented | Medium | No dependency scanning in the repo [Code/IaC]; Inspector Lambda scanning status is `DISABLED` [Verified live] | Enable Inspector Lambda scanning and Dependabot | evidence updated |
| FND05-BP09 | Cloud Foundations | Cannot Determine |  | No security investigation tooling in repo [NOS] | Interview |  |
| FND05-BP10 | Cloud Foundations | Cannot Determine |  | No forensic capability in repo [NOS] | Interview |  |
| FND05-BP11 | Cloud Foundations | Implemented |  | CMK with rotation (T:230-273); DynamoDB and log groups use it; policy conditions `kms:ViaService`/`kms:CallerAccount` [Code/IaC] Live: key manager `CUSTOMER`, state `Enabled`, rotation enabled [Verified live]; |  | evidence updated |
| FND06-BP01 | Cloud Foundations | Cannot Determine |  | Cost and usage report configuration is account level, not in this IaC [NOS] | Verify CUR/Cost Explorer are enabled |  |
| FND06-BP02 | Cloud Foundations | Partially Implemented | Low | Attribution is not standardized: 0 tags in the IaC (see COST02-BP01) [Code/IaC] Live: stack has 0 tags [Verified live]; | Stack-level tags | evidence updated |
| FND06-BP03 | Cloud Foundations | Partially Implemented | Low | A monthly budget and an anomaly monitor exist [Verified live]; no tags to attribute cost (0 stack tags [Verified live]) [Code/IaC] | Stack-level tags | Cannot Determine → Partially Implemented / Low |
| FND06-BP04 | Cloud Foundations | Not Applicable |  | No third-party licensing; Apache 2.0 and open-source dependencies [Docs] |  |  |
| FND06-BP05 | Cloud Foundations | Cannot Determine |  | No organizational optimization metrics in repo [NOS] |  |  |
| FND06-BP06 | Cloud Foundations | Not Applicable |  | On-demand serverless at demo scale; commitment discounts are not material [Docs] |  |  |
| FND07-BP01 | Cloud Foundations | Not Applicable |  | No VPC or hybrid connectivity; public AWS service endpoints with IAM [Code/IaC] |  |  |
| FND07-BP02 | Cloud Foundations | Not Applicable |  | No centralized network protection needed without a VPC (see SEC05-BP03 for WAF) [Code/IaC] |  |  |
| FND07-BP03 | Cloud Foundations | Not Applicable |  | No custom DNS; default execute-api endpoint [Code/IaC] |  |  |
| OPS01-BP01 | Operational excellence | Partially Implemented | Low | Content-free structured logs plus three metrics derived from them [Verified live]; no EMF or metrics for duration and verdict [Code/IaC] | Emit EMF metrics | Partially Implemented / Medium → Partially Implemented / Low |
| OPS01-BP02 | Operational excellence | Not Applicable |  | No end-user UI; callers are API clients [Docs] |  |  |
| OPS01-BP03 | Operational excellence | Partially Implemented | Low | AgentCore Harness/Gateway emit traces (X-Ray grants T:1108-1114, metrics grant T:1115-1123) used by the eval span collector; Lambda calls to Bedrock/DynamoDB not instrumented [Code/IaC] Live: Lambda tracing mode `PassThrough` on all 22 functions [Verified live]; | Enable Lambda active tracing | evidence updated |
| OPS01-BP04 | Operational excellence | Partially Implemented | Medium | Harness traces exist (T:1108); 0 `Tracing:`/`TracingEnabled` on any Lambda or the API stage (T:101-127) [Code/IaC] Live: all 22 functions report tracing `PassThrough` and the API stage has tracing off [Verified live]; | Add `Tracing: Active` in Globals and `TracingEnabled: true` on the API | evidence updated |
| OPS02-BP01 | Operational excellence | Partially Implemented | Low | Offline KPIs (six eval pillars, docs/testing.md) plus a runtime failure/complete count and an operations dashboard [Verified live]; no verdict mix or latency KPI [Docs] | Publish verdict mix | evidence updated |
| OPS02-BP02 | Operational excellence | Partially Implemented | Low | Dashboard `examspector-operations` exists with an inspection-outcome graph and the four alarm states (T:1370-1387) [Verified live]. No latency, cost or verdict widgets [Code/IaC] | Add duration and verdict widgets once metrics exist | Not Implemented / Medium → Partially Implemented / Low |
| OPS02-BP03 | Operational excellence | Partially Implemented | Low | Metric analysis happens offline in eval reports (docs/evaluations.md); none for production [Docs] |  |  |
| OPS02-BP04 | Operational excellence | Partially Implemented | Low | Logs Insights is used by the eval span collector (CloudWatchSpanCollector.kt); no saved operational queries [Code/IaC] |  |  |
| OPS02-BP05 | Operational excellence | Partially Implemented | Low | Traces are analysed by evaluators over `aws/spans` (docs/testing.md); no routine review [Docs] |  |  |
| OPS02-BP06 | Operational excellence | Cannot Determine |  | No AI assistant for observability in repo [NOS] |  |  |
| OPS03-BP01 | Operational excellence | Partially Implemented | Medium | Scripted build+deploy (deploy.sh, samconfig.toml) but no pipeline: no `.github/`, tech.md says none in Stage 1 [Code/IaC] | GitHub Actions with OIDC (tech.md Stage 2) |  |
| OPS03-BP02 | Operational excellence | Implemented |  | 234 test files: unit, property (jqwik), architecture and configuration-contract tests; Kover 80% gate (build.gradle.kts); `testLocal` task; `sam validate --lint` rule [Code/IaC] |  |  |
| OPS03-BP03 | Operational excellence | Partially Implemented | Low | Kover coverage, architecture tests, kotlin-conventions skill; no linter/static analysis configured; 512 build outputs (`bin/`) are tracked in git [Code/IaC] | Untrack `bin/`, add detekt/ktlint |  |
| OPS03-BP04 | Operational excellence | Partially Implemented | Medium | deploy.sh automates build and deploy but is human-triggered with `confirm_changeset = true` (samconfig.toml) [Code/IaC] | Pipeline with approval step |  |
| OPS03-BP05 | Operational excellence | Partially Implemented | Low | Managed runtime patched by AWS; dependency updates manual [Code/IaC] | Dependabot/Renovate |  |
| OPS04-BP01 | Operational excellence | Not Implemented | Medium | All 22 functions use `AutoPublishAlias: live` but 0 `DeploymentPreference`: alias shifts all-at-once, including the tool Lambdas behind the Gateway [Code/IaC] Live: no deployment preference in the template (0 matches); alias `live` has no routing config [Verified live]; | Add `DeploymentPreference: Canary10Percent5Minutes` with alarms | evidence updated |
| OPS04-BP02 | Operational excellence | Partially Implemented | Medium | Pre-deploy tests and a manual post-deploy smoke test (scripts/post-deploy-test.sh); no automated rollback because there are no alarms [Code/IaC] | Alarm-driven rollback |  |
| OPS04-BP03 | Operational excellence | Partially Implemented | Low | Model ids are server-owned parameters (T:20-35), harness endpoint pins `TargetVersion` (T:1412-1418); new model versions go through evals (P6) [Code/IaC] |  |  |
| OPS05-BP01 | Operational excellence | Partially Implemented | Low | docs/operations.md is a runbook for the four alarms: meaning, first action with content-free commands, rollback, how to remove the demo fault [Docs]. It does not yet cover the kill switches or a stuck inspection procedure, and its status line still says "not yet verified on a deployed stack", which is now out of date | Update the status line; add kill-switch and stuck-inspection sections | Not Implemented / Low → Partially Implemented / Low |
| OPS05-BP02 | Operational excellence | Partially Implemented | Low | docs/operations.md gives a per-alarm first-action sequence, which is a basic incident playbook for operations faults [Docs]; none for security events | Add a playbook for guardrail findings and policy-denial bursts | Not Implemented / Low → Partially Implemented / Low |
| OPS05-BP03 | Operational excellence | Cannot Determine |  | Support plan is an account setting [NOS] |  |  |
| OPS05-BP04 | Operational excellence | Partially Implemented | Low | Kill switches (T:46-56), explicit execution limits (T:7-28) and smoke test exist; no readiness checklist [Code/IaC] |  |  |
| OPS06-BP01 | Operational excellence | Partially Implemented | Medium | Four alarms exist and are `OK`, each with ALARM and OK actions and a runbook pointer in its description (T:1280-1366; `describe-alarms` returned 4) [Verified live]. The `FailedInspections` alarm closes the handled-failure blind spot. Gaps: the `examspector-alerts` topic has 0 subscriptions [Verified live], so a human is not reached; no alert on policy denials, guardrail findings or Bedrock errors [Code/IaC] | Subscribe an address or chat endpoint (`AlarmNotificationEmail`); add alarms on denials and findings | Not Implemented / High → Partially Implemented / Medium |
| OPS06-BP02 | Operational excellence | Not Implemented | Medium | No `OnFailure`/DLQ on the runner (T:1467-1468 sets only `MaximumRetryAttempts: 0`); the kill switch is manual [Code/IaC] Live: runner event invoke config has no `OnFailure` destination [Verified live]; | Failure destination that marks the inspection FAILED | evidence updated |
| OPS06-BP03 | Operational excellence | Cannot Determine |  | No escalation paths in repo [NOS] |  |  |
| OPS07-BP01 | Operational excellence | Implemented |  | docs/failure-log.md: dated entries with run id, root cause, fix layer, re-run evidence and cost (mandated by testing-and-evals steering) [Docs] |  |  |
| OPS07-BP02 | Operational excellence | Implemented |  | Each failure becomes a path test, contract test or eval scenario (failure-log.md, docs/testing.md) [Docs] |  |  |
| OPS07-BP03 | Operational excellence | Implemented |  | docs/architecture.md, agent-policies.md, testing.md, evaluations.md, steering and skills; `docs/adr/` is empty [Docs] |  |  |
| SEC01-BP01 | Security | Cannot Determine |  | Account separation is outside the repo [NOS] |  |  |
| SEC01-BP02 | Security | Implemented |  | Nine rules mapped to enforcing mechanisms (docs/agent-policies.md, hackathon-requirements.md) [Docs] |  |  |
| SEC01-BP03 | Security | Partially Implemented | Low | Advisory security hooks (.kiro/hooks/security-review.json, security-scan-advisor.json) and CVE `because()` notes; no feed [Code/IaC] |  |  |
| SEC01-BP04 | Security | Implemented |  | Fully managed services: Lambda, DynamoDB, API Gateway, AgentCore; no instances [Code/IaC] |  |  |
| SEC01-BP05 | Security | Partially Implemented | Low | Controls declared in SAM and asserted by contract tests; no organization-level automation [Code/IaC] |  |  |
| SEC01-BP06 | Security | Partially Implemented | Low | Adversarial suite ADV-001..007 and the nine rules act as a threat catalogue; no formal threat-model document found [Docs] | Run a threat model review with the AWS Security Agent power |  |
| SEC01-BP07 | Security | Implemented |  | Adopts new services: AgentCore Policy in ENFORCE (T:659-675), Guardrails (T:1208), AgentCore Evaluations (T:1495+) [Code/IaC] |  |  |
| SEC02-BP01 | Security | Implemented |  | Principals and roles enumerated; harness role named in Cedar policies (policies/*.cedar); one role per function [Code/IaC] |  |  |
| SEC02-BP02 | Security | Implemented |  | Lambda execution roles, SigV4 on the API (T:121), no access keys in repo [Code/IaC] |  |  |
| SEC02-BP03 | Security | Implemented |  | No secrets are needed by the stack; SecretShapeDetector and a secret scan script (transparent-demo skill) guard output [Code/IaC] |  |  |
| SEC02-BP04 | Security | Cannot Determine |  | Human identity provider not in repo [NOS] |  |  |
| SEC02-BP05 | Security | Implemented |  | No long-lived machine credentials; KMS rotation enabled (T:234) [Code/IaC] |  |  |
| SEC03-BP01 | Security | Partially Implemented | Low | Scoped per-function roles, GetItem-only fetch tool, model ARNs scoped [Code/IaC]. `ReviewFunction` still runs on a SAM-generated role carrying the managed `AWSLambdaBasicExecutionRole` [Verified live]; X-Ray/PutMetricData `*` documented (T:1108-1123) | Explicit role for ReviewFunction | evidence updated |
| SEC03-BP02 | Security | Cannot Determine |  | No central permission management in repo [NOS] |  |  |
| SEC03-BP03 | Security | Partially Implemented | Low | No public resource policies; KMS DynamoDB statement fenced by `kms:ViaService` + `kms:CallerAccount` (T:262-273); the new CloudWatch statement is fenced by `aws:SourceAccount` and an alarm-name `aws:SourceArn` (T:285-297) [Code/IaC]. No Access Analyzer in the account [Verified live] | Enable IAM Access Analyzer | evidence updated |
| SEC03-BP04 | Security | Not Applicable |  | No resource sharing within an organization [Docs] |  |  |
| SEC03-BP05 | Security | Not Applicable |  | No third-party resource sharing [Docs] |  |  |
| SEC04-BP01 | Security | Partially Implemented | Medium | 21 of 22 log groups are KMS-encrypted; `/aws/lambda/examspector-review` has no KMS key [Verified live]. Stage `prod` has no access log settings, no execution logging and tracing off [Verified live] [Code/IaC] | Add KMS to the log group; add API access logs | evidence updated |
| SEC04-BP02 | Security | Partially Implemented | Medium | Alarms now cover API 5XX and runner errors [Verified live]; still no alarm on denied tool calls, guardrail findings or auth failures [Code/IaC] | Metric filters and alarms on policy denial and finding counts | Not Implemented / Medium → Partially Implemented / Medium |
| SEC05-BP01 | Security | Not Applicable |  | Serverless, no VPC by design; isolation is IAM and resource policies [Code/IaC] |  |  |
| SEC05-BP02 | Security | Implemented |  | `AWS_IAM` authorizer (T:121); tool Lambdas invokable only by the Gateway with SourceArn conditions (T:379-388); Cedar policy default-deny, forbid-wins [Code/IaC] Live: API stage `prod` throttling 10 rps / burst 20; Gateway authorizer `AWS_IAM`; AgentCore policy engine `ACTIVE`, Gateway `READY` [Verified live]; |  | evidence updated |
| SEC05-BP03 | Security | Not Implemented | Low | 0 `WebACL`/WAF resources; API Gateway IAM-auth only; app-level size validation and Guardrail prompt-attack detection exist [Code/IaC] | Optional WAF rate rule if the API is ever exposed beyond IAM callers |  |
| SEC05-BP04 | Security | Not Applicable |  | No VPC/network protections to automate [Code/IaC] |  |  |
| SEC06-BP01 | Security | Not Implemented | Medium | No dependency or code vulnerability scanning in the repo [Code/IaC]; Inspector Lambda scanning is `DISABLED` [Verified live] | Dependabot plus Inspector Lambda standard scanning | evidence updated |
| SEC06-BP02 | Security | Not Applicable |  | Managed Lambda runtime, no images or AMIs [Code/IaC] |  |  |
| SEC06-BP03 | Security | Implemented |  | No SSH/shell: Lambda only; the agent has no shell, file or web tools (AllowedTools, T:1366-1372) [Code/IaC] |  |  |
| SEC06-BP04 | Security | Partially Implemented | Low | Gradle wrapper pinned; no Lambda code signing (0 `CodeSigningConfig`) or dependency checksum verification [Code/IaC] | Gradle dependency verification |  |
| SEC06-BP05 | Security | Partially Implemented | Low | Runtime patched by AWS; no automated compute protection beyond that [Code/IaC] |  |  |
| SEC07-BP01 | Security | Implemented |  | security-policies.md Data Handling: submitted content is caller data, content-free logging, TTL [Docs] |  |  |
| SEC07-BP02 | Security | Implemented |  | CMK for table and logs; spans log groups KMS-encrypted with short retention (architecture.md) [Docs] |  |  |
| SEC07-BP03 | Security | Partially Implemented | Low | Guardrail sensitive-information filters and SecretShapeDetector, but screening runs in DETECT (T:57-63) [Code/IaC] | Promote to ENFORCE after calibration (already planned) |  |
| SEC07-BP04 | Security | Implemented |  | `expiresAt` TTL is `ENABLED` and PITR is `DISABLED` on the table [Verified live]; retention 24 h, max 168 h (T:70-77) |  | evidence updated |
| SEC08-BP01 | Security | Implemented |  | CMK with rotation and scoped key policy (T:230-273); roles use `kms:ViaService` [Code/IaC] Live: key rotation enabled [Verified live]; |  | evidence updated |
| SEC08-BP02 | Security | Partially Implemented | Low | DynamoDB SSE with the CMK [Verified live]; SNS topic encrypted with the CMK [Verified live]; all log groups use the CMK except `/aws/lambda/examspector-review` [Verified live] | Add `KmsKeyId` to that log group | evidence updated |
| SEC08-BP03 | Security | Implemented |  | Encryption is declarative in SAM; no manual path [Code/IaC] |  |  |
| SEC08-BP04 | Security | Implemented |  | Tool roles hold `GetItem` only; key use fenced by `ViaService` (T:340-348); no Query/Scan [Code/IaC] |  |  |
| SEC09-BP01 | Security | Implemented |  | API Gateway default execute-api endpoint with AWS-managed TLS; no certificates to manage [Code/IaC] |  |  |
| SEC09-BP02 | Security | Implemented |  | execute-api is HTTPS only; SDK calls use TLS [Code/IaC] |  |  |
| SEC09-BP03 | Security | Implemented |  | SigV4 callers; Gateway `AuthorizerType: AWS_IAM` (T:673); confused-deputy conditions on roles [Code/IaC] |  |  |
| SEC10-BP01 | Security | Cannot Determine |  | Incident contacts not in repo [NOS] |  |  |
| SEC10-BP02 | Security | Cannot Determine |  | No incident management plan in repo [NOS] |  |  |
| SEC10-BP03 | Security | Not Implemented | Low | No security IR playbooks (grep: 0 matches) [Docs] | Playbook: guardrail finding, policy denial burst |  |
| SEC10-BP04 | Security | Partially Implemented | Low | Adversarial scenarios simulate attacks on the live stack (docs/evaluations.md); no IR drill [Docs] |  |  |
| SEC10-BP05 | Security | Implemented |  | failure-log.md enforces learn-from-failure with fix layers [Docs] |  |  |
| SEC11-BP01 | Security | Cannot Determine |  | Training/ownership not observable [NOS] |  |  |
| SEC11-BP02 | Security | Implemented |  | kotlin-conventions skill, input validators with size bounds, content-free logging tests [Code/IaC] |  |  |
| SEC11-BP03 | Security | Partially Implemented | Medium | Adversarial suite, contract tests, advisory security hooks; no SAST/DAST/dependency scan in an automated pipeline [Code/IaC] | Pipeline stage with scans |  |
| SEC11-BP04 | Security | Partially Implemented | Low | Adversarial eval suite is a form of testing; no independent penetration test [Docs] |  |  |
| SEC11-BP05 | Security | Partially Implemented | Low | PR merges exist in git history and a reviewer agent is defined (.kiro/agents/security-architecture-reviewer.json); single-owner repo [Code/IaC] |  |  |
| SEC11-BP06 | Security | Not Implemented | Low | build.gradle.kts resolves directly from `mavenCentral()`; no private package repository [Code/IaC] | CodeArtifact if multi-team |  |
| SEC11-BP07 | Security | Implemented |  | Deployment scripted via SAM CLI (deploy.sh), no console changes [Code/IaC] |  |  |
| SEC11-BP08 | Security | Not Applicable |  | No pipeline exists to assess (see OPS03-BP01) [Code/IaC] |  |  |
| REL01-BP01 | Reliability | Cannot Determine |  | No quota inventory in repo [NOS] |  |  |
| REL01-BP02 | Reliability | Not Applicable |  | Single account and Region [Docs] |  |  |
| REL01-BP03 | Reliability | Implemented |  | The 29 s API Gateway limit is designed around with `202` + status endpoint (T:1424-1428, security-policies Correction B) [Code/IaC] |  |  |
| REL01-BP04 | Reliability | Partially Implemented | Low | Alarm on runner `Throttles` exists and is `OK` [Verified live]; no alarm on API 429 or account concurrency [Code/IaC] | Add an API 429 alarm | Not Implemented / Low → Partially Implemented / Low |
| REL01-BP05 | Reliability | Not Applicable |  | No quota automation required at this scale [Docs] |  |  |
| REL01-BP06 | Reliability | Cannot Determine |  | No quota headroom data [NOS] |  |  |
| REL02-BP01 | Reliability | Implemented |  | Regional API Gateway endpoint (T:118-119), managed multi-AZ [Code/IaC] |  |  |
| REL02-BP02 | Reliability | Not Applicable |  | No private network connectivity [Code/IaC] |  |  |
| REL03-BP01 | Reliability | Implemented |  | Separate API, runner, four tool Lambdas, evaluators [Code/IaC] |  |  |
| REL03-BP02 | Reliability | Implemented |  | Modules by capability: domain, application, tools, store, orchestrator, eval [Docs] |  |  |
| REL03-BP03 | Reliability | Implemented |  | OpenAPI contract (docs/api/openapi.yaml) and tool schemas asserted by ToolWireContractTest [Code/IaC] |  |  |
| REL04-BP01 | Reliability | Implemented |  | Async Event invocation and eventual status polling documented (architecture.md) [Docs] |  |  |
| REL04-BP02 | Reliability | Implemented |  | API -> async runner -> Gateway tools; each decoupled [Code/IaC] |  |  |
| REL04-BP03 | Reliability | Not Applicable |  | Constant-work pattern is not relevant to this request/response workload [Docs] |  |  |
| REL04-BP04 | Reliability | Partially Implemented | Medium | Create is idempotent-once (`attribute_not_exists`, DynamoRepairStore.kt:~44) but state updates only check `attribute_exists` (updateMeta): a second delivery of the at-least-once Event could re-run the harness and overwrite a COMPLETED result [Code/IaC] | Conditional writes that only allow ACCEPTED->RUNNING->terminal |  |
| REL05-BP01 | Reliability | Partially Implemented | Low | Kill switch returns a marked feature-unavailable result (InspectionRunner.kt run order step 1); screening failure becomes a finding not a failure [Code/IaC] |  |  |
| REL05-BP02 | Reliability | Implemented |  | API throttling 10 rps / burst 20 on `/*` (T:78-91, T:123-127), async `202` [Code/IaC] Live: stage `prod` throttling 10 rps / burst 20 [Verified live]; |  | evidence updated |
| REL05-BP03 | Reliability | Implemented |  | Review retries bounded (REVIEW_MAX_RETRIES default 1, Environment.kt:39); Lambda async retries 0 (T:1467-1468); `RepairBudget` [Code/IaC] |  |  |
| REL05-BP04 | Reliability | Partially Implemented | Low | `EventInvokeConfig` sets only retries; `MaximumEventAgeInSeconds` stays at the 6 h default, so a throttled event could run long after the caller gave up (T:1467-1468) [Code/IaC] Live: runner event invoke config has `MaximumRetryAttempts` 0, no `MaximumEventAgeInSeconds`, no destinations [Verified live]; | Set `MaximumEventAgeInSeconds` to about 600 | evidence updated |
| REL05-BP05 | Reliability | Partially Implemented | Low | Lambda timeouts are explicit (T:107, T:1429, T:1462) and harness timeout 240 s (T:19-23); AWS SDK clients use default timeouts (no config in adapters) [Code/IaC] |  |  |
| REL05-BP06 | Reliability | Implemented |  | Stateless Lambdas; state in DynamoDB [Code/IaC] |  |  |
| REL05-BP07 | Reliability | Implemented |  | Kill switches `AI_REVIEW_ENABLED`, `EXPENSIVE_MODEL_ENABLED` (T:46-56) and `ScreeningMode` [Code/IaC] |  |  |
| REL06-BP01 | Reliability | Partially Implemented | Low | Logs on every function, AgentCore metrics, plus alarms on runner Errors/Throttles, API 5XX and failed inspections [Verified live]. No DynamoDB or latency alarms [Code/IaC] | Add latency and DynamoDB alarms if usage grows | Partially Implemented / Medium → Partially Implemented / Low |
| REL06-BP02 | Reliability | Partially Implemented | Low | Three log-derived custom metrics in namespace `ExamSpector` (`FailedInspections`, `CompletedInspections`, `FeatureUnavailableInspections`; filters T:1249-1277) [Verified live]. Still no duration, verdict or stop-reason metric and no EMF [Code/IaC] | Emit EMF for duration, verdict, stop reason | Not Implemented / Medium → Partially Implemented / Low |
| REL06-BP03 | Reliability | Partially Implemented | Medium | Real-time alarming works: `examspector-failed-inspections` went `OK`→`ALARM`→`OK` several times and every action was `Successfully executed` [Verified live]. The topic is KMS-encrypted but has 0 subscriptions and 0 pending [Verified live], so the notification has no recipient [Code/IaC] | Add at least one confirmed subscription | Not Implemented / High → Partially Implemented / Medium |
| REL06-BP04 | Reliability | Not Implemented | Low | Alarm actions only notify (`AlarmActions: [AlertTopic]`, T:1294-1297); nothing responds automatically [Code/IaC] | Optional: alarm-driven rollback once `DeploymentPreference` exists | Not Implemented / Medium → Not Implemented / Low |
| REL06-BP05 | Reliability | Partially Implemented | Low | Logs are structured and queryable; no routine analysis [Code/IaC] |  |  |
| REL06-BP06 | Reliability | Cannot Determine |  | No periodic monitoring review in repo [NOS] |  |  |
| REL06-BP07 | Reliability | Partially Implemented | Medium | Harness traces only; Lambdas and API not traced (see OPS01-BP04) [Code/IaC] | Enable active tracing |  |
| REL07-BP01 | Reliability | Implemented |  | Lambda, API Gateway and DynamoDB on-demand scale automatically (T:286) [Code/IaC] |  |  |
| REL07-BP02 | Reliability | Implemented |  | Managed services replace impaired capacity [Code/IaC] |  |  |
| REL07-BP03 | Reliability | Implemented |  | On-demand scaling [Code/IaC] |  |  |
| REL07-BP04 | Reliability | Not Implemented | Low | No load-test tooling in repo (grep: 0 real matches) [Code/IaC] | Small k6/Artillery run before sharing widely |  |
| REL08-BP01 | Reliability | Partially Implemented | Low | Deployment documented in tech.md and scripted in deploy.sh; no formal runbook [Docs] |  |  |
| REL08-BP02 | Reliability | Partially Implemented | Low | Manual smoke test and on-demand remote evals; not wired into deployment [Code/IaC] |  |  |
| REL08-BP03 | Reliability | Not Implemented | Low | No fault-injection or resilience test in deployment (0 matches) [Code/IaC] |  |  |
| REL08-BP04 | Reliability | Implemented |  | Versioned Lambdas with `AutoPublishAlias`, SAM redeploy [Code/IaC] |  |  |
| REL08-BP05 | Reliability | Partially Implemented | Medium | Scripted but human-triggered; no pipeline (see OPS03-BP04) [Code/IaC] |  |  |
| REL09-BP01 | Reliability | Not Applicable |  | Inspection data is ephemeral by design: TTL, PITR off (T:301-305) [Docs] Live: PITR `DISABLED`, TTL `ENABLED` [Verified live]; |  | evidence updated |
| REL09-BP02 | Reliability | Not Applicable |  | No backups by design [Docs] |  |  |
| REL09-BP03 | Reliability | Not Applicable |  | No backups by design [Docs] |  |  |
| REL09-BP04 | Reliability | Not Applicable |  | No backups by design [Docs] |  |  |
| REL09-BP05 | Reliability | Not Applicable |  | No backups by design [Docs] |  |  |
| REL10-BP01 | Reliability | Implemented |  | Lambda, DynamoDB, API Gateway are multi-AZ; single Region accepted for standard criticality [Code/IaC] |  |  |
| REL10-BP02 | Reliability | Not Applicable |  | No single-location components [Code/IaC] |  |  |
| REL10-BP03 | Reliability | Partially Implemented | Low | Per-tool functions and roles isolate faults; 0 reserved concurrency so runner, API and 13 evaluator functions share the account pool [Code/IaC] Live: no reserved concurrency on the runner [Verified live]; account limit 1000, 990 unreserved [Verified live]; | Reserved concurrency for the runner | evidence updated |
| REL11-BP01 | Reliability | Partially Implemented | Medium | Failures recorded as FAILED with a fixed reason (InspectionRunner.kt), but nothing detects a run that never reports [Code/IaC] | See finding F-02 |  |
| REL11-BP02 | Reliability | Implemented |  | `eu.` cross-Region inference profile routes model calls across EU Regions (T:20-35) [Code/IaC] |  |  |
| REL11-BP03 | Reliability | Partially Implemented | Medium | Bounded retries and FAILED recording exist, but a runner that dies before recording leaves the inspection ACCEPTED/RUNNING until TTL: no `OnFailure` destination (0), and `GET` has no staleness rule (it does not read `createdAt`, InspectionApiHandler.kt `read`/DynamoRepairStore.kt `snapshot`) [Code/IaC] | See finding F-02 |  |
| REL11-BP04 | Reliability | Not Applicable |  | No control-plane-dependent recovery path [Code/IaC] |  |  |
| REL11-BP05 | Reliability | Not Applicable |  | Not a capacity-constrained or multi-AZ-managed workload [Code/IaC] |  |  |
| REL11-BP06 | Reliability | Partially Implemented | Medium | Alarms cover the runner and API availability signals and publish to a topic [Verified live]; the topic has no subscriber [Verified live] [Code/IaC] | Subscribe a recipient | Not Implemented / Medium → Partially Implemented / Medium |
| REL11-BP07 | Reliability | Cannot Determine |  | No stated availability target or SLO [NOS] | Define a target with the owner |  |
| REL12-BP01 | Reliability | Partially Implemented | Low | docs/operations.md gives steps to investigate a FAILED spike by reason enum, runner errors and throttles [Docs] | Extend to harness and tool failures | Not Implemented / Low → Partially Implemented / Low |
| REL12-BP02 | Reliability | Implemented |  | failure-log.md [Docs] |  |  |
| REL12-BP03 | Reliability | Not Implemented | Low | No scalability/performance test (see REL07-BP04) [Code/IaC] |  |  |
| REL12-BP04 | Reliability | Not Implemented | Low | No chaos engineering (0 matches) [Code/IaC] |  |  |
| REL12-BP05 | Reliability | Partially Implemented | Low | Adversarial runs against the live stack resemble game days but are not scheduled [Docs] |  |  |
| REL13-BP01 | Reliability | Not Implemented | Low | No RTO/RPO stated (grep over docs and README: 0 matches) [Docs] | State RTO/RPO; likely hours/24 h for a suggest-only tool |  |
| REL13-BP02 | Reliability | Partially Implemented | Low | Redeploy from SAM (deploy.sh) is the de-facto strategy but is not declared [Code/IaC] |  |  |
| REL13-BP03 | Reliability | Cannot Determine |  | Depends on the RTO/RPO decision [NOS] |  |  |
| REL13-BP04 | Reliability | Not Applicable |  | No DR site [Docs] |  |  |
| REL13-BP05 | Reliability | Not Applicable |  | No DR automation needed for ephemeral data [Docs] |  |  |
| PERF01-BP01 | Performance efficiency | Partially Implemented | Low | Limits chosen explicitly (T:7-35) but no latency/throughput requirement; template notes the repair budget is 'chosen, not measured' (T:35) [Code/IaC] |  |  |
| PERF01-BP02 | Performance efficiency | Implemented |  | Trade-offs recorded: model choice, `TieredStopAtLevel=1`, token budgets (docs/testing.md, template comments) [Docs] |  |  |
| PERF01-BP03 | Performance efficiency | Partially Implemented | Low | Efficiency KPIs live in eval pillar P4 (offline); none at runtime [Docs] |  |  |
| PERF01-BP04 | Performance efficiency | Not Implemented | Low | No latency or degradation alarms (0 alarms) [Code/IaC] |  |  |
| PERF02-BP01 | Performance efficiency | Implemented |  | Lambda arm64 java25 with SnapStart (T:101-110, T:184-186); AgentCore Harness [Code/IaC] |  |  |
| PERF02-BP02 | Performance efficiency | Partially Implemented | Low | Only default Lambda metrics and AgentCore metrics [Code/IaC] |  |  |
| PERF02-BP03 | Performance efficiency | Partially Implemented | Low | `MemorySize: 1024` for every function including 13 evaluators (T:106), not measured [Code/IaC] | Power Tuning on runner and review |  |
| PERF02-BP04 | Performance efficiency | Implemented |  | Automatic scaling [Code/IaC] |  |  |
| PERF02-BP05 | Performance efficiency | Not Applicable |  | No accelerator workload [Code/IaC] |  |  |
| PERF03-BP01 | Performance efficiency | Implemented |  | DynamoDB for key lookups by inspection id [Code/IaC] |  |  |
| PERF03-BP02 | Performance efficiency | Implemented |  | On-demand, TTL, single table [Code/IaC] |  |  |
| PERF03-BP03 | Performance efficiency | Partially Implemented | Low | Default DynamoDB metrics only [Code/IaC] |  |  |
| PERF03-BP04 | Performance efficiency | Implemented |  | Access limited to GetItem/PutItem/UpdateItem/BatchWriteItem by IAM; no Scan/Query [Code/IaC] |  |  |
| PERF03-BP05 | Performance efficiency | Not Applicable |  | Single-key reads; caching would add no value [Docs] |  |  |
| PERF04-BP01 | Performance efficiency | Not Applicable |  | Serverless endpoints, no network tuning [Code/IaC] |  |  |
| PERF04-BP02 | Performance efficiency | Not Applicable |  | Not applicable to this architecture [Code/IaC] |  |  |
| PERF04-BP03 | Performance efficiency | Not Applicable |  | No hybrid connectivity [Code/IaC] |  |  |
| PERF04-BP04 | Performance efficiency | Not Applicable |  | API Gateway is managed [Code/IaC] |  |  |
| PERF04-BP05 | Performance efficiency | Not Applicable |  | Not applicable [Code/IaC] |  |  |
| PERF04-BP06 | Performance efficiency | Implemented |  | eu-west-1 with `eu.` inference profile, documented availability check (architecture.md §4) [Docs] |  |  |
| PERF04-BP07 | Performance efficiency | Not Applicable |  | Not applicable [Code/IaC] |  |  |
| PERF05-BP01 | Performance efficiency | Partially Implemented | Low | Run logs record tool calls and stop reason; no runtime performance monitoring [Code/IaC] |  |  |
| PERF05-BP02 | Performance efficiency | Implemented |  | Eval pillar P4 efficiency and P6 model comparison (MT-001A/B) [Docs] |  |  |
| PERF05-BP03 | Performance efficiency | Not Implemented | Low | No automated performance remediation (0 alarms) [Code/IaC] |  |  |
| PERF05-BP04 | Performance efficiency | Implemented |  | Kotlin 2.3.20, java25, AWS SDK 1.9.38, harness endpoint tracks current version (T:1412-1418) [Code/IaC] |  |  |
| PERF05-BP05 | Performance efficiency | Partially Implemented | Low | Evals are re-run on prompt/model changes, not at a fixed interval [Docs] |  |  |
| COST01-BP01 | Cost optimization | Partially Implemented | Low | One monthly COST budget exists in the account [Verified live] (not in IaC; thresholds and alert targets not inspected). The agent loop is still bounded by 20 iterations (T:8-12) [Code/IaC] | Declare the budget in the template or record its thresholds | Not Implemented / Medium → Partially Implemented / Low |
| COST01-BP02 | Cost optimization | Partially Implemented | Low | Per-run cost recorded in docs with measured/estimated labels; no target [Docs] |  |  |
| COST01-BP03 | Cost optimization | Not Applicable |  | Single project, no portfolio lifecycle [Docs] |  |  |
| COST01-BP04 | Cost optimization | Implemented |  | Adopts current AgentCore resources; tech.md mandates reading current docs [Docs] |  |  |
| COST02-BP01 | Cost optimization | Not Implemented | Low | 0 `Tags:` in IaC (exhaustive) [Code/IaC] Live: stack has 0 tags [Verified live]; | Stack-level tags | evidence updated |
| COST02-BP02 | Cost optimization | Partially Implemented | Low | EvalCost.kt splits agent and judge cost offline; no runtime per-inspection cost [Code/IaC] |  |  |
| COST02-BP03 | Cost optimization | Partially Implemented | Low | One Cost Anomaly Detection monitor exists in the account [Verified live] (not in IaC; subscription not inspected) [Code/IaC] | Confirm it has a subscriber | Not Implemented / Medium → Partially Implemented / Low |
| COST03-BP01 | Cost optimization | Partially Implemented | Low | SAM template is the inventory; no tags [Code/IaC] |  |  |
| COST03-BP02 | Cost optimization | Implemented |  | TTL, log retention, IaC deletion [Code/IaC] |  |  |
| COST03-BP03 | Cost optimization | Implemented |  | TTL <= 168 h (T:70-77), log retention parameter (T:66-69) [Code/IaC] |  |  |
| COST04-BP01 | Cost optimization | Not Applicable |  | Small payloads, no NAT/VPC [Code/IaC] |  |  |
| COST04-BP02 | Cost optimization | Not Applicable |  | Not material [Code/IaC] |  |  |
| COST04-BP03 | Cost optimization | Not Applicable |  | Not material [Code/IaC] |  |  |
| COST05-BP01 | Cost optimization | Partially Implemented | Low | Cost recorded per run, no per-request cost requirement [Docs] |  |  |
| COST05-BP02 | Cost optimization | Implemented |  | docs/evaluations.md breaks cost down by phase [Docs] |  |  |
| COST05-BP03 | Cost optimization | Partially Implemented | Low | No TCO; pay-per-use positioning (product.md) [Docs] |  |  |
| COST05-BP04 | Cost optimization | Implemented |  | Apache 2.0, no Marketplace models (tech.md rule) [Docs] |  |  |
| COST05-BP05 | Cost optimization | Implemented |  | Model selection recorded, `ExpensiveModelEnabled` gate (T:50-56) [Code/IaC] |  |  |
| COST05-BP06 | Cost optimization | Partially Implemented | Low | Cost reviewed when evals run; not continuous [Docs] |  |  |
| COST06-BP01 | Cost optimization | Partially Implemented | Low | Prices configurable in eval cost model; no pre-deploy model for production [Code/IaC] |  |  |
| COST06-BP02 | Cost optimization | Partially Implemented | Low | Token limits chosen with evidence; Lambda memory not measured (T:106) [Code/IaC] |  |  |
| COST06-BP03 | Cost optimization | Not Applicable |  | Not applicable to Lambda memory at this scale [Code/IaC] |  |  |
| COST06-BP04 | Cost optimization | Implemented |  | One shared evaluator jar, one KMS key, one table [Code/IaC] |  |  |
| COST07-BP01 | Cost optimization | Implemented |  | `PAY_PER_REQUEST` (T:286) and Lambda on-demand fit spiky, low volume [Code/IaC] |  |  |
| COST07-BP02 | Cost optimization | Partially Implemented | Low | Region chosen for model availability and data location, not cost [Docs] |  |  |
| COST07-BP03 | Cost optimization | Not Applicable |  | No third-party agreements [Docs] |  |  |
| COST08-BP01 | Cost optimization | Cannot Determine |  | No demand data in repo [NOS] |  |  |
| COST08-BP02 | Cost optimization | Implemented |  | API throttling (T:78-91), async queue, harness limits [Code/IaC] |  |  |
| COST08-BP03 | Cost optimization | Implemented |  | Everything provisioned on demand [Code/IaC] |  |  |
| COST09-BP01 | Cost optimization | Partially Implemented | Low | Evals re-run only on prompt/model/policy change (testing-and-evals steering); no scheduled workload review [Docs] |  |  |
| COST09-BP02 | Cost optimization | Partially Implemented | Low | Continuous cost notes in failure-log; no routine optimization [Docs] |  |  |
| COST10-BP01 | Cost optimization | Partially Implemented | Low | deploy.sh automates deployment; no scheduled operations automation [Code/IaC] |  |  |
| COST10-BP02 | Cost optimization | Implemented |  | Built with Kiro skills, hooks and specs; product itself is AI-assisted [Docs] |  |  |
| SUS01-BP01 | Sustainability | Partially Implemented | Low | On-demand serverless; no efficiency metrics [Code/IaC] |  |  |
| SUS01-BP02 | Sustainability | Not Implemented | Low | 0 dashboards, so no usage/impact view [Code/IaC] |  |  |
| SUS01-BP03 | Sustainability | Cannot Determine |  | Region chosen for data and model availability; sustainability criteria not stated [NOS] |  |  |
| SUS02-BP01 | Sustainability | Implemented |  | Fully elastic services [Code/IaC] |  |  |
| SUS02-BP02 | Sustainability | Implemented |  | No persistent dev environments; evals run on demand and gated [Docs] |  |  |
| SUS02-BP03 | Sustainability | Partially Implemented | Low | Uniform 1024 MB for all functions (T:106) [Code/IaC] |  |  |
| SUS02-BP04 | Sustainability | Not Applicable |  | No steady baseload [Docs] |  |  |
| SUS03-BP01 | Sustainability | Implemented |  | SnapStart and tiered compilation reduce startup compute [Code/IaC] |  |  |
| SUS03-BP02 | Sustainability | Implemented |  | Async runner and throttling smooth peaks [Code/IaC] |  |  |
| SUS03-BP03 | Sustainability | Implemented |  | Deterministic Kotlin checks run before any model call (structural validation first) [Docs] |  |  |
| SUS03-BP04 | Sustainability | Implemented |  | arm64 Graviton (T:103-104) [Code/IaC] |  |  |
| SUS04-BP01 | Sustainability | Implemented |  | TTL, content-free logs, harness memory disabled (T:1374-1375) [Code/IaC] |  |  |
| SUS04-BP02 | Sustainability | Not Applicable |  | Small JSON payloads [Code/IaC] |  |  |
| SUS04-BP03 | Sustainability | Implemented |  | Minimal footprint: one table, managed services [Code/IaC] |  |  |

Row count check: 261 rows, equal to the manifest total.

## What changed since the first report
23 best practices changed status or risk. Rows that changed only in evidence are marked `evidence updated` in the ledger.

| BP | Title | Before | After | Cause |
|---|---|---|---|---|
| OPS06-BP01 | Create actionable alerts | Not Implemented / High | Partially Implemented / Medium | F-01 fix (template) |
| REL06-BP01 | Monitor all components for the workload (Generation) | Partially Implemented / Medium | Partially Implemented / Low | F-01 fix (template) |
| REL06-BP02 | Define and calculate metrics (Aggregation) | Not Implemented / Medium | Partially Implemented / Low | F-01 fix (template) |
| REL06-BP03 | Send notifications with real-time processing and alarming | Not Implemented / High | Partially Implemented / Medium | F-01 fix (template) |
| REL06-BP04 | Automate responses to alarms | Not Implemented / Medium | Not Implemented / Low | F-01 fix (template) |
| REL11-BP06 | Send notifications when events impact availability | Not Implemented / Medium | Partially Implemented / Medium | F-01 fix (template) |
| OPS02-BP02 | Create actionable insights with dashboards | Not Implemented / Medium | Partially Implemented / Low | F-01 fix (template) |
| SEC04-BP02 | Prepare metrics, alarms, and dashboards | Not Implemented / Medium | Partially Implemented / Medium | F-01 fix (template) |
| REL01-BP04 | Monitor and manage quotas | Not Implemented / Low | Partially Implemented / Low | F-01 fix (template) |
| OPS01-BP01 | Develop application telemetry | Partially Implemented / Medium | Partially Implemented / Low | F-01 fix (template) |
| OPS05-BP01 | Develop and test runbooks to perform procedures | Not Implemented / Low | Partially Implemented / Low | Docs (operations.md) |
| OPS05-BP02 | Develop and test playbooks to respond to incidents | Not Implemented / Low | Partially Implemented / Low | Docs (operations.md) |
| REL12-BP01 | Use playbooks to investigate failures | Not Implemented / Low | Partially Implemented / Low | Docs (operations.md) |
| COST01-BP01 | Establish cloud budgets and forecasts | Not Implemented / Medium | Partially Implemented / Low | Live account check |
| COST02-BP03 | Monitor cost proactively | Not Implemented / Medium | Partially Implemented / Low | Live account check |
| FND06-BP03 | Configure billing and cost management tools | Cannot Determine | Partially Implemented / Low | Live account check |
| FND01-BP01 | Establish management account and organizational structure | Cannot Determine | Not Implemented / Low | Live account check |
| FND02-BP01 | Protect account root users, and establish alternate contacts | Cannot Determine | Partially Implemented / Low | Live account check |
| FND02-BP09 | Establish a process to continually review and refine permissions | Cannot Determine | Not Implemented / Low | Live account check |
| FND03-BP03 | Establish centralized event monitoring and response | Cannot Determine | Not Implemented / Low | Live account check |
| FND05-BP03 | Configure audit logging of cloud operations | Cannot Determine | Not Implemented / Medium | Live account check |
| FND05-BP05 | Maintain an auditable cloud inventory record | Cannot Determine | Not Implemented / Low | Live account check |
| FND05-BP07 | Implement threat detection mechanisms | Cannot Determine | Not Implemented / Medium | Live account check |

**Reading it.** The F-01 fix accounts for the improvement in Operational excellence, Reliability and Security (alerting, metrics, dashboard). Three rows (OPS05-BP01/02, REL12-BP01) improved because `docs/operations.md` was written as part of the fix. Ten rows in Cloud Foundations and Cost moved because live checks replaced "Cannot Determine" (eight rows) or "no budget in IaC" (two rows) with what the account actually has.

**Not changed, on purpose.** OPS06-BP02, REL11-BP03, REL04-BP04 and REL05-BP04 (F-02, dead runner) keep their status. The live runner has no `OnFailure` destination and no event age limit. OPS01-BP04 (tracing) and SEC04-BP01 (API logs, one unencrypted log group) keep their status; live checks confirm tracing is `PassThrough` on all 22 functions.

## Residual and new findings

### N-01 (High until removed) — the demo fault policy is still on the live runner role  [Verified live]
- **Evidence**: `list-role-policies` on `examspector-inspection-runner-role` returns `examspector-demo-fault`. Its statement is a single `Deny` on `bedrock-agentcore:InvokeHarness` and `bedrock-agentcore:InvokeAgentRuntime`. `scripts/wa-demo/fault.sh status` prints `ON`. The last alarm state change was `ALARM` to `OK` at 20:50 local; the check ran at 23:14.
- **Impact x Likelihood**: High x High while attached: every new inspection ends `FAILED`. It is a deny-only policy, so it cannot widen access, which is why this is availability and honesty risk, not a security-permission risk. The alarm is `OK`, most likely because no inspection has been submitted since the last recovery (inferred, not checked). The next submission should raise the alarm.
- **Why it matters for the submission**: spec 07 lists "Fault policy confirmed absent at the end" as a definition-of-done item, and `docs/operations.md` says it "must never be left on".
- **Fix** (not run by this review, it is read-only): `DEMO_FAULT_CONFIRM=yes scripts/wa-demo/fault.sh off`, then `scripts/wa-demo/fault.sh status` must print `OFF`.
- **Effort**: 1 minute.

### N-02 (Medium) — alarms notify a topic with no subscriber  [Verified live]
`examspector-alerts` is KMS-encrypted `[Verified live]` and alarm actions run `Successfully executed`, but `SubscriptionsConfirmed` and `SubscriptionsPending` are both 0 and `list-subscriptions` finds none. The email subscription is optional by design (`AlarmNotificationEmail` defaults to empty), so the stack as deployed alerts nobody. OPS06-BP01, REL06-BP03 and REL11-BP06 stay Partially Implemented for this reason. Fix: redeploy with `AlarmNotificationEmail` on the command line (never in a file) and confirm the email, or subscribe a chat endpoint. Effort: 5 minutes.

### F-01 (was High) — residual, now Medium
Resolved for failed inspections, runner errors, runner throttles and API 5XX. Still open: no alarm on policy denials, guardrail findings, Bedrock errors or latency (SEC04-BP02, PERF01-BP04), no EMF duration or verdict metrics (REL06-BP02), no synthetic check, so an idle or broken system looks like `OK` (N-01 shows this). Note also that `TreatMissingData: notBreaching` is the right choice here, and it is exactly why a silent system reads healthy.

### N-03 (Medium) — no account-level audit or threat-detection baseline in eu-west-1  [Verified live]
`describe-trails` returns 0 trails (only the 90-day event history exists), GuardDuty has 0 detectors, no Config recorder, no Access Analyzer, Inspector Lambda scanning is `DISABLED`, Security Hub is not enabled, and AWS Organizations is not in use. Affects FND05-BP03/05/07/08, FND02-BP09, FND03-BP03, FND01-BP01, SEC06-BP01. Acceptable for a single-owner demo account, not for anything shared. Fix: a multi-Region trail with log-file validation and a CMK, GuardDuty, Inspector Lambda scanning, Access Analyzer. These are account settings, not part of this stack. Effort: 1 hour.

### Findings carried over, status after the re-check
| ID | Title | After | Note |
|---|---|---|---|
| F-02 | A dead runner leaves an inspection `ACCEPTED`/`RUNNING` until TTL | **Open, Medium** | Live runner has no `OnFailure`, no event age limit. `docs/operations.md` now lists it as a known gap. The new alarms may fire on a runner crash (Errors), but a silent drop is still invisible |
| F-03 | No tracing, no API access logs | Open, Medium | Live: tracing `PassThrough` on 22 of 22 functions, stage `prod` has no access logs `[Verified live]` |
| F-04 | Manual, all-at-once deployment | Open, Medium | The prerequisite for alarm-driven rollback (alarms) now exists; `DeploymentPreference` still 0 |
| F-05 | No dependency or code scanning | Open, Medium | Inspector Lambda scanning `DISABLED` live |
| F-06 | No budget or cost anomaly monitoring | **Reduced to Low** | A monthly budget and an anomaly monitor exist `[Verified live]`; not in IaC, thresholds and subscribers not inspected |
| F-07 | `ReviewFunction` role and log group off the repo standard | Open, Low | Live: managed `AWSLambdaBasicExecutionRole`; log group `/aws/lambda/examspector-review` has no KMS key |
| F-08 | No runbooks or playbooks | **Partly addressed, Low** | `docs/operations.md` covers the four alarms and rollback; its status line is stale ("not yet verified on a deployed stack") |
| F-09 | No tags | Open, Low | Live: stack has 0 tags |
| F-10 | Tracked build outputs | **In progress** | The index now holds the deletions of `bin/`, `.jqwik-database` and the `.pyc` (staged, 0 tracked build outputs by `git ls-files`), but they are **not committed**; `HEAD` still carries them. Status of OPS03-BP03 not changed until committed |
| F-11 | No reserved concurrency; event age at 6 h default | Open, Low | Confirmed live |
| F-12 | No load, chaos or RTO/RPO statement | Open, Low | Unchanged |

## Cross-Pillar Trade-offs
- **Reliability vs Security, again (F-02).** Retries stay off on purpose. The alarms make a recorded failure visible; they do not catch an unrecorded one.
- **Observability vs content-free logging.** The new metrics are counts derived from log lines that carry only ids, reasons and statuses, so the content-free rule is respected. Any future EMF dimension must follow the same rule.
- **Observability vs least privilege.** The CloudWatch key statement is the narrow kind: one service principal, `aws:SourceAccount`, an alarm-name `aws:SourceArn` pattern, and only `Decrypt` and `GenerateDataKey*`. No wildcard principal was added.
- **Cost vs Reliability.** Four alarms, a dashboard and three metrics add a small recurring cost. The article should not quote a figure that was not measured; use the pricing page for the number or label it estimated.

## Prioritize Improvements — Eisenhower Matrix
| Quadrant | Findings |
|---|---|
| **Do First** (High importance, Low effort) | **N-01** remove the fault policy; **N-02** add a subscriber; F-03 tracing and API logs; F-07 role and log group; F-09 tags; F-10 commit the untracking |
| **Plan** (High importance, High effort) | F-02 terminal-state guarantee; F-04 safe deploys; F-05 scanning; N-03 account baseline |
| **Delegate** (Low importance, Low effort) | F-06 confirm budget and monitor subscribers, then declare them in IaC; F-08 finish the runbook; F-11 concurrency and event age |
| **Defer** (Low importance, High effort) | F-12 |

### SMART goals (Do First)
| Finding | Goal | Check |
|---|---|---|
| N-01 | Fault policy removed today | `fault.sh status` prints `OFF`; `list-role-policies` returns no `examspector-demo-fault` |
| N-02 | One confirmed subscription by the next deploy | `SubscriptionsConfirmed` is 1 |
| F-10 | Untracking committed this week | `git ls-tree -r HEAD --name-only | grep -c /bin/` equals 0 |
| F-03 | 22 of 22 functions traced, API access log present by next deploy | contract test, `get-function-configuration` shows `Active` |

## Next Steps
1. Remove the demo fault policy (N-01) and verify `OFF`.
2. Subscribe a recipient to `examspector-alerts` (N-02). If you want the article to say "I received the notification", do this first and record it (spec task 8.3).
3. Update the status line in `docs/operations.md`: the alarms are now verified on a deployed stack.
4. Commit the staged untracking (F-10) in its own commit.
5. Then F-02, the next real reliability gap.

Would you like me to:
- Deep-dive into a specific pillar with expanded analysis?
- Generate IaC templates to remediate a specific finding?
- Create a migration plan for a specific architectural change?
- Compare your workload against a specific WA Lens in detail?
- Generate automated checks (Config rules, custom metrics) for ongoing compliance?
- Produce a WA Tool import for tracking in the AWS console?
