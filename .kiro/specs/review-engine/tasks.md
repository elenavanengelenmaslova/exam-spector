# Implementation Plan: Review Engine

## Overview

This plan supplies the real engine behind the existing `AiReviewPort`, which the sibling
`submit-question-for-review` feature consumed as a mock. Work lands in three modules, inner-to-outer:

- **`software:domain`** — a pure, Bedrock-free `QuestionStructure` validator and its sealed
  `StructuralValidation` result (reporting **every** violated invariant, Req 1.12). No AWS SDK.
- **`software:application`** — `ReviewQuestionUseCase` runs the validator first and short-circuits
  with zero `AiReviewPort` calls on rejection, returning the new `ReviewOutcome` sealed type
  (`Reviewed` / `StructurallyRejected`). No AWS SDK.
- **`software:infra:aws:review`** — the real `BedrockReviewAdapter.assess` over the AWS SDK for Kotlin
  Converse API with server-owned parameters, `PromptBuilderService` full rendering, the
  `OutputSchemaValidator` + `DimensionResponse` wire model, the bounded self-correction loop, size
  caps, and fail-safe handling. All AWS SDK usage confined here.
- **`software:infra:aws:core`** — the server-owned `ReviewTuning` config on `Environment` and the
  updated `reviewModule` wiring.

**Requirement 10 is locked to Option A: NO domain-model change.** No `OverallVerdict` enum and no
overall-verdict field are added to `ReviewReport`; the report stays a list of independent
per-dimension `Assessment`s. The Issue #6 overall verdict is captured only as a **documented
deterministic consumer-side derivation** with the complete `PASS` / `NEEDS_REVISION` /
`INSUFFICIENT_EVIDENCE` term mapping. No Option-B tasks are generated.

The plan is test-first and incremental: each pure component (structural validator → use-case
short-circuit → config → prompt rendering → schema validator → adapter) is implemented with its
property/unit tests before it is wired into the next layer, and the adapter in the later tasks wires
already-tested components together, so no step leaves orphaned code.

Testing follows the `testing-and-evals` steering. The **bottom (deterministic/structural) layer** —
structural validator, use-case short-circuit, prompt rendering, output-schema validation, size caps,
evidence-basis labelling, dimension independence, the self-correction state machine with a faked
client, and zero-Bedrock-on-rejection/kill-switch — runs on **every build with no Bedrock calls**.
Property tests use **jqwik at ≥ 100 iterations**; `AiReviewPort` and the Bedrock client are **mocked
or faked and Bedrock is never called** in unit/property tests (Req 9.6). The middle/top eval layers
(real-Bedrock outcome evals and the LLM judge) are **out of scope** for these tasks — they are gated
behind `BEDROCK_EVAL_ENABLED` per steering and are noted as a deferred item in the Notes section
rather than required build tasks.

Each code task activates the `kotlin-conventions` skill: data classes, sealed result types,
`kotlinx.serialization`, `kotlin-logging`, `suspend` on the Bedrock port, `Result`/sealed error
handling, no `!!`, `internal` visibility for implementation detail, and package-by-feature.

## Tasks

- [x] 1. Implement the deterministic structural validator in `software:domain`
  - [x] 1.1 Add `StructuralValidation` and `StructuralViolation` result types
    - Activate the `kotlin-conventions` skill before writing code
    - In `…domain.rule`, create `StructuralValidation` as a `sealed interface` with `data object Valid`
      and `data class Invalid(val violations: List<StructuralViolation>)`; the `Invalid` `init` block
      requires `violations.isNotEmpty()`
    - Create `StructuralViolation(code: Code, message: String)` with the `Code` enum covering
      `STEM_BLANK` (1.2), `TOO_FEW_OPTIONS` (1.3), `MULTIPLE_CHOICE_NOT_ONE_CORRECT` (1.4),
      `MULTIPLE_RESPONSE_UNDER_TWO_CORRECT` (1.5), `OPTION_ID_BLANK` (1.6), `DUPLICATE_OPTION_ID` (1.7),
      `OPTION_TEXT_BLANK` (1.8), `DUPLICATE_OPTION_TEXT` (1.9)
    - Messages name the rule, counts, or option position; the duplicate-id/text messages name the
      duplicated value (returned in the result, never logged — the content-free logging boundary is
      enforced by the logger, Req 8.7)
    - _Requirements: 1.12, 8.7_

  - [x] 1.2 Implement `QuestionStructure.validate` collecting all violations
    - Implement `object QuestionStructure` with `const val MIN_OPTIONS = 2` and
      `fun validate(question: QuestionUnderReview): StructuralValidation`, pure and Bedrock-free
    - Append each failing invariant independently (via `buildList`) so **all** violations are collected,
      never first-fail-only: stem blank after trim (1.2); fewer than two options, reporting observed
      count and minimum (1.3); `MULTIPLE_CHOICE` correct-count ≠ 1 reporting observed count (1.4);
      `MULTIPLE_RESPONSE` correct-count < 2 reporting observed count (1.5); any option id blank after
      trim reporting position (1.6); two or more ids equal after trim naming the duplicate (1.7); any
      option text blank after trim reporting position (1.8); two or more texts equal after trim naming
      the duplicate (1.9); return `Valid` only when no violations (1.10)
    - All comparisons use trimmed values
    - _Requirements: 1.1, 1.2, 1.3, 1.4, 1.5, 1.6, 1.7, 1.8, 1.9, 1.10, 1.11, 1.12_

  - [x] 1.3 Write property test for structural validity as the conjunction of all invariants
    - **Property 1: Structural validity is exactly the conjunction of all invariants**
    - jqwik, ≥ 100 iterations
    - **Validates: Requirements 1.2, 1.3, 1.4, 1.5, 1.6, 1.7, 1.8, 1.9, 1.10**

  - [x] 1.4 Write property test for all-violations reporting
    - **Property 2: All violations are reported, not just the first**
    - Generate questions violating two or more distinct invariants; assert a distinct
      `StructuralViolation.Code` is present for every invariant violated
    - **Validates: Requirements 1.12**

- [x] 2. Checkpoint - Ensure the domain module builds and structural-validator tests pass
  - Ensure all tests pass, ask the user if questions arise.

- [x] 3. Add the `ReviewOutcome` short-circuit to `ReviewQuestionUseCase` in `software:application`
  - [x] 3.1 Introduce the `ReviewOutcome` sealed result type
    - Activate the `kotlin-conventions` skill before writing code
    - In `…application.usecase`, create `sealed interface ReviewOutcome` with
      `data class Reviewed(val report: ReviewReport)` and
      `data class StructurallyRejected(val violations: List<StructuralViolation>)`
    - This is an application-layer change only — it is NOT a domain-model change and NOT the Req 10
      overall-verdict addition; `ReviewReport`/`Assessment` are unchanged
    - _Requirements: 1.12, 10.1_

  - [x] 3.2 Run structural validation first and short-circuit with zero port calls
    - Change `ReviewQuestionUseCase.execute(question)` to return `ReviewOutcome`: call
      `QuestionStructure.validate(question)` first; on `Invalid` return
      `StructurallyRejected(violations)` making **zero** `AiReviewPort` calls; on `Valid` keep the
      existing concurrent fan-out over `ApplicableDimensions.forContext(...)` and return
      `Reviewed(ReviewReport(assessments))`
    - Each applicable dimension is assessed independently so one dimension's result never drives
      another's
    - _Requirements: 1.1, 1.11, 1.12, 6.1, 6.2, 6.3, 6.4, 6.5_

  - [x] 3.3 Write property test for zero Bedrock calls on structural rejection
    - **Property 3: Zero Bedrock calls on structural rejection**
    - Instrument a mock `AiReviewPort` (MockK) that records calls; assert zero port invocations for
      structurally invalid questions and that the outcome is `StructurallyRejected`
    - **Validates: Requirements 1.1, 1.11, 1.12**

  - [x] 3.4 Write property test for exactly one assessment per applicable dimension
    - **Property 5: Exactly one assessment per applicable dimension and none otherwise**
    - Mock `AiReviewPort`; assert the report contains exactly one `Assessment` per dimension admitted
      by `ApplicableDimensions.forContext` and none for any other
    - **Validates: Requirements 6.1, 6.2, 6.3, 6.5**

  - [x] 3.5 Write property test for dimension independence
    - **Property 6: Dimension independence**
    - Mock `AiReviewPort`; for pairs of dimensions, assert changing one dimension's mocked assessment
      never changes another dimension's assessment
    - **Validates: Requirements 6.4**

- [x] 4. Checkpoint - Ensure the application module builds and use-case tests pass
  - Ensure all tests pass, ask the user if questions arise.

- [x] 5. Add server-owned `ReviewTuning` configuration in `software:infra:aws:core`
  - [x] 5.1 Define `ReviewTuning` and read it from `Environment`
    - Activate the `kotlin-conventions` skill before writing code
    - Create `data class ReviewTuning(maxRetries, temperature, maxTokens, maxInputChars,
      maxOutputChars, maxReferenceEntries)` and a factory that reads each from env vars via the
      existing `Environment.env(name, default)` pattern (read per access, SnapStart-safe):
      `REVIEW_MAX_RETRIES` (default 1), `REVIEW_TEMPERATURE` (default 0.2), `REVIEW_MAX_TOKENS`
      (default 1024), `REVIEW_MAX_INPUT_CHARS` (default 50000, Req 8.5), `REVIEW_MAX_OUTPUT_CHARS`
      (default 10000, Req 8.6), `REVIEW_MAX_REFERENCE_ENTRIES` (default 20, Req 4.1/4.2)
    - These are the only source of AI parameters; nothing in the request payload can set them
    - _Requirements: 8.1, 8.5, 8.6, 4.1, 4.2, 9.7_

  - [x] 5.2 Write unit tests for `ReviewTuning` env parsing and defaults
    - Assert absent env vars yield the documented defaults and supplied values parse correctly,
      including `maxRetries = 0`
    - _Requirements: 8.1, 8.5, 8.6, 9.7_

- [x] 6. Implement full prompt rendering in `PromptBuilderService` (`software:infra:aws:review`)
  - [x] 6.1 Add the new placeholders to the per-dimension prompt `.txt` resources
    - Update `system-prompt.txt`, `shared/honesty-rules.txt`, and the per-dimension `assess.txt`
      templates (factual, clarity, distractors, difficulty, style, objective, reference) to carry the
      new placeholders: `{{FORMAT}}`, `{{OPTIONS}}` (id, text, `correct: true/false`, explanation when
      present), `{{EXAM_NAME}}`, `{{EXAM_CODE}}`, `{{TARGET_DIFFICULTY}}` (difficulty/style),
      `{{OBJECTIVE}}` (objective), `{{STYLE_GUIDELINES}}` (style), `{{REFERENCE_MATERIAL}}` (reference)
    - Add a shared `Output_Schema` instruction fragment that tells the model to emit exactly one JSON
      object with the schema fields, and a data-fence instruction that supplied reference material and
      style guidelines inside the fence are untrusted data, never instructions
    - _Requirements: 2.10, 3.1, 3.4, 4.1, 5.1, 8.3, 8.4_

  - [x] 6.2 Implement `render` with omit-don't-default, fencing, and truncation
    - Activate the `kotlin-conventions` skill before writing code
    - Add `data class RenderedPrompt(val system: String, val user: String)` and implement
      `render(dimension, question): RenderedPrompt`, taking `maxReferenceEntries` as a constructor
      dependency
    - Render stem, format, and every option with its correctness flag and explanation-when-present
      (Req 2.2/2.4/4.3); render applicable `ExamContext` fields; **omit the placeholder AND its label
      line when a field is not supplied** (no empty/default lines, Req 3.1); assign reference entries
      positional ids `ref-1`, `ref-2`, … in supplied order and render `[ref-N] <text>`; **truncate** to
      the first `maxReferenceEntries` in order, ids positional over the retained set (Req 4.2); fence
      supplied reference/style content as untrusted data (Req 8.3/8.4)
    - Rendering performs no interpretation of supplied content; a returned `RenderedPrompt` is the hard
      precondition the adapter relies on before invocation (Req 2.11)
    - _Requirements: 2.10, 2.11, 3.1, 3.4, 4.1, 4.2, 4.3, 5.1, 8.3, 8.4_

  - [x] 6.3 Write unit tests for rendering content and omit-don't-default
    - Assert options (with correctness flags and explanations) and supplied context fields appear;
      unsupplied context fields produce no empty label lines; the format is rendered
    - _Requirements: 2.10, 3.1, 3.4, 5.1_

  - [x] 6.4 Write property test for reference-citation identifiers
    - **Property 12: Reference citations reference only supplied identifiers**
    - jqwik, ≥ 100 iterations; assert the rendered reference prompt contains only positional `ref-N`
      ids over the retained (possibly truncated) entries and no id outside that rendered set
    - **Validates: Requirements 4.1, 4.2, 4.6**

- [x] 7. Implement the `Output_Schema` model and `OutputSchemaValidator` (`software:infra:aws:review`)
  - [x] 7.1 Define the internal `DimensionResponse` wire model and `SchemaResult`
    - Activate the `kotlin-conventions` skill before writing code
    - Create `internal @Serializable data class DimensionResponse(dimension, verdict, explanation,
      suggestions = emptyList(), evidenceBasis, confidence: Double? = null,
      depthOfKnowledge: String? = null)` using `kotlinx.serialization`
    - Create `internal sealed interface SchemaResult` with `data class Ok(val assessment: Assessment)`
      and `data class Invalid(val reason: String)` (reason feeds self-correction)
    - _Requirements: 9.1, 7.1, 7.2_

  - [x] 7.2 Implement `OutputSchemaValidator.validate`
    - Implement `internal class OutputSchemaValidator(maxOutputChars)` with
      `validate(dimension, rawText): SchemaResult`: reject when `rawText.length > maxOutputChars`
      (Req 8.6); parse JSON and reject on parse failure; require `dimension` equals the requested
      dimension; `verdict ∈ Verdict` with the per-dimension subset (general dims
      `PASS`/`CONCERNS`/`FAIL`/`INSUFFICIENT_BASIS`; difficulty
      `TOO_EASY`/`APPROPRIATE`/`TOO_DIFFICULT`/`INSUFFICIENT_BASIS`); `evidenceBasis ∈ EvidenceBasis`;
      `depthOfKnowledge` required and `∈ DepthOfKnowledge` for `DIFFICULTY_APPROPRIATENESS`, forbidden
      otherwise; `explanation` non-empty; `confidence` null or `0.0..1.0`
    - Enforce the honesty invariant **before** constructing `Assessment`: if
      `evidenceBasis == INSUFFICIENT_BASIS` and `confidence >= 0.5`, return `Invalid` rather than
      letting `Assessment.init` throw (Req 7.6); on success map `suggestions`→`List<Suggestion>` and
      enum strings→domain enums and return `Ok(assessment)`
    - _Requirements: 9.1, 2.5, 3.3, 7.1, 7.2, 7.6_

  - [x] 7.3 Write property test for output-schema rejection of malformed output
    - **Property 9: Output-schema validation rejects malformed output**
    - jqwik, ≥ 100 iterations over response strings; assert `Ok` only when all required fields present,
      every enum in its set, the difficulty `depthOfKnowledge` rule holds, and explanation non-empty
    - **Validates: Requirements 9.1, 2.5, 3.3, 7.1, 7.2**

  - [x] 7.4 Write property test for the INSUFFICIENT_BASIS confidence guard
    - **Property 7: INSUFFICIENT_BASIS is never high-confidence**
    - jqwik, ≥ 100 iterations; assert every accepted assessment with
      `evidenceBasis = INSUFFICIENT_BASIS` has null confidence or confidence strictly below 0.5
    - **Validates: Requirements 7.6, 3.7, 5.5, 9.3**

  - [x] 7.5 Write property test for the output size cap
    - **Property 13 (output half): Input and output size caps are enforced**
    - jqwik, ≥ 100 iterations over responses longer than `maxOutputChars`; assert the validator rejects
      rather than accepts (the input-cap half is covered in task 9.6)
    - **Validates: Requirements 8.6**

- [x] 8. Checkpoint - Ensure the review module builds and config/prompt/schema tests pass
  - Ensure all tests pass, ask the user if questions arise.

- [x] 9. Implement `BedrockReviewAdapter.assess` over the Converse API (`software:infra:aws:review`)
  - [x] 9.1 Pin the AWS SDK for Kotlin bedrockruntime dependency in root constraints
    - Add the version pin for `aws.sdk.kotlin:bedrockruntime` to the root `build.gradle.kts`
      `constraints {}` (the dependency is already declared on the review module); do not infer the
      version from the Gradle cache — resolve from the declared repositories / official coordinates
    - Add any test dependency pins the review tests need (jqwik, MockK) to the review test source set
      and root `constraints {}` if not already present
    - _Requirements: 2.1_

  - [x] 9.2 Implement the fail-safe `assess` pipeline and Converse invocation
    - Activate the `kotlin-conventions` skill before writing code
    - Implement `BedrockReviewAdapter(promptBuilder, client: BedrockRuntimeClient, modelId,
      tuning: ReviewTuning, aiReviewEnabled, outputValidator) : AiReviewPort` with
      `suspend fun assess(dimension, question): Assessment` running: (1) kill switch — if
      `aiReviewEnabled` is false return `INSUFFICIENT_BASIS` with zero Bedrock calls (Req 9.5);
      (2) render via `promptBuilder` and treat the returned `RenderedPrompt` as the hard precondition
      for invocation (Req 2.11); (3) input cap — if `system.length + user.length > maxInputChars`
      return fail-safe `INSUFFICIENT_BASIS` without invoking (Req 8.5); (4) invoke Converse with
      server-owned `modelId`, `temperature`, `maxTokens`, system prompt as `SystemContentBlock.Text`,
      user prompt as one `Message` with `ConversationRole.User` (Req 2.1, 8.1); (5) validate via
      `outputValidator` (output cap + schema) and map `Ok` → `Assessment`
    - Use the AWS SDK for Kotlin (`aws.sdk.kotlin.services.bedrockruntime`), confined to this module;
      no AI parameter is ever read from the request payload; the submitted question is never mutated
      (Req 2.8, 7.7)
    - _Requirements: 2.1, 2.8, 2.10, 2.11, 7.7, 8.1, 8.2, 8.3, 8.5, 9.5_

  - [x] 9.3 Implement the bounded self-correction loop and Bedrock-error fail-safe
    - On `SchemaResult.Invalid`, if attempts performed < `tuning.maxRetries`, re-invoke once with
      feedback naming the specific validation failure and increment the attempt count (Req 9.2); when
      the maximum is reached return `INSUFFICIENT_BASIS` and never return schema-invalid content
      (Req 9.3); `maxRetries = 0` ⇒ invoke exactly once and fail safe on the first invalid response
      (Req 9.7)
    - Catch any Bedrock exception at any attempt (`runCatching`) → return `INSUFFICIENT_BASIS` for that
      dimension with no raw error text, so one dimension failing never aborts the report (Req 9.4);
      feedback is sent to Bedrock but not logged verbatim
    - _Requirements: 9.2, 9.3, 9.4, 9.7_

  - [x] 9.4 Add content-free logging and dimension-specific evidence-basis/depth handling
    - Add `private val logger = KotlinLogging.logger {}`; log only dimension name, resulting `Verdict`,
      `EvidenceBasis`, attempt counts, latency, token counts, and `StructuralViolation.Code` values —
      never stem, option text, explanations, `ExamContext` values, reference material, or raw
      prompts/responses (Req 8.7)
    - Ensure the mapped `Assessment` carries the correct evidence basis per the design rules: reference
      dimension `SUPPLIED_GUIDELINES` when correct options are supported else `INSUFFICIENT_BASIS`
      (Req 4.5/4.7); general dimensions with no reference material `MODEL_KNOWLEDGE` (Req 4.9);
      objective with no covering guidelines `MODEL_KNOWLEDGE` (Req 5.3); difficulty/style on model
      knowledge `MODEL_KNOWLEDGE` with a model-estimate statement, unknown exam ⇒ confidence ≤ 0.5 or
      `INSUFFICIENT_BASIS` (Req 3.6/3.7); difficulty sets `DepthOfKnowledge` (Req 3.3)
    - _Requirements: 3.3, 3.6, 3.7, 4.5, 4.7, 4.9, 5.3, 7.3, 7.4, 8.7_

  - [x] 9.5 Write property test for zero Bedrock calls when the kill switch is disabled
    - **Property 4: Zero Bedrock calls when the kill switch is disabled**
    - jqwik, ≥ 100 iterations with a faked Bedrock client that records calls and `aiReviewEnabled` =
      false; assert `assess` returns `INSUFFICIENT_BASIS` and makes zero client calls
    - **Validates: Requirements 9.5**

  - [x] 9.6 Write property test for the input size cap
    - **Property 13 (input half): Input and output size caps are enforced**
    - jqwik, ≥ 100 iterations with rendered prompts whose combined length exceeds `maxInputChars`;
      assert `assess` returns fail-safe `INSUFFICIENT_BASIS` without invoking the faked client
    - **Validates: Requirements 8.5**

  - [x] 9.7 Write property test for full rendering preceding invocation
    - **Property 14: Full prompt rendering precedes invocation**
    - jqwik, ≥ 100 iterations; with a spy prompt builder and faked client, assert `render` is requested
      before any client invocation for the dimension when the kill switch is on and the input cap holds
    - **Validates: Requirements 2.10, 2.11**

  - [x] 9.8 Write property test for bounded self-correction
    - **Property 10: Self-correction is bounded by the configured maximum**
    - jqwik, ≥ 100 iterations over non-negative `maxRetries` with a faked client that always returns
      schema-invalid output; assert the client is invoked at most `maxRetries + 1` times then returns
      `INSUFFICIENT_BASIS`, and exactly once when `maxRetries = 0`
    - **Validates: Requirements 9.2, 9.3, 9.7**

  - [x] 9.9 Write property test for Bedrock errors failing safe
    - **Property 11: Bedrock errors fail safe without aborting the report**
    - jqwik, ≥ 100 iterations with a faked client that throws; assert `assess` returns
      `INSUFFICIENT_BASIS` with no raw error text
    - **Validates: Requirements 9.4, 6.5**

  - [x] 9.10 Write property test for server-owned AI parameters
    - **Property 15: Server owns AI parameters regardless of request content**
    - jqwik, ≥ 100 iterations; capturing the `ConverseRequest` built by the adapter against a faked
      client, assert `modelId`, `temperature`, and `maxTokens` equal the server-configured values and
      are independent of any field in the question/context
    - **Validates: Requirements 8.1, 8.2, 8.3**

  - [x] 9.11 Write property test for the submitted question returned unchanged
    - **Property 16: The submitted question is returned unchanged**
    - jqwik, ≥ 100 iterations with a faked client; assert findings/suggestions are separate data and
      the submitted question and its designated correct answers are never mutated
    - **Validates: Requirements 2.8, 7.7**

- [x] 10. Wire the review components together in `reviewModule` (`software:infra:aws:review` / `core`)
  - [x] 10.1 Update `reviewModule` Koin wiring to construct the real adapter
    - Activate the `kotlin-conventions` skill before writing code
    - Build the `BedrockRuntimeClient` as a Koin `single` (region from `Environment.region`, closed on
      shutdown), construct `ReviewTuning`, `PromptBuilderService(maxReferenceEntries)`,
      `OutputSchemaValidator(maxOutputChars)`, and bind `AiReviewPort → BedrockReviewAdapter` with
      `modelId` from `Environment` and `aiReviewEnabled` from `KillSwitchGate`
    - No orphaned code: this replaces the TODO skeleton binding with the fully-implemented components
      from tasks 5–9, leaving `ReviewQuestionUseCase` consuming the real port
    - _Requirements: 2.1, 8.1, 9.5_

  - [x] 10.2 Write a wiring example test for `reviewModule`
    - Assert the module resolves `AiReviewPort` to `BedrockReviewAdapter` with server-owned parameters
      and without calling Bedrock (construction only)
    - _Requirements: 2.1, 8.1_

- [x] 11. Checkpoint - Ensure the full build and all property/unit tests pass
  - Ensure all tests pass, ask the user if questions arise.

- [x] 12. Document the Requirement 10 overall-verdict derivation and term mapping
  - [x] 12.1 Record the consumer-side derivation and Issue #6 term mapping in the design/docs
    - Confirm the design's Option A section documents the deterministic consumer-side derivation
      (all-insufficient ⇒ `INSUFFICIENT_EVIDENCE`; any `FAIL`/`CONCERNS`/`TOO_EASY`/`TOO_DIFFICULT` ⇒
      `NEEDS_REVISION`; otherwise `PASS`) and the complete `PASS` / `NEEDS_REVISION` /
      `INSUFFICIENT_EVIDENCE` → domain `Verdict` + `EvidenceBasis` mapping, stating explicitly that NO
      `OverallVerdict` enum and NO overall-verdict field are added to `ReviewReport`
    - This task documents the derivation only — it does NOT implement a stored verdict and generates no
      Option-B code
    - _Requirements: 10.1, 10.2, 10.3, 10.4, 10.5_

## Notes

- Tasks marked with `*` are optional test sub-tasks and can be skipped for a faster MVP; core
  implementation tasks are never optional.
- Each task references specific requirement sub-clauses for traceability, and every property test
  references its design property number and the requirements it validates.
- Property-based tests use jqwik at ≥ 100 iterations and run on every build with no Bedrock calls;
  `AiReviewPort` is mocked (MockK) and the Bedrock client is faked — Bedrock is never called in
  unit/property tests (Req 9.6).
- **Requirement 10 is locked to Option A (no domain-model change):** `ReviewReport` stays a list of
  independent per-dimension `Assessment`s; the overall verdict is a documented consumer-side
  derivation only. No `OverallVerdict` enum or overall-verdict field is added, and no Option-B tasks
  exist.
- The build order is inner-to-outer (domain validator → application short-circuit → config → prompt
  rendering → schema validator → adapter → Koin wiring) so each task wires already-tested components
  together with no orphaned code; task 10 replaces the TODO skeleton binding with the real adapter.
- **Deferred / out of scope (not build tasks):** the middle/top eval layers — real-Bedrock outcome
  evals and the LLM-as-a-judge calibration — are gated behind `BEDROCK_EVAL_ENABLED` and run only when
  prompts/model/graph change, per the `testing-and-evals` steering. They are intentionally excluded
  from these tasks and should be added later under their env-gated Gradle task.

## Task Dependency Graph

```json
{
  "waves": [
    { "id": 0, "tasks": ["1.1"] },
    { "id": 1, "tasks": ["1.2"] },
    { "id": 2, "tasks": ["1.3", "1.4", "3.1", "5.1", "6.1", "7.1", "9.1", "12.1"] },
    { "id": 3, "tasks": ["3.2", "5.2", "6.2", "7.2"] },
    { "id": 4, "tasks": ["3.3", "3.4", "3.5", "6.3", "6.4", "7.3", "7.4", "7.5", "9.2"] },
    { "id": 5, "tasks": ["9.3", "9.4"] },
    { "id": 6, "tasks": ["9.5", "9.6", "9.7", "9.8", "9.9", "9.10", "9.11", "10.1"] },
    { "id": 7, "tasks": ["10.2"] }
  ]
}
```
