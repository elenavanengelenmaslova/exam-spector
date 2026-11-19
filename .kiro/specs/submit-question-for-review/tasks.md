# Implementation Plan: Submit Question for Review

## Overview

This plan builds the HTTP/infrastructure edge of Stage 1 — `POST /v1/reviews` — in the existing
clean-architecture modules. Work lands mainly in `software:infra:aws:api` (DTOs, validation, mapping,
error responder, handler, SnapStart priming) and `software:infra:aws:core` (`KillSwitchGate`,
`Environment` alignment, Koin wiring). The domain and application layers (`QuestionUnderReview`,
`QuestionOption`, `QuestionFormat`, `ExamContext`, `DifficultyLevel`, `ReviewReport`, `Assessment`,
`ReviewQuestionUseCase`, `AiReviewPort`) already exist and are consumed as-is — they are not redesigned.

The plan is test-first and incremental: each pure component (DTOs → kill switch → validator → mapper →
serialization config) is implemented with its property-based tests before it is wired into the handler,
and the handler is wired before the SAM/OpenAPI edge work. No step leaves orphaned code — every
component is integrated into the handler pipeline or the deployment by a later step.

Testing follows the `testing-and-evals` steering: deterministic structural/mapping/kill-switch checks
and the 19 design correctness properties run on **every build with no Bedrock calls**; handler tests
mock `AiReviewPort` (MockK) and never call Bedrock; property tests use **jqwik at ≥ 100 iterations**.
Edge-enforced criteria (403/413/429), OpenAPI validity, no-persistence, and the serialization-failure
path are covered by example/integration tests.

## Tasks

- [x] 1. Add test dependencies and align kill-switch configuration in `infra:aws:core`
  - [x] 1.1 Add jqwik and MockK to the test setup
    - Add the jqwik (JUnit 5 property testing) and MockK dependencies, with pinned versions in the
      root `constraints {}`, to the `infra:aws:core` and `infra:aws:api` test source sets
    - Confirm `useJUnitPlatform()` includes the jqwik engine so `@Property` tests are discovered
    - _Requirements: 8.1, 8.4, 8.5_

  - [x] 1.2 Introduce `KillSwitchGate` with correct absent/empty semantics in `…core.config`
    - Create `KillSwitchGate` with `aiReviewEnabled()` and `expensiveModelEnabled()` reading live from
      `Environment` (not captured at construction, so SnapStart restore sees current values)
    - `AI_REVIEW_ENABLED`: absent or empty → enabled; literal `"true"` → enabled; any other value →
      disabled. `EXPENSIVE_MODEL_ENABLED`: absent or empty → disabled; only literal `"true"` → enabled
    - Align `Environment.aiReviewEnabled` so it no longer uses `String.toBoolean()` (which wrongly
      treats absent/empty as `false`); make the gate the single source of truth for the semantics
    - _Requirements: 8.1, 8.3, 8.4, 8.5_

  - [x] 1.3 Write property tests for `KillSwitchGate`
    - **Property 10: The kill switch disables review for any non-true value**
    - **Property 12: The expensive-model gate is off unless explicitly true**
    - **Validates: Requirements 8.1, 8.3, 8.4, 8.5**

- [x] 2. Checkpoint - Ensure the core module builds and kill-switch tests pass
  - Ensure all tests pass, ask the user if questions arise.

- [x] 3. Define the public request/response DTOs in `infra:aws:api`
  - [x] 3.1 Replace `ReviewDtos.kt` with the flat public contract in `…api.dto`
    - Define `@Serializable` `ReviewRequest` (nullable `stem`, `options`, raw `String? format`,
      optional `examContext`), `AnswerOptionDto` (nullable `id`, `text`, `isCorrect`, `explanation`),
      and `ExamContextDto` (all fields nullable, `targetDifficulty` raw `String?`)
    - Define the API-facing `QuestionFormatDto { SINGLE_ANSWER, MULTIPLE_ANSWER }` enum and the
      `@Serializable data class ErrorResponse(val error: String)` envelope (exactly one field)
    - Every scalar nullable with a `null` default so absent fields become validation (not parse)
      failures; `format`/`targetDifficulty` stay raw strings so unknown values list permitted values
    - Remove the superseded `ReviewRequest(question=…)` / `ReviewResponse(report=…)` shape
    - _Requirements: 2.3, 3.1, 3.2, 3.3, 3.4, 6.1, 9.1, 11.5_

  - [x] 3.2 Provide the shared `Json` serialization configuration
    - Create a module-level `Json { ignoreUnknownKeys = true; explicitNulls = false }` used for both
      request parsing and response encoding, so unknown AI-parameter keys are dropped (never echoed)
      and null optional assessment fields are omitted rather than emitted as `null`
    - _Requirements: 7.5, 11.5_

- [x] 4. Implement response serialization of the domain `ReviewReport`
  - [x] 4.1 Wire `ReviewReport` serialization through the shared `Json` config
    - Confirm the response body is the serialized domain `ReviewReport` (top-level `assessments` array)
      using the `explicitNulls = false` `Json`, with no wrapper object, so the response matches the
      OpenAPI `ReviewReport` schema and omits absent `confidence`/`depthOfKnowledge`
    - _Requirements: 7.1, 7.2, 7.3, 7.4, 7.5, 7.6_

  - [x] 4.2 Write property tests for `ReviewReport` serialization
    - **Property 8: ReviewReport serialization round-trips**
    - **Property 9: Absent optional assessment fields are omitted, not null**
    - **Validates: Requirements 7.1, 7.2, 7.3, 7.4, 7.5**

- [x] 5. Implement the request validator in `…api.validation`
  - [x] 5.1 Implement `ReviewRequestValidator` and `ValidationResult`
    - Create the `ValidationResult` sealed interface (`Valid(ValidatedReviewRequest)` /
      `Invalid(message)`) and `ValidatedReviewRequest` carrying the parsed `QuestionFormatDto` and the
      resolved `DifficultyLevel?` so the mapper does not re-parse enums
    - Implement first-failure-wins, deterministic-order checks: format recognized; stem present and
      ≤ 4000 after trim; option count 2..10; option id present, ≤ 64, unique after trim
      (case-sensitive); option text 1..2000; optional explanation 1..2000; `isCorrect` present;
      per-format correct count (SINGLE exactly 1, MULTIPLE 2..3); exam-name 1..200; exam-code 1..50;
      target-difficulty enum; objective 1..2000; style guidelines 1..10000; reference material 1..20
      entries each 1..20000
    - Field-naming messages that never contain payload content except an offending option identifier
      (which R4.5 requires surfacing)
    - _Requirements: 2.3, 2.4, 3.1, 3.2, 3.3, 4.1, 4.2, 4.3, 4.4, 4.5, 4.6, 5.1, 5.2, 5.3, 5.4, 6.2, 6.3, 6.5, 6.6, 6.7, 6.8, 6.9, 9.4_

  - [x] 5.2 Write property test for field-bounds acceptance/rejection
    - **Property 1: Validation accepts iff every field is within its bounds**
    - **Validates: Requirements 3.1, 3.2, 3.3, 4.1, 4.2, 4.3, 4.4, 4.6, 6.2, 6.3, 6.5, 6.6, 6.7, 6.9, 9.4**

  - [x] 5.3 Write property test for identifier uniqueness
    - **Property 2: Answer-option identifiers must be unique after trim, case-sensitively**
    - **Validates: Requirements 4.5**

  - [x] 5.4 Write property test for format-value acceptance
    - **Property 3: Format value is accepted iff it is one of the two API values**
    - **Validates: Requirements 2.3, 2.4**

  - [x] 5.5 Write property test for per-format correct-answer counts
    - **Property 4: Correct-answer count is enforced per format**
    - **Validates: Requirements 5.1, 5.2, 5.3, 5.4**

  - [x] 5.6 Write property test for target-difficulty acceptance
    - **Property 5: Target difficulty is accepted iff it is one of the four levels**
    - **Validates: Requirements 6.8**

- [x] 6. Checkpoint - Ensure DTO, serialization, and validator tests pass
  - Ensure all tests pass, ask the user if questions arise.

- [x] 7. Implement the request mapper in `…api.mapping`
  - [x] 7.1 Implement `RequestMapper` (pure DTO → domain)
    - Implement `toDomain`, `toDomainFormat`, and `toExamContext` operating on a validated request:
      trim the stem; map each `AnswerOptionDto` to `QuestionOption` with trimmed id/text, correctness
      flag, and trimmed explanation (blank/absent → `null`)
    - Format reconciliation: `SINGLE_ANSWER → QuestionFormat.MULTIPLE_CHOICE`,
      `MULTIPLE_ANSWER → QuestionFormat.MULTIPLE_RESPONSE`
    - Exam context: wholly-absent (or all-fields-absent) `examContext` → domain `null`; otherwise trim
      and map each present field, mapping `targetDifficulty` to the validated `DifficultyLevel` and
      trimming reference-material entries. No I/O and no AI-parameter decisions
    - _Requirements: 2.1, 2.2, 3.4, 3.5, 6.1, 6.2, 6.3, 6.4, 6.5, 6.6, 6.7_

  - [x] 7.2 Write property test for faithful mapping
    - **Property 6: A valid request maps faithfully onto the domain model**
    - **Validates: Requirements 2.1, 2.2, 3.4, 3.5, 6.1, 6.2, 6.3, 6.4, 6.5, 6.6, 6.7**

  - [x] 7.3 Write property test for format-name round-trip
    - **Property 7: Question-format name mapping round-trips**
    - **Validates: Requirements 2.1, 2.2**

- [x] 8. Implement the error responder in `…api.error`
  - [x] 8.1 Implement `ErrorResponder`
    - Implement `error(status, message)` returning an `APIGatewayProxyResponseEvent` with body
      `{"error": "<message>"}` and `Content-Type: application/json`, so every in-Lambda exit (400, 415,
      500, 503) uses one shape; never place exception text, stack traces, class names, or raw model
      errors in the message
    - _Requirements: 1.6, 9.1, 9.3_

  - [x] 8.2 Write unit tests for the error envelope shape
    - Assert each status produces exactly one top-level `error` key with a non-empty string and the
      `application/json` content type, with no internal detail
    - _Requirements: 1.6, 9.1, 9.3_

- [x] 9. Implement SnapStart priming and confirm Koin wiring in `infra:aws:api`
  - [x] 9.1 Implement the `ReviewPriming` CRaC resource in `…api.runtime`
    - Implement `ReviewPriming(warmUp: () -> Unit) : org.crac.Resource` whose `beforeCheckpoint` forces
      lazily-initialised singletons (Bedrock client, serializers) to initialise and warms serializer
      reflection; `afterRestore` is a no-op. `org.crac:crac` is a compile-only dependency
    - Capture no per-request state (no credentials, clocks, random seeds, or caller data) in the snapshot
    - _Requirements: 11.1_

  - [x] 9.2 Confirm idempotent `KoinBootstrap` wiring binds `AiReviewPort`
    - Ensure `KoinBootstrap.init()` is idempotent and composes `coreModule` (binds
      `ReviewQuestionUseCase`) with `reviewModule` (binds `AiReviewPort → BedrockReviewAdapter`); this
      feature does not change the binding graph, only ensures bootstrap runs during constructor-time
      priming rather than on first request
    - _Requirements: 8.2_

  - [x] 9.3 Write unit test for the priming hook
    - Assert `ReviewPriming.beforeCheckpoint` initialises the Koin graph and resolves
      `ReviewQuestionUseCase` without throwing, and that no payload content is part of initialisation
    - _Requirements: 11.1_

- [x] 10. Implement the handler pipeline wiring all components together in `…api.handler`
  - [x] 10.1 Implement `ReviewHandler` pipeline in the normative order
    - Implement `ReviewHandler : RequestHandler<APIGatewayProxyRequestEvent, APIGatewayProxyResponseEvent>`
      resolving `ReviewQuestionUseCase` via Koin (`by inject()`) and running the short-circuiting
      pipeline: media-type check (415) → `KillSwitchGate.aiReviewEnabled()` (503, before parse/validate
      so zero Bedrock calls) → parse with the shared `Json` (400 parse error, validator never called on
      parse failure) → `ReviewRequestValidator.validate` (400 field message, use case not called) →
      `RequestMapper.toDomain` → `runBlocking { reviewQuestion.execute(question) }` → serialize via the
      `explicitNulls = false` `Json` (500 on serialization failure, no partial report)
    - Read `Content-Type` case-insensitively and strip any `; charset=…` parameter before comparing to
      `application/json`
    - Catch `Throwable` at the outermost level → fixed generic 500 via `ErrorResponder`; register the
      `ReviewPriming` resource and do the heavy initialisation in the constructor
    - Log only a generated request id, applicable dimension names, verdicts, and timing/metrics — never
      stem, options, explanations, exam-context, or reference material
    - _Requirements: 1.1, 1.2, 1.3, 1.5, 1.6, 1.7, 7.7, 8.1, 8.2, 9.2, 9.3, 9.4, 10.4, 10.5, 11.2, 11.5_

  - [x] 10.2 Write property test for kill-switch zero-invocation
    - **Property 11: A disabled kill switch triggers zero review invocations** (mocked `AiReviewPort`)
    - **Validates: Requirements 8.2**

  - [x] 10.3 Write property test for validation-precedes-review
    - **Property 13: Validation always precedes review invocation** (mocked/spy `AiReviewPort`)
    - **Validates: Requirements 10.4, 10.5**

  - [x] 10.4 Write property test for parse-before-validate short-circuit
    - **Property 14: Parse failure short-circuits before validation** (spy validator)
    - **Validates: Requirements 1.3, 1.7, 9.2**

  - [x] 10.5 Write property test for the uniform error shape
    - **Property 15: Every error response has exactly the `{"error": …}` shape**
    - **Validates: Requirements 9.1, 1.6**

  - [x] 10.6 Write property test for non-leaking internal faults
    - **Property 16: Internal faults never leak detail** (mock `AiReviewPort` to throw)
    - **Validates: Requirements 7.7, 9.3**

  - [x] 10.7 Write property test for unsupported media type
    - **Property 17: Unsupported media type is rejected for any non-JSON content type**
    - **Validates: Requirements 1.2**

  - [x] 10.8 Write property test for content-free logging
    - **Property 18: Logs never contain payload content** (capture log output during handling)
    - **Validates: Requirements 11.2**

  - [x] 10.9 Write property test for ignored/echoed AI parameters
    - **Property 19: Caller-supplied AI parameters are never honoured or echoed**
    - **Validates: Requirements 11.5**

- [ ] 11. Checkpoint - Ensure the full handler pipeline and all property tests pass
  - Ensure all tests pass, ask the user if questions arise.

- [x] 12. Add example/architecture tests for non-PBT invariants
  - [x] 12.1 Write serialization-failure and assessment-independence example tests
    - Inject an encoder that throws → assert `500` generic envelope with no partial body (R7.7)
    - Serialize a 5-dimension and a 7-dimension report → assert each assessment serializes identically
      regardless of which other dimensions are present (R7.6)
    - _Requirements: 7.6, 7.7_

  - [x] 12.2 Write privacy/no-persistence and data-not-instructions tests
    - Architecture assertion that `infra:aws:api` has no datastore dependency and the handler holds no
      mutable cross-request field (R11.1)
    - Two requests differing only in reference/style text (including injection-like text) yield
      identical dimension selection and identical server-owned parameters through the same pipeline
      (R11.3, R11.4)
    - _Requirements: 11.1, 11.3, 11.4_

- [x] 13. Author the OpenAPI specification at `docs/api/openapi.yaml`
  - [x] 13.1 Write the OpenAPI 3.x document
    - Describe `POST /v1/reviews` with request media type `application/json`, a `200` success response,
      and responses for 400, 403, 413, 415, 429, 500, 503 each referencing the `Error_Response` schema
    - Define the `ReviewRequest` schema (`stem` required; `options` required array of `AnswerOption`
      minItems 2 / maxItems 10; `format` required enum exactly `SINGLE_ANSWER`/`MULTIPLE_ANSWER`;
      `examContext` optional), the `AnswerOption` schema, and the optional `ExamContext` fields with
      documented length bounds and the `targetDifficulty` enum
    - Define the `ReviewReport` response schema with the `dimension`, `verdict`, `evidenceBasis`,
      `difficultyLevel`, and `depthOfKnowledge` enumerations (complete permitted values), optional
      `confidence` 0.0..1.0, and the single-field `Error_Response` schema
    - Declare an `apiKey` security scheme (header `x-api-key`) and apply it to the operation
    - _Requirements: 12.1, 12.2, 12.3, 12.4, 12.5_

  - [x] 13.2 Write OpenAPI lint/content smoke tests
    - Assert the document is valid OpenAPI 3.x and documents the operation, request/response schemas
      with every enum, all seven error responses referencing `Error_Response`, and the API-key scheme
    - _Requirements: 12.1, 12.2, 12.3, 12.4, 12.5_

- [x] 14. Update the SAM template for the route, runtime, edge, and IAM
  - [x] 14.1 Update `deployment/aws/sam/template.yaml`
    - Change the event path from `/review` to `/v1/reviews`, method `post`, keeping the handler
      reference `nl.vintik.questiondoctor.infra.aws.api.handler.ReviewHandler::handleRequest`
    - Confirm `Runtime: java25`, `Architectures: [arm64]`,
      `JAVA_TOOL_OPTIONS: "-XX:+TieredCompilation -XX:TieredStopAtLevel=1"`, `AutoPublishAlias: live`,
      `SnapStart.ApplyOn: PublishedVersions`; keep env vars `BEDROCK_REVIEW_MODEL_ID`,
      `AI_REVIEW_ENABLED`, `EXPENSIVE_MODEL_ENABLED`
    - Keep `Auth.ApiKeyRequired: true` and the usage plan (burst/rate/quota) for 403/429 and the 256 KB
      payload cap for 413; add `AWS::ApiGateway::GatewayResponse` entries re-templating
      `MISSING_AUTHENTICATION_TOKEN`/`UNAUTHORIZED`, `REQUEST_TOO_LARGE`, and `THROTTLED` into the
      `{"error": …}` JSON shape with `Content-Type: application/json`
    - Keep least-privilege IAM: `bedrock:InvokeModel` scoped to the specific `${BedrockReviewModelId}`
      foundation-model and inference-profile ARNs in `${AWS::Region}` (no `bedrock:*`, no
      `Resource: "*"`); keep the explicit `ReviewFunctionLogGroup` with short `RetentionInDays`
    - _Requirements: 1.1, 8.1, 10.1, 10.2, 10.3, 11.1, 11.2_

  - [x] 14.2 Validate the SAM template
    - Run `sam validate --lint` from `deployment/aws/sam/` and confirm exit code 0; pre-existing
      SnapStart `W2530` warnings are acceptable, errors must be fixed
    - _Requirements: 1.1, 10.1, 10.2, 10.3_

- [ ] 15. Final checkpoint - Ensure the build, all tests, OpenAPI lint, and SAM validate pass
  - Ensure all tests pass, ask the user if questions arise.

## Notes

- Tasks marked with `*` are optional test sub-tasks and can be skipped for a faster MVP; core
  implementation tasks are never optional.
- Each task references specific requirement sub-clauses for traceability, and every property test
  references its design property number and the requirements it validates.
- Property-based tests use jqwik at ≥ 100 iterations and run on every build with no Bedrock calls;
  handler tests mock `AiReviewPort` (MockK) — Bedrock is never called in unit/property tests.
- The build order is pure-component-first (kill switch → DTOs → serialization → validator → mapper →
  error responder → priming) so the handler in task 10 wires already-tested components together with no
  orphaned code; OpenAPI and SAM edge work follow once the handler contract is fixed.
- The `Environment.aiReviewEnabled` `toBoolean()` fix (R8.4) is handled in task 1.2 alongside the new
  `KillSwitchGate` so there is one source of truth for kill-switch semantics.

## Task Dependency Graph

```json
{
  "waves": [
    { "id": 0, "tasks": ["1.1"] },
    { "id": 1, "tasks": ["1.2", "3.1", "13.1"] },
    { "id": 2, "tasks": ["1.3", "3.2", "5.1", "9.1", "9.2", "13.2", "14.1"] },
    { "id": 3, "tasks": ["4.1", "5.2", "5.3", "5.4", "5.5", "5.6", "7.1", "8.1", "9.3", "14.2"] },
    { "id": 4, "tasks": ["4.2", "7.2", "7.3", "8.2", "10.1"] },
    { "id": 5, "tasks": ["10.2", "10.3", "10.4", "10.5", "10.6", "10.7", "10.8", "10.9", "12.1", "12.2"] }
  ]
}
```
