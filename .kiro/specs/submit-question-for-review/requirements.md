# Requirements Document

## Introduction

This feature adds the public REST entry point through which an exam creator submits a multiple-choice
question for quality review. It exposes `POST /v1/reviews`, validates the submission, maps the
API-facing request onto the existing `QuestionUnderReview` domain model, runs the review via the
existing `ReviewQuestionUseCase`, and returns the structured `ReviewReport` as JSON. It also documents
the endpoint with an OpenAPI specification.

The feature is the HTTP/infrastructure edge of Stage 1 (stateless, Kotlin/JVM clean architecture, API
Gateway + Lambda on ARM64 with SnapStart, Amazon Bedrock review, manual SAM deploy). The domain and
application layers already exist (`QuestionUnderReview`, `QuestionOption`, `QuestionFormat`,
`ExamContext`, `DifficultyLevel`, `ReviewReport`, `Assessment`, `ReviewQuestionUseCase`,
`AiReviewPort`); this feature does not redesign them. It adds request/response contracts, validation,
mapping, error handling, OpenAPI documentation, and applies the Stage-1 security constraints.

### Naming reconciliation (API-facing vs domain)

The issue names the two question formats `SINGLE_ANSWER` and `MULTIPLE_ANSWER`. The existing domain
enum `QuestionFormat` names the same concepts `MULTIPLE_CHOICE` (exactly one correct option) and
`MULTIPLE_RESPONSE` (two or more correct options). These are the same two concepts under different
names. This feature keeps the issue's names on the public API surface and maps them to the domain enum
at the infrastructure boundary, so the stable public contract is decoupled from internal naming:

- API `SINGLE_ANSWER` ⇄ domain `QuestionFormat.MULTIPLE_CHOICE`
- API `MULTIPLE_ANSWER` ⇄ domain `QuestionFormat.MULTIPLE_RESPONSE`

## Glossary

- **Review_API**: The infrastructure component (API Gateway route + Lambda handler) that accepts a
  review submission over HTTP, validates it, invokes the review, and returns the result.
- **Review_Request**: The JSON request body submitted to `POST /v1/reviews`.
- **Review_Response**: The JSON response body returned on a successful review, a serialization of the
  domain `ReviewReport`.
- **Question_Format**: The API-facing question type: `SINGLE_ANSWER` or `MULTIPLE_ANSWER`.
- **Answer_Option**: One answer choice in a Review_Request, carrying an identifier, option text, a
  correctness flag, and an optional per-option explanation.
- **Exam_Context**: The optional target-exam metadata block in a Review_Request (exam name, exam code,
  target difficulty, objective, style guidelines, reference material).
- **Correct_Option**: An Answer_Option whose correctness flag is set to true.
- **Review_Report**: The domain result object: a list of independent `Assessment` objects.
- **Error_Response**: The JSON body `{"error": "<message>"}` returned on any failure.
- **Payload_Content**: Caller-supplied content — question text, option text, explanations, exam
  context fields, and reference material — treated as the caller's private data.
- **AI_Review_Kill_Switch**: The `AI_REVIEW_ENABLED` environment variable master switch for
  Bedrock-backed review.
- **Expensive_Model_Kill_Switch**: The `EXPENSIVE_MODEL_ENABLED` environment variable gate for any
  premium model.
- **OpenAPI_Specification**: The OpenAPI document describing `POST /v1/reviews`, its request schema,
  response schema, and error responses.

## Requirements

### Requirement 1: Expose the review endpoint

**User Story:** As an exam creator, I want to submit a question to a single REST endpoint, so that
QuestionDoctor can evaluate its quality.

#### Acceptance Criteria

1. THE Review_API SHALL accept HTTP POST requests at the path `/v1/reviews`.
2. IF a Review_Request is received with a `Content-Type` header whose media type is not
   `application/json`, THEN THE Review_API SHALL respond with HTTP status 415 and an Error_Response
   indicating the media type is unsupported.
3. IF a Review_Request body is not well-formed JSON, THEN THE Review_API SHALL respond with HTTP
   status 400 and an Error_Response indicating the body could not be parsed.
7. IF a Review_Request body is both not well-formed JSON and not schema-valid, THEN THE Review_API
   SHALL return the HTTP status 400 JSON-parse Error_Response described in criterion 3 and SHALL NOT
   attempt schema validation.
4. IF a Review_Request body exceeds 256 KB, THEN THE Review_API SHALL respond with HTTP status 413 and
   an Error_Response indicating the request is too large, without processing the body.
5. WHEN a well-formed, schema-valid Review_Request is received, THE Review_API SHALL respond with HTTP
   status 200 and a Review_Response.
6. THE Review_API SHALL set the response `Content-Type` header to `application/json` on every
   Review_Response and Error_Response.

### Requirement 2: Accept both supported question formats

**User Story:** As an exam creator, I want to submit both single-answer and multiple-answer questions,
so that I can review the question types my exam uses.

#### Acceptance Criteria

1. WHEN a Review_Request whose Question_Format is `SINGLE_ANSWER` is received, THE Review_API SHALL map
   the submission to domain `QuestionFormat.MULTIPLE_CHOICE`.
2. WHEN a Review_Request whose Question_Format is `MULTIPLE_ANSWER` is received, THE Review_API SHALL
   map the submission to domain `QuestionFormat.MULTIPLE_RESPONSE`.
3. IF the Question_Format field is absent, empty, or holds a value other than `SINGLE_ANSWER` or
   `MULTIPLE_ANSWER`, THEN THE Review_API SHALL respond with HTTP status 400 and an Error_Response
   whose message identifies the invalid or missing Question_Format value, and SHALL NOT invoke the
   review workflow.
4. WHEN a Review_Request carries a recognized Question_Format value of `SINGLE_ANSWER` or
   `MULTIPLE_ANSWER`, THE Review_API SHALL complete the format mapping without rejecting the request
   for any format reason, where rejection for correct-answer count is governed by Requirement 5 and
   other content validation is governed by Requirements 3 and 4.

### Requirement 3: Accept question content

**User Story:** As an exam creator, I want to submit the question text, its answer options, and the
designated correct answers, so that the review evaluates the question as authored.

#### Acceptance Criteria

1. THE Review_Request SHALL carry a question stem as a non-empty text string of 1 to 4000 characters
   after trimming.
2. THE Review_Request SHALL carry a list of Answer_Options containing at least 2 and at most 10
   entries.
3. THE Answer_Option SHALL carry an identifier of 1 to 64 characters, option text of 1 to 2000
   characters after trimming, and a boolean correctness flag.
4. WHEN an Answer_Option supplies a valid per-option explanation of 1 to 2000 characters, THE
   Review_API SHALL accept and retain that explanation on the mapped domain `QuestionOption`.
5. WHEN a valid Review_Request is received, THE Review_API SHALL map the stem, options, declared
   format, correctness flags, and optional explanations onto a domain `QuestionUnderReview`.

### Requirement 4: Validate question stem and options

**User Story:** As an exam creator, I want malformed submissions rejected with a clear message, so that
I can correct my input before a review is attempted.

#### Acceptance Criteria

1. IF the question stem is absent, empty, or whitespace-only, THEN THE Review_API SHALL respond with
   HTTP status 400, SHALL NOT invoke the review, and SHALL return an Error_Response whose message
   identifies the question stem as invalid.
2. IF the question stem exceeds 4000 characters, THEN THE Review_API SHALL respond with HTTP status
   400, SHALL NOT invoke the review, and SHALL return an Error_Response identifying the stem length as
   the cause.
3. IF the Answer_Option list is absent, contains fewer than 2, or contains more than 10 Answer_Options,
   THEN THE Review_API SHALL respond with HTTP status 400, SHALL NOT invoke the review, and SHALL
   return an Error_Response identifying the Answer_Option count as the cause.
4. IF any Answer_Option has an absent, empty, or whitespace-only identifier, THEN THE Review_API SHALL
   respond with HTTP status 400, SHALL NOT invoke the review, and SHALL return an Error_Response
   identifying the offending Answer_Option.
5. IF two or more Answer_Options share the same identifier after trimming (compared case-sensitively),
   THEN THE Review_API SHALL respond with HTTP status 400, SHALL NOT invoke the review, and SHALL
   return an Error_Response identifying the duplicated identifier.
6. IF any Answer_Option has absent, empty, or whitespace-only option text, or option text exceeding
   2000 characters, THEN THE Review_API SHALL respond with HTTP status 400, SHALL NOT invoke the
   review, and SHALL return an Error_Response identifying the offending Answer_Option.

### Requirement 5: Validate correct-answer counts per format

**User Story:** As an exam creator, I want the correct-answer count enforced for each format, so that
single-answer and multiple-answer questions are structurally valid before review.

#### Acceptance Criteria

1. WHEN the Question_Format value is `SINGLE_ANSWER` and exactly one Answer_Option is a Correct_Option,
   THE Review_API SHALL accept the correct-answer count and proceed to review.
2. IF the Question_Format value is `SINGLE_ANSWER` and the number of Correct_Options is not exactly
   one, THEN THE Review_API SHALL respond with HTTP status 400, an Error_Response indicating
   SINGLE_ANSWER requires exactly one correct option, and SHALL NOT invoke the review.
3. WHEN the Question_Format value is `MULTIPLE_ANSWER` and the number of Correct_Options is between two
   and three inclusive, THE Review_API SHALL accept the correct-answer count and proceed to review.
4. IF the Question_Format value is `MULTIPLE_ANSWER` and the number of Correct_Options is fewer than
   two or greater than three, THEN THE Review_API SHALL respond with HTTP status 400, an Error_Response
   indicating MULTIPLE_ANSWER requires between two and three correct options inclusive, and SHALL NOT
   invoke the review.

### Requirement 6: Accept optional exam context

**User Story:** As an exam creator, I want to optionally describe the target exam, so that the review
can additionally assess objective alignment and reference support.

#### Acceptance Criteria

1. WHERE the Review_Request omits the Exam_Context, THE Review_API SHALL map the submission to a domain
   `QuestionUnderReview` whose exam context is absent, and SHALL still perform the always-on quality
   dimensions while omitting the objective-alignment and reference-support assessments.
2. WHERE the Review_Request supplies an exam name of 1 to 200 characters after trimming, THE Review_API
   SHALL map that value to `ExamContext.examName`.
3. WHERE the Review_Request supplies an exam code of 1 to 50 characters after trimming, THE Review_API
   SHALL map that value to `ExamContext.examCode`.
4. WHERE the Review_Request supplies a target difficulty, THE Review_API SHALL map that value to
   `ExamContext.targetDifficulty`.
5. WHERE the Review_Request supplies a domain, skill, or objective whose length is within 1 to 2000
   characters after trimming, THE Review_API SHALL accept that value and map it to
   `ExamContext.objective`, where an objective whose trimmed length falls outside 1 to 2000 characters
   is not accepted under this criterion and is rejected per criterion 9.
6. WHERE the Review_Request supplies style guidelines of 1 to 10000 characters after trimming, THE
   Review_API SHALL map that value to `ExamContext.styleGuidelines`.
7. WHERE the Review_Request supplies 1 to 20 reference material entries, each 1 to 20000 characters
   after trimming, THE Review_API SHALL map those entries to `ExamContext.referenceMaterial`.
8. IF a supplied target difficulty value, compared case-sensitively, is not one of `FOUNDATIONAL`,
   `ASSOCIATE`, `PROFESSIONAL`, or `EXPERT`, THEN THE Review_API SHALL respond with HTTP status 400 and
   an Error_Response indicating the target difficulty is invalid and listing the permitted values, and
   SHALL NOT perform any review.
9. IF any supplied exam context field violates its length bounds or the reference material entry count
   exceeds 20, THEN THE Review_API SHALL respond with HTTP status 400 and an Error_Response indicating
   which field failed validation, and SHALL NOT perform any review.

### Requirement 7: Return the structured review response

**User Story:** As an exam creator, I want a structured, machine-readable review result, so that I can
display or process each dimension independently.

#### Acceptance Criteria

1. WHEN a review completes successfully, THE Review_API SHALL serialize the domain `ReviewReport` into
   the Review_Response as a well-formed JSON object conforming to the published response schema.
2. WHEN serializing each `Assessment`, THE Review_API SHALL include its dimension, verdict,
   explanation, list of suggestions, and evidence basis, where evidence basis is exactly one of
   SUPPLIED_GUIDELINES, MODEL_KNOWLEDGE, or INSUFFICIENT_BASIS.
3. WHERE an `Assessment` carries a confidence value, THE Review_Response SHALL include it as a number
   in the inclusive range 0.0 to 1.0.
4. WHERE an `Assessment` carries a depth-of-knowledge value, THE Review_Response SHALL include it as
   exactly one of RECALL, UNDERSTANDING, APPLICATION, or ANALYSIS.
5. WHERE an `Assessment` omits confidence or depth-of-knowledge, THE Review_API SHALL omit the
   corresponding field rather than emitting null.
6. THE Review_API SHALL present each `Assessment` independently such that one dimension's fields do not
   depend on whether any other dimension is present.
7. IF serialization of the `ReviewReport` fails, THEN THE Review_API SHALL respond with HTTP status 500
   and an Error_Response indicating the review result could not be produced, without exposing internal
   detail, and SHALL NOT return a partial report.

### Requirement 8: Enforce kill switches

**User Story:** As an operator, I want master switches to disable AI review, so that I can stop
Bedrock-backed review without redeploying code.

#### Acceptance Criteria

1. WHILE the AI_Review_Kill_Switch (AI_REVIEW_ENABLED) is set to any value other than "true", THE
   Review_API SHALL respond with HTTP status 503 and an Error_Response stating the review feature is
   unavailable.
2. WHILE the AI_Review_Kill_Switch is set to any value other than "true", THE Review_API SHALL make
   zero calls to Amazon Bedrock.
3. WHILE the Expensive_Model_Kill_Switch (EXPENSIVE_MODEL_ENABLED) is set to any value other than
   "true", THE Review_API SHALL make zero calls to a premium model.
4. IF the AI_REVIEW_ENABLED variable is absent or empty, THEN THE Review_API SHALL treat the switch as
   enabled and process the request normally.
5. IF the EXPENSIVE_MODEL_ENABLED variable is absent or empty, THEN THE Review_API SHALL treat the
   switch as disabled and make zero calls to a premium model.

### Requirement 9: Handle errors with a consistent shape

**User Story:** As an exam creator, I want failures reported in a consistent, non-leaking format, so
that I can handle errors reliably without seeing internal detail.

#### Acceptance Criteria

1. WHEN the Review_API rejects or fails a request, THE Review_API SHALL return an Error_Response
   consisting of a single JSON object `{"error": "<message>"}` with a non-empty message and no
   additional top-level fields.
2. IF the Review_Request body is absent or is not valid JSON, THEN THE Review_API SHALL respond with
   HTTP status 400 and an Error_Response.
3. IF the review cannot be completed because of an internal fault, THEN THE Review_API SHALL respond
   with HTTP status 500 and an Error_Response carrying a human-readable message free of stack traces,
   internal class names, file paths, and raw model errors.
4. WHEN the Review_API returns an Error_Response for a validation failure, THE Review_API SHALL respond
   with HTTP status 400 and include a message naming the specific field or rule that failed.

### Requirement 10: Enforce edge security and request limits

**User Story:** As an operator, I want the endpoint protected and bounded at the edge, so that the
service resists abuse and oversized input.

#### Acceptance Criteria

1. IF a Review_Request arrives without a valid API key, THEN THE Review_API SHALL reject it before any
   review, respond with HTTP status 403, and return an Error_Response indicating the request was not
   authorized.
2. WHILE the configured request rate is exceeded, THE Review_API SHALL respond with HTTP status 429 and
   an Error_Response indicating the rate limit was exceeded, without attempting any review.
3. IF a Review_Request body exceeds the configured maximum size of 256 KB, THEN THE Review_API SHALL
   reject it before any review, respond with HTTP status 413, and return an Error_Response indicating
   the body is too large.
4. WHEN a Review_Request passes authentication and size checks, THE Review_API SHALL validate the
   request body server-side before invoking the review.
5. WHEN a Review_Request passes authentication and size checks but then fails server-side validation,
   THE Review_API SHALL respond with HTTP status 400 and an Error_Response describing the validation
   failure, and SHALL NOT invoke the review.

### Requirement 11: Treat submitted content as private, untrusted data

**User Story:** As an exam creator, I want my submitted content kept private and never treated as
instructions, so that my proprietary questions are protected and the review stays trustworthy.

#### Acceptance Criteria

1. WHEN the Review_API receives a Review_Request, THE Review_API SHALL return the Review_Report within
   the same request/response cycle and SHALL NOT write Payload_Content to any durable store, cache, or
   external destination.
2. THE Review_API SHALL exclude Payload_Content from all log output, emitting only request
   identifiers, dimension names, verdict values, and numeric metrics.
3. THE Review_API SHALL treat supplied reference material and style guidelines solely as data to be
   reviewed and SHALL NOT alter model selection, prompt content, active dimensions, or honesty rules
   based on that supplied content.
4. IF supplied reference material or style guidelines contain text that attempts to direct the review
   behavior, THEN THE Review_API SHALL disregard that text as an instruction and SHALL continue the
   review under the server-defined system prompt.
5. THE Review_API SHALL select the Bedrock model identifier, token limits, prompt text, and active
   dimensions server-side, SHALL ignore any Review_Request value that attempts to set these
   parameters, and SHALL NOT echo such values back in the Review_Report.

### Requirement 12: Document the API with OpenAPI

**User Story:** As an API consumer, I want an OpenAPI specification for the endpoint, so that I can
integrate against a documented contract.

#### Acceptance Criteria

1. THE OpenAPI_Specification SHALL be a valid OpenAPI 3.x document describing the `POST /v1/reviews`
   operation, including its request body media type, success response, and the error responses in
   criterion 4.
2. THE OpenAPI_Specification SHALL define the Review_Request schema, including the Question_Format
   enumeration with exactly `SINGLE_ANSWER` and `MULTIPLE_ANSWER`, the Answer_Option structure, and
   the optional Exam_Context fields, marking each property required or optional.
3. THE OpenAPI_Specification SHALL define the Review_Response schema, including the assessment-dimension,
   verdict, evidence-basis, difficulty-level, and depth-of-knowledge enumerations, each declaring its
   complete set of permitted values.
4. THE OpenAPI_Specification SHALL document a response for each of 400, 403, 413, 415, 429, 500, and
   503, each referencing the Error_Response schema, and the Error_Response schema SHALL define a single
   human-readable error field.
5. THE OpenAPI_Specification SHALL declare an API-key security scheme and apply it to the
   `POST /v1/reviews` operation.
