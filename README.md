# ExamSpector

**Catch flawed exam questions before your candidates do. Find what's wrong. Suggest a fix.**

An agent on the **Amazon Bedrock AgentCore managed harness** that investigates a multiple-choice exam question,
proposes a complete corrected version, revalidates it, and returns a verdict computed by deterministic Kotlin code
from the tool results, not taken from the agent's answer.

> **Current state:** built and deployed (eu-west-1), stress-tested and evaluated. The write-up, with every result and
> every failure, is [`docs/hackathon/submission.md`](docs/hackathon/submission.md).

## The job

Given a question, its options, the marked answer key and optional reference chunks, ExamSpector returns:

- `REPAIRED`: a complete correction passed structural validation and a full re-review, with no failed or denied tool call.
- `UNRESOLVED`: a repair was needed but could not be proven. The proposal is still returned, with every open finding.
- `REVIEW_ONLY`: nothing needed repair.

It only suggests: it never approves, publishes or changes the original question.

## How it works

- **Harness**: the AgentCore managed harness runs the loop with Amazon Nova Pro, an explicit four-tool allowlist and
  explicit iteration, token and time limits.
- **Tools**: four Kotlin Lambdas behind one AgentCore Gateway: `validate_question_structure` (deterministic),
  `review_question` (calls a model), `fetch_reference_chunk` (deterministic, `GetItem` only),
  `revalidate_corrected_question` (calls a model).
- **Policy**: Cedar policies in Policy in AgentCore, mode `ENFORCE`, default deny.
- **Verdict code**: deterministic Kotlin in the runner computes the report and verdict from the tool results.
- **API**: `POST /v1/inspections` (returns `202` and an id) and `GET /v1/inspections/{id}`, IAM (SigV4) only.
  `POST /v1/reviews` is a stateless review endpoint.
- **Store**: one KMS-encrypted DynamoDB table with a TTL on every item.

Rules and how each is enforced: [`docs/agent-policies.md`](docs/agent-policies.md),
[`docs/architecture.md`](docs/architecture.md). Diagram: [`docs/architecture/exam-spector-architecture.svg`](docs/architecture/exam-spector-architecture.svg).

## Evidence

- Evaluation runs and costs: [`docs/evaluations.md`](docs/evaluations.md)
- Every observed failure, its root cause and fix: [`docs/failure-log.md`](docs/failure-log.md)
- Stress-test reports: [`docs/hackathon/evidence/`](docs/hackathon/evidence/)
- Before/after demo videos: [`docs/demo/03-testing-and-evaluations/`](docs/demo/03-testing-and-evaluations/)
- Testing approach: [`docs/testing.md`](docs/testing.md)

## Modules

| Module | Role |
|---|---|
| `software:domain`, `software:application` | Review model, honesty rules, review use case and ports |
| `software:agent:domain`, `software:agent:application` | Repair model and the deterministic verdict code |
| `software:infra:aws:core`, `api`, `review` | Shared AWS config, `/v1/reviews` handler, Bedrock review adapter and prompts |
| `software:infra:aws:agent-tools` | The four Gateway tool Lambdas |
| `software:infra:aws:agent-store` | DynamoDB inspection store |
| `software:infra:aws:agent-orchestrator` | Inspection API and runner |
| `software:infra:aws:agent-evaluators` | Code-based evaluators for AgentCore Evaluations |
| `software:eval`, `eval-bedrock`, `eval-aws` | Eval suites, judge calibration and their AWS adapters |

## Build and test

```bash
./gradlew build testLocal   # unit, property, path and configuration-contract tests; no model, no AWS
```

Remote evals call real Bedrock and AgentCore and cost money. They are gated by environment variables and run with
dedicated tasks (`evalPrompts`, `evalAgent`, `evalAdversarial`, `evalJudgeCalibration`, `evalModelComparison`).

## Deploy (manual)

There is no pipeline. Prerequisites: AWS CLI with credentials, the SAM CLI, JDK 25.

```bash
./deploy.sh              # build the Lambda jars, then sam deploy (confirms the changeset)
./deploy.sh --guided     # first-ever deploy
cd deployment/aws/sam && sam validate --lint
```

## Derivation and attribution

ExamSpector's review engine (`review_question` and `POST /v1/reviews`) derives from an earlier review service by the
same author, licensed under the Apache License 2.0. See [NOTICE](NOTICE).

## License

Apache License 2.0. See [LICENSE](LICENSE) and [NOTICE](NOTICE).
