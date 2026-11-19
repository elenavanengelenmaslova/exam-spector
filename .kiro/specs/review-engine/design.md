# Design Document

## Overview

The review engine is the real implementation behind the existing `AiReviewPort`. The sibling
`submit-question-for-review` feature built the HTTP edge (API Gateway route, Lambda handler,
DTO-bounds validation, serialization, kill switches, SnapStart, SAM template) and consumed
`AiReviewPort` as a mock. This feature supplies the engine that port fronts, in four parts:

1. **Deterministic structural validation** (domain + application) that runs in Kotlin *before* any
   Amazon Bedrock call and drops a structurally invalid question with zero model calls, reporting
   **every** violated invariant (Req 1).
2. **Bedrock-backed per-dimension AI review** fleshing out `BedrockReviewAdapter.assess` over the AWS
   SDK for Kotlin Converse API, with server-owned parameters, JSON output-schema validation, and a
   bounded self-correction loop (Req 2, 3, 8, 9).
3. **Prompt rendering** in `PromptBuilderService` that threads the stem, every option (with its
   correctness flag and explanation), and the applicable `ExamContext` fields into each per-dimension
   template, with full rendering as a hard precondition for invocation (Req 2.10, 2.11, 3.1, 4, 5).
4. **The conditional dimensions** — reference-material support and learning-objective alignment —
   driven by the existing `ApplicableDimensions` rule, assembled into the existing `ReviewReport`
   (Req 4, 5, 6).

The design **extends** the existing domain/application model and does not redesign it. Clean
architecture is preserved: structural validation and orchestration stay in `domain`/`application`
with no AWS SDK dependency; the Bedrock client, prompt building, schema enforcement, and
self-correction stay in `infra:aws:review`.

> **Decision requiring confirmation (Requirement 10):** this design **recommends NOT adding an
> overall-verdict field to `ReviewReport` in this stage** and instead documents a deterministic
> derivation consumers can compute from the per-dimension assessments. The alternative (a flagged
> domain addition) is fully specified so it can be adopted if the maintainer prefers it. See
> [Requirement 10 — Overall-verdict reconciliation](#requirement-10--overall-verdict-reconciliation-decision-required).

### What already exists (consumed as-is)

- **Domain** (`software:domain`): `QuestionUnderReview`, `QuestionOption`, `QuestionFormat`,
  `ExamContext`, `DifficultyLevel`, `DepthOfKnowledge`, `ReviewReport`, `Assessment`,
  `ReviewDimension`, `Verdict`, `EvidenceBasis`, `Suggestion`. `Assessment` already enforces two
  invariants in its `init` block: `confidence in 0.0..1.0` when present, and
  `INSUFFICIENT_BASIS` ⇒ not high confidence (`HIGH_CONFIDENCE = 0.5`).
- **Domain rule**: `ApplicableDimensions.forContext(examContext)` — the five general dimensions
  always, plus `LEARNING_OBJECTIVE_ALIGNMENT` when `hasObjective`, plus `REFERENCE_MATERIAL_SUPPORT`
  when `hasReferenceMaterial`.
- **Application**: `AiReviewPort.assess(dimension, question): Assessment` (suspend) and
  `ReviewQuestionUseCase.execute(question)` which currently resolves dimensions and fans out to the
  port concurrently.
- **Infra**: `BedrockReviewAdapter` (TODO body, fail-safe skeleton), `PromptBuilderService` (loads
  templates, renders only `{{STEM}}` and `{{SHARED_RULES}}`), `reviewModule` (Koin binding),
  `Environment` (`bedrockModelId`, region, kill switches) and `KillSwitchGate`.
- **Prompts** (`infra:aws:review/src/main/resources/prompts/`): `system-prompt.txt`,
  `shared/honesty-rules.txt`, and per-dimension `assess.txt` for factual, clarity, distractors,
  difficulty, style, objective, reference. **Every template today contains only `{{STEM}}` and
  `{{SHARED_RULES}}`** — they must gain placeholders for options and exam context (see
  [Prompt rendering](#3-prompt-rendering-promptbuilderservice)).

## Architecture

### Layering and dependency direction

```
domain  ←  application  ←  infra:aws:core  ←  infra:aws:review
```

- **domain** gains `QuestionStructure` (pure structural validator) and its result types. No AWS SDK.
- **application** gains a short-circuit in `ReviewQuestionUseCase` that runs the validator first and
  returns a structurally-rejected result without touching `AiReviewPort`. No AWS SDK.
- **infra:aws:review** gains the real Bedrock call, the output-schema model + validator, the
  self-correction loop, and the full prompt rendering. All AWS SDK usage confined here.
- **infra:aws:core** gains the server-side review tuning config (retries, temperature, token limits,
  size caps, reference-material cap) on `Environment`.

### Component diagram

```mermaid
flowchart TB
    subgraph domain [software:domain]
        QV[QuestionStructure<br/>structural validator]
        VR[StructuralValidation result<br/>Valid / Invalid listOf Violation]
        AD[ApplicableDimensions rule]
        RR[ReviewReport / Assessment / enums]
    end

    subgraph application [software:application]
        UC[ReviewQuestionUseCase]
        PORT[AiReviewPort]
    end

    subgraph review [software:infra:aws:review]
        ADAPT[BedrockReviewAdapter]
        PB[PromptBuilderService<br/>full rendering]
        OSV[OutputSchemaValidator<br/>+ DimensionResponse model]
        SC[Self-correction loop]
        BR[BedrockRuntimeClient<br/>Converse API]
    end

    subgraph core [software:infra:aws:core]
        ENV[Environment + ReviewTuning]
        KSG[KillSwitchGate]
    end

    UC -->|1 validate first| QV
    QV --> VR
    UC -->|2 if valid: resolve dims| AD
    UC -->|3 fan out per dimension| PORT
    PORT -.bound to.-> ADAPT
    ADAPT -->|render precondition| PB
    ADAPT -->|invoke| BR
    ADAPT -->|validate| OSV
    ADAPT -->|retry on schema fail| SC
    SC --> BR
    ADAPT --> ENV
    ADAPT --> KSG
    UC --> RR
    ADAPT --> RR
```

### Request flow (happy path and short-circuits)

```mermaid
sequenceDiagram
    participant UC as ReviewQuestionUseCase
    participant QV as QuestionStructure (domain)
    participant AD as ApplicableDimensions
    participant AD2 as BedrockReviewAdapter
    participant PB as PromptBuilderService
    participant BR as Bedrock (Converse)

    UC->>QV: validate(question)
    alt structurally invalid
        QV-->>UC: Invalid(violations)
        UC-->>UC: StructurallyRejected (0 Bedrock calls)
    else structurally valid
        QV-->>UC: Valid
        UC->>AD: forContext(examContext)
        AD-->>UC: dimensions
        loop each dimension (independent, concurrent)
            UC->>AD2: assess(dimension, question)
            alt kill switch disabled
                AD2-->>UC: INSUFFICIENT_BASIS (0 Bedrock calls)
            else enabled
                AD2->>PB: render(dimension, question)
                PB-->>AD2: fully rendered prompt
                Note over AD2: precondition: prompt fully rendered before invoke
                AD2->>AD2: enforce input ≤ 50,000 chars
                AD2->>BR: converse(system, user, inferenceConfig)
                BR-->>AD2: text (candidate JSON)
                AD2->>AD2: enforce output ≤ 10,000 chars; validate schema
                alt schema invalid and retries remain
                    AD2->>BR: converse again with error feedback
                end
                AD2-->>UC: Assessment (or INSUFFICIENT_BASIS fail-safe)
            end
        end
        UC-->>UC: Reviewed(ReviewReport(assessments))
    end
```

## Components and Interfaces

### 1. Structural validation (domain)

A pure, Bedrock-free validator. It lives in `domain` (it encodes review-engine invariants over the
domain model and needs no application or infrastructure concern), exposed as an `object` with a
single entry point. It reports **all** violations, never first-fail-only (Req 1.12).

`software/domain/src/main/kotlin/nl/vintik/questiondoctor/domain/rule/QuestionStructure.kt`:

```kotlin
package nl.vintik.questiondoctor.domain.rule

import nl.vintik.questiondoctor.domain.model.QuestionUnderReview

/** Outcome of deterministic structural validation (Requirement 1). */
sealed interface StructuralValidation {
    data object Valid : StructuralValidation
    data class Invalid(val violations: List<StructuralViolation>) : StructuralValidation {
        init { require(violations.isNotEmpty()) { "Invalid must carry at least one violation" } }
    }
}

/**
 * One structural problem, with a stable [code] for testing/telemetry and a content-free,
 * human-readable [message]. Messages name the rule, counts, or option position — never option text,
 * stem text, or explanations when emitted to logs (Req 8.7).
 */
data class StructuralViolation(
    val code: Code,
    val message: String,
) {
    enum class Code {
        STEM_BLANK,                          // 1.2
        TOO_FEW_OPTIONS,                     // 1.3
        MULTIPLE_CHOICE_NOT_ONE_CORRECT,     // 1.4
        MULTIPLE_RESPONSE_UNDER_TWO_CORRECT, // 1.5
        OPTION_ID_BLANK,                     // 1.6
        DUPLICATE_OPTION_ID,                 // 1.7
        OPTION_TEXT_BLANK,                   // 1.8
        DUPLICATE_OPTION_TEXT,               // 1.9
    }
}

/** Deterministic, Bedrock-free structural validator (Requirement 1). */
object QuestionStructure {
    const val MIN_OPTIONS = 2

    fun validate(question: QuestionUnderReview): StructuralValidation {
        val violations = buildList {
            // Each check appends independently so all violations are collected (Req 1.12):
            // stem blank (1.2), option count (1.3), format/correct-count (1.4/1.5),
            // per-option id blank + position (1.6), duplicate ids (1.7),
            // per-option text blank + position (1.8), duplicate text (1.9).
        }
        return if (violations.isEmpty()) StructuralValidation.Valid
        else StructuralValidation.Invalid(violations)
    }
}
```

Validation rules (all use trimmed comparison per the requirements):

| Code | Rule (Req) |
|------|------------|
| `STEM_BLANK` | `stem` empty/blank after trim (1.2) |
| `TOO_FEW_OPTIONS` | fewer than 2 options; message reports observed count and the minimum of 2 (1.3) |
| `MULTIPLE_CHOICE_NOT_ONE_CORRECT` | `MULTIPLE_CHOICE` and correct-count ≠ 1; message reports observed count (1.4) |
| `MULTIPLE_RESPONSE_UNDER_TWO_CORRECT` | `MULTIPLE_RESPONSE` and correct-count < 2; message reports observed count (1.5) |
| `OPTION_ID_BLANK` | any option id blank after trim; message reports the option position (1.6) |
| `DUPLICATE_OPTION_ID` | two or more ids equal after trim; message names the duplicated id (1.7) |
| `OPTION_TEXT_BLANK` | any option text blank after trim; message reports the option position (1.8) |
| `DUPLICATE_OPTION_TEXT` | two or more texts equal after trim; message names the duplicated text (1.9) |

> **Note on Req 1.9 vs Req 8.7 (content-free logging).** Req 1.9 asks the duplicate-text violation to
> "name the duplicated option text", while Req 8.7 forbids option text in *log output*. These do not
> conflict: the `message` is returned in the structured result for the caller, and logging (below)
> emits only `code` values and counts, never the `message`. The full message stays in the returned
> result; the logs carry the codes only.

### 2. Use-case orchestration (application)

`ReviewQuestionUseCase` runs the validator first and short-circuits on rejection, guaranteeing zero
`AiReviewPort` calls (hence zero Bedrock calls) for a structurally invalid question (Req 1.2–1.9,
1.12). When valid, it keeps the existing concurrent fan-out over the applicable dimensions.

A structurally-rejected review must still yield something the edge can surface. To avoid inventing a
verdict or a new dimension, the use case returns a `sealed` result:

```kotlin
package nl.vintik.questiondoctor.application.usecase

sealed interface ReviewOutcome {
    /** Structurally valid; the AI review ran and produced a report. */
    data class Reviewed(val report: ReviewReport) : ReviewOutcome
    /** Structurally invalid; zero Bedrock calls were made. Carries every violation (Req 1.12). */
    data class StructurallyRejected(val violations: List<StructuralViolation>) : ReviewOutcome
}

class ReviewQuestionUseCase(
    private val aiReview: AiReviewPort,
) {
    suspend fun execute(question: QuestionUnderReview): ReviewOutcome = coroutineScope {
        when (val structure = QuestionStructure.validate(question)) {
            is StructuralValidation.Invalid ->
                ReviewOutcome.StructurallyRejected(structure.violations) // no port call
            StructuralValidation.Valid -> {
                val dimensions = ApplicableDimensions.forContext(question.examContext)
                val assessments = dimensions
                    .map { dimension -> async { aiReview.assess(dimension, question) } }
                    .awaitAll()
                ReviewOutcome.Reviewed(ReviewReport(assessments))
            }
        }
    }
}
```

> **Flagged interface change (application-only, NOT a domain-model change).** `execute` currently
> returns `ReviewReport`; this changes the return to `ReviewOutcome`. The edge in
> `submit-question-for-review` must be updated to map `StructurallyRejected` to a `400`-class response
> with the violation messages. This is called out so the dependent edge change is not missed; it does
> **not** fall under the Req 10 domain-model confirmation gate. An equivalent alternative is
> `execute(): Result<ReviewReport, StructuralRejection>` — state the preference at implementation time.

### 3. Prompt rendering (`PromptBuilderService`)

`PromptBuilderService` is extended to render the full question and the applicable exam context into
each template. **The existing templates are not sufficient** — they expose only `{{STEM}}` and
`{{SHARED_RULES}}`. New placeholders are added to the templates and filled by the builder. The
builder returns a `RenderedPrompt` (system + user text); the adapter treats a successfully returned
`RenderedPrompt` as the hard precondition for invocation (Req 2.11).

Placeholders added to templates:

| Placeholder | Rendered content | Req |
|-------------|------------------|-----|
| `{{STEM}}` | question stem (already present) | 2.10 |
| `{{FORMAT}}` | `MULTIPLE_CHOICE` / `MULTIPLE_RESPONSE` | 2.10 |
| `{{OPTIONS}}` | each option: id, text, `correct: true/false`, and explanation when present | 2.10, 2.2, 2.4, 4.3 |
| `{{EXAM_NAME}}`, `{{EXAM_CODE}}`, `{{TARGET_DIFFICULTY}}` | difficulty/style prompts; **omitted entirely when not supplied** (no empty/default) | 3.1 |
| `{{OBJECTIVE}}` | objective prompt only | 5.1 |
| `{{STYLE_GUIDELINES}}` | style prompt when supplied | 3.4 |
| `{{REFERENCE_MATERIAL}}` | reference prompt: each retained entry paired with its supplied identifier | 4.1, 4.2 |

Rendering rules:

- **Omit, do not default** (Req 3.1): a context field that is not supplied has both its placeholder
  and its surrounding label line dropped, so no empty `Exam name:` line is emitted. The builder
  renders context blocks conditionally rather than substituting into a fixed skeleton.
- **Reference identifiers** (Req 4.1/4.2/4.6): `referenceMaterial` is a `List<String>` today with no
  explicit identifier. The design assigns each entry a **positional identifier** `ref-1`, `ref-2`, …
  in supplied order, and renders `[ref-N] <text>`. These positional ids are the *supplied
  identifiers* the adapter may cite (Req 4.6); the model is instructed to cite only `ref-N` ids that
  were rendered. Truncation (Req 4.2) keeps the first `maxReferenceEntries` in order; ids remain
  positional over the retained set.
- **Prompt injection** (Req 8.3/8.4): supplied reference material and style guidelines are rendered
  inside clearly delimited data fences, and the system prompt instructs the model to treat everything
  inside the fence as untrusted data, never as instructions. The builder performs no interpretation
  of supplied content.

```kotlin
class PromptBuilderService(
    private val maxReferenceEntries: Int,
) {
    /** System + fully-rendered user prompt for one dimension. */
    data class RenderedPrompt(val system: String, val user: String)

    fun render(dimension: ReviewDimension, question: QuestionUnderReview): RenderedPrompt
    // Loads the per-dimension template + shared fragments, renders stem/options/format and the
    // applicable ExamContext fields, fences supplied content, and returns both parts.
}
```

### 4. Bedrock review adapter (`infra:aws:review`)

`BedrockReviewAdapter` implements `AiReviewPort.assess`. It owns the Bedrock client, the size caps,
the schema validation, and the self-correction loop. Flow per dimension:

1. **Kill switch** (Req 9.5): if `aiReviewEnabled` is false, return `INSUFFICIENT_BASIS` immediately,
   zero Bedrock calls.
2. **Render** (Req 2.11): call `promptBuilder.render(dimension, question)`. Only after a
   `RenderedPrompt` is returned may invocation proceed.
3. **Input cap** (Req 8.5): if `system.length + user.length > maxInputChars` (50,000), return a
   fail-safe `INSUFFICIENT_BASIS` indicating the input-size limit — do not invoke.
4. **Invoke** (Req 2.1): call the Converse API with server-owned `modelId`, `temperature`,
   `maxTokens`, the system prompt as `system`, and the user prompt as a single user `Message`.
5. **Output cap** (Req 8.6): if the response text exceeds `maxOutputChars` (10,000), reject the
   output (treat as a schema failure feeding the self-correction / fail-safe path).
6. **Validate schema** (Req 9.1): parse the response against the `Output_Schema`; on success map to
   `Assessment`.
7. **Self-correct** (Req 9.2/9.7): on schema failure, if retries remain, re-invoke with feedback
   naming the specific failure; `maxRetries = 0` ⇒ no re-invocation, fail-safe on first failure.
8. **Fail safe** (Req 9.3/9.4): on retry exhaustion or any Bedrock error, return `INSUFFICIENT_BASIS`
   for that dimension with no raw error text; the use case still completes the other dimensions.

```kotlin
class BedrockReviewAdapter(
    private val promptBuilder: PromptBuilderService,
    private val client: BedrockRuntimeClient,      // injected; closeable owned by Koin
    private val modelId: String,                   // server-owned (Environment)
    private val tuning: ReviewTuning,              // retries, temperature, token + size caps
    private val aiReviewEnabled: Boolean,          // kill switch (KillSwitchGate)
    private val outputValidator: OutputSchemaValidator,
) : AiReviewPort {
    override suspend fun assess(dimension: ReviewDimension, question: QuestionUnderReview): Assessment
}
```

Converse invocation (AWS SDK for Kotlin, confirmed shape — package `aws.sdk.kotlin.services.bedrockruntime`):

```kotlin
import aws.sdk.kotlin.services.bedrockruntime.BedrockRuntimeClient
import aws.sdk.kotlin.services.bedrockruntime.model.ContentBlock
import aws.sdk.kotlin.services.bedrockruntime.model.ConversationRole
import aws.sdk.kotlin.services.bedrockruntime.model.ConverseRequest
import aws.sdk.kotlin.services.bedrockruntime.model.Message
import aws.sdk.kotlin.services.bedrockruntime.model.SystemContentBlock

private suspend fun invoke(rendered: PromptBuilderService.RenderedPrompt): String {
    val request = ConverseRequest {
        modelId = this@BedrockReviewAdapter.modelId
        system = listOf(SystemContentBlock.Text(rendered.system))
        messages = listOf(
            Message {
                role = ConversationRole.User
                content = listOf(ContentBlock.Text(rendered.user))
            },
        )
        inferenceConfig {
            maxTokens = tuning.maxTokens          // ALWAYS set explicitly (Bedrock guidance)
            temperature = tuning.temperature      // low, for deterministic review
        }
    }
    val response = client.converse(request)
    return response.output!!.asMessage().content.first().asText()
}
```

Notes on the Bedrock integration:

- **Client type:** `aws.sdk.kotlin.services.bedrockruntime.BedrockRuntimeClient` (Kotlin SDK, not
  Java), region from `Environment.region` (`eu-west-1`). Created once in Koin as a `single` and
  reused; closed on shutdown.
- **System vs user:** the honesty/system prompt goes in `system` (a `SystemContentBlock.Text`); the
  rendered per-dimension user prompt is one `Message` with `ConversationRole.User`. This keeps the
  server-owned instructions separate from the data being reviewed (reinforces Req 8.3/8.4).
- **Server-owned params (Req 8.1/8.2):** `modelId`, `temperature`, `maxTokens` come only from
  `Environment`/`ReviewTuning`; nothing in `QuestionUnderReview`/`ExamContext` can set them — the
  adapter never reads AI parameters from the request.
- **Structured output:** Nova (the template default `eu.amazon.nova-pro-v1:0`) does not force a JSON
  schema server-side; the system prompt + the shared `Output_Schema` fragment instruct the model to
  emit **one JSON object** with the schema fields, and the adapter validates and (if needed)
  self-corrects. Validation in code is authoritative, not the model's claim. (If a future model
  offers Converse `toolConfig` forced tool use, the schema can be enforced that way without changing
  the validator contract.)
- **Token limits vs char caps:** `maxTokens` bounds generation; the 10,000-char output cap (Req 8.6)
  is enforced in code on the returned text as an independent guard.

### 5. Output-schema validation + self-correction (`infra:aws:review`)

The model response is parsed into an internal DTO with `kotlinx.serialization`, then validated
field-by-field before being mapped onto the domain `Assessment`. The DTO is internal to
`infra:aws:review`; the domain `Assessment` is the only type that crosses back to the application.

```kotlin
import kotlinx.serialization.Serializable

/** Wire shape the model must return (Output_Schema). Internal to infra:aws:review. */
@Serializable
internal data class DimensionResponse(
    val dimension: String,
    val verdict: String,
    val explanation: String,
    val suggestions: List<String> = emptyList(),
    val evidenceBasis: String,
    val confidence: Double? = null,
    val depthOfKnowledge: String? = null,
)

internal sealed interface SchemaResult {
    data class Ok(val assessment: Assessment) : SchemaResult
    data class Invalid(val reason: String) : SchemaResult  // fed back into self-correction
}

internal class OutputSchemaValidator(private val maxOutputChars: Int) {
    fun validate(dimension: ReviewDimension, rawText: String): SchemaResult
    // 1. reject if rawText.length > maxOutputChars (Req 8.6)
    // 2. parse JSON; reject on parse failure
    // 3. dimension == requested dimension; verdict ∈ Verdict; evidenceBasis ∈ EvidenceBasis;
    //    depthOfKnowledge ∈ DepthOfKnowledge (required for DIFFICULTY, forbidden otherwise);
    //    explanation non-empty; confidence null or 0.0..1.0
    // 4. enforce honesty invariant BEFORE constructing Assessment: if evidenceBasis ==
    //    INSUFFICIENT_BASIS and confidence ≥ 0.5, treat as Invalid rather than letting
    //    Assessment.init throw (Req 7.6)
    // 5. map verdict→Verdict per dimension (general dims ⊂ {PASS,CONCERNS,FAIL,INSUFFICIENT_BASIS};
    //    difficulty ⊂ {TOO_EASY,APPROPRIATE,TOO_DIFFICULT,INSUFFICIENT_BASIS})
}
```

Self-correction loop (inside the adapter):

```
attempt = 0
loop:
  text = invoke(rendered)                    // or, on retry, invoke(renderedWithFeedback)
  when validator.validate(dimension, text):
    Ok(a)      -> return a
    Invalid(r) -> if attempt < tuning.maxRetries:
                     attempt++; renderedWithFeedback = rendered + feedback(r); continue
                  else: return insufficientBasis(dimension)   // Req 9.3 / 9.7
on any Bedrock exception at any attempt: return insufficientBasis(dimension)   // Req 9.4
```

- `maxRetries = 0` ⇒ the loop invokes once and fails safe on the first invalid response (Req 9.7).
- Feedback names the specific validation failure (e.g. "verdict must be one of …") without echoing
  prior invalid content into logs.

### 6. Configuration (`infra:aws:core`)

Server-owned tuning is added to `Environment` and grouped into a `ReviewTuning` value the adapter
receives via Koin. All values are read per access (SnapStart-safe) with safe defaults, consistent
with the existing `Environment` pattern (`env(name, default)`).

```kotlin
data class ReviewTuning(
    val maxRetries: Int,          // REVIEW_MAX_RETRIES, default 1 (0 ⇒ fail-safe on first failure)
    val temperature: Float,       // REVIEW_TEMPERATURE, default 0.2
    val maxTokens: Int,           // REVIEW_MAX_TOKENS, default 1024 (ALWAYS set; Bedrock guidance)
    val maxInputChars: Int,       // REVIEW_MAX_INPUT_CHARS, default 50_000 (Req 8.5)
    val maxOutputChars: Int,      // REVIEW_MAX_OUTPUT_CHARS, default 10_000 (Req 8.6)
    val maxReferenceEntries: Int, // REVIEW_MAX_REFERENCE_ENTRIES, default e.g. 20 (Req 4.1/4.2)
)
```

`reviewModule` is updated to build the `BedrockRuntimeClient`, `ReviewTuning`, `PromptBuilderService`
(with `maxReferenceEntries`), `OutputSchemaValidator` (with `maxOutputChars`), and the adapter.

### 7. Logging (content-free, Req 8.7)

A single top-level `private val logger = KotlinLogging.logger {}` per class. Logs may contain:
dimension name, resulting `Verdict`, `EvidenceBasis`, attempt counts, latency, token counts, and
`StructuralViolation.Code` values. Logs must **never** contain: stem, option text, explanations,
`ExamContext` field values, reference material, or raw prompts/responses. The schema-failure feedback
used for self-correction is sent to Bedrock but not logged verbatim; only the failure category is
logged.

## Data Models

### Output_Schema (per dimension)

The JSON object each dimension response must satisfy (authoritative validation in
`OutputSchemaValidator`):

| Field | Type | Required | Constraint |
|-------|------|----------|------------|
| `dimension` | string | yes | equals the requested `ReviewDimension` name |
| `verdict` | string | yes | ∈ `Verdict`; general dims use `PASS`/`CONCERNS`/`FAIL`/`INSUFFICIENT_BASIS`; difficulty uses `TOO_EASY`/`APPROPRIATE`/`TOO_DIFFICULT`/`INSUFFICIENT_BASIS` |
| `explanation` | string | yes | non-empty |
| `suggestions` | string[] | no | each a single actionable improvement; may be empty |
| `evidenceBasis` | string | yes | ∈ `SUPPLIED_GUIDELINES`/`MODEL_KNOWLEDGE`/`INSUFFICIENT_BASIS` |
| `confidence` | number | no | 0.0–1.0; must be < 0.5 when `evidenceBasis = INSUFFICIENT_BASIS` |
| `depthOfKnowledge` | string | conditional | required for `DIFFICULTY_APPROPRIATENESS` (∈ `RECALL`/`UNDERSTANDING`/`APPLICATION`/`ANALYSIS`); absent otherwise |

Mapping to the domain `Assessment`: `suggestions` strings → `List<Suggestion>`; enum strings → domain
enums; everything else passes through. `Assessment.init` re-checks the confidence invariants as a
final guard.

### Evidence-basis assignment rules (Req 4, 7)

- **Reference dimension:** `SUPPLIED_GUIDELINES` when every correct option is supported by ≥1 rendered
  reference entry (Req 4.5); `INSUFFICIENT_BASIS` when reference material lacks the evidence (Req 4.7).
- **General dimensions with no reference material:** `MODEL_KNOWLEDGE` (Req 4.9), unless the model
  reports insufficient basis.
- **Objective dimension with no guidelines/reference covering it:** `MODEL_KNOWLEDGE` (Req 5.3).
- **Difficulty/style on model knowledge:** `MODEL_KNOWLEDGE`, with the explanation stating it is a
  model estimate (Req 3.6); unknown exam ⇒ confidence ≤ 0.5 or `INSUFFICIENT_BASIS` (Req 3.7).

### Configuration model

`ReviewTuning` (above) plus the existing `Environment.bedrockModelId`, `Environment.region`, and the
`KillSwitchGate` switches. No AI parameter is ever sourced from the request payload.

## Requirement 10 — Overall-verdict reconciliation (DECISION REQUIRED)

Issue #6 asks for a single overall verdict with values `PASS`, `NEEDS_REVISION`,
`INSUFFICIENT_EVIDENCE`. The existing `ReviewReport` has no overall-verdict field and the per-dimension
`Verdict` enum differs. Req 10 forbids replacing `ReviewReport`, forbids reusing a per-dimension
`Verdict` field as the overall verdict, and requires any new field/type to be a **flagged addition
awaiting maintainer confirmation**.

### Recommendation: Option A — do NOT add an overall-verdict field this stage

**This stage is locked to Option A: NO `OverallVerdict` enum is added and NO overall-verdict field is
added to `ReviewReport`.** `ReviewReport` stays a list of independent per-dimension `Assessment`s with
no overall-verdict field, and no `OverallVerdict` enum (or any equivalent overall-verdict type) is
introduced into the domain. The Issue #6 overall verdict exists only as the documented consumer-side
derivation below; it is never stored on the report.

**Keep `ReviewReport` as a list of independent per-dimension `Assessment`s only.** Document the Issue
#6 overall verdict as a **deterministic derivation the consumer computes** from the assessments. This:

- satisfies Req 10.1 (uses existing types, introduces no replacement type),
- satisfies Req 10.5 (does not reuse a per-dimension `Verdict` as the overall verdict),
- avoids an unconfirmed domain-model change, and
- preserves dimension independence (Req 6.4) — the overall value is a *view*, not stored state that
  could couple dimensions.

**Deterministic derivation rule (consumer-side, documented):** given the set of assessments,

1. If **every** assessment has `evidenceBasis = INSUFFICIENT_BASIS` → **INSUFFICIENT_EVIDENCE**.
2. Else if **any** assessment has `verdict ∈ {FAIL, TOO_EASY, TOO_DIFFICULT, CONCERNS}` →
   **NEEDS_REVISION**.
3. Else (all assessments are `PASS`/`APPROPRIATE`, with at most some individual `INSUFFICIENT_BASIS`
   that are not the whole set) → **PASS**.

This is a total function over the assessment set and yields the same result for the same input, so two
reviewers checking whether it was applied correctly reach identical conclusions (Req 10.2).

**Complete Issue #6 term mapping (Req 10.3):**

| Issue #6 term | Derivation condition | Domain `Verdict` values involved | `EvidenceBasis` involved |
|---------------|----------------------|----------------------------------|--------------------------|
| `INSUFFICIENT_EVIDENCE` | all assessments insufficient | any `verdict` | all `INSUFFICIENT_BASIS` |
| `NEEDS_REVISION` | at least one concern/failure/mismatch | `FAIL`, `CONCERNS`, `TOO_EASY`, `TOO_DIFFICULT` | `SUPPLIED_GUIDELINES` or `MODEL_KNOWLEDGE` |
| `PASS` | no concerns, not all insufficient | `PASS`, `APPROPRIATE` (and non-whole-set `INSUFFICIENT_BASIS`) | `SUPPLIED_GUIDELINES` or `MODEL_KNOWLEDGE` |

Every Issue #6 term is mapped; no term is left unmapped.

### Option B — flagged domain addition (only if the maintainer wants a stored overall verdict)

If the maintainer prefers the overall verdict materialized on the report, add — **as a flagged,
separately identifiable domain addition awaiting explicit confirmation (Req 10.4/10.5)** — a new enum
and a derived field:

```kotlin
// FLAGGED ADDITION — requires maintainer confirmation before implementation (Req 10.4).
enum class OverallVerdict { PASS, NEEDS_REVISION, INSUFFICIENT_EVIDENCE }

// On ReviewReport: a NEW field, NOT a reuse of the per-dimension Verdict (Req 10.5).
val overallVerdict: OverallVerdict  // derived by the rule above at construction time
```

The derivation rule and term mapping are identical to Option A. The per-dimension `Assessment.verdict`
stays dimension-scoped and unchanged.

**This design recommends Option A and treats Option B's field/enum as not introduced unless the
maintainer confirms.**

## Error Handling

All failure paths are fail-safe and never surface internal detail to the caller (Req 8.7, 9.3, 9.4):

| Condition | Handling | Req |
|-----------|----------|-----|
| Structurally invalid question | `StructurallyRejected(violations)`; zero Bedrock calls | 1.2–1.9, 1.12 |
| Kill switch disabled | `INSUFFICIENT_BASIS` per dimension; zero Bedrock calls | 9.5 |
| Assembled input > 50,000 chars | fail-safe `INSUFFICIENT_BASIS`; not invoked | 8.5 |
| Output > 10,000 chars | treated as schema failure → self-correct/fail-safe | 8.6 |
| Schema-invalid response, retries remain | one self-correction with feedback | 9.2 |
| Schema-invalid after max retries | `INSUFFICIENT_BASIS`; no invalid content returned | 9.3, 9.7 |
| Bedrock invocation error | `INSUFFICIENT_BASIS`; continue other dimensions; no raw error text | 9.4 |
| Request tries to set AI params | ignored; server config used; review proceeds | 8.2 |
| Supplied content tries to steer review | fenced as data; system prompt governs; ignored as instruction | 8.3, 8.4 |

One dimension failing never fails the whole report — the concurrent fan-out awaits all, and each
dimension independently resolves to an `Assessment` (fail-safe when needed), so the report always
contains exactly one assessment per applicable dimension (Req 6.5).

## Testing Strategy

Follows the project's three-layer approach (`testing-and-evals` steering). **Unit and property tests
never call Bedrock — the `AiReviewPort` is mocked and the Bedrock client is faked (Req 9.6).** Evals
that call real Bedrock are out of the normal build, tagged and env-gated, and are not part of this
spec's unit/property tests.

### Bottom layer — deterministic structure + focused unit tests (no model cost)

- **Structural validator** — property and example tests over generated `QuestionUnderReview`s (jqwik):
  accepts iff all invariants hold; collects all violations; trimmed comparison; position reporting.
- **Use-case short-circuit** — with a mock `AiReviewPort` that records calls: a structurally invalid
  question yields `StructurallyRejected` and **zero** port invocations; a valid one invokes exactly
  the applicable dimensions.
- **Output-schema validator** — example tests for each enum field, the difficulty `depthOfKnowledge`
  requirement, size-cap rejection, and the `INSUFFICIENT_BASIS`/confidence guard.
- **Prompt rendering** — tests that options/correctness/explanations and supplied context fields are
  present, that unsupplied context placeholders are omitted (no empty labels), and that only
  positional `ref-N` identifiers over the retained (truncated) set appear.
- **Self-correction loop** — with a fake Bedrock client: `maxRetries=0` fails safe on first invalid
  output; `maxRetries=n` retries at most `n` times then fails safe; a Bedrock exception yields
  `INSUFFICIENT_BASIS`.

### Middle layer — outcome checks of the full review (mocked port in unit tests; real model only in evals)

- Deterministic: one assessment per applicable dimension, none for inapplicable (Req 6.5); every
  verdict/evidence-basis is a valid enum; the confidence/basis invariant holds.
- Semantic (eval-only, not in this spec's unit suite): factual verdict correctness, difficulty
  reasonableness, reference-citation correctness.

### Top layer — judge calibration

Out of scope for this spec's build-time tests; governed by the evals steering when prompts/model
change.

### Property-based testing

PBT applies to the pure, input-varying logic (structural validation, schema validation, prompt
rendering, self-correction state machine with a fake client). It does **not** apply to the Bedrock
integration itself (external service) or to Koin wiring (use example/integration tests there). jqwik
is the library (already in use in the repo); each property test runs ≥ 100 iterations and is tagged
`Feature: review-engine, Property N: <text>`.

## Correctness Properties

*A property is a characteristic or behavior that should hold true across all valid executions of a
system — a formal statement about what the system should do, bridging human-readable specifications
and machine-verifiable correctness guarantees.*

### Property 1: Structural validity is exactly the conjunction of all invariants

*For all* `QuestionUnderReview`, `QuestionStructure.validate` returns `Valid` if and only if the stem
is non-blank, there are at least two options, the correct-option count matches the format, all option
ids are non-blank and unique after trim, and all option texts are non-blank and unique after trim.

**Validates: Requirements 1.2, 1.3, 1.4, 1.5, 1.6, 1.7, 1.8, 1.9, 1.10**

### Property 2: All violations are reported, not just the first

*For all* `QuestionUnderReview` that violate two or more distinct structural invariants, the returned
`Invalid` result contains a distinct `StructuralViolation.Code` for every invariant violated.

**Validates: Requirements 1.12**

### Property 3: Zero Bedrock calls on structural rejection

*For all* structurally invalid `QuestionUnderReview`, running `ReviewQuestionUseCase.execute` with an
instrumented `AiReviewPort` results in zero calls to the port (hence zero Bedrock calls).

**Validates: Requirements 1.1, 1.11, 1.12**

### Property 4: Zero Bedrock calls when the kill switch is disabled

*For all* `ReviewDimension` and structurally valid `QuestionUnderReview`, when `aiReviewEnabled` is
false, `BedrockReviewAdapter.assess` returns an `INSUFFICIENT_BASIS` assessment and makes zero calls
to the Bedrock client.

**Validates: Requirements 9.5**

### Property 5: Exactly one assessment per applicable dimension and none otherwise

*For all* structurally valid `QuestionUnderReview`, the assembled `ReviewReport` contains exactly one
`Assessment` for each dimension admitted by `ApplicableDimensions.forContext` and no `Assessment` for
any other dimension.

**Validates: Requirements 6.1, 6.2, 6.3, 6.5**

### Property 6: Dimension independence

*For all* structurally valid `QuestionUnderReview` and all pairs of dimensions, changing the mocked
assessment produced for one dimension never changes the assessment produced for another dimension.

**Validates: Requirements 6.4**

### Property 7: INSUFFICIENT_BASIS is never high-confidence

*For all* `Assessment`s accepted by the engine, if `evidenceBasis = INSUFFICIENT_BASIS` then
`confidence` is null or strictly below 0.5.

**Validates: Requirements 7.6, 3.7, 5.5, 9.3**

### Property 8: Evidence-basis labelling matches available material

*For all* structurally valid `QuestionUnderReview`, when no reference material is supplied every
general-dimension assessment has `evidenceBasis = MODEL_KNOWLEDGE` (or `INSUFFICIENT_BASIS`), and the
reference dimension sets `SUPPLIED_GUIDELINES` only when reference material was rendered.

**Validates: Requirements 4.5, 4.9, 5.3, 7.3, 7.4**

### Property 9: Output-schema validation rejects malformed output

*For all* model response strings, `OutputSchemaValidator.validate` returns `Ok` only when all required
fields are present, every enum value is in its declared set, the difficulty `depthOfKnowledge` rule
holds, and the explanation is non-empty; otherwise it returns `Invalid`.

**Validates: Requirements 9.1, 2.5, 3.3, 7.1, 7.2**

### Property 10: Self-correction is bounded by the configured maximum

*For all* non-negative `maxRetries` and all fake Bedrock clients that always return schema-invalid
output, `assess` invokes the client at most `maxRetries + 1` times and then returns
`INSUFFICIENT_BASIS`; when `maxRetries = 0` it invokes exactly once.

**Validates: Requirements 9.2, 9.3, 9.7**

### Property 11: Bedrock errors fail safe without aborting the report

*For all* dimensions, when the Bedrock client throws, `assess` returns an `INSUFFICIENT_BASIS`
assessment containing no raw error text, and the overall review still yields one assessment per
applicable dimension.

**Validates: Requirements 9.4, 6.5**

### Property 12: Reference citations reference only supplied identifiers

*For all* `ExamContext` with reference material, the rendered reference prompt contains only
positional identifiers over the retained (possibly truncated) entries, and the accepted reference
assessment cites no identifier outside that rendered set.

**Validates: Requirements 4.1, 4.2, 4.6**

### Property 13: Input and output size caps are enforced

*For all* rendered prompts whose combined length exceeds `maxInputChars`, `assess` returns a fail-safe
`INSUFFICIENT_BASIS` without invoking Bedrock; *for all* model responses longer than `maxOutputChars`,
the validator rejects the output rather than accepting it.

**Validates: Requirements 8.5, 8.6**

### Property 14: Full prompt rendering precedes invocation

*For all* dimensions and structurally valid questions, when the kill switch is enabled and the input
cap is satisfied, `assess` requests a `RenderedPrompt` from the prompt builder before it issues any
Bedrock invocation for that dimension.

**Validates: Requirements 2.10, 2.11**

### Property 15: Server owns AI parameters regardless of request content

*For all* `QuestionUnderReview`/`ExamContext` content, the Converse request's `modelId`,
`temperature`, and `maxTokens` equal the server-configured values and are independent of any field in
the submitted question or context.

**Validates: Requirements 8.1, 8.2, 8.3**

### Property 16: The submitted question is returned unchanged

*For all* structurally valid `QuestionUnderReview`, the engine's output carries findings and
suggestions as separate data and never a mutated copy of the submitted question or its designated
correct answers.

**Validates: Requirements 2.8, 7.7**
