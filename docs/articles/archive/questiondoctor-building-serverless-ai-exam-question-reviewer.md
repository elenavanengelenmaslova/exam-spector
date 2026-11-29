> Archived: QuestionDoctor-era article. ExamSpector's write-up is [`../building-examspector-managed-agent.md`](../building-examspector-managed-agent.md).

# Building a Serverless AI Exam Question Reviewer with Kotlin and Amazon Bedrock

> **Status:** Living draft — maintained alongside Stage 1 implementation. Sections carry `TODO` markers
> until the corresponding code exists; nothing here should claim a feature is implemented before it is.
>
> **Dual purpose — one article, both jobs:**
> 1. **AWS Builder Center** technical article (the serverless AI technique; sections 1–10 and 12 are the
>    hero, Kiro stays a focused "how it was built" section).
> 2. **Kiroween 2026 Bonus Blog post** — this same article, published on a public third-party blog,
>    satisfies the bonus: it is about the project *and* Kiro (section 11), plus a one-line note that it
>    was written for the Kiroween 2026 hackathon. Section 11 also condenses into the submission's
>    mandatory "how Kiro was used" write-up on Devpost.
>
> Keep the body technical and non-promotional so it is publishable on Builder Center as-is; add a touch
> more color only in the blog-published copy. "Kiro" = the development tool (specs, hooks, steering, MCP,
> powers). "Kiroween" = the hackathon, mentioned once, not explained.
>
> **Scope:** Stage 1 only (a serverless Lambda review engine with direct Amazon Bedrock invocation,
> deployed manually without CI/CD). Later stages are mentioned only as brief future possibilities.

Audience: experienced AWS and JVM developers. The goal is to show *how the application is built* —
the architecture, the trade-offs, and real code — not to market a product.

---

## 1. Introduction — Why AI-generated exam questions need independent validation

<!-- TODO: Explain the problem. AI question generators (and human authors) produce questions that can
be factually wrong, ambiguous, too easy/hard for the target exam, or stylistically off. A generator
grading its own output is not independent. QuestionDoctor is a separate reviewer that gives a
second opinion across independent dimensions. Keep this concrete and short. -->

TODO — write once the domain model and the seven review dimensions are finalized in code.

Key framing to preserve (already a project invariant, see `.kiro/steering/product.md`):
- The reviewer separates **verified evidence** (assessed against supplied guidelines/reference
  material) from **model judgment** (the model's own knowledge of an exam). Difficulty and style
  estimates are model judgments, not empirically validated measurements.

## 2. Architecture — Kotlin, Java 25, Lambda, API Gateway, and Bedrock

<!-- TODO: One request path: API Gateway (API key) -> Review Lambda (ARM64, SnapStart) -> Amazon
Bedrock (direct InvokeModel). Stateless: nothing persisted. Insert the architecture diagram from
docs/architecture once drawn. -->

TODO — architecture diagram + narrative.

Decided so far:
- **Runtime:** AWS Lambda with **direct Amazon Bedrock model invocation** (not AgentCore / Managed
  Agents). The review engine is kept independent of its execution environment so Stage 2 can introduce
  Bedrock Managed Agents without rewriting the core.
- **Language/runtime:** Kotlin on JVM / Java 25, Gradle multi-module.
- **Edge:** API Gateway REST with an API key + throttling.
- **Stateless:** no DynamoDB/S3 in Stage 1.

## 3. Clean Architecture — separating validation rules, application logic, and infrastructure

<!-- TODO: Show the module boundaries (domain / application / infra:aws:*) and the inward dependency
rule. Explain why the AiReviewPort interface lives in application and the Bedrock adapter in infra. -->

TODO — include the real module layout and a short code example of the port + use case.

Draft code example (from the current code — verify before publishing):

```kotlin
// application layer — the port the use case depends on; no Bedrock knowledge here
interface AiReviewPort {
    suspend fun assess(dimension: ReviewDimension, question: QuestionUnderReview): Assessment
}
```

The use case sits on top of that port. It validates structure first and only fans out to the port
when the question is sound, so its result is a sealed `ReviewOutcome` — either the report, or a
structural rejection that never touched the port:

```kotlin
suspend fun execute(question: QuestionUnderReview): ReviewOutcome = coroutineScope {
    when (val structure = QuestionStructure.validate(question)) {
        is StructuralValidation.Invalid ->
            ReviewOutcome.StructurallyRejected(structure.violations)   // no port call
        StructuralValidation.Valid -> {
            val dimensions = ApplicableDimensions.forContext(question.examContext)
            val assessments = dimensions
                .map { dimension -> async { aiReview.assess(dimension, question) } }
                .awaitAll()
            ReviewOutcome.Reviewed(ReviewReport(assessments = assessments))
        }
    }
}
```

## 4. Deterministic Validation — catching structural errors before AI inference

<!-- TODO: Before spending a Bedrock call, cheap deterministic checks catch structural problems
(e.g. a MULTIPLE_CHOICE question with zero or many correct options, empty stem, duplicate option ids).
This complements AI review: structure is checked with code, meaning is checked with the model. -->

The validator now exists: `QuestionStructure.validate` in the domain layer, pure and Bedrock-free. It
runs before any model call and collects **every** violated invariant rather than stopping at the first
— blank stem, too few options, a `MULTIPLE_CHOICE` question without exactly one correct option, a
`MULTIPLE_RESPONSE` under two, blank or duplicate option ids, blank or duplicate option text — so a
structurally broken question is dropped without spending a Bedrock call.

The short-circuit itself lives in the application layer (shown in section 3): `ReviewQuestionUseCase`
runs the validator first, and on an `Invalid` result it returns `StructurallyRejected(violations)`
immediately — the `async`/`awaitAll` fan-out over the applicable dimensions is never reached, so a
rejected question makes exactly **zero** `AiReviewPort` (hence zero Bedrock) calls. Only a `Valid`
question proceeds to inference. Because the two outcomes are distinct branches of a sealed type, the
HTTP edge maps them deterministically: a `StructurallyRejected` becomes a `400` carrying the violation
messages, a `Reviewed` serializes the report as the success response. Structure is checked with code,
meaning is checked with the model — and the cheap check always gates the expensive one.

## 5. AI-Powered Review — factual errors, ambiguity, weak distractors, difficulty, exam style

<!-- TODO: Show one per-dimension prompt fragment and the parsed Assessment. The Converse call, the
output-schema validation, and the bounded self-correction + fail-safe are now described below. -->

The Bedrock adapter now exists: `BedrockReviewAdapter.assess` runs one dimension at a time over the
Amazon Bedrock **Converse** API (via the AWS SDK for Kotlin), confined to the `infra:aws:review`
module so no cloud dependency leaks inward. The method is a fail-safe pipeline, and every guard is
reached in order *before* any model call:

1. **Kill switch** — if `AI_REVIEW_ENABLED` is off, the dimension returns an `INSUFFICIENT_BASIS`
   assessment and Bedrock is never called.
2. **Render first** — the prompt builder produces a system + user prompt; a successfully rendered
   prompt is the hard precondition for invocation. No rendered prompt, no call.
3. **Input cap** — if the combined system+user length exceeds the server-owned limit, the dimension
   fails safe without spending a call.
4. **Invoke** — one Converse call with server-owned parameters only.
5. **Validate** — the response text is checked against the output schema (and an output-size cap)
   before anything is mapped onto an `Assessment`.

The call itself keeps the server firmly in control of the model: the honesty/system prompt goes in the
`system` block, the rendered per-dimension prompt is the single user message, and the model id,
temperature, and token limit all come from server configuration — never from the request payload. The
submitted question is only ever read, never mutated.

```kotlin
private suspend fun invoke(rendered: PromptBuilderService.RenderedPrompt): String {
    val request = ConverseRequest {
        modelId = this@BedrockReviewAdapter.modelId          // server-owned
        system = listOf(SystemContentBlock.Text(rendered.system))
        messages = listOf(
            Message {
                role = ConversationRole.User
                content = listOf(ContentBlock.Text(rendered.user))
            },
        )
        inferenceConfig {
            maxTokens = tuning.maxTokens                      // always set explicitly
            temperature = tuning.temperature                  // low, for deterministic review
        }
    }
    val response = client.converse(request)
    return response.output!!.asMessage().content.first().asText()
}
```

Validation in code is authoritative — never the model's own claim that it returned valid JSON. And
because the model will occasionally return something the schema rejects, validation feeds a **bounded
self-correction loop**: on a rejection the validator hands back a specific, content-free reason, that
reason is appended to the user prompt as corrective feedback, and `invoke` is re-entered. The loop is
bounded by one server-owned number, `maxRetries` — total attempts are `maxRetries + 1`, so
`maxRetries = 0` means exactly one attempt and no retry. When every attempt is exhausted the dimension
fails safe to `INSUFFICIENT_BASIS`; invalid content is never served.

```kotlin
var prompt = rendered
// total attempts = maxRetries + 1; attempt 0 is the initial try, attempts 1..maxRetries retry.
for (attempt in 0..tuning.maxRetries) {
    val rawText = try {
        invoke(prompt)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.warn(e) { "Bedrock invocation failed; failing safe for dimension=$dimension" }
        return insufficientBasis(dimension, FAILED_EXPLANATION)
    }

    when (val result = outputValidator.validate(dimension, rawText)) {
        is SchemaResult.Ok -> return result.assessment
        is SchemaResult.Invalid -> prompt = rendered.withCorrectiveFeedback(result.reason)
    }
}
return insufficientBasis(dimension, FAILED_EXPLANATION)   // self-correction exhausted
```

Two details matter for a service that reviews other people's content. First, the `catch` turns *any*
Bedrock or SDK error — throttling, access denied, a timeout, a transport blip — into the same fail-safe
`INSUFFICIENT_BASIS` for that one dimension. The error is logged as an object (never its payload) and
never propagated, so one flaky dimension cannot abort the rest of the report and no internal detail
leaks to the caller. Second, `CancellationException` is rethrown rather than swallowed: `catch
(Exception)` would otherwise break coroutine cancellation and structured concurrency. Every fail-safe
path — kill switch, input cap, retries exhausted, Bedrock error — routes through one
`insufficientBasis` builder, so the honesty invariant (an `INSUFFICIENT_BASIS` assessment carries no
high confidence) holds by construction and the caller-facing explanation stays a safe, generic string.

The same discipline governs what the loop writes to the log. QuestionDoctor reviews other people's
exam content and is stateless by design, so the adapter never logs a payload: every outcome — kill
switch, input cap, each attempt's validation result, a Bedrock error, retries exhausted, success —
is one line tagged with a stable `outcome=` and nothing but non-content fields. On success that line
carries the produced assessment's `verdict`, `evidenceBasis`, and confidence (all enum or numeric),
the attempt number, and the Converse call's own telemetry — `usage` token counts and `metrics`
latency — which the adapter threads out of the response purely so it can be logged. The stem, the
options, the exam context, the reference material, the rendered prompt, and the raw model response
are never arguments to a log call. Even the self-correction feedback is only *sent* to Bedrock; what
reaches the log is a short failure tag (the leading field name of the validator's reason), not the
reason verbatim. Content-free logging is a product invariant here, not a nicety, so it is enforced at
the one place the content actually exists — the adapter — rather than trusted to a downstream filter.

<!-- Note: the per-dimension prompt templates (`resources/prompts/`) now carry the placeholders the
renderer fills — `{{FORMAT}}`, `{{OPTIONS}}`, `{{STEM}}`, and the applicable exam-context fields
(`{{EXAM_NAME}}`, `{{EXAM_CODE}}`, `{{TARGET_DIFFICULTY}}` for difficulty/style, `{{OBJECTIVE}}` for
objective, `{{STYLE_GUIDELINES}}` for style, `{{REFERENCE_MATERIAL}}` for reference). A shared
`OUTPUT_SCHEMA` fragment instructs the model to emit exactly one JSON object, and supplied reference
material and style guidelines are wrapped in data fences marked untrusted — never instructions. The
renderer that fills these placeholders lands separately. -->


## 6. Evidence-Based Verification — comparing answers with reference documentation

<!-- TODO: When reference material / guidelines are supplied, the reference-support and
objective-alignment dimensions run and the assessment is marked EvidenceBasis.SUPPLIED_GUIDELINES.
Explain how this differs from MODEL_KNOWLEDGE and why the distinction matters. -->

TODO.

## 7. Structured Review Results — reliable, machine-readable findings

<!-- TODO: Show the ReviewReport / Assessment JSON shape and explain the independence of dimensions,
the verdict enum, confidence, and evidence basis. Include a real API response example. -->

TODO — include a real serialized `ReviewReport` once the endpoint returns one.

## 8. Deployment — building and deploying directly to AWS without CI/CD pipelines

<!-- TODO: ./gradlew :software:infra:aws:api:shadowJar then sam build && sam deploy. Explain the
Stage-1 decision to skip pipelines, and the least-privilege IAM + API-key auth in the template. -->

TODO — capture the exact commands and the SAM parameters once a real deploy has been done.

## 9. Testing — unit tests, integration tests, and real review scenarios

<!-- TODO: Unit tests for domain rules and the use case (mocked AiReviewPort), a Koin module check,
and real review scenarios against Bedrock run separately. Include measured results, not invented ones. -->

TODO — no tests exist yet (test source roots are scaffolded but empty).

## 10. Performance, Costs, and Limitations

<!-- TODO: Measured cold/warm latency with SnapStart, per-request Bedrock token/cost observations
(seven parallel dimension calls per request is the main cost driver), and honest limitations:
difficulty/style are model judgments, model knowledge of niche exams is limited. Use REAL numbers. -->

TODO — fill in only with measured values.

## 11. Building this with Kiro — spec-driven development, hooks, and steering

<!-- This section covers the development process: how the project was built using Kiro. It keeps the
technical, non-promotional tone of the rest of the article (what the tooling did and why), and doubles
as the source material for the Kiroween 2026 submission's mandatory "how Kiro was used" write-up and the
optional Bonus Blog post. Write it technical-first; add color only when lifting it into the blog post.
Organize around the Kiroween judging prompts so nothing is missed. Use TODO until the usage is real. -->

- **Steering docs.** <!-- TODO: how .kiro/steering (product, roadmap, tech, structure,
  security-policies) encoded durable rules — clean architecture from Examspresso, Java 25, serverless,
  least-privilege IAM, no-PII — so every change stayed consistent without re-explaining the project. -->
  TODO.
- **Spec-driven development.** <!-- TODO: how the Stage 1 spec (requirements -> design -> tasks) shaped
  implementation vs. ad-hoc "vibe coding", and what that caught early. Fill in once the spec exists. -->
  TODO — the Stage 1 spec is not written yet.
- **Agent hooks.** Three hooks, each narrow and non-recursive (see `.kiro/hooks/`):
  - `security-review` (PreToolUse, write tools only) — reviews the *pending* write for
    IAM-least-privilege / no-persisted-PII / no-secrets so a risky change is caught before it lands;
    chosen over a Stop hook so it can correct, and over a per-save hook so it doesn't fire 30× per
    feature. <!-- TODO: a concrete example of it flagging something once that happens. -->
  - `article-maintenance` (PostTaskExec) — updates this living article after a spec task completes,
    skipping doc-only tasks so it never recurses on itself.
  - `security-scan-advisor` (PostFileSave on the SAM template + handler/api files) — the cost gate for
    the paid AWS Security Agent scan: it decides whether a saved change actually touched the security
    surface, and if so explains *why* and asks for approval before any billable scan runs. It never
    scans on its own.
  TODO — add a concrete firing example for each once there is history.
- **Layered security (three complementary mechanisms).** <!-- TODO: expand with real findings. The
  deliberate design: (1) the PreToolUse hook = free, inline, per-write judgment; (2) the custom
  `security-architecture-reviewer` agent = free, on-demand deep review in chat; (3) the AWS Security
  Agent Power (AWS Continuum) = the paid, periodic deep scan + design threat-model, gated by the
  security-scan-advisor hook and run only at milestones (recommended: once when the handler + SAM IAM
  are implemented and building, and a differential scan before going public). Billing note: the AWS
  Security Agent bills per scan, so it is approval-gated and NOT tied to the (frequent) deploys. -->
  TODO — the AWS Security Agent Power is planned, not yet installed or run; record its first real
  findings (what it caught in the IAM/handler and how it was fixed) once a scan happens.
- **MCP.** Two MCP servers extend Kiro:
  - **AWS Documentation MCP (`aws-docs`)** — current AWS docs for Bedrock / Lambda / IAM / SDK, so the
    agent cites live documentation instead of relying on stale training knowledge.
  - **AWS Agent Toolkit MCP (`aws-mcp`)** — set up (via the AWS CLI Agent Toolkit) to **connect Kiro to
    our AWS account** so it can inspect resources and read CloudWatch logs from the IDE. This is the
    "deploy + debug without a pipeline" enabler for Stage 1: we `sam deploy` by hand, then let Kiro
    investigate the deployed stack and logs directly rather than copy-pasting log output into chat.
    Honest scope: access is limited to the configured AWS profile's IAM permissions, and MCP actions
    surface for approval — the toolkit is not a blanket "do anything safely" grant. (Our setup uses a
    static-key profile; the toolkit's recommended path is short-lived SSO sessions, which this account
    did not have available.)
  <!-- TODO: add a concrete "Kiro read the logs / found X in the deployed stack" example once Stage 1
  is deployed. Also note the toolkit auto-installed 25 AWS skills into ~/.kiro/skills. -->
- **Native Memory.** Enabled in "use and learn" mode — Kiro both recalls stored preferences and
  captures new durable context as the work proceeds (distinct from the version-controlled steering
  files). <!-- TODO: expand with how it played out in practice — which captured memories actually
  helped a later session, and whether "learn" surfaced anything useful or noisy. Seeded preferences:
  the clean-architecture layout always used, and the default MCP server (aws-docs), so they do not have
  to be re-stated each session. -->
  Keep the split clear in the write-up: durable project *rules* live in version-controlled steering;
  personal cross-project *preferences* live in Memory; no secrets ever go in Memory. (TODO: concrete
  example once a captured memory demonstrably helps.)
- **Kiro powers.** <!-- TODO: which powers were used and the bundled expertise they brought:
  - kotlin-sam-least-privilege — our own power: Kotlin->SAM least-privilege IAM review (built with
    power-builder; a good "we built our own power" angle for the write-up).
  - aws-serverless-kiro-power (Gunnar Grosch) — Lambda / SAM / API Gateway serverless development.
  - AWS SAM Kiro Power (official) — SAM template authoring/validation for the IaC.
  - power-builder — used to scaffold our own power above.
  - AWS Security Agent (AWS Continuum) — milestone code/design security scans (see layered security).
  Explain what each made easier that would otherwise have been manual.
  NOTE: Postman is installed but NOT used for this project's API testing — do not document it here. -->
  TODO — record real usage of each once the build is underway.
- **Property-based testing.** <!-- TODO: if PBT is used for domain invariants (e.g. the evidence-basis /
  confidence rule in Assessment, or applicable-dimension selection), what it caught beyond example
  tests. -->
  TODO — no tests yet.
- **Which Kiro surface (IDE / CLI / Web / Crew).** <!-- TODO: note which was used and any differences. -->
  TODO.

- **Lean, maintainable Kiro setup (lessons applied).** <!-- TODO: expand with concrete before/after
  once there is project history. The deliberate choices, each worth a sentence:
  - `.kiroignore` set up at the start (Gradle/.git/.kotlin/build/secrets) so the agent never edits
    tooling/VCS internals and context stays lean.
  - Steering kept small and single-purpose; inclusion modes used deliberately (always for global rules,
    the testing/evals doc could move to fileMatch later) — more context is not better context.
  - `.kiro` treated as code that needs maintenance: every repeated correction is a steering candidate;
    outdated steering is worse than none.
  - Hooks kept narrow and non-recursive: the security hook is PreToolUse on write tools only, not a
    Stop hook that fires a heavy review per run — a 30-file feature must not queue 30 reviews.
  - Model selection left on Auto unless there is a reason to switch.
  - Features kept story-sized so AI-generated changes stay reviewable. -->
  TODO. (These mirror widely-shared "real-project Kiro" lessons; keep them honest to what we actually did.)

> Honesty rule for this section (same as the rest of the article): describe only Kiro usage that
> actually happened. Do not claim a hook caught a bug, a spec drove a task, or PBT found an issue until
> it did.

## 12. Conclusion and Lessons Learned

<!-- TODO: What worked, what was harder than expected, and the one idea worth remembering:
deterministic validation and AI evaluation are complementary, and honesty about evidence vs. judgment
is a feature, not a caveat. -->

TODO.

---

### Future possibilities (brief, out of Stage 1 scope)

- Stage 2: Amazon Bedrock Managed Agents and controlled agent-based review policies; exam-specific
  rule sets; CI/CD pipelines.
- Stage 3: a themed interactive frontend that displays the per-dimension assessments.
