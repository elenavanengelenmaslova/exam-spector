# Requirements Document

## Introduction

This feature implements the review engine that sits behind the existing `AiReviewPort`. The sibling
feature `submit-question-for-review` built the HTTP/infrastructure edge — the API Gateway route, the
Lambda handler, DTO/field-bounds validation, request/response mapping, serialization, kill switches,
SnapStart, and the SAM template — and it consumed `AiReviewPort` as a stub that was mocked in every
test. This feature supplies the real engine behind that port.

Concretely, this feature:

1. Adds **deterministic, domain-level structural validation** of the submitted `QuestionUnderReview`
   that runs in Kotlin before any Amazon Bedrock call and drops a structurally invalid question
   without spending a model call. This domain validation is distinct from the edge DTO-bounds
   validation already delivered in `submit-question-for-review`; it enforces review-engine invariants
   (correct-answer count matches the format, option identifiers are unique, options are non-empty,
   and marked answers reference real options).
2. Implements the **Bedrock-backed AI review** across the seven review dimensions — fleshing out
   `BedrockReviewAdapter.assess` (currently a TODO that always returns INSUFFICIENT_BASIS) and the
   prompt rendering in `PromptBuilderService` so that question options and exam context reach the
   per-dimension prompts.
3. Implements **verification against supplied reference material** (the reference-support dimension)
   and **objective alignment** (the learning-objective dimension), each running only when the
   `ExamContext` supplies the relevant material.
4. Produces the structured **`ReviewReport`** result that the already-built edge serializes.

### Reuse of the existing domain and application model

The domain and application types already exist and are consumed as-is: `QuestionUnderReview`,
`QuestionOption`, `QuestionFormat`, `ExamContext`, `DifficultyLevel`, `DepthOfKnowledge`,
`ReviewReport`, `Assessment`, `ReviewDimension`, `Verdict`, `EvidenceBasis`, `Suggestion`,
`AiReviewPort`, `ReviewQuestionUseCase`, and the `ApplicableDimensions` rule. This feature does not
redesign them. Where a requirement cannot be met by the existing model, that gap is captured as an
explicit open question (see Requirement 10) rather than silently assumed.

### Clean-architecture placement

- Structural validation and review-orchestration rules belong in the domain and application layers and
  are implemented without any AWS SDK dependency.
- The Amazon Bedrock adapter, prompt building, JSON-schema enforcement, and self-correction belong in
  `infra:aws:review`.
- The server owns all AI parameters (model identifier, token limits, prompt text, temperature, which
  dimensions run). Callers never select them.

### Verdict terminology reconciliation (Issue #6)

Issue #6 names an overall verdict with values `PASS`, `NEEDS_REVISION`, and `INSUFFICIENT_EVIDENCE`,
and asks for a single overall verdict on the report. The existing domain model differs: `ReviewReport`
has no overall-verdict field, and the per-dimension `Verdict` enum uses `PASS`, `CONCERNS`, `FAIL`,
`TOO_EASY`, `APPROPRIATE`, `TOO_DIFFICULT`, and `INSUFFICIENT_BASIS`. This feature favours the existing
domain model and treats the overall verdict and the terminology mapping as an explicit reconciliation
point (Requirement 10), to be resolved in design rather than assumed here.

## Glossary

- **Review_Engine**: The combined domain, application, and `infra:aws:review` components that validate
  a question structurally, run the AI review across the applicable dimensions, and assemble a
  `ReviewReport`. This is the implementation behind `AiReviewPort` and `ReviewQuestionUseCase`.
- **Structural_Validator**: The deterministic, Bedrock-free domain/application component that checks the
  structural invariants of a `QuestionUnderReview` before any model call.
- **Question_Under_Review**: The domain input object (`QuestionUnderReview`): stem, options, declared
  `QuestionFormat`, and optional `ExamContext`.
- **Question_Option**: One answer option (`QuestionOption`): identifier, option text, correctness flag,
  and optional explanation.
- **Correct_Option**: A Question_Option whose correctness flag is true.
- **Question_Format**: The domain question type (`QuestionFormat`): `MULTIPLE_CHOICE` (exactly one
  correct option) or `MULTIPLE_RESPONSE` (two or more correct options).
- **Exam_Context**: The optional target-exam metadata (`ExamContext`): exam name, exam code, target
  difficulty, objective, style guidelines, and reference material entries.
- **Reference_Material**: The optional list of reference text entries supplied in the Exam_Context,
  against which the reference-support dimension assesses the designated answers.
- **Review_Dimension**: One of the seven `ReviewDimension` values the engine can assess.
- **General_Dimension**: One of the five always-on dimensions: factual correctness, clarity/ambiguity,
  answer/distractor quality, difficulty appropriateness, exam-style alignment.
- **Conditional_Dimension**: Learning-objective alignment or reference-material support; each runs only
  when the Exam_Context supplies the relevant material.
- **AI_Review_Port**: The application port (`AiReviewPort`) the Review_Engine implements to assess one
  Review_Dimension of one Question_Under_Review.
- **Bedrock_Adapter**: The `infra:aws:review` implementation of AI_Review_Port over Amazon Bedrock
  (`BedrockReviewAdapter`).
- **Prompt_Builder**: The `infra:aws:review` component (`PromptBuilderService`) that loads prompt
  templates from resources and renders the question and context into them.
- **Output_Schema**: The JSON object schema each dimension's model response must satisfy — fields
  `dimension`, `verdict`, `explanation`, `suggestions`, `evidenceBasis`, optional `confidence`, and
  optional `depthOfKnowledge`.
- **Assessment**: One dimension's independent result (`Assessment`): dimension, verdict, explanation,
  suggestions, evidence basis, optional confidence, optional depth of knowledge.
- **Review_Report**: The engine's full result (`ReviewReport`): one independent Assessment per
  applicable dimension.
- **Verdict**: A per-dimension outcome (`Verdict`): `PASS`, `CONCERNS`, `FAIL`, `TOO_EASY`,
  `APPROPRIATE`, `TOO_DIFFICULT`, or `INSUFFICIENT_BASIS`.
- **Evidence_Basis**: Where a judgment came from (`EvidenceBasis`): `SUPPLIED_GUIDELINES`,
  `MODEL_KNOWLEDGE`, or `INSUFFICIENT_BASIS`.
- **Depth_Of_Knowledge**: The cognitive level a question demands (`DepthOfKnowledge`): `RECALL`,
  `UNDERSTANDING`, `APPLICATION`, or `ANALYSIS`.
- **High_Confidence**: A confidence value strictly greater than the domain `HIGH_CONFIDENCE` threshold
  (0.5) defined on `Assessment`.
- **Self_Correction**: The bounded retry in which, after a schema-invalid model response, the engine
  re-invokes the model with error feedback up to the configured maximum before failing safe.
- **Validation_Error**: A structured, human-readable description of a structural problem returned by
  the Structural_Validator, naming the specific field or rule that failed.

## Requirements

### Requirement 1: Validate question structure before any model call

**User Story:** As an exam creator, I want QuestionDoctor to identify structural problems before
invoking AI, so that invalid questions are rejected efficiently without spending a model call.

#### Acceptance Criteria

1. WHEN a Question_Under_Review is submitted for review, THE Structural_Validator SHALL evaluate all structural invariants defined in criteria 2 through 9 before the Review_Engine invokes Amazon Bedrock.
2. IF the Question_Under_Review has a stem that is absent, empty, or contains only whitespace characters after trimming leading and trailing whitespace, THEN THE Structural_Validator SHALL reject the question with a Validation_Error identifying the stem as the cause, and the Review_Engine SHALL make zero calls to Amazon Bedrock for that question.
3. IF the Question_Under_Review has fewer than two Question_Options, THEN THE Structural_Validator SHALL reject the question with a Validation_Error identifying the option count and the required minimum of two as the cause, and the Review_Engine SHALL make zero calls to Amazon Bedrock for that question.
4. IF the Question_Format is `MULTIPLE_CHOICE` and the count of Question_Options marked as correct is any value other than exactly one, THEN THE Structural_Validator SHALL reject the question with a Validation_Error stating that `MULTIPLE_CHOICE` requires exactly one Correct_Option and reporting the observed count, and the Review_Engine SHALL make zero calls to Amazon Bedrock for that question.
5. IF the Question_Format is `MULTIPLE_RESPONSE` and the count of Question_Options marked as correct is fewer than two, THEN THE Structural_Validator SHALL reject the question with a Validation_Error stating that `MULTIPLE_RESPONSE` requires at least two Correct_Options and reporting the observed count, and the Review_Engine SHALL make zero calls to Amazon Bedrock for that question.
6. IF any Question_Option has an identifier that is absent, empty, or contains only whitespace characters after trimming leading and trailing whitespace, THEN THE Structural_Validator SHALL reject the question with a Validation_Error identifying the position of the offending Question_Option within the submitted option sequence, and the Review_Engine SHALL make zero calls to Amazon Bedrock for that question.
7. IF two or more Question_Options have identifiers that are identical after trimming leading and trailing whitespace, THEN THE Structural_Validator SHALL reject the question with a Validation_Error naming the duplicated identifier, and the Review_Engine SHALL make zero calls to Amazon Bedrock for that question.
8. IF any Question_Option has option text that is absent, empty, or contains only whitespace characters after trimming leading and trailing whitespace, THEN THE Structural_Validator SHALL reject the question with a Validation_Error identifying the position of the offending Question_Option within the submitted option sequence, and the Review_Engine SHALL make zero calls to Amazon Bedrock for that question.
9. IF two or more Question_Options have option text that is identical after trimming leading and trailing whitespace, THEN THE Structural_Validator SHALL reject the question with a Validation_Error naming the duplicated option text, and the Review_Engine SHALL make zero calls to Amazon Bedrock for that question.
10. WHEN a Question_Under_Review satisfies every structural invariant defined in criteria 2 through 9, THE Structural_Validator SHALL report the question as structurally valid and allow the Review_Engine to proceed to the AI review.
11. THE Structural_Validator SHALL perform every structural check in deterministic Kotlin without invoking Amazon Bedrock.
12. IF a single Question_Under_Review violates more than one structural invariant defined in criteria 2 through 9, THEN THE Structural_Validator SHALL reject the question reporting each violated invariant, and the Review_Engine SHALL make zero calls to Amazon Bedrock for that question.

### Requirement 2: Evaluate question quality and correctness with Amazon Bedrock

**User Story:** As an exam creator, I want AI to review the question and its answers, so that factual
errors, ambiguity, and weak distractors are identified.

#### Acceptance Criteria

1. WHEN the Review_Engine assesses a structurally valid Question_Under_Review, THE Bedrock_Adapter SHALL invoke Amazon Bedrock through the AWS SDK for Kotlin, with the invocation confined to the `infra:aws:review` module.
2. WHEN the factual-correctness dimension is assessed, THE Bedrock_Adapter SHALL produce an Assessment that states, for the designated answer key, whether it is correct, and states, for each non-correct option individually, whether it is genuinely incorrect.
3. WHEN the clarity-and-ambiguity dimension is assessed, THE Bedrock_Adapter SHALL produce an Assessment that reports the presence or absence of each of the following and names the offending text where present: ambiguous wording, unintended clues, misleading explanations, and the existence of more than one defensibly correct option.
4. WHEN the answer-and-distractor-quality dimension is assessed, THE Bedrock_Adapter SHALL produce an Assessment that evaluates, for each non-correct option individually, its plausibility for the intended level, where plausibility is reported on the Verdict scale of PASS, CONCERNS, or FAIL.
5. WHEN any General_Dimension is assessed, THE Bedrock_Adapter SHALL return exactly one Verdict drawn from the set {PASS, CONCERNS, FAIL, INSUFFICIENT_BASIS}, a non-empty explanation, and a list of zero or more Suggestions, where each Suggestion states a single actionable improvement.
6. WHEN a finding indicates a confirmed problem, THE Bedrock_Adapter SHALL render it with a Verdict of `FAIL` or `CONCERNS` and a non-empty explanation that states the reasoning for the Verdict.
7. IF a finding indicates a potential problem requiring further verification, THEN THE Bedrock_Adapter SHALL label the finding as potential within the explanation and SHALL NOT render that finding as a `FAIL` Verdict.
8. THE Bedrock_Adapter SHALL NOT alter the designated correct answers of the Question_Under_Review.
9. IF the Assessment lacks sufficient justification to confirm that the designated answers are correct, THEN THE Bedrock_Adapter SHALL return an `INSUFFICIENT_BASIS` Verdict and SHALL NOT assert that the designated answers are correct.
10. WHEN the Prompt_Builder constructs a per-dimension prompt, THE Prompt_Builder SHALL render into the prompt template the question stem, every Question_Option together with its correctness flag and its explanation where present, and every applicable Exam_Context field.
11. THE Bedrock_Adapter SHALL treat completed prompt rendering as a hard precondition for invocation and SHALL NOT invoke Amazon Bedrock for a Review_Dimension until the Prompt_Builder has returned the fully rendered prompt for that dimension.

### Requirement 3: Evaluate exam difficulty and style

**User Story:** As an exam creator, I want QuestionDoctor to assess whether a question matches its
target exam, so that practice questions have an appropriate difficulty and examination style.

#### Acceptance Criteria

1. WHERE the Exam_Context supplies an exam name, exam code, or target difficulty, THE Bedrock_Adapter SHALL render each supplied value into both the difficulty and exam-style prompts, and SHALL omit any placeholder for which no value was supplied rather than inserting an empty or default value.
2. WHEN the difficulty-appropriateness dimension is assessed, THE Bedrock_Adapter SHALL set the Verdict to exactly one of `TOO_EASY`, `APPROPRIATE`, or `TOO_DIFFICULT` evaluated against the supplied target difficulty, or against the exam name or exam code when no target difficulty is supplied.
3. WHEN the difficulty-appropriateness dimension is assessed, THE Bedrock_Adapter SHALL set the Depth_Of_Knowledge field to exactly one of `RECALL`, `UNDERSTANDING`, `APPLICATION`, or `ANALYSIS`.
4. WHEN the exam-style-alignment dimension is assessed, THE Bedrock_Adapter SHALL produce a separate judgment for each of the four style factors scenario complexity, terminology, question length, and distractor quality, evaluated against the expected exam style, including AWS certification styles when the Exam_Context identifies such an exam.
5. WHEN the difficulty or exam-style dimension yields one or more Suggestions, THE Bedrock_Adapter SHALL frame each Suggestion to preserve the intended learning objective.
6. WHEN the difficulty-appropriateness or exam-style-alignment Assessment is based on the model's own knowledge of the exam, THE Bedrock_Adapter SHALL set the Evidence_Basis to `MODEL_KNOWLEDGE` and SHALL include in the explanation a statement that the judgment is a model estimate and not an official exam measurement.
7. IF the target exam is unknown or the Review_Engine has insufficient knowledge of it, THEN THE Bedrock_Adapter SHALL state that uncertainty in the explanation, and SHALL either set the Assessment confidence to a value no higher than 0.5 on a 0.0-to-1.0 scale or set the Evidence_Basis to `INSUFFICIENT_BASIS`.

### Requirement 4: Verify answers against reference material

**User Story:** As an exam creator, I want to provide reference documentation, so that QuestionDoctor
can assess whether the correct answers and explanations are supported by the source material.

#### Acceptance Criteria

1. WHERE the Exam_Context supplies between 1 and the maximum supported number of Reference_Material entries, THE Review_Engine SHALL run the reference-material-support dimension and the Bedrock_Adapter SHALL render every supplied Reference_Material entry, each paired with its supplied identifier, into the reference prompt.
2. IF the Exam_Context supplies more Reference_Material entries than the maximum supported number, THEN THE Review_Engine SHALL run the reference-material-support dimension on the first maximum-supported entries in supplied order (truncating the remainder) and the Bedrock_Adapter SHALL render only those retained entries, each paired with its supplied identifier, into the reference prompt.
3. WHEN the reference-material-support dimension is assessed, THE Bedrock_Adapter SHALL produce a single Assessment stating, for each designated Correct_Option and its explanation, whether the supplied Reference_Material supports it, does not support it, or contradicts it.
4. IF the supplied Reference_Material contradicts the question or any designated Correct_Option, THEN THE Bedrock_Adapter SHALL state in the Assessment explanation which designated answer is contradicted and cite the supplied identifier of each contradicting Reference_Material entry.
5. WHERE every designated Correct_Option is supported by at least one Reference_Material entry, THE Bedrock_Adapter SHALL cite the supplied identifier of each supporting entry in the Assessment and SHALL set the Evidence_Basis to `SUPPLIED_GUIDELINES`.
6. THE Bedrock_Adapter SHALL cite only identifiers that exactly match Reference_Material entry identifiers supplied in the Exam_Context and SHALL NOT include any source reference or documentation claim whose identifier was not supplied.
7. IF the supplied Reference_Material does not contain enough evidence to determine whether every designated Correct_Option is supported, THEN THE Bedrock_Adapter SHALL return an Assessment with Evidence_Basis set to `INSUFFICIENT_BASIS` and SHALL NOT report the designated answers as supported.
8. WHERE the Exam_Context supplies no Reference_Material entry, THE Review_Engine SHALL omit the reference-material-support dimension from the Review_Report.
9. WHERE the Exam_Context supplies no Reference_Material entry, THE Review_Engine SHALL assess each General_Dimension with the Evidence_Basis set to `MODEL_KNOWLEDGE`.

### Requirement 5: Assess objective alignment when an objective is supplied

**User Story:** As an exam creator, I want QuestionDoctor to check whether the question matches the
stated learning objective, so that the question tests what the objective describes.

#### Acceptance Criteria

1. WHERE the Exam_Context supplies an objective whose trimmed length is between 1 and 2,000 characters, THE Review_Engine SHALL include the learning-objective-alignment dimension in the Review_Report and the Bedrock_Adapter SHALL render the supplied objective text into the objective prompt.
2. WHEN the learning-objective-alignment dimension is assessed, THE Bedrock_Adapter SHALL produce exactly one Assessment for that dimension containing a Verdict drawn from the defined Verdict enum, a non-empty explanation, and an Evidence_Basis value.
3. WHERE the Exam_Context supplies an objective and no exam guidelines or reference material covering that objective are supplied, THE Bedrock_Adapter SHALL set the Assessment Evidence_Basis to `MODEL_KNOWLEDGE`.
4. WHERE the Exam_Context supplies no objective, or the supplied objective is empty after trimming whitespace, THE Review_Engine SHALL omit the learning-objective-alignment dimension from the Review_Report.
5. IF the Bedrock_Adapter output for the learning-objective-alignment dimension fails Output_Schema validation after the maximum number of Self_Correction retries, THEN THE Review_Engine SHALL record the dimension with an `INSUFFICIENT_BASIS` Evidence_Basis and a low-confidence Verdict, and SHALL NOT omit the dimension or return invalid content.

### Requirement 6: Run the applicable dimensions independently

**User Story:** As an API consumer, I want each dimension assessed independently, so that one
dimension's outcome never silently drives another's.

#### Acceptance Criteria

1. WHEN the Review_Engine reviews a structurally valid Question_Under_Review, THE Review_Engine SHALL assess all five General_Dimensions regardless of whether an Exam_Context is supplied, producing exactly one Assessment for each of the five General_Dimensions.
2. WHEN the Review_Engine reviews a structurally valid Question_Under_Review and the Exam_Context supplies the material that the `ApplicableDimensions` rule requires for a given Conditional_Dimension, THE Review_Engine SHALL assess that Conditional_Dimension.
3. IF the Exam_Context does not supply the material that the `ApplicableDimensions` rule requires for a given Conditional_Dimension, THEN THE Review_Engine SHALL NOT assess that Conditional_Dimension and SHALL NOT include an Assessment for it in the Review_Report.
4. THE Review_Engine SHALL assess each applicable Review_Dimension independently such that the Verdict, explanation, confidence, and Evidence_Basis of each Assessment are computed only from the Question_Under_Review and the supplied Exam_Context, and not from the Verdict, explanation, confidence, or Evidence_Basis of any other Assessment.
5. THE Review_Engine SHALL assemble a Review_Report that contains exactly one Assessment for each applicable Review_Dimension and zero Assessments for each inapplicable Review_Dimension, where a Review_Dimension is applicable if and only if it is one of the five General_Dimensions or a Conditional_Dimension admitted by the `ApplicableDimensions` rule.

### Requirement 7: Return structured, honest review results

**User Story:** As an API consumer, I want consistent, machine-readable review results, so that
applications such as Examspresso can process them programmatically.

#### Acceptance Criteria

1. WHEN the Review_Engine completes a review, THE Review_Engine SHALL return a Review_Report in which every Assessment carries a non-null Review_Dimension, a non-null Verdict, a non-empty explanation, a Suggestions list (which MAY be empty), and a non-null Evidence_Basis.
2. THE Review_Engine SHALL set each Assessment's Review_Dimension and Verdict to exactly one of their defined enum values, and each Assessment's Evidence_Basis to exactly one of `SUPPLIED_GUIDELINES`, `MODEL_KNOWLEDGE`, or `INSUFFICIENT_BASIS`.
3. WHEN an Assessment is based on the model's own knowledge rather than supplied guidelines or Reference_Material, THE Review_Engine SHALL set its Evidence_Basis to `MODEL_KNOWLEDGE` and state in its explanation that the judgment is a model judgment.
4. WHEN an Assessment is assessed against supplied guidelines or Reference_Material, THE Review_Engine SHALL set its Evidence_Basis to `SUPPLIED_GUIDELINES`.
5. WHERE confidence is meaningful for an Assessment, THE Review_Engine SHALL set its confidence to a value within the inclusive range 0.0 to 1.0.
6. IF an Assessment's Evidence_Basis is `INSUFFICIENT_BASIS`, THEN THE Review_Engine SHALL set its confidence to a value below the High_Confidence threshold of 0.5.
7. THE Review_Engine SHALL return the submitted Question_Under_Review unchanged, returning findings and Suggestions as separate data rather than a rewritten question.
8. WHERE a finding carries a severity, THE Review_Engine SHALL convey that severity through the Verdict and the explanation of the corresponding Assessment rather than through any separate severity field.

### Requirement 8: Control all AI parameters server-side and resist prompt injection

**User Story:** As an operator, I want the server to control every AI parameter and treat supplied
content as data, so that the review stays trustworthy and callers cannot steer it.

#### Acceptance Criteria

1. THE Review_Engine SHALL select the Bedrock model identifier, token limits, prompt text, temperature, and the set of active Review_Dimensions exclusively from server-side configuration.
2. IF the Question_Under_Review or Exam_Context contains any field that attempts to set the Bedrock model identifier, token limits, prompt text, temperature, or active Review_Dimensions, THEN THE Review_Engine SHALL ignore that value, SHALL use the server-side configured value instead, and SHALL proceed with the review.
3. THE Bedrock_Adapter SHALL treat supplied Reference_Material and style guidelines solely as data to be reviewed and SHALL NOT alter model selection, prompt content, active dimensions, or honesty rules based on that supplied content.
4. IF supplied Reference_Material or style guidelines contain text that attempts to direct the review behaviour, THEN THE Bedrock_Adapter SHALL disregard that text as an instruction and SHALL continue the review under the server-defined system prompt.
5. WHEN the Bedrock_Adapter submits input to the model for a Review_Dimension, THE Bedrock_Adapter SHALL enforce a maximum input size of 50,000 characters per dimension, and IF the assembled input exceeds that limit, THEN THE Bedrock_Adapter SHALL reject the request for that dimension with a result indicating the input-size limit was exceeded rather than submitting it to the model.
6. WHEN the Bedrock_Adapter receives output from the model for a Review_Dimension, THE Bedrock_Adapter SHALL enforce a maximum output size of 10,000 characters per dimension, and IF the output exceeds that limit, THEN THE Bedrock_Adapter SHALL reject the output with a result indicating the output-size limit was exceeded rather than accepting it.
7. THE Review_Engine SHALL exclude question stem text, option text, explanations, Exam_Context field values, Reference_Material, and raw model prompts and responses from all log output, logging only dimension names, Verdict values, Evidence_Basis values, and numeric metrics.

### Requirement 9: Validate model output and fail safe

**User Story:** As an API consumer, I want invalid or failed model output handled safely, so that the
engine never serves malformed or guessed content.

#### Acceptance Criteria

1. WHEN the Bedrock_Adapter receives a model response for a Review_Dimension, THE Bedrock_Adapter SHALL validate that response against the Output_Schema before accepting it as an Assessment, treating a response as valid only when all required Output_Schema fields are present and each field value conforms to its declared type and enumerated value set.
2. IF a model response fails Output_Schema validation AND the number of Self_Correction retries already performed for that Review_Dimension is less than the configured maximum retry count, THEN THE Bedrock_Adapter SHALL perform one Self_Correction by re-invoking the model with feedback identifying the specific validation failure, and SHALL increment the retry count for that Review_Dimension.
3. IF a model response still fails Output_Schema validation after the configured maximum retry count has been reached, THEN THE Bedrock_Adapter SHALL return an Assessment for that Review_Dimension with an `INSUFFICIENT_BASIS` Evidence_Basis and SHALL NOT return any content that fails Output_Schema validation.
4. IF an Amazon Bedrock invocation fails with an error, THEN THE Bedrock_Adapter SHALL return an Assessment for that Review_Dimension with an `INSUFFICIENT_BASIS` Evidence_Basis, SHALL continue processing the remaining requested Review_Dimensions in the Review_Report, and SHALL exclude raw model error text, stack traces, and provider error codes from the returned Assessment.
5. WHILE the AI review kill switch is disabled, THE Bedrock_Adapter SHALL return an Assessment with an `INSUFFICIENT_BASIS` Evidence_Basis for each requested Review_Dimension and SHALL make zero calls to Amazon Bedrock.
6. WHEN unit tests exercise the Review_Engine, THE unit tests SHALL substitute a mock implementation of the AI_Review_Port and SHALL make zero calls to Amazon Bedrock.
7. IF the configured maximum retry count is zero, THEN THE Bedrock_Adapter SHALL perform zero Self_Correction re-invocations and SHALL apply the after-maximum-retries behavior defined in criterion 3 on the first Output_Schema validation failure.

### Requirement 10: Reconcile the overall-verdict terminology with the existing domain model

**User Story:** As a maintainer, I want the Issue #6 overall-verdict terminology reconciled with the
existing domain model, so that the engine extends the current model deliberately rather than by
assumption.

#### Acceptance Criteria

1. THE Review_Engine SHALL produce its result using the existing `ReviewReport` and `Assessment` types and the existing `Verdict` and `Evidence_Basis` enumerations as the baseline, and SHALL NOT introduce an alternative result type that replaces `ReviewReport`.
2. WHERE the design introduces an overall report-level verdict to satisfy the Issue #6 request for a single overall verdict, THE design SHALL define the derivation of the overall verdict from the complete set of independent per-dimension Assessments as a deterministic rule that yields the same overall verdict for the same set of Assessments, such that two independent reviewers reach identical pass/fail conclusions on whether the rule was applied correctly.
3. WHERE the design introduces an overall report-level verdict, THE design SHALL record a complete and unambiguous mapping between each Issue #6 term (`PASS`, `NEEDS_REVISION`, `INSUFFICIENT_EVIDENCE`) and the specific domain `Verdict` and `Evidence_Basis` values each term corresponds to, with every Issue #6 term mapped and no term left unmapped.
4. WHERE satisfying Issue #6 requires a new field or type on the domain model, THE design SHALL record the proposed addition as an explicit, separately identifiable item flagged for maintainer confirmation, and SHALL NOT treat the addition as introduced until that confirmation is recorded.
5. IF satisfying Issue #6 would otherwise require reusing an existing per-dimension `Verdict` field as the overall report-level verdict, THEN THE design SHALL reject that reuse and SHALL instead record the new overall-verdict field or type as a flagged addition per criterion 4, preserving each per-dimension Assessment's `Verdict` as dimension-scoped.