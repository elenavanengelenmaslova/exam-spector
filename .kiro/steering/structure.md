---
inclusion: always
---

# ExamSpector — Project Structure

Mirrors the clean-architecture, capability-organised layout of
[MockNest Serverless](../../../mocknest-serverless-recovered) and
[Examspresso](../../../examspresso).

## Gradle Multi-Module Layout (Stage 1 target)

```
exam-spector/
├── software/                          # Business logic and application code
│   ├── domain/                        # Pure review model and rules
│   │   └── src/main/kotlin/nl/vintik/examspector/domain/
│   ├── application/                   # Use cases, ports, deterministic agent decision core
│   │   └── src/main/kotlin/nl/vintik/examspector/application/
│   └── infra/
│       └── aws/
│           ├── core/                  # Shared AWS config, Koin modules, Bedrock client config
│           ├── api/                   # API Gateway Lambda handler (review endpoint)
│           └── review/                # Bedrock review adapter + prompt loading
├── deployment/
│   └── aws/
│       └── sam/                       # template.yaml, samconfig.toml
├── docs/
│   ├── api/                           # OpenAPI spec
│   ├── architecture/                  # Diagrams
│   └── adr/                           # Architecture Decision Records
├── frontend/                          # (Stage 3, if a UI is built) free stack choice — React/TS/Vite suggested, NOT Kotlin
├── .github/                           # (Stage 2) workflows, dependabot
├── .kiro/
│   ├── steering/                      # This guidance
│   ├── settings/                      # MCP config
│   ├── hooks/                         # Agent hooks
│   └── specs/                         # Feature specs
├── build.gradle.kts
├── settings.gradle.kts
├── gradle.properties
└── README.md
```

> `.github/` workflows arrive in **Stage 2** (no pipelines in Stage 1). S3/DynamoDB modules appear
> only if a later stage needs persistence — Stage 1 review is stateless.

## Base Package

`nl.vintik.examspector`

```
nl.vintik.examspector.domain.model        # QuestionUnderReview, ReviewReport, Assessment, ...
nl.vintik.examspector.domain.rule          # Pure invariants (evidence-basis/confidence, etc.)

nl.vintik.examspector.application.usecase  # ReviewQuestionUseCase
nl.vintik.examspector.application.port     # AiReviewPort, (Stage 2) RulePolicyPort, ReferencePort

nl.vintik.examspector.infra.aws.core       # Shared AWS/Koin/Bedrock config
nl.vintik.examspector.infra.aws.api        # API Gateway handler, request/response mapping
nl.vintik.examspector.infra.aws.review     # Bedrock adapter, prompt builder
```

## Module Responsibilities

### software:domain
Pure review model. Zero infrastructure dependencies (Kotlin stdlib + `kotlinx-serialization-json` only).
Contains the domain types from `product.md` and the honesty/consistency rules (e.g. an
`INSUFFICIENT_BASIS` assessment may not be high-confidence; the seven dimensions stay independent).

### software:application
Use cases and ports. `ReviewQuestionUseCase` orchestrates the per-dimension review: it always runs the
five general dimensions and conditionally runs objective-alignment and reference-support when the
`ExamContext` supplies the relevant material. Depends on domain and coroutines only — **no agent
framework**. Also holds the deterministic agent decision core (repair decision, retry budget,
revalidation gate, evidence ledger, review scope, final verdict): pure Kotlin that
computes mandatory outcomes from tool results so no prompt can talk its way past them.

### software:infra:aws:core
Shared AWS infrastructure: Bedrock client config, Koin modules binding ports to implementations,
environment-variable configuration. Depends on domain, application, AWS SDK, Koin.

### software:infra:aws:api
API Gateway Lambda handler(s): request/response mapping, input validation, error formatting. Java 25,
ARM64, SnapStart L1, least-privilege IAM.

### software:infra:aws:review
Bedrock review adapter implementing `AiReviewPort`, plus the prompt builder that loads templates from
`src/main/resources/prompts/` and enforces the JSON output schema + honesty rules.

## Clean Architecture Diagram

```mermaid
flowchart TB
    subgraph Domain
        D1[Review Models]
        D2[Honesty & Consistency Rules]
    end
    subgraph Application
        A1[ReviewQuestionUseCase]
        A2[Ports: AiReviewPort, ...]
    end
    subgraph Infrastructure
        I1[infra:aws:core - Koin, Bedrock config]
        I2[infra:aws:api - Lambda handler]
        I3[infra:aws:review - Bedrock adapter + prompts]
    end
    A1 --> D1
    A1 --> D2
    A1 --> A2
    I1 --> A2
    I2 --> I1
    I3 --> I1
```

## AWS Solution Design (Stage 1)

```mermaid
graph TB
    Client[Caller: content team / question generator]
    APIGW[API Gateway REST API]
    L[Review Lambda ARM64 + SnapStart L1]
    BR[Amazon Bedrock structured review prompts]
    CW[CloudWatch Logs]

    Client -->|POST /review| APIGW
    APIGW --> L
    L -->|per-dimension prompts| BR
    L -.->|logs| CW
```

Stage 1 is stateless: the request carries the question and optional exam context, the Lambda runs the
per-dimension review via Bedrock, and returns the `ReviewReport`. No database, no stored submissions.

## Package Organization Guidelines

- Domain models and rules in `software:domain` — never add AWS dependencies here
- Ports and use cases in `software:application`
- Shared Koin modules / Bedrock client config in `software:infra:aws:core`
- Lambda handler in `infra:aws:api`; Bedrock adapter + prompts in `infra:aws:review`
- Dependencies flow infra → application → domain, never the reverse
- `internal` visibility for implementation details within a module

## SAM Deployment Structure

```
deployment/aws/sam/
├── template.yaml          # Review Lambda, API Gateway, IAM, CloudWatch log group, kill switches
└── samconfig.toml
```

Stage 1 deploys manually: `sam build && sam deploy` from a developer machine. Run
`sam validate --lint` after any template change (see `tech.md`).
</text>
