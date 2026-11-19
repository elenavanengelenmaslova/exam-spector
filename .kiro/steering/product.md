---
inclusion: always
---

# QuestionDoctor — Product Context

## Product Overview

QuestionDoctor is a Kotlin/AWS serverless service that reviews exam questions. Given a question (stem,
options, marked answer(s), and explanations) and an optional target-exam context, it returns a
structured, multi-dimensional quality report powered by Amazon Bedrock.

**Tagline:** A second opinion on every exam question — correctness, clarity, difficulty, and exam fit.

## Core Value Proposition

- Reviews not just *is the answer right*, but *is this the right question for this exam*
- Independent, per-dimension assessments — a question can be factually correct yet too easy, off-style,
  or poorly aligned to the stated objective
- Works with or without a supplied exam context (general quality checks always run)
- Grounds every judgment in an explicit evidence basis, and clearly separates model judgment from
  assessments verified against supplied examination guidelines
- Returns actionable, structured suggestions, not just a pass/fail

## Target Users

- **Exam authors / content teams** — validate draft questions before publishing
- **Platforms generating questions with AI** (e.g. Examspresso) — a downstream reviewer / second judge
- **Instructional designers** — check alignment to learning objectives and target difficulty

## What QuestionDoctor Reviews

The caller submits a `QuestionUnderReview` and an optional `ExamContext`. QuestionDoctor returns a
`ReviewReport` containing **independent** assessments across these dimensions:

1. **Factual correctness** — is the marked answer actually correct; are "wrong" options genuinely wrong
2. **Clarity & ambiguity** — is the stem unambiguous, well-scoped, and free of unintended clues
3. **Answer & distractor quality** — are distractors plausible for the level; is the correct option
   obvious only because the others are unrealistic
4. **Difficulty appropriateness** — too easy / appropriate / too difficult for the intended exam, with
   the depth of knowledge assessed (recall vs. understanding vs. application vs. analysis)
5. **Exam-style alignment** — wording, terminology, scenario complexity, length, realistic options,
   scenario-based vs. knowledge-based fit, consistency with the requested format
6. **Learning-objective alignment** — *only when a domain / skill / objective is supplied*
7. **Reference-material support** — *only when supporting docs / examples / rubrics are supplied*

Each assessment carries: a **verdict**, an **explanation**, a **confidence** where meaningful, and
**actionable suggestions**. Assessments are kept independent — one dimension's verdict never silently
drives another's.

## Exam Context (optional input)

The caller may optionally supply any of:

- Exam name and code (e.g. `AWS Certified AI Practitioner`, `AIF-C01`)
- Target difficulty level (foundational / associate / professional / expert)
- Exam domain, skill, or learning objective
- Expected question style or examination guidelines
- Supporting documentation, reference examples, or assessment rubrics

When none of this is provided, QuestionDoctor still performs the general question-quality checks
(dimensions 1–5), and omits objective-alignment and reference-support assessments.

## Evidence Basis & Honesty Rules (product invariant)

These rules are non-negotiable and shared across prompts, domain, and output:

- **Label model judgments as model judgments.** Difficulty and style estimates based on the model's
  own knowledge of an exam are model judgments, **not empirically validated difficulty measurements**.
- **Prefer supplied guidelines over model knowledge.** When official guidelines, examples, or reference
  documents are supplied, assessments are made against them and marked as such.
- **Report uncertainty.** When the model has limited knowledge of the target exam, say so and lower
  confidence.
- **Never claim official conformance without evidence.** Do not assert a question "matches official
  examination standards" unless supplied guidelines support it.
- **Do not invent rules.** Never fabricate official exam rules, requirements, or counts.
- **Fail safe.** If support is insufficient to judge a dimension, return a clearly-marked low-confidence
  / "insufficient basis" verdict rather than guessing.

Every assessment exposes an `EvidenceBasis` enum (e.g. `SUPPLIED_GUIDELINES`, `MODEL_KNOWLEDGE`,
`INSUFFICIENT_BASIS`) so consumers can tell verified assessments from model-knowledge ones.

## Domain Language

- **QuestionUnderReview** — the submitted question: stem, options, marked correct answer(s),
  option-level explanations, declared format
- **QuestionOption** — one answer option with its explanation and (if marked) correctness
- **QuestionFormat** — e.g. multiple-choice (1 correct) or multiple-response (N correct)
- **ExamContext** — optional target-exam metadata: exam name/code, difficulty level, domain/skill/
  objective, expected style/guidelines, supplied reference material
- **DifficultyLevel** — foundational / associate / professional / expert
- **DepthOfKnowledge** — recall / understanding / application / analysis
- **ReviewReport** — the full result: a collection of independent `Assessment`s plus overall metadata
- **Assessment** — one dimension's result: `ReviewDimension`, `Verdict`, explanation, optional
  `confidence`, `EvidenceBasis`, and a list of `Suggestion`s
- **ReviewDimension** — the dimension enum (factual correctness, clarity, answer/distractor quality,
  difficulty, exam style, objective alignment, reference support)
- **Verdict** — the per-dimension outcome (e.g. appropriate / too-easy / too-hard for difficulty;
  pass / concerns / fail for quality dimensions)
- **EvidenceBasis** — where the judgment came from (supplied guidelines vs. model knowledge vs.
  insufficient basis)
- **Suggestion** — an actionable improvement

## MVP Scope (Stage 1)

Included:
- Single review endpoint: submit `QuestionUnderReview` + optional `ExamContext`, receive `ReviewReport`
- All seven dimensions (5 always-on, 2 conditional on supplied context)
- Structured JSON output with independent assessments and evidence basis per assessment
- Amazon Bedrock with structured review prompts
- Manual SAM deployment (no pipelines — see `roadmap.md`)

Out of scope for Stage 1:
- CI/CD pipelines (Stage 2)
- Agent-based / exam-specific rule policies (Stage 2)
- Result-display UI and public-repo quality badges (Stage 3)
- Empirically validated difficulty calibration (always a model judgment unless supplied data proves it)
- Storing submitted questions long-term / any PII (see `security-policies.md`)

## Product Positioning

- A focused reviewer, not a question *generator* — complements generators like Examspresso
- Honest about the limits of model judgment; never overclaims official conformance
- Independent dimensions so consumers can act on exactly the concern that matters
- Serverless, pay-per-use, deployable into the user's own AWS account
</text>
