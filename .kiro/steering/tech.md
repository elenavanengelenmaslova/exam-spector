---
inclusion: always
---

# QuestionDoctor — Technology Stack & Conventions

Follows the engineering style of [MockNest Serverless](../../../mocknest-serverless-recovered) and
[Examspresso](../../../examspresso). When those projects and this document agree, that agreement is
the convention; when this document is silent, defer to the MockNest conventions.

## Stack

- **Language:** Kotlin/JVM (latest stable, targeting JVM 25)
- **Build:** Gradle multi-module with Kotlin DSL
- **DI:** Koin (constructor injection; `KoinBootstrap` for SnapStart-safe startup)
- **AI Provider:** Amazon Bedrock (see "Bedrock Model Selection" below — no Marketplace models)
- **AI (Stage 1):** structured review prompts over Bedrock (JSON-schema-constrained output)
- **Agent orchestration:** **Amazon Bedrock AgentCore Managed Harness** — the config-based managed
  agent loop. **Never implement a custom agent loop.** Koog, a Strands loop of our own, LangGraph and
  any other agent framework are out of scope: the harness owns reasoning, model invocation, sessions
  and tool selection; Kotlin owns the domain, the tools, the validation and the final verdict.
- **Agent tool surface:** Kotlin tool Lambdas exposed as **AgentCore Gateway** targets (MCP).
- **Agent authorization:** **Policy in AgentCore** — plain Cedar policies on a policy engine
  attached to the Gateway, default-deny and forbid-wins. No Dogwood temporal policies (dropped in
  Feature 2: suggest-only, no protected actions; the Kotlin `RepairBudget` is the only retry control).
- **AI eval framework:** **AgentCore Evaluations** — built-in evaluators, custom LLM-as-a-judge
  evaluators, and custom **code-based evaluators implemented as Kotlin Lambdas**. A thin Kotlin/JUnit
  layer only submits scenarios, asserts deterministic outcomes and builds reports. Never on the
  production request path. See `testing-and-evals.md`.
- **Response streaming:** progressive SSE from the managed JVM runtime via the `streaming-sse` /
  `streaming-core` libraries from `aws-lambda-streaming-jvm-runtime` (the `-javaagent` technique that
  patches the runtime interface client, keeping AWS's invocation loop and CRaC hooks intact). Never
  reintroduce response padding — it was measured as strictly worse and deleted upstream.
- **Cloud:** AWS (Lambda, API Gateway, Bedrock, CloudWatch; S3/DynamoDB only if a later stage needs
  persistence — Stage 1 is stateless)
- **Lambda architecture:** ARM64 (Graviton) — `Architectures: [arm64]`
- **Lambda cold start:** SnapStart with L1 optimization (`ApplyOn: PublishedVersions`,
  `OptimizationMode: L1`)
- **Frontend (Stage 3, if a UI is built):** not fixed. The backend is Kotlin/JVM, but the frontend is
  a free choice — pick whatever best serves the design (e.g. a themed "Kiroween" result view).
  React + TypeScript + Vite is the suggested default *if you want consistency with Examspresso*, but
  it is not a requirement. The only hard rule: the frontend is **not Kotlin**, and it must respect the
  security policies (no secrets in the bundle, the backend owns all AI parameters).
- **IaC:** **AWS SAM only** — not CDK, not Terraform. All infrastructure lives in
  `deployment/aws/sam/template.yaml` and is deployed with the SAM CLI.
- **CI/CD:** none in Stage 1 (manual `sam deploy`); GitHub Actions with OIDC from Stage 2
- **Coverage:** Kover + Codecov
- **Default region:** eu-west-1

## Architecture: Clean Architecture

Three layers with strict inward-only dependencies, following
["Keeping Business Logic Portable in Serverless Functions with Clean Architecture"](https://medium.com/nntech/keeping-business-logic-portable-in-serverless-functions-with-clean-architecture-bd1976276562)
as applied in MockNest.

### Domain layer
- Pure review model and rules: `QuestionUnderReview`, `ExamContext`, `ReviewReport`, `Assessment`,
  `ReviewDimension`, `Verdict`, `EvidenceBasis`, `DifficultyLevel`, `DepthOfKnowledge`, `Suggestion`
- **Zero infrastructure dependencies** — no AWS SDK, Bedrock, AgentCore, Lambda, or API Gateway
- Encodes the honesty invariants from `product.md` (e.g. an assessment with
  `EvidenceBasis = INSUFFICIENT_BASIS` cannot carry high confidence)

### Application layer
- Use cases (e.g. `ReviewQuestionUseCase`) and **ports** (interfaces) for external concerns:
  an AI review port, and later a rule-policy port and reference-material port
- Orchestrates the per-dimension review without knowing about Bedrock or Lambda
- Owns the **deterministic agent decision core**: the routing, gating and verdict decisions the
  application must own rather than delegate to a prompt (repair decision, retry budget, revalidation
  gate, approval gate, evidence ledger, review scope, final verdict). Pure Kotlin, no AWS, no model —
  this is what makes a manipulated agent unable to change an outcome, and what the local path tests
  cover.

### Infrastructure layer (`infra:aws:*`)
- Concrete implementations: API Gateway Lambda handler(s), Bedrock adapter, prompt loading
- Only layer allowed to depend on cloud SDKs or platform libraries

### Dependency direction

```
domain ← application ← infra:aws:core ← infra:aws:api
                                       ← infra:aws:review
```

Infrastructure depends on application, application depends on domain, never the reverse.

## Kotlin Style (MockNest conventions)

- `data class` for domain models; `sealed class`/`sealed interface` for variants (e.g. `Verdict`)
- `kotlinx.serialization` for JSON (fall back to Jackson only for libraries that require it)
- `kotlin-logging` (`private val logger = KotlinLogging.logger {}` as a top-level private member)
- Coroutines for async; `suspend` functions on ports that call Bedrock
- `Result` / sealed types for domain error handling; avoid `!!`
- Prefer `require`/`requireNotNull` for bug detection, `check`/`checkNotNull`/`error` for state;
  not for user-input validation (validate input explicitly and return structured errors)
- `runCatching { }` over try/catch/finally; `.use { }` for closeables
- Constructor dependencies default to `private val`; use plain params when only forwarded; public
  `val` only when it is genuinely part of the class API
- Proper imports, never fully-qualified class names in code
- `internal` visibility for implementation details; package by feature within each module

## AWS SDK & Dependency API Discovery (IMPORTANT)

- Use the **Kotlin** AWS SDK (not the Java SDK); keep all AWS SDK usage inside `software/infra/aws/`
- **Never** read `.jar`, `.class`, decompiled bytecode, or the Gradle cache to discover APIs
- For AWS APIs: use the `aws-docs` MCP server
- For AgentCore (Harness, Gateway, Policy, Evaluations, Observability): the `aws-docs` MCP server or
  the AgentCore developer guide. These services change often — **read the current docs, never answer
  from memory**, and never assume Bedrock Agents (classic), AgentCore Runtime and the AgentCore
  Managed Harness are interchangeable
- For any other library: look up the official docs / the GitHub repo at the version in `build.gradle.kts`

## Bedrock Model Selection (mandatory)

- **No AWS Marketplace models.** Never select a Bedrock model that is transacted through AWS
  Marketplace (for example Anthropic Claude). Do not add `aws-marketplace:*` permissions.
- **Approved models:** Amazon Nova Pro (`eu.amazon.nova-pro-v1:0` inference profile) and OpenAI
  gpt-oss (`openai.gpt-oss-120b-1:0`, on-demand). Other Nova tiers or gpt-oss sizes are allowed only
  after the same availability check.
- **Check availability before suggesting a model.** Before proposing any model id in a spec, template
  or prompt, confirm in eu-west-1 that the account can use it, with read-only calls:
  `aws bedrock get-foundation-model-availability --region eu-west-1 --model-id <id>` must show
  `authorizationStatus: AUTHORIZED` and `entitlementAvailability`/`regionAvailability: AVAILABLE`;
  for an inference profile, `aws bedrock list-inference-profiles --region eu-west-1` must list it
  `ACTIVE`. Never suggest a model from memory.
- **Agent and judge differ.** The eval judge uses a different model family from the agent (e.g. Nova
  Pro agent, gpt-oss judge). For model comparison the judge sits outside the compared set.
- Availability is not capability: tool-calling reliability inside the Managed Harness is measured in
  evals, never assumed.

## Bedrock Review Prompts

- Store prompts as `.txt` files in `src/main/resources/prompts/` — never hardcoded in Kotlin
- Use `{{PLACEHOLDER}}` substitution; separate the system prompt from per-dimension task prompts
- Organise by dimension: `prompts/factual/`, `prompts/clarity/`, `prompts/difficulty/`,
  `prompts/style/`, etc.; extract shared instructions (output schema, honesty rules, evidence-basis
  labelling) into reusable fragments so they cannot drift apart
- Each prompt sets an explicit JSON output schema and includes the honesty rules from `product.md`
  (label model judgments, prefer supplied guidelines, report uncertainty, never claim official
  conformance without evidence, do not invent rules, fail safe)
- Validate AI output against the schema before accepting; on failure, retry with error feedback
  (bounded self-correction); after max retries return a structured error, never serve invalid content
- Never call Bedrock in unit tests — mock the AI port

## Lambda Conventions

- ARM64 (Graviton), SnapStart L1, Java 25 runtime
- JVM option `JAVA_TOOL_OPTIONS: "-XX:+TieredCompilation -XX:TieredStopAtLevel=1"`
- Least-privilege IAM per function; Bedrock permissions scoped to specific models and region
- Non-streaming handler pattern: `RequestHandler<APIGatewayProxyRequestEvent, APIGatewayProxyResponseEvent>`
- Koin DI via `KoinBootstrap`
- Consistent error JSON `{"error": "Human-readable message"}` — never leak internal detail

### SnapStart priming (mandatory)

- Heavy initialisation (Koin graph, use-case resolution, clients, serializer warm-up) runs at
  **construction time** so the published-version snapshot captures it.
- A CRaC `Resource` is registered for the same reason. **Registration needs a real construction
  site**: a `Resource` that registers itself inside its own constructor is completely inert if
  nothing constructs it — no error, no failing test, and coverage gates never notice. Register
  explicitly in the handler's `init` block, or use an eager `private companion object val`.
- The priming **behaviour** test and the priming **wiring** test are different tests. A test that
  constructs the resource itself can never catch a missing construction site, because it supplies
  one. Assert the wiring separately — reflectively, off the handler class the SAM template names.
- Priming must capture **no per-request state**: no credentials, clocks, random seeds or caller
  content may enter the snapshot.
- Verify in a deployed function by looking for the hook's own log line during the snapshot phase of a
  version publish. Absence of that line means the hook is not wired.

### Response streaming (SSE) — deferred, but these rules apply when it lands

Streaming is **not** in the initial scope: endpoints ship as buffered JSON. These are the standing
conventions for when the `99-deferred-response-streaming-sse` spec is picked up — they exist because each one was
learned the hard way upstream.

- Use the `streaming-sse` + `streaming-core` libraries from `aws-lambda-streaming-jvm-runtime`. The
  managed JVM runtime buffers a handler return, so progressive streaming requires the `-javaagent`
  technique that suppresses the runtime client's duplicate response post; that keeps AWS's invocation
  loop — and therefore CRaC/SnapStart coordination — intact.
- Packaging consequence: a streaming function's deployment package **must be a `.zip` carrying
  `lib/<jar>`**, because `-javaagent` needs a real jar file on disk. A bare-jar `CodeUri` is extracted
  loose and leaves nothing to point at. One Gradle `Zip` task per streaming function.
- `JAVA_TOOL_OPTIONS` carries the `-javaagent:/var/task/lib/<jar>` flag alongside the tiered-compilation
  flags. No Lambda layer, no `provided.*` runtime, no `AWS_LAMBDA_EXEC_WRAPPER`.
- **Fail safe:** if the patch did not apply, refuse to stream and fall back to the buffered path
  rather than risking a `Runtime.ExitError`. Expose whether it applied.
- **Validate before opening the stream.** The HTTP status is committed the moment metadata reaches the
  wire, so keep pre-commit error paths (400/413/500) on the buffered response.
- **Never reintroduce response padding.** It was measured at ~1,280× more bytes on the wire for a
  first-byte time ~44× later, and the padding classes were deleted upstream.
- The streaming transport itself cannot be primed — there is no invocation id during the snapshot
  phase. Prime the SSE encoder and the metadata serializer instead.

## Gradle Conventions

- Root `build.gradle.kts`: plugin versions (`apply false`), `allprojects` group/version/repositories,
  `subprojects` shared Kotlin/test config and dependency constraints, Kover aggregation
- Module build files declare only their own dependencies; `api()` vs `implementation()` deliberately
- Pin all versions in root `constraints {}`; use BOMs where available; document CVE fixes in `because()`
- `resolutionStrategy.eachDependency` for security overrides of vulnerable transitives
- Exclude unnecessary transitive deps in Lambda modules to keep package size down

## Deployment (Stage 1, manual — no pipeline)

Deploy from a developer machine with the root `deploy.sh` wrapper (mirrors the Examspresso script,
adapted to QuestionDoctor's single review Lambda):

```bash
./deploy.sh              # clean build -> shadowJar -> sam build -> sam deploy (confirms changeset)
./deploy.sh --skip-build # reuse the existing fat JAR
./deploy.sh --yes        # deploy without the interactive changeset confirmation
./deploy.sh --guided     # sam deploy --guided (first-time setup / reconfigure)
```

- The script builds `:software:infra:aws:api:shadowJar` (produces `questiondoctor-api.jar`, the
  `CodeUri` in `template.yaml`), runs `sam build` + `sam deploy` from `deployment/aws/sam/`, then
  prints the stack outputs (API base URL + review endpoint).
- `samconfig.toml` uses the `default` config-env with `confirm_changeset = true`, so a plain
  `./deploy.sh` shows the changeset and waits; `--yes` opts out.
- Credentials/region come from the developer's shell (default region `eu-west-1`); the script does
  not modify AWS config. Run `./deploy.sh --guided` for the first-ever deploy.
- The review endpoint is `ApiKeyRequired: true`; fetch the key with
  `aws apigateway get-api-keys --include-values`.

## SAM Validation (mandatory)

After any change to `deployment/aws/sam/template.yaml`, run `sam validate --lint` from
`deployment/aws/sam/` and confirm exit code 0 before marking the work complete. Pre-existing
SnapStart `W2530` warnings are acceptable; errors must be fixed.
</text>
