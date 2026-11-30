# ExamSpector

A managed agent that investigates, repairs and revalidates multiple-choice exam questions under
deterministically enforced review policies.

> **Current state: foundation only. The agent layer is not built yet, and nothing is deployed.**
> This repository is Feature 1 of four (see [`docs/delivery-plan.md`](docs/delivery-plan.md)). Today
> the working tree is the inherited QuestionDoctor review service, renamed to ExamSpector. There is
> no Managed Harness, no AgentCore Gateway, no policy engine and no repair flow in the code yet.
> Everything under "The job" is design, not shipped behaviour.

## The job

ExamSpector has one defined job: given a multiple-choice exam question with its answer options and marked
answer key (and optional reference material), **investigate** what is wrong with the question, the options
or the key, **propose a complete corrected question**,
**revalidate** that proposal, and return both its findings and the suggested fix, with a verdict saying
whether the fix was proven (`REPAIRED`) or what remains open (`UNRESOLVED`). It runs as an agent on the **Amazon Bedrock AgentCore Managed Harness**, inside a
boundary the agent cannot talk its way past.

Planned outcomes, computed by application code and not by the agent's prose:

- `REPAIRED`: a revalidated corrected question, with a diff against the original.
- `UNRESOLVED`: the repair attempt failed validation or ran out of budget; unresolved findings returned.
- `REVIEW_ONLY`: nothing required repair; the review is returned.

The design, the rule-enforcement table and the topology diagram are in
[`docs/architecture.md`](docs/architecture.md). The hackathon requirements this maps to are in
[`docs/hackathon-requirements.md`](docs/hackathon-requirements.md).

## What exists today

The only working functionality is the **inherited QuestionDoctor review engine**: a stateless Kotlin
serverless service that reviews one exam question across independent dimensions (factual correctness,
clarity, answer and distractor quality, difficulty, exam style, and, when context is supplied,
learning-objective alignment and reference support) with Amazon Bedrock, returning a structured
report with an explicit evidence basis on each assessment. It is exposed as `POST /v1/reviews`.

This is **not** new agent functionality. It is carried over unchanged in behaviour, and it is
intended to become the agent's first tool (`review_question`).

## What is planned (not yet built)

| Area | Status |
|---|---|
| Repair domain model and deterministic decision core | Planned, Feature 1 |
| Five Kotlin tool Lambdas behind an AgentCore Gateway | Planned, Feature 1 |
| Gateway, policy engine, Harness and execution role in SAM | Planned, Feature 1 |
| Orchestrator and `/v1/inspections` API | Planned, Feature 1 |
| Agent behaviour: system prompt, investigation, repair flow, approval | Planned, Feature 2 |
| Evaluation suite and adversarial scenarios | Planned, Feature 3 |
| Deployment, article, public submission | Planned, Feature 4 |

Nothing in this table has been deployed or run against AWS.

## Architecture (as implemented today)

Clean architecture, Gradle multi-module, dependencies pointing inward only:

```
software/
├── domain/              # Pure review model + honesty/consistency rules (no infra deps)
├── application/         # Use cases + ports (AiReviewPort, ReviewQuestionUseCase)
└── infra/aws/
    ├── core/            # Shared Koin/Bedrock config, kill switches
    ├── api/             # API Gateway Lambda handler, validation, mapping, serialization
    └── review/          # Bedrock review adapter + prompt loading
```

The current request path is API Gateway (`AWS_IAM`, SigV4) to the review Lambda (ARM64, SnapStart L1,
Java 25) to Amazon Bedrock. It is stateless; nothing is persisted. The target agent architecture is
described in [`docs/architecture.md`](docs/architecture.md).

## Build and test

```bash
./gradlew build        # compile + run all unit/property tests
./gradlew test         # tests only
```

## Deploy (manual, inherited review service only)

There is no pipeline. The `deploy.sh` wrapper targets the `exam-spector` stack and no other. It
deploys only the inherited review service, since no agent infrastructure exists yet.

**Prerequisites:** AWS CLI configured with credentials, the SAM CLI, and JDK 25.

```bash
./deploy.sh              # clean build → sam build → sam deploy (confirms the changeset)
./deploy.sh --skip-build # reuse the existing fat JAR, skip the Gradle build
./deploy.sh --yes        # deploy without the interactive changeset confirmation
./deploy.sh --guided     # sam deploy --guided (use this for the first-ever deploy)
```

Credentials and region (default `eu-west-1`) come from your shell. Callers sign requests with AWS
credentials (SigV4) and need `execute-api:Invoke` on the API.

To validate infrastructure changes before deploying:

```bash
cd deployment/aws/sam && sam validate --lint
```

## API

The only endpoint today is `POST /v1/reviews`. The contract is documented in
[`docs/api/openapi.yaml`](docs/api/openapi.yaml).

## Derivation and attribution

ExamSpector is derived from
[QuestionDoctor](https://github.com/elenavanengelenmaslova/question-doctor), licensed under the
Apache License 2.0. The review engine described above (domain model, `ReviewQuestionUseCase`, the
Bedrock review adapter, prompts and the `/v1/reviews` endpoint) is inherited from QuestionDoctor and
is not new ExamSpector agent functionality; it becomes the agent's first tool. See [NOTICE](NOTICE).

### Module provenance

Every Gradle module, marked **inherited** (carried over from QuestionDoctor, unchanged in role) or
**new** (ExamSpector agent work). Inherited modules are review-engine components, not agent
functionality. Agent modules may depend on inherited modules; inherited modules never depend on
agent modules.

| Module | Status | Note |
|---|---|---|
| `software:domain` | Inherited | Pure review model and honesty/consistency rules. |
| `software:application` | Inherited | `ReviewQuestionUseCase`, `AiReviewPort`, structural validation. |
| `software:infra:aws:core` | Inherited | Shared Koin/Bedrock config and kill switches. |
| `software:infra:aws:review` | Inherited | Bedrock review adapter and prompt loading. |
| `software:infra:aws:api` | Inherited | `/v1/reviews` Lambda handler, validation, mapping. |
| `software:agent:domain` | New (planned) | Repair domain model: proposals, findings, verdicts, citations. |
| `software:agent:application` | New (planned) | Deterministic decision core and agent ports. |
| `software:infra:aws:agent-store` | New (planned) | DynamoDB inspection store adapter. |
| `software:infra:aws:agent-tools` | New (planned) | Tool Lambda handlers exposed through AgentCore Gateway. |
| `software:infra:aws:agent-orchestrator` | New (planned) | Inspection API and runner handlers. |

Planned modules are not yet in `settings.gradle.kts`; the table will be updated as each is added.

## License

Apache License 2.0 — see [LICENSE](LICENSE) and [NOTICE](NOTICE).
