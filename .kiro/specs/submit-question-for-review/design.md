# Design Document

## Overview

This feature builds the HTTP/infrastructure edge of Stage 1: the public REST entry point
`POST /v1/reviews`. A caller submits a multiple-choice question (optionally with target-exam context);
the Review_API authenticates and bounds the request at the API Gateway edge, validates the body
server-side, maps the API-facing request onto the existing `QuestionUnderReview` domain model, runs the
existing `ReviewQuestionUseCase`, and returns the `ReviewReport` as JSON. A kill switch can disable
AI review without a redeploy. The endpoint is documented with an OpenAPI 3.x specification.

The design lives in `software:infra:aws:api` (handler, DTOs, mapping, validation, error formatting,
kill-switch gate, SnapStart priming) and `software:infra:aws:core` (shared config and Koin wiring),
with SAM changes in `deployment/aws/sam/template.yaml` and the contract in `docs/api/`. It does **not**
redesign the domain or application layers — `QuestionUnderReview`, `QuestionOption`, `QuestionFormat`,
`ExamContext`, `DifficultyLevel`, `DepthOfKnowledge`, `ReviewReport`, `Assessment`, `ReviewDimension`,
`Verdict`, `EvidenceBasis`, `Suggestion`, `ReviewQuestionUseCase`, and `AiReviewPort` already exist and
are consumed as-is.

The existing `software:infra:aws:api` scaffolding (a thin `{"question": …}` request at `/review`) is
**superseded** by this design: the public contract becomes a flat `Review_Request` at `/v1/reviews`
with its own API-facing format names, full server-side validation, an edge kill-switch gate, and
SnapStart priming. Those changes are enumerated in Components and Interfaces.

### Scope

| In scope | Out of scope |
| --- | --- |
| `Review_Request` / `Review_Response` / `Error_Response` DTOs (`@Serializable`) | Domain/application model changes |
| DTO → domain mapping (incl. `SINGLE_ANSWER`/`MULTIPLE_ANSWER` ⇄ `QuestionFormat`) | The Bedrock adapter's model invocation (separate feature) |
| Server-side structural validation before the use case | Persistence (Stage 1 is stateless) |
| Consistent `{"error": …}` envelope and status mapping | CI/CD pipelines (Stage 2) |
| Kill-switch gate at the start of the workflow | Agent-based / exam-specific rule policies (Stage 2) |
| API Gateway edge concerns (auth, throttle, size, media type) | Result-display UI (Stage 3) |
| Lambda runtime: ARM64, SnapStart L1, Java 25, priming hook | |
| Koin DI wiring (`KoinBootstrap`) | |
| OpenAPI 3.x specification | |
| SAM template changes | |

### Requirement coverage map

| Requirement | Where addressed |
| --- | --- |
| R1 Expose the review endpoint | API Gateway route, handler entry, media-type/parse/size/success paths |
| R2 Both question formats | `QuestionFormatDto` + format mapping |
| R3 Accept question content | `ReviewRequest`/`AnswerOptionDto` + `RequestMapper` |
| R4 Validate stem and options | `ReviewRequestValidator` |
| R5 Correct-answer counts per format | `ReviewRequestValidator` (format-aware) |
| R6 Optional exam context | `ExamContextDto` + validator + mapper |
| R7 Structured review response | `ReviewResponse` serialization of `ReviewReport` |
| R8 Kill switches | `KillSwitchGate` + `Environment` |
| R9 Consistent error shape | `ErrorResponse` + `ErrorResponder` status mapping |
| R10 Edge security and limits | API Gateway auth/usage plan/size + server-side validation order |
| R11 Private, untrusted data | No persistence, content-free logging, server-owned AI params |
| R12 OpenAPI | `docs/api/openapi.yaml` |

## Architecture

### Request flow

```mermaid
flowchart TB
    Client[Exam creator / question generator]
    subgraph Edge[API Gateway REST API - prod stage]
      Auth[API key check -> 403]
      Rate[Usage plan throttle -> 429]
      Size[256 KB payload limit -> 413]
      Route[POST /v1/reviews]
    end
    subgraph Lambda[Review Lambda - ARM64 + SnapStart L1]
      Media[Media-type check -> 415]
      Kill[KillSwitchGate -> 503]
      Parse[JSON parse -> 400 parse error]
      Validate[ReviewRequestValidator -> 400 field error]
      Map[RequestMapper -> QuestionUnderReview]
      UseCase[ReviewQuestionUseCase]
      Serialize[ReviewResponse serialize -> 500 on failure]
    end
    BR[Amazon Bedrock - server-owned model]
    CW[CloudWatch Logs - no payload content]

    Client --> Auth --> Rate --> Size --> Route --> Media --> Kill --> Parse --> Validate --> Map --> UseCase --> Serialize
    UseCase -->|per-dimension, only if enabled| BR
    Lambda -.->|ids, dimensions, verdicts, metrics only| CW
```

The edge checks (auth 403, rate 429, size 413) are enforced by API Gateway **before** the Lambda is
invoked (Requirement 10.1–10.3). Everything from the media-type check inward runs in the handler.

### Handler pipeline ordering (normative)

The handler is a fixed, short-circuiting pipeline. Order matters for several acceptance criteria:

1. **Media type** — if `Content-Type` media type is not `application/json` → `415` (R1.2). Checked
   first so a wrong content type never reaches the parser.
2. **Kill switch** — if `AI_REVIEW_ENABLED` is any value other than `true` (and not absent/empty) →
   `503` with zero Bedrock calls (R8.1, R8.2). Placed before parsing and validation so a disabled
   service does no work and cannot call Bedrock.
3. **Parse** — decode the body as `Review_Request`. Malformed JSON → `400` parse error and **no schema
   validation** (R1.3, R1.7, R9.2). This short-circuit is why parsing precedes validation.
4. **Validate** — structural/field validation (R4, R5, R6 bounds, R2.3 format). First failure → `400`
   with a field-naming message (R9.4, R10.5). No use-case call on failure.
5. **Map** — DTO → `QuestionUnderReview`, including format-name reconciliation (R2.1/R2.2) and exam
   context (R6).
6. **Invoke** — `ReviewQuestionUseCase.execute(question)` (bridged from `suspend` via `runBlocking`).
7. **Serialize** — encode the `ReviewReport` into a `Review_Response`; serialization failure → `500`
   with no partial report and no internal detail (R7.7, R9.3).

Any uncaught internal fault anywhere in steps 3–7 maps to `500` with a generic message (R9.3).

> **Edge vs. Lambda for 413 and 415.** The 256 KB size limit (R10.3/R1.4) is enforced at the API
> Gateway edge so an oversized body is rejected before the Lambda runs and before the body is parsed.
> The handler keeps a defensive media-type check (415) because API Gateway content-type handling is
> permissive; the handler is the component that guarantees R1.2. Both behaviours are documented in the
> OpenAPI spec regardless of which layer enforces them.

### Module responsibilities

```mermaid
flowchart LR
    subgraph api[software:infra:aws:api]
      H[ReviewHandler]
      D[DTOs: ReviewRequest / AnswerOptionDto / ExamContextDto / ReviewResponse / ErrorResponse]
      V[ReviewRequestValidator]
      M[RequestMapper]
      E[ErrorResponder]
      P[ReviewPriming - CRaC Resource]
      KB[KoinBootstrap]
    end
    subgraph core[software:infra:aws:core]
      Env[Environment]
      KG[KillSwitchGate]
      CM[coreModule]
    end
    subgraph app[software:application]
      UC[ReviewQuestionUseCase]
      Port[AiReviewPort]
    end
    subgraph review[software:infra:aws:review]
      BA[BedrockReviewAdapter]
    end
    H --> V --> M --> UC
    H --> E
    H --> KG
    KB --> CM
    KB --> BA
    P --> KB
    UC --> Port
    BA -.binds.-> Port
```

`KillSwitchGate` lives in `core` so the kill-switch semantics are shared and testable without the AWS
Lambda types. Everything AWS-specific (Lambda handler, API Gateway event mapping, SDK clients) stays in
`infra:aws:*`, honouring the clean-architecture rule that cloud SDKs never leak inward.

## Components and Interfaces

### 1. Request/response DTOs (`infra:aws:api`, package `…api.dto`)

All DTOs are `kotlinx.serialization` `@Serializable`. They are a **separate, stable public contract**
from the domain models — the domain may be renamed without breaking the API. The current
`ReviewDtos.kt` (`ReviewRequest(question=…)` / `ReviewResponse(report=…)`) is replaced by the flat
shape below.

```kotlin
@Serializable
data class ReviewRequest(
    val stem: String? = null,
    val options: List<AnswerOptionDto>? = null,
    val format: String? = null,            // raw; validated against QuestionFormatDto (R2.3)
    val examContext: ExamContextDto? = null,
)

@Serializable
data class AnswerOptionDto(
    val id: String? = null,
    val text: String? = null,
    val isCorrect: Boolean? = null,
    val explanation: String? = null,
)

@Serializable
data class ExamContextDto(
    val examName: String? = null,
    val examCode: String? = null,
    val targetDifficulty: String? = null,  // raw; validated against DifficultyLevel (R6.8)
    val objective: String? = null,
    val styleGuidelines: String? = null,
    val referenceMaterial: List<String>? = null,
)
```

Design decisions and their rationale:

- **Every scalar is nullable with a `null` default.** Absent fields must be *validation* failures with
  a field-naming message (R4.1, R4.3, R2.3), not *parse* failures. If `stem`/`format` were non-nullable
  `String`, `kotlinx.serialization` would raise a `MissingFieldException` and the handler would emit the
  generic parse error, losing the field name. Nullable + default lets the validator name the field.
- **`format` and `targetDifficulty` are raw `String?`, not enums.** An unknown enum value must become a
  `400` that *lists the permitted values* (R2.3, R6.8). Decoding directly into a Kotlin enum would throw
  a generic serialization error instead. The validator converts the raw string to `QuestionFormatDto` /
  `DifficultyLevel` and produces the precise message.
- **`isCorrect` nullable** so a missing correctness flag is a named validation error, not a parse error.

`QuestionFormatDto` is the API-facing enum; it is mapped to the domain enum in the mapper:

```kotlin
enum class QuestionFormatDto { SINGLE_ANSWER, MULTIPLE_ANSWER }
```

Response and error envelopes:

```kotlin
@Serializable
data class ErrorResponse(val error: String)   // exactly one field (R9.1)
```

The success body is the serialized `ReviewReport`. Because `ReviewReport`/`Assessment` are already
`@Serializable` with nullable `confidence`/`depthOfKnowledge` defaulting to `null`, serializing the
domain report directly yields the required shape. The response envelope is the report itself (a top-level
object with an `assessments` array), configured with a `Json` instance that **omits null fields**
(R7.5) via `explicitNulls = false`. No wrapper object is introduced, so the response schema is exactly
the `ReviewReport` schema documented in OpenAPI (R7.1).

> **Honesty / privacy note (R11.5):** the DTOs deliberately carry **no** model-selection, token-limit,
> prompt, temperature, or dimension fields. There is nowhere in the contract for a caller to set AI
> parameters, and `ignoreUnknownKeys = true` means any such extra JSON keys are dropped on parse and
> never echoed back.

### 2. Request mapping (`infra:aws:api`, package `…api.mapping`)

`RequestMapper` converts a **validated** `ReviewRequest` into a domain `QuestionUnderReview`. It runs
only after validation has passed, so it can assume well-formed input and trims string fields.

```kotlin
object RequestMapper {
    fun toDomain(request: ReviewRequest): QuestionUnderReview
    internal fun toDomainFormat(format: QuestionFormatDto): QuestionFormat
    internal fun toExamContext(dto: ExamContextDto?): ExamContext?
}
```

Mapping rules:

- Format reconciliation (R2.1, R2.2): `SINGLE_ANSWER → QuestionFormat.MULTIPLE_CHOICE`,
  `MULTIPLE_ANSWER → QuestionFormat.MULTIPLE_RESPONSE`.
- Each `AnswerOptionDto` → `QuestionOption(id = id.trim(), text = text.trim(), isCorrect = …,
  explanation = explanation?.trim())`. A blank/absent explanation maps to `null` (R3.4).
- Stem is trimmed (R3.1).
- Exam context (R6): a wholly-absent `examContext` → domain `examContext = null` (R6.1). Otherwise each
  present field is trimmed and mapped (R6.2–R6.7); `targetDifficulty` maps to the validated
  `DifficultyLevel`; `referenceMaterial` entries are trimmed. An `ExamContextDto` all of whose fields
  are absent maps to `null` so the use case treats it as "no context" (consistent with R6.1).

The mapper performs **no I/O and no AI-parameter decisions**; it is a pure function, which is what makes
the mapping correctness properties testable without Bedrock.

### 3. Validation (`infra:aws:api`, package `…api.validation`)

`ReviewRequestValidator` performs all server-side structural validation **before** the use case is
invoked (R10.4). It is a pure function returning a typed result, not throwing, so the handler controls
the HTTP mapping.

```kotlin
sealed interface ValidationResult {
    data class Valid(val request: ValidatedReviewRequest) : ValidationResult
    data class Invalid(val message: String) : ValidationResult   // field-naming message (R9.4)
}

object ReviewRequestValidator {
    fun validate(request: ReviewRequest): ValidationResult
}
```

`ValidatedReviewRequest` is an internal type carrying the parsed `QuestionFormatDto`, the resolved
`DifficultyLevel?`, and the original (untrimmed) fields, so the mapper does not re-parse the enums.

Validation performs the first-failure-wins checks below. The **message always names the offending field
or rule** (R9.4) and never contains payload content beyond, at most, an offending identifier value
(which R4.5 explicitly requires surfacing). Order within a single request is deterministic so messages
are stable, but only the *first* failure is reported.

| Rule | Bound / condition | Requirement |
| --- | --- | --- |
| Format recognized | `format` present and ∈ {`SINGLE_ANSWER`,`MULTIPLE_ANSWER`} | R2.3 |
| Stem present | non-null, trimmed length ≥ 1 | R4.1 |
| Stem length | trimmed length ≤ 4000 | R3.1, R4.2 |
| Option count | list present, size ∈ 2..10 | R3.2, R4.3 |
| Option id present | each `id` non-null, trimmed length ≥ 1 | R3.3, R4.4 |
| Option id length | trimmed length ≤ 64 | R3.3 |
| Option id unique | trimmed ids unique, compared case-sensitively | R4.5 |
| Option text | present, trimmed length ∈ 1..2000 | R3.3, R4.6 |
| Option explanation | if present, trimmed length ∈ 1..2000 | R3.4 |
| `isCorrect` present | each option carries a boolean flag | R3.3 |
| Correct count (SINGLE) | if `SINGLE_ANSWER`, exactly 1 correct | R5.1, R5.2 |
| Correct count (MULTIPLE) | if `MULTIPLE_ANSWER`, 2..3 correct | R5.3, R5.4 |
| Exam name | if present, trimmed length ∈ 1..200 | R6.2, R6.9 |
| Exam code | if present, trimmed length ∈ 1..50 | R6.3, R6.9 |
| Target difficulty | if present, ∈ {`FOUNDATIONAL`,`ASSOCIATE`,`PROFESSIONAL`,`EXPERT`} | R6.8 |
| Objective | if present, trimmed length ∈ 1..2000 | R6.5, R6.9 |
| Style guidelines | if present, trimmed length ∈ 1..10000 | R6.6, R6.9 |
| Reference material | if present, count ∈ 1..20, each entry trimmed length ∈ 1..20000 | R6.7, R6.9 |

Message conventions (examples, no payload content):

- `"Question format is required and must be one of: SINGLE_ANSWER, MULTIPLE_ANSWER."` (R2.3)
- `"Question stem is required and must not be blank."` (R4.1)
- `"Question stem must be at most 4000 characters."` (R4.2)
- `"A question must have between 2 and 10 answer options."` (R4.3)
- `"Answer option at index 3 has a blank identifier."` (R4.4)
- `"Duplicate answer option identifier: 'B'."` (R4.5 — id surfaced by requirement)
- `"SINGLE_ANSWER questions require exactly one correct option."` (R5.2)
- `"MULTIPLE_ANSWER questions require between two and three correct options."` (R5.4)
- `"Target difficulty must be one of: FOUNDATIONAL, ASSOCIATE, PROFESSIONAL, EXPERT."` (R6.8)
- `"Exam name must be between 1 and 200 characters."` (R6.9)

### 4. Kill-switch gate (`infra:aws:core`, package `…core.config`)

```kotlin
object KillSwitchGate {
    /** True when AI review may run. AI_REVIEW_ENABLED absent/empty => enabled (R8.4). */
    fun aiReviewEnabled(): Boolean
    /** True only when EXPENSIVE_MODEL_ENABLED == "true". Absent/empty => disabled (R8.5). */
    fun expensiveModelEnabled(): Boolean
}
```

Semantics (read live from `Environment`, not captured at construction, so SnapStart restore sees current
values):

- `AI_REVIEW_ENABLED`: absent or empty → **enabled** (R8.4); the literal `"true"` → enabled; any other
  value → **disabled** (R8.1).
- `EXPENSIVE_MODEL_ENABLED`: absent or empty → **disabled** (R8.5); only the literal `"true"` → enabled
  (R8.3).

`Environment.aiReviewEnabled` currently uses `String.toBoolean()`, which treats absent/empty as
`false`. That contradicts R8.4 (absent/empty must be *enabled*). The gate therefore implements the
"absent/empty ⇒ enabled" rule explicitly rather than relying on `toBoolean()`, and `Environment` is
adjusted to match so there is one source of truth. When the gate reports AI review disabled, the handler
returns `503` **before** mapping/invoking, guaranteeing zero Bedrock calls (R8.2). The adapter's own
`aiReviewEnabled` fallback remains as defence-in-depth but is never reached in the disabled path because
the handler short-circuits first.

### 5. Error responder (`infra:aws:api`, package `…api.error`)

Centralizes the `{"error": …}` envelope and status mapping so every exit uses the same shape (R9.1) and
the `Content-Type: application/json` header (R1.6).

```kotlin
internal object ErrorResponder {
    fun error(status: Int, message: String): APIGatewayProxyResponseEvent
}
```

Status mapping handled in-Lambda vs at the edge:

| Status | Meaning | Enforced by | Requirement |
| --- | --- | --- | --- |
| 400 | parse error / validation failure | Lambda | R1.3, R1.7, R2.3, R4.*, R5.*, R6.8/6.9, R9.2, R9.4 |
| 403 | missing/invalid API key | API Gateway | R10.1 |
| 413 | body > 256 KB | API Gateway | R1.4, R10.3 |
| 415 | unsupported media type | Lambda (defensive) | R1.2 |
| 429 | rate limit exceeded | API Gateway (usage plan) | R10.2 |
| 500 | internal fault / serialization failure | Lambda | R7.7, R9.3 |
| 503 | AI review disabled | Lambda (kill switch) | R8.1 |

For edge-enforced statuses (403/413/429) API Gateway returns its default body shape. To keep the
`{"error": …}` contract consistent across **all** failures (R9.1), the API defines **Gateway Responses**
(`AWS::ApiGateway::GatewayResponse`) that re-template `MISSING_AUTHENTICATION_TOKEN`/`UNAUTHORIZED`
(403), `REQUEST_TOO_LARGE` (413), and `THROTTLED` (429) into `{"error": "<message>"}` with
`Content-Type: application/json`. This is a key design decision: the error contract is uniform even for
responses the Lambda never sees.

The Lambda **never** places exception text, stack traces, class names, or raw model errors in the
message (R9.3, R11). Internal detail is logged server-side (without payload content) and the caller
receives a fixed generic message.

### 6. Review handler (`infra:aws:api`, package `…api.handler`)

`ReviewHandler : RequestHandler<APIGatewayProxyRequestEvent, APIGatewayProxyResponseEvent>` runs the
pipeline from Architecture. Key behaviours:

- Reads `Content-Type` from the event headers case-insensitively, strips any `; charset=…` parameter,
  and compares the media type to `application/json` (R1.2).
- Consults `KillSwitchGate.aiReviewEnabled()`; if disabled, returns `503` immediately (R8.1/R8.2).
- Parses with a module-level `Json { ignoreUnknownKeys = true; explicitNulls = false }`; a decode
  failure → `400` parse error (R1.3) and the validator is never called (R1.7).
- Calls `ReviewRequestValidator.validate(...)`; `Invalid` → `400` with the field message (R9.4).
- Calls `RequestMapper.toDomain(...)` then `runBlocking { reviewQuestion.execute(question) }`.
- Serializes the report; any serialization throwable → `500` generic message (R7.7).
- Logs only a generated request id, the applicable dimension names, verdicts, and timing/metrics —
  never stem/options/explanations/context/reference material (R11.2).

The use case is injected via Koin (`by inject()`), matching the existing handler style.

### 7. SnapStart priming / warm-up hook (`infra:aws:api`, package `…api.runtime`)

To make the SnapStart snapshot capture a fully-initialised context (Koin graph, Bedrock client,
serializers), the handler registers a CRaC priming resource and performs the heavy initialisation in its
constructor so it is captured in the published-version snapshot rather than paid on every restore.

```kotlin
import org.crac.Core
import org.crac.Resource

internal class ReviewPriming(
    private val warmUp: () -> Unit,
) : Resource {
    override fun beforeCheckpoint(context: org.crac.Context<out Resource>) {
        warmUp()   // force Koin graph, Bedrock client, Json serializers to initialise
    }
    override fun afterRestore(context: org.crac.Context<out Resource>) { /* no-op */ }
}
```

Wiring for SnapStart-safe startup:

1. The `ReviewHandler` constructor calls `KoinBootstrap.init()` (idempotent — see component 8), then
   resolves the `ReviewQuestionUseCase` and the `AiReviewPort`/Bedrock client, and eagerly builds the
   `Json` instances. Doing this in the constructor means it runs during **snapshot creation**
   (`ApplyOn: PublishedVersions`), so a restored execution environment starts with the graph already
   built.
2. A `ReviewPriming` resource is registered with `Core.getGlobalContext().register(...)` whose
   `beforeCheckpoint` forces any lazily-initialised singletons (e.g. the Bedrock SDK client, which may
   defer network/credential setup) to initialise, and warms serializer reflection by encoding/decoding a
   tiny throwaway sample. This guarantees the snapshot captures the initialised state.
3. **No per-request state** (no credentials, no clocks, no random seeds, no caller data) is captured in
   the snapshot — only framework/client scaffolding — so SnapStart restore is safe and the privacy rule
   (R11) is upheld (no payload content is ever part of initialisation).

The `org.crac:crac` API is a compile-only dependency; on the Lambda Java SnapStart runtime the hooks are
honoured automatically. Locally and in unit tests the priming resource is a plain object whose `warmUp`
lambda can be invoked directly to assert it initialises the graph without throwing. The SnapStart
configuration itself (`ApplyOn: PublishedVersions`, L1 optimization) is in the SAM template (component
11).

### 8. Koin DI wiring (`KoinBootstrap`, `infra:aws:api`)

`KoinBootstrap.init()` stays idempotent (safe across cold start + snapshot restore) and composes
`coreModule` (binds `ReviewQuestionUseCase`) with `reviewModule` (binds `AiReviewPort` →
`BedrockReviewAdapter`). This feature does not change the binding graph; it ensures the bootstrap is
invoked during constructor-time priming (component 7) rather than on the first request. The handler's
dependencies (`ReviewQuestionUseCase`) are resolved through Koin; validator, mapper, and error responder
are stateless objects and need no DI.

## Data Models

The feature introduces only the DTO/validation types above (`infra:aws:api`) and `KillSwitchGate`
(`infra:aws:core`). It consumes the existing domain models unchanged. The boundary mapping is:

```mermaid
flowchart LR
    subgraph DTO[API DTOs - infra:aws:api]
      RR[ReviewRequest]
      AO[AnswerOptionDto]
      EC[ExamContextDto]
      QF[QuestionFormatDto: SINGLE_ANSWER / MULTIPLE_ANSWER]
    end
    subgraph Domain[Domain models - unchanged]
      QUR[QuestionUnderReview]
      QO[QuestionOption]
      DEC[ExamContext]
      DQF[QuestionFormat: MULTIPLE_CHOICE / MULTIPLE_RESPONSE]
    end
    RR -->|RequestMapper| QUR
    AO -->|RequestMapper| QO
    EC -->|RequestMapper| DEC
    QF -->|SINGLE_ANSWER->MULTIPLE_CHOICE, MULTIPLE_ANSWER->MULTIPLE_RESPONSE| DQF
```

Field-by-field mapping (after validation + trimming):

| API (`ReviewRequest`) | Domain (`QuestionUnderReview`) | Notes |
| --- | --- | --- |
| `stem` | `stem` | trimmed (R3.1) |
| `options[].id` | `options[].id` | trimmed (R3.3) |
| `options[].text` | `options[].text` | trimmed (R3.3) |
| `options[].isCorrect` | `options[].isCorrect` | boolean (R3.3) |
| `options[].explanation` | `options[].explanation` | trimmed, blank → `null` (R3.4) |
| `format` | `format` | `SINGLE_ANSWER→MULTIPLE_CHOICE`, `MULTIPLE_ANSWER→MULTIPLE_RESPONSE` (R2) |
| `examContext` | `examContext` | `null` when wholly absent (R6.1) |
| `examContext.examName` | `examContext.examName` | trimmed (R6.2) |
| `examContext.examCode` | `examContext.examCode` | trimmed (R6.3) |
| `examContext.targetDifficulty` | `examContext.targetDifficulty` | enum (R6.4, R6.8) |
| `examContext.objective` | `examContext.objective` | trimmed (R6.5) |
| `examContext.styleGuidelines` | `examContext.styleGuidelines` | trimmed (R6.6) |
| `examContext.referenceMaterial` | `examContext.referenceMaterial` | trimmed entries (R6.7) |

The response is the serialized `ReviewReport`: a top-level object with an `assessments` array, each
`Assessment` carrying `dimension`, `verdict`, `explanation`, `suggestions[]`, `evidenceBasis`, and
`confidence`/`depthOfKnowledge` present only when non-null (R7.2–R7.6).

## Correctness Properties

*A property is a characteristic or behavior that should hold true across all valid executions of a
system — essentially, a formal statement about what the system should do. Properties serve as the
bridge between human-readable specifications and machine-verifiable correctness guarantees.*

These properties target the **pure, input-varying logic** of this feature: validation, DTO→domain
mapping, kill-switch semantics, response serialization, and the handler's control-flow/output
invariants (tested with a mocked `AiReviewPort` — never a real Bedrock call). Edge-enforced criteria
(auth 403, rate 429, size 413, routing) and the OpenAPI document are verified by integration/smoke
tests, not property tests (see Testing Strategy).

### Property 1: Validation accepts iff every field is within its bounds

*For any* `ReviewRequest` whose format is recognized and whose stem, option count, option ids
(present, ≤ 64 chars), option texts (1..2000 after trim), per-option explanations (absent or 1..2000),
and — when present — exam-name (1..200), exam-code (1..50), objective (1..2000), style guidelines
(1..10000), and reference material (1..20 entries, each 1..20000) are all within bounds, the validator
returns `Valid`; and *for any* request that violates at least one of those bounds, the validator
returns `Invalid` with a non-empty message that names the offending field or rule.

**Validates: Requirements 3.1, 3.2, 3.3, 4.1, 4.2, 4.3, 4.4, 4.6, 6.2, 6.3, 6.5, 6.6, 6.7, 6.9, 9.4**

### Property 2: Answer-option identifiers must be unique after trim, case-sensitively

*For any* set of answer options in which two or more ids are equal after trimming and compared
case-sensitively, the validator returns `Invalid` naming the duplicated identifier; and *for any* set
whose trimmed ids are all distinct (including ids that differ only by letter case), the uniqueness check
passes.

**Validates: Requirements 4.5**

### Property 3: Format value is accepted iff it is one of the two API values

*For any* `format` string that is not exactly `SINGLE_ANSWER` or `MULTIPLE_ANSWER` (including null and
empty), the validator returns `Invalid` with a message identifying the missing/invalid format and
listing the permitted values; and *for any* of the two valid values, the format check passes.

**Validates: Requirements 2.3, 2.4**

### Property 4: Correct-answer count is enforced per format

*For any* valid-format request, the correct-answer count is accepted exactly when: the format is
`SINGLE_ANSWER` and exactly one option is correct, or the format is `MULTIPLE_ANSWER` and between two
and three options inclusive are correct; every other correct-count is rejected with `Invalid` whose
message states the per-format rule.

**Validates: Requirements 5.1, 5.2, 5.3, 5.4**

### Property 5: Target difficulty is accepted iff it is one of the four levels

*For any* supplied `targetDifficulty` string that is not one of `FOUNDATIONAL`, `ASSOCIATE`,
`PROFESSIONAL`, `EXPERT` (case-sensitive), the validator returns `Invalid` with a message listing the
permitted values; and *for any* of the four values, it resolves to the matching `DifficultyLevel`.

**Validates: Requirements 6.8**

### Property 6: A valid request maps faithfully onto the domain model

*For any* `ReviewRequest` that passes validation, the `QuestionUnderReview` produced by `RequestMapper`
has: the trimmed stem; one `QuestionOption` per input option preserving trimmed id, trimmed text,
correctness flag, and trimmed explanation (blank/absent explanation → `null`); the domain format from
the reconciliation (`SINGLE_ANSWER→MULTIPLE_CHOICE`, `MULTIPLE_ANSWER→MULTIPLE_RESPONSE`); and an
`examContext` that is `null` when the request supplies none and otherwise reproduces each present field
(trimmed) with the mapped `DifficultyLevel` and trimmed reference entries.

**Validates: Requirements 2.1, 2.2, 3.4, 3.5, 6.1, 6.2, 6.3, 6.4, 6.5, 6.6, 6.7**

### Property 7: Question-format name mapping round-trips

*For any* `QuestionFormatDto` value, mapping it to the domain `QuestionFormat` and back yields the
original value, and the mapping is a total bijection over the two values.

**Validates: Requirements 2.1, 2.2**

### Property 8: ReviewReport serialization round-trips

*For any* `ReviewReport` (any list of `Assessment`s with valid confidence/depth-of-knowledge),
serializing it to JSON and deserializing it back yields an equal `ReviewReport`, with every
assessment's dimension, verdict, explanation, suggestions, and evidence basis preserved.

**Validates: Requirements 7.1, 7.2, 7.3, 7.4**

### Property 9: Absent optional assessment fields are omitted, not null

*For any* `Assessment` whose `confidence` or `depthOfKnowledge` is null, the serialized JSON contains no
key for the null field; and *for any* assessment where they are present, the corresponding keys appear.

**Validates: Requirements 7.5**

### Property 10: The kill switch disables review for any non-true value

*For any* `AI_REVIEW_ENABLED` value that is neither absent, empty, nor the literal `"true"`,
`KillSwitchGate.aiReviewEnabled()` is false and the handler responds `503`; and when the value is
absent, empty, or `"true"`, review is enabled.

**Validates: Requirements 8.1, 8.4**

### Property 11: A disabled kill switch triggers zero review invocations

*For any* request received while AI review is disabled, the handler invokes the `ReviewQuestionUseCase`
/ `AiReviewPort` zero times (no Bedrock call is reachable).

**Validates: Requirements 8.2**

### Property 12: The expensive-model gate is off unless explicitly true

*For any* `EXPENSIVE_MODEL_ENABLED` value other than the literal `"true"` (including absent and empty),
`KillSwitchGate.expensiveModelEnabled()` is false and no premium-model path is invoked.

**Validates: Requirements 8.3, 8.5**

### Property 13: Validation always precedes review invocation

*For any* `ReviewRequest` that fails validation, the handler returns `400` and the
`ReviewQuestionUseCase` is invoked zero times.

**Validates: Requirements 10.4, 10.5**

### Property 14: Parse failure short-circuits before validation

*For any* request body that is not well-formed `Review_Request` JSON, the handler returns the `400`
parse-error envelope and the `ReviewRequestValidator` is invoked zero times.

**Validates: Requirements 1.3, 1.7, 9.2**

### Property 15: Every error response has exactly the `{"error": …}` shape

*For any* failing outcome (415, 400 parse, 400 validation, 500, 503), the response body parses to a JSON
object with exactly one top-level key `error` whose value is a non-empty string, and the response
carries `Content-Type: application/json`.

**Validates: Requirements 9.1, 1.6**

### Property 16: Internal faults never leak detail

*For any* exception thrown by the `ReviewQuestionUseCase`, the handler responds `500` with a fixed
generic message containing no stack trace, class name, file path, or raw model error text.

**Validates: Requirements 7.7, 9.3**

### Property 17: Unsupported media type is rejected for any non-JSON content type

*For any* `Content-Type` whose media type (ignoring any `; charset=…` parameter and letter case) is not
`application/json`, the handler responds `415`; and any `application/json` content type passes the
media-type check.

**Validates: Requirements 1.2**

### Property 18: Logs never contain payload content

*For any* request (valid or invalid), the log output captured during handling contains none of the
caller's stem, option text, option explanations, exam-context field values, or reference-material text —
only request identifiers, dimension names, verdict values, and numeric metrics appear.

**Validates: Requirements 11.2**

### Property 19: Caller-supplied AI parameters are never honoured or echoed

*For any* request carrying extra JSON keys that look like AI parameters (model, tokens, prompt,
temperature, dimensions), parsing drops them, the server-owned dimension selection and model parameters
are unchanged, and the response body contains none of those keys or values.

**Validates: Requirements 11.5**

## Error Handling

All failures converge on a single `Error_Response` shape `{"error": "<message>"}` with
`Content-Type: application/json` (Property 15, R9.1, R1.6). Error production is centralized in
`ErrorResponder` (in-Lambda) and `AWS::ApiGateway::GatewayResponse` templates (edge), so no path can
emit a divergent shape.

### Failure taxonomy and handling

| Trigger | Status | Message style | Where | Requirements |
| --- | --- | --- | --- | --- |
| Non-`application/json` media type | 415 | "Content-Type must be application/json." | Lambda | R1.2 |
| AI review disabled | 503 | "The review feature is currently unavailable." | Lambda | R8.1 |
| Malformed / absent JSON body | 400 | "Request body is not valid JSON." | Lambda | R1.3, R1.7, R9.2 |
| Validation failure | 400 | field/rule-naming message | Lambda | R2.3, R4.*, R5.*, R6.8/6.9, R9.4 |
| Serialization failure | 500 | "The review result could not be produced." | Lambda | R7.7 |
| Any other internal fault | 500 | "The review could not be completed." | Lambda | R9.3 |
| Missing/invalid API key | 403 | "The request was not authorized." | API Gateway | R10.1 |
| Request body > 256 KB | 413 | "The request body is too large." | API Gateway | R1.4, R10.3 |
| Rate limit exceeded | 429 | "Rate limit exceeded. Try again later." | API Gateway | R10.2 |

### Non-leaking and fail-safe rules

- **No internal detail** ever reaches the caller (R9.3, R11): the handler catches `Throwable` at the
  outermost level, logs it server-side (message + type, **no payload content**), and returns a fixed
  generic `500`. Exception messages, stack traces, class names, file paths, and raw model errors are
  never serialized into the response.
- **No partial report** on serialization failure (R7.7): serialization happens into a buffer; only a
  fully-encoded report is returned with `200`, otherwise `500`.
- **Fail-safe review content**: when a dimension cannot be judged, the `AiReviewPort` already returns an
  `INSUFFICIENT_BASIS` assessment (not an error), so a completed review with low-confidence dimensions
  is still a `200` — the error paths above are reserved for transport/validation/internal faults.
- **First-failure-wins validation** keeps messages deterministic and prevents a combinatorial message
  that might concatenate payload fragments.

### Privacy in error handling (R11)

Error logs record the generated request id, the failing stage (media/parse/validation/invoke/serialize),
the HTTP status, and — for validation — the rule name, never the caller's content. The only caller
string a message may contain is a duplicated option identifier (R4.5 requires surfacing it); identifiers
are structural labels, not question content.

## Testing Strategy

Testing follows the three-layer pyramid in the `testing-and-evals` steering: cheap deterministic
checks and mapping/validation property tests at the bottom (no Bedrock), handler tests with a mocked
`AiReviewPort` in the middle, and the model-backed review evals (a separate feature) at the top. **No
unit or property test in this feature calls Bedrock** — the `AiReviewPort` is always mocked (MockK) or
stubbed, per the `tech` steering rule "never call Bedrock in unit tests".

### Where PBT applies (and where it does not)

This feature's validation, mapping, kill-switch semantics, and serialization are **pure functions with
large input spaces and clear invariants**, so property-based testing is the right tool for Properties
1–19. Criteria that are **not** PBT-suitable are tested otherwise:

- **Edge-enforced** (routing R1.1; auth 403 R10.1; rate 429 R10.2; size 413 R1.4/R10.3) → integration
  tests against a deployed/mock-integrated API plus SAM-template assertions. These are API Gateway
  configuration, not input-varying handler logic.
- **OpenAPI document** (R12.1–12.5) → schema-lint + content assertions (smoke), not PBT.
- **Assessment independence** (R7.6), **serialization-failure 500** (R7.7), **no-persistence**
  (R11.1), **reference/style treated as data** (R11.3, R11.4) → example/architecture tests.

### Property-based tests

- Library: **jqwik** (JUnit 5 property testing for the JVM) — chosen for first-class JUnit Platform
  integration (the build already uses `useJUnitPlatform()`); not implemented from scratch.
- Each property test runs **≥ 100 iterations** (`@Property(tries = 100)` or higher).
- Each test is tagged with a comment referencing its design property, format:
  **Feature: submit-question-for-review, Property {number}: {property_text}**.
- Generators: a "valid `ReviewRequest`" generator (in-bounds fields, correct per-format counts, unique
  ids) and targeted "invalid" generators (out-of-bounds stem/options/exam-context, duplicate ids,
  unknown format/difficulty, whitespace-only strings, mixed-case ids for the case-sensitivity edge,
  oversized reference lists). The valid generator feeds mapping (P6/P7) and happy-path handler tests;
  invalid generators feed the rejection properties (P1–P5).
- Handler-level properties (P11, P13, P14, P15, P16, P17, P18, P19) use a **spy/mock `AiReviewPort`**
  (and spy validator/parser where ordering is asserted) to verify control flow and zero-invocation
  guarantees without any model call.

Property → primary component under test:

| Property | Component |
| --- | --- |
| P1, P2, P3, P4, P5 | `ReviewRequestValidator` |
| P6, P7 | `RequestMapper` / `QuestionFormatDto` |
| P8, P9 | `ReviewReport` serialization (`Json` config) |
| P10, P12 | `KillSwitchGate` |
| P11, P13, P14, P15, P16, P17, P18, P19 | `ReviewHandler` (mocked `AiReviewPort`) |

### Unit / example tests

- **Serialization-failure path** (R7.7): inject a serializer/encoder that throws; assert `500` generic
  envelope and no partial body.
- **Assessment independence** (R7.6): a report with a 5-dimension subset serializes each assessment
  identically to a 7-dimension report.
- **No-persistence** (R11.1): architecture assertion that `infra:aws:api` has no datastore dependency
  and the handler holds no mutable cross-request field.
- **Reference/style as data** (R11.3, R11.4): two requests differing only in reference/style text
  (including injection-like text) yield identical dimension selection and identical server-owned
  parameters, and route through the same pipeline.
- **Priming hook** (component 7): invoking `ReviewPriming.beforeCheckpoint` initialises the Koin graph
  and resolves `ReviewQuestionUseCase` without throwing.

### Integration / smoke tests

- **Routing / happy path** (R1.1, R1.5): `POST /v1/reviews` with a valid body and a mock Bedrock
  integration returns `200` and a schema-valid `ReviewReport`.
- **Edge behaviours** (R10.1 403, R10.2 429, R10.3/R1.4 413): posting without an API key, exceeding the
  usage-plan rate, and posting a > 256 KB body; plus SAM-template assertions (`ApiKeyRequired: true`,
  usage-plan throttle values, 256 KB limit).
- **OpenAPI** (R12): lint `docs/api/openapi.yaml` as OpenAPI 3.x and assert it documents the operation,
  request/response schemas with every enum, the 400/403/413/415/429/500/503 responses referencing the
  `Error_Response` schema, and the API-key security scheme.

### Build & cost conventions

Validation, mapping, kill-switch, serialization, and handler property/unit tests run on **every build
at no model cost**. Bedrock-backed evals (a different feature) stay out of the normal build, tagged and
env-gated per the `testing-and-evals` steering. Coverage is enforced by the root Kover gate.

## OpenAPI Specification

### Location and role

The specification lives at `docs/api/openapi.yaml` (per the `structure` steering: `docs/api/` holds the
OpenAPI spec). In Stage 1 it is **standalone documentation and a test fixture**, not the source of the
API Gateway definition — the SAM template defines the API imperatively (component 11). The OpenAPI
document and the template are kept in sync by review and by the OpenAPI content tests above; promoting
the spec to drive API Gateway via `DefinitionBody`/`x-amazon-apigateway-integration` is a possible
Stage-2 refinement, noted but out of scope here.

### Contents (R12)

- **OpenAPI 3.x**, one operation: `POST /v1/reviews` with request body media type `application/json`,
  a `200` success response, and responses for `400`, `403`, `413`, `415`, `429`, `500`, `503`
  (R12.1, R12.4).
- **`ReviewRequest` schema** (R12.2): `stem` (required), `options` (required array of `AnswerOption`,
  minItems 2 / maxItems 10), `format` (required enum exactly `SINGLE_ANSWER`, `MULTIPLE_ANSWER`),
  `examContext` (optional). `AnswerOption`: `id` (required), `text` (required), `isCorrect` (required
  boolean), `explanation` (optional). `ExamContext` fields all optional with documented length bounds;
  `targetDifficulty` enum `FOUNDATIONAL`/`ASSOCIATE`/`PROFESSIONAL`/`EXPERT`.
- **`ReviewReport` response schema** (R12.3): `assessments` array of `Assessment` with
  `dimension` enum (the seven `ReviewDimension` values), `verdict` enum (the seven `Verdict` values),
  `explanation`, `suggestions` array, `evidenceBasis` enum (`SUPPLIED_GUIDELINES`, `MODEL_KNOWLEDGE`,
  `INSUFFICIENT_BASIS`), optional `confidence` (number 0.0..1.0), optional `depthOfKnowledge` enum
  (`RECALL`, `UNDERSTANDING`, `APPLICATION`, `ANALYSIS`). `DifficultyLevel` enum is declared for reuse.
- **`Error_Response` schema** (R12.4): a single required `error` string; every error response references
  it.
- **Security** (R12.5): an `apiKey` security scheme (header `x-api-key`) declared and applied to the
  `POST /v1/reviews` operation.

## SAM Template Changes

Changes to `deployment/aws/sam/template.yaml` (then `sam validate --lint` must exit 0; pre-existing
SnapStart `W2530` warnings are acceptable, errors are not):

1. **Route**: change the event path from `/review` to **`/v1/reviews`**, method `post`, on the existing
   `QuestionDoctorApi` (R1.1). The function handler reference stays
   `nl.vintik.questiondoctor.infra.aws.api.handler.ReviewHandler::handleRequest`.
2. **Lambda runtime** (already mostly present; keep/confirm): `Runtime: java25`,
   `Architectures: [arm64]`, `JAVA_TOOL_OPTIONS: "-XX:+TieredCompilation -XX:TieredStopAtLevel=1"`,
   `AutoPublishAlias: live`, `SnapStart.ApplyOn: PublishedVersions` (L1 optimization is the AWS default
   for Java SnapStart and is not expressed in CloudFormation). Add the `org.crac` priming described in
   component 7 (code-side; no template change beyond `SnapStart`).
3. **Env vars**: keep `BEDROCK_REVIEW_MODEL_ID`, `AI_REVIEW_ENABLED`, `EXPENSIVE_MODEL_ENABLED`
   (R8). `AWS_REGION` is provided by the Lambda runtime.
4. **API Gateway edge** (R10): keep `Auth.ApiKeyRequired: true` and the `UsagePlan`
   (`Throttle.BurstLimit`/`RateLimit`, `Quota`) → 403/429. The 256 KB cap is the API Gateway maximum
   payload size, documented and asserted → 413. Add `AWS::ApiGateway::GatewayResponse` entries
   re-templating `MISSING_AUTHENTICATION_TOKEN`/`UNAUTHORIZED`, `REQUEST_TOO_LARGE`, and `THROTTLED`
   to the `{"error": …}` JSON shape (component 5).
5. **Least-privilege IAM** (security steering + `kotlin-sam-least-privilege` power): keep the Bedrock
   policy scoped to `bedrock:InvokeModel` on the specific `${BedrockReviewModelId}` foundation-model and
   inference-profile ARNs in `${AWS::Region}` — **no** `bedrock:*`, **no** `Resource: "*"`. One role for
   the one function.
6. **CloudWatch**: keep the explicit `ReviewFunctionLogGroup` with `RetentionInDays` (short default,
   e.g. 7) — no unbounded retention (R11 data-retention concern).

`sam validate --lint` is run after the edits and must pass before the work is considered complete.
