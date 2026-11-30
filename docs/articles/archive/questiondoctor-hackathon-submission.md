> Archived: QuestionDoctor-era submission. ExamSpector's write-up is docs/articles/building-examspector-managed-agent.md.

# QuestionDoctor — Serverless AI Exam-Question Reviewer

**Hackathon submission write-up.** Built with Kotlin + Amazon Bedrock on fully serverless AWS, with
**no servers and no deployment pipeline to manage** — deployed by hand with AWS SAM.

> Fill-in marker: the one remaining **{{ }}** is the demo video link in §4. Everything else is drawn
> from the real, deployed build.

---

## 1. The problem and what the build does

AI question generators (and human authors) produce exam questions that can be factually wrong,
ambiguous, too easy or too hard for the target exam, or built around weak distractors. A generator
grading its own output is not an independent check.

**QuestionDoctor is a second opinion on an exam question.** You submit a question (stem, options, the
marked answer, optional exam context); it returns a structured, per-dimension review:

- **Factual correctness** — is the marked answer actually right, are the "wrong" options genuinely wrong
- **Clarity & ambiguity** — is the stem unambiguous, free of unintended give-aways
- **Answer & distractor quality** — are the distractors plausible, or does one overlap the answer
- **Difficulty appropriateness** — too easy / appropriate / too hard, with depth-of-knowledge
- **Exam-style alignment** — wording, scenario style, fit to the requested format
- **Learning-objective alignment** — *only when an objective is supplied*
- **Reference-material support** — *only when reference docs are supplied*

Each assessment carries a **verdict, explanation, confidence, actionable suggestions, and an evidence
basis** (`SUPPLIED_GUIDELINES` vs `MODEL_KNOWLEDGE` vs `INSUFFICIENT_BASIS`) so a consumer can tell a
guideline-grounded judgment from a model-knowledge one. Dimensions are independent — one verdict never
silently drives another. The service is **stateless**: it reviews the submitted question and returns a
report; it stores nothing.

**Who it's for.** Exam authors and content teams validating drafts before publishing, platforms that
generate questions with AI and need an independent reviewer (a second judge, not the generator marking
its own homework), and instructional designers checking alignment to an objective. Because it's a single
HTTP endpoint with a structured JSON contract, any of them can call it from existing tooling.

**What's different.** Most "AI review" is a single prompt that returns a vague pass/fail. QuestionDoctor
asks a harder question than "is the answer right": *is this the right question for this exam?* It does
that by separating the review into independent dimensions, and by being honest about where each
judgment comes from. Difficulty and style are model judgments and are labelled as such; when you supply
guidelines or reference material, the assessment is made against them, cites them, and is labelled
`SUPPLIED_GUIDELINES`. When the model can't judge, it says so (`INSUFFICIENT_BASIS`) instead of guessing.

## 2. Serverless AWS services and how they connect

A single request path, nothing to babysit, scales to zero when idle:

**Caller → Amazon API Gateway → AWS Lambda → Amazon Bedrock**, with Amazon CloudWatch for logs.

- **Amazon API Gateway (REST)** — the endpoint `POST /v1/reviews`. Protected by **IAM (SigV4) auth** and
  request throttling. Returns the uniform `{"error": "..."}` shape on 403/413/429.
- **AWS Lambda** — the review function. **Kotlin/JVM 25 on ARM64 (Graviton)** with **SnapStart** for fast
  cold starts. Clean-architecture code: validates the request, runs the per-dimension review, maps the
  result to a `ReviewReport`. Least-privilege IAM role (Bedrock invoke scoped to the specific model).
- **Amazon Bedrock** — the AI review itself, via the **Converse API** against **Amazon Nova Pro** (an EU
  cross-region inference profile). One structured prompt per review dimension; output validated against
  a JSON schema with bounded self-correction, and a fail-safe `INSUFFICIENT_BASIS` verdict if the model
  call fails (so a Bedrock error never aborts the report).
- **Amazon CloudWatch Logs** — content-free structured logs (ids, dimension names, verdicts, metrics —
  never the submitted question text), with explicit retention.

**No DynamoDB / S3 / Step Functions** — Stage 1 is deliberately stateless, so there is no data store or
orchestration to manage. (Those are natural extensions if persistence or multi-step workflows are added
later.)

### Solution-design diagram

![QuestionDoctor solution design](../../architecture/SolutionDesign.png)

Deployment: AWS SAM. Manual sam deploy. No CI/CD pipelines

## 3. At least one serverless service, no servers / no pipeline to manage

- **Serverless compute:** AWS Lambda (scales to zero; no instances to patch or capacity-plan).
- **Serverless endpoint:** Amazon API Gateway.
- **Serverless AI:** Amazon Bedrock (fully managed model access — no model infrastructure).
- **No deployment pipeline:** infrastructure is **AWS SAM**, deployed manually from a laptop
  (`./deploy.sh` → `sam deploy`). There is no CI/CD to stand up or maintain — reproducible from one
  template and one command.

**How the pieces connect.** API Gateway uses a **Lambda proxy integration**: it hands the full HTTP
request to the function and returns exactly what the function responds with. The response is a single
buffered JSON document (no streaming), because each dimension's output has to be validated against a
schema before it can be accepted.

**Built to run reliably, not just to demo.**

- **Clean architecture.** Domain, application and infrastructure layers with dependencies pointing
  inward only; the Bedrock adapter sits behind a port, so the review engine is independent of where it
  runs.
- **Deterministic checks first.** Structural problems (no correct answer, duplicate option ids, blank
  stem) are caught in plain code *before* any model call, so a malformed question never costs a Bedrock
  invocation.
- **Fail-safe by design.** If a Bedrock call fails or returns invalid output, the dimension returns a
  clearly-marked `INSUFFICIENT_BASIS` result after a bounded number of self-correction retries. A model
  error never aborts the whole report and invalid content is never served.
- **Least privilege and no payload logging.** The Lambda role may invoke only the Nova Pro model family;
  logs never contain the submitted question text.
- **Tested at every layer.** Property-based tests cover the review engine, and a post-deploy smoke test
  asserts the review *actually ran*: it fails if every dimension comes back `INSUFFICIENT_BASIS`, because
  an HTTP 200 alone isn't proof the AI review worked. (A first live deploy returned 200 with
  all-fallback results because of a wrong Bedrock permission, which is why the test checks for this.)

**Reusable pattern (AWS SAM):** the whole stack is one `deployment/aws/sam/template.yaml` — the REST API
with `DefaultAuthorizer: AWS_IAM` + stage-level throttling, the ARM64/SnapStart Lambda, a least-privilege
`bedrock:InvokeModel` policy scoped to the Nova Pro model family, and CloudWatch log retention. Deploy
with `sam deploy`; smoke-test with `scripts/post-deploy-test.sh`.

## 4. Demo (end-to-end, under 3 minutes)

{{ DEMO_VIDEO_LINK — paste your public YouTube/Vimeo link here }}

**What the demo shows (a real "review → revise → pass" loop against the live API):**

1. **A flawed question caught.** We open a real AWS Certified AI Practitioner (AIF-C01) question whose
   option *b* quietly rephrases the correct answer, and submit it with a signed `curl` to the live
   `POST /v1/reviews`. QuestionDoctor returns **CONCERNS** on clarity and on answer-&-distractor quality,
   pinpointing the overlapping distractor — with a concrete suggestion to fix it.
2. **Revise, review again.** We fix the overlap but leave a weak (implausible) distractor. The next
   review clears the earlier concerns and returns **one** remaining concern on distractor quality —
   visible progress.
3. **A clean pass.** We replace the weak distractor with a plausible one. The final review comes back
   **all green** (PASS / APPROPRIATE across every dimension).

It also shows the security posture live: an **unsigned** request to the same endpoint is rejected with
**HTTP 403** (IAM enforced). Credentials are handled as shell variables and never shown on screen.

> Narration cue: emphasise that each revision is driven by the service's *own* feedback, and that the
> evidence basis is labelled honestly (model knowledge vs supplied guidelines).

## 5. Judge calibration

> New for ExamSpector's evaluation layer, not part of the inherited QuestionDoctor reviewer described above.

**Why we calibrate.** Some quality criteria can't be checked in code: is the fix really a fix, are the
distractors plausible, is the difficulty right for the exam. An LLM judge scores those. The judge is
probabilistic too, so its scores aren't ground truth. A human-labelled set comes first, and the judge is
measured against it before any judged result is trusted.

**Method.**

- **Labels on real outputs, per criterion.** Each example is the exact submitted JSON and the exact
  `GET /v1/inspections/{id}` response from the deployed stack: 39 outputs from 39 different questions. Every
  example is labelled on all eleven criteria of `judge-rubric-v3`. The overall label is derived (any FAIL is
  FAIL, then any BORDERLINE is BORDERLINE, otherwise PASS) and is never chosen separately.
- **Who labelled.** To save time, the assistant drafted the labels under the owner's written rules. The owner
  reviewed one example's labels (CQ-14) and the overall label of three more.
- **Calibration and held-out split.** 27 tuning and 12 held-out examples, stratified by the derived label, with
  one question never on both sides. The held-out split is read exactly once, to compare `judge-rubric-v2` with
  `judge-rubric-v3`.
- **Frozen before the judge.** The SHA-256 of the set and the split were recorded before the first judge call. A
  label is never changed after seeing judge scores.
- **Judge outside the agent's family.** The judge is gpt-oss-120b; the agent is Amazon Nova Pro. That's a
  precaution against shared failure modes, not a substitute for calibration.

**Status: judge run on the frozen set; judge agreement with assistant-drafted labels; 1 of 39 owner-reviewed
per criterion; NOT HUMAN-CALIBRATED.** The tuning run under `judge-rubric-v3` had an overall agreement of 74.1%
(20/27), with false passes 1/22 and false fails 6/10, and 0 invalid outputs. On the 12 held-out examples, read
once, overall false passes went from 2/10 under v2 to 0/10 under v3, and agreement from 7/12 to 9/12. The code
reports `IMPROVED_FALSE_PASSES` and claims no improvement, because the labels are not owner-reviewed. Judge cost:
51 calls, USD 0.0817 (tokens measured, price estimated). The main weakness found: the judge failed the evidence
criterion on every output whose house-style guidelines were supplied without a chunk, and it passed most form
clues (an over-long key, a grammatical cue, a missing "Select TWO"). Until the owner reviews the labels, no judge
score appears in the article as a quality result. Detail: [`docs/evaluations.md`](../../evaluations.md), "18.7 judge
calibration".

Labels, progress, interesting results and corrections are logged in
[`docs/articles/hackathon-log.md`](../hackathon-log.md); the procedure is in
[`docs/testing.md`](../../testing.md).

---

### Build facts (for the submission form)

- **Language/runtime:** Kotlin / JVM 25, AWS Lambda ARM64 (Graviton), SnapStart
- **AI:** Amazon Bedrock, Converse API, Amazon Nova Pro (EU cross-region inference profile)
- **Edge:** Amazon API Gateway REST, IAM (SigV4) auth + throttling
- **IaC:** AWS SAM (manual `sam deploy` — no pipeline)
- **Region:** eu-west-1
- **State:** stateless (no database/storage)
- **Endpoint:** `POST /v1/reviews`
