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
- **AI Provider:** Amazon Bedrock
- **AI (Stage 1):** structured review prompts over Bedrock (JSON-schema-constrained output)
- **AI (Stage 2+):** Koog strategy graphs for agent-based evaluation policies, on top of the Stage-1
  prompts (same pattern as MockNest / Examspresso)
- **AI eval framework:** Dokimos (`dev.dokimos:*`), **test source set only** — outcome evals + the
  LLM-as-a-judge for semantic checks and judge calibration, via the `dokimos-koog` integration. Never
  on the production request path. See `testing-and-evals.md`.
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
- **Zero infrastructure dependencies** — no AWS SDK, Bedrock, Koog, Lambda, or API Gateway
- Encodes the honesty invariants from `product.md` (e.g. an assessment with
  `EvidenceBasis = INSUFFICIENT_BASIS` cannot carry high confidence)

### Application layer
- Use cases (e.g. `ReviewQuestionUseCase`) and **ports** (interfaces) for external concerns:
  an AI review port, and later a rule-policy port and reference-material port
- Orchestrates the per-dimension review without knowing about Bedrock or Lambda
- May depend on Koog for agent orchestration (Stage 2+)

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
- For Koog: the official docs at https://jetbrains-koog.mintlify.app/ or the repo at the pinned version
- For any other library: look up the official docs / the GitHub repo at the version in `build.gradle.kts`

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
- Priming/warm-up hook so the SnapStart snapshot captures a fully-initialised context
- JVM option `JAVA_TOOL_OPTIONS: "-XX:+TieredCompilation -XX:TieredStopAtLevel=1"`
- Least-privilege IAM per function; Bedrock permissions scoped to specific models and region
- Handler pattern: `RequestHandler<APIGatewayProxyRequestEvent, APIGatewayProxyResponseEvent>`
- Koin DI via `KoinBootstrap`
- Consistent error JSON `{"error": "Human-readable message"}` — never leak internal detail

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
