---
name: kotlin-conventions
description: ExamSpector's Kotlin coding conventions (clean architecture, idioms, error handling, logging, DI, serialization, visibility). Activate when writing or reviewing Kotlin code in this repo.
---

# Kotlin Conventions (ExamSpector)

Apply when writing or reviewing Kotlin here. Based on the MockNest Serverless / Examspresso house style
(`../mocknest-serverless-recovered` tech steering) and this repo's `.kiro/steering/tech.md` and
`structure.md`. For testing specifics see the `evals-and-judge-calibration` skill and
`testing-and-evals.md`.

## Clean architecture (non-negotiable)
- Three layers, dependencies inward only: `domain` ← `application` ← `infra:aws:*`.
- Domain is pure: Kotlin stdlib + `kotlinx-serialization-json` only. No AWS SDK, Bedrock, AgentCore,
  Lambda, and no agent framework (no Koog, no custom agent loop) anywhere in domain or application.
- Ports (interfaces) in `application`; adapters (Bedrock, Lambda) in `infra`. Use the Kotlin AWS SDK,
  only inside `software/infra/aws/`.
- Base package `nl.vintik.examspector`; package by feature within each module; `internal` for
  implementation details.

## Imports
- Always use proper imports — never fully-qualified class names in code or tests.
  Good: `assertFailsWith<ReviewException> { ... }`. Bad: `kotlin.test.assertFailsWith<nl.vintik...>`.

## Idioms
- `data class` for models; `sealed class`/`sealed interface` for variants.
- Prefer `runCatching { }` over try/catch/finally; `.use { }` for closeables. Avoid `!!`.
- Lean on null safety and smart casts.
- Prefer the stdlib precondition functions over manually throwing (see "Preconditions" below).
- Prefer latest language features, e.g. `enum.entries` over `enum.values()`.
- Escaping `$`: use multi-dollar interpolation — `$$"${file}"`, not `"\${file}"`.
- Koin named qualifiers: `named("name")` in modules, `get(named("name"))` to resolve.

## Preconditions: `require` / `check` / `error` (not manual throws, not for user input)

Use the stdlib precondition functions to assert **internal invariants and detect bugs** — never to
validate user input. Do not hand-throw `IllegalArgumentException` / `IllegalStateException`.

| Function | Throws | Use for |
|----------|--------|---------|
| `require(cond)` / `requireNotNull(x)` | `IllegalArgumentException` | a bug in the **arguments** passed to this function |
| `check(cond)` / `checkNotNull(x)` | `IllegalStateException` | a bug in the **object/state** at this point |
| `error(msg)` | `IllegalStateException` | an unreachable branch / impossible state |

```kotlin
// argument invariant (programmer error if violated) — returns the smart-cast non-null value
fun loadTemplate(path: String): String {
    val stream = checkNotNull(javaClass.getResourceAsStream(path)) { "Prompt template missing: $path" }
    return stream.use { it.bufferedReader().readText() }
}

// state invariant
check(dimensions.isNotEmpty()) { "ReviewQuestionUseCase resolved zero dimensions — bug in ApplicableDimensions" }

// impossible branch
val label = when (verdict) {
    Verdict.PASS -> "pass"
    Verdict.FAIL -> "fail"
    else -> error("unhandled verdict $verdict")   // never reached if the when is exhaustive
}
```

**User input is different.** A malformed `QuestionUnderReview` from an API caller is NOT a bug — do not
`require` on it. Validate explicitly and return a structured error (e.g. a 400 with `{"error": "..."}`),
never an uncaught `IllegalArgumentException`.

```kotlin
// Wrong: user input through a precondition -> 500 + stack trace
require(request.question.options.isNotEmpty())           // don't

// Right: explicit validation -> structured 400
if (request.question.options.isEmpty()) {
    return respond(400, ErrorResponse("A question must have at least one option."))
}
```

Also never use `require`/`check` for test assertions — use the test framework's assertions.

## Constructor visibility (minimum necessary)
- Stored & used internally → `private val`.
- Only forwarded to a superclass, or only needed during init → plain parameter (no `val`/`var`).
- `protected val` only when subclasses need it. `public val` only when it is genuinely part of the
  class API (e.g. a `data class` result). Never add explicit `public` without an API reason.
- Constructor injection (Koin or direct) defaults to `private val`.

```kotlin
// stored privately
class ReviewQuestionUseCase(private val aiReview: AiReviewPort)
// forwarded, not stored
class ReviewHandler(private val useCase: ReviewQuestionUseCase, mapper: RequestMapper) : BaseHandler(mapper)
// public only when it is real API/state
data class ReviewReport(val assessments: List<Assessment>)
```

## Error handling (`runCatching`, not try/catch/finally)
- **Never swallow exceptions silently** — always log at ≥ WARN before handling.
- Always pass the exception object to the logger (full stack trace), never just `exception.message`.
- **Cancellation-safety (critical — our ports are `suspend`).** `runCatching` catches `Throwable`, so
  it also swallows `CancellationException` (breaks coroutine cancellation / structured concurrency) and
  `Error` (e.g. `OutOfMemoryError`, which should never be turned into a fallback). The Kotlin stdlib has
  no cancellation-safe variant, so use this project extension instead of bare `runCatching` around any
  suspend/IO call, and rethrow non-`Exception` throwables and cancellation:

  ```kotlin
  // in a small util (e.g. domain or a shared util module), used everywhere instead of runCatching:
  inline fun <T, R> T.runCatchingCancellable(block: T.() -> R): Result<R> =
      runCatching(block).onFailure { t ->
          if (t is CancellationException || t !is Exception) throw t   // rethrow cancellation + Errors
      }
  ```

  Rationale: only genuine `Exception`s become a `Result.failure` to log/fall back on; cancellation and
  `Error`/other `Throwable`s propagate so the coroutine cancels and fatal errors are not masked.
- **Scope-function style** for a single call that may fail (often an expected/recoverable failure):

  ```kotlin
  bedrockClient.runCatchingCancellable { converse(request) }
      .onFailure { e -> logger.warn(e) { "Converse failed for dimension=$dimension" } }
      .getOrNull()
  ```

- **Traditional style** for a block of multiple operations or more complex control flow:

  ```kotlin
  runCatchingCancellable {
      val response = bedrockClient.converse(request)
      parseAssessment(response)          // may also throw
  }.onFailure { e ->
      logger.error(e) { "Review failed for dimension=$dimension" }
  }.getOrElse { fallbackAssessment(dimension) }   // fail safe for real Exceptions; cancellation rethrown
  ```

- Choose by context: scope-function style for a single method call, traditional `runCatching { ... }`
  when several operations share one failure path.
- Convert the caught failure into a domain outcome (e.g. an `INSUFFICIENT_BASIS` assessment) or rethrow
  deliberately — do not let it escape unlogged.
- `simple.runCatching { input.toInt() }.getOrThrow()` is fine for a one-liner, but still log on failure
  if the failure is meaningful.

## Logging (security-critical here)
- `private val logger = KotlinLogging.logger {}` as a private top-level member of the file.
- Structured: `logger.info { "reviewed dimension=$dimension verdict=$verdict" }`;
  `logger.error(e) { "review failed: dimension=$dimension" }`.
- Levels: ERROR = operation-blocking; WARN = recoverable/fallback/expected failure; INFO = normal flow /
  state change; DEBUG = detail, expected retry exceptions.
- NEVER log question stems, options, exam context, reference material, or raw model prompts/responses.
  Only ids, dimension names, verdicts, and metrics are safe (see `security-policies.md`).

## Serialization
- Prefer `kotlinx.serialization`: `@Serializable` data classes, `Json.encodeToString` /
  `decodeFromString`, for production and tests. Fall back to Jackson only when a library forces it, and
  then reuse a shared mapper (`jacksonObjectMapper()`, never `ObjectMapper()`) rather than new instances.

## DI (Koin)
- One module per Gradle module; constructor injection; `single {}` / `factory {}`.
- `KoinBootstrap` for SnapStart-safe, idempotent startup.
- Server owns all AI parameters (model id, token limits, kill switches) — never the caller.

## Testing (summary — see evals skill + testing-and-evals.md)
- JUnit 5/6, MockK (`relaxed = true` at property level; `clearMocks(...)` in teardown, not
  `clearAllMocks()`), given-when-then backticked names.
- Suspend tests directly for suspend code; `runTest` for time control; avoid `runBlocking`.
- `coEvery`/`coVerify` for suspend; prefer specific matchers over `any()`; `assertEquals` over
  `assertTrue(a == b)`; null-check before asserting on a nullable.
- Never call Bedrock in unit tests — mock the port. Evals are separate, gated, and ask-before-run.
