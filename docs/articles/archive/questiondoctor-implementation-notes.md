# Implementation Notes — QuestionDoctor Stage 1

A working scratchpad feeding the living article
(`questiondoctor-building-serverless-ai-exam-question-reviewer.md`). Capture raw material here first; promote
verified, polished details into the article at milestone boundaries. Keep entries dated and factual.
Never invent performance or cost numbers — record only measured values. Never store secrets here.

## Interesting problems encountered

- _(none yet)_

## Technical decisions and rationale

- **2026-11-13 — Direct Bedrock invocation, not AgentCore (Stage 1).** Keep the review engine
  independent of its runtime so Stage 2 can introduce Bedrock Managed Agents without rewriting the
  core. Simpler, cheaper, fewer moving parts for a hackathon submission.
- **2026-11-13 — Seven independent review dimensions.** Five always run (factual, clarity,
  answer/distractor quality, difficulty, exam style); objective-alignment and reference-support run
  only when the exam context supplies the relevant material. Dimensions are independent — no verdict
  drives another.
- **2026-11-13 — Evidence basis on every assessment.** `SUPPLIED_GUIDELINES` vs `MODEL_KNOWLEDGE` vs
  `INSUFFICIENT_BASIS`, with an invariant that an `INSUFFICIENT_BASIS` assessment cannot be
  high-confidence. This is the honesty story the article should foreground.
- **2026-11-13 — No CI/CD in Stage 1.** Manual `sam build && sam deploy`. Pipelines are Stage 2.
- **Structural validation lives in the domain as a pure `object`.** `QuestionStructure.validate`
  encodes the review-engine invariants over the domain model with no AWS/Bedrock dependency, returning
  a sealed `StructuralValidation` (`Valid` / `Invalid`). It collects **all** violations via `buildList`
  rather than failing on the first, and every comparison is on trimmed values. This is the
  "structure checked with code, meaning checked with the model" split made concrete, and it keeps the
  cheap check ahead of any paid model call.
- **AWS SDK for Kotlin `bedrockruntime` pinned at `1.6.92`.** Pinned in the root `build.gradle.kts`
  `constraints {}` (with a `because()` note); the review module declares the dependency without a
  version. Version resolved from the official Maven Central coordinates (current stable release at
  pin time), never from the Gradle cache per the steering discovery rule. The review test source set
  now declares `net.jqwik:jqwik` and `io.mockk:mockk` (versions from root constraints) so the Stage-1
  review property/unit tests resolve; `testRuntimeClasspath` confirmed `bedrockruntime -> 1.6.92`,
  `jqwik -> 1.9.2`, `mockk -> 1.14.9`.

- **Koin wiring finalized — `reviewModule` constructs the real `BedrockReviewAdapter` (section 3
  wiring / section 8 Lambda composition).** The module now binds `AiReviewPort → BedrockReviewAdapter`
  from its already-tested collaborators: `ReviewTuning.fromEnvironment()` (the single source of the
  inference settings and size caps), `PromptBuilderService(maxReferenceEntries)`,
  `OutputSchemaValidator(maxOutputChars)`, and the server-owned `modelId` + `AI_REVIEW_ENABLED` kill
  switch from `Environment`. Every AI parameter is server-owned and read from config, never from the
  request payload — the composition root is where that guarantee becomes visible in one place.
  The `BedrockRuntimeClient` is a single, lifecycle-managed definition: built eagerly
  (`createdAtStart = true`) so the SnapStart snapshot captures a fully-initialised client instead of
  paying construction on the first request, and closed on context stop so its connection pool is
  released. One wiring snag worth noting for the article: the Koin `onClose` release callback would
  not resolve as a bare infix on the classic-DSL `single { }` (type inference picked the wrong
  `onClose` overload); moving it inside `withOptions { onClose { it?.close() } }` with an explicit
  `single<BedrockRuntimeClient>(...)` type resolved it cleanly. Finalizing this binding also compiled
  the `api` module fresh, confirming the composition root ties the handler to the real engine.

## Potential article examples (verify before publishing)

- The `AiReviewPort` interface + `ReviewQuestionUseCase` parallel fan-out (clean-architecture section).
- The `Assessment.init` invariant enforcing evidence-basis/confidence consistency (structured-results
  section).
- The scoped `bedrock:InvokeModel` IAM statement in the SAM template (deployment/security section).

## Measured performance and cost observations

- _(none yet — do not fill in until measured against real AWS)_

## Useful AWS documentation references

- _(collect links as used — Bedrock Runtime InvokeModel/Converse, Lambda SnapStart for Java, API
  Gateway API keys & usage plans, IAM least-privilege for Bedrock)_

## Kiro Memory

Status: **enabled in "use and learn" mode** (recalls stored preferences and auto-captures new durable
context). Could not be enabled/written from the agent (no memory tool; the store
`~/.kiro/memories/memories.db` is Kiro-managed) — done by the user via the command palette.

Durable, non-secret preferences to keep stored:

- "I always use Clean Architecture: domain / application / infra:aws:* multi-module Kotlin, dependencies
  inward only, ports in application, adapters in infra, base package nl.vintik.<project>."
- "My default MCP server: aws-docs (AWS Documentation MCP) for Bedrock / Lambda / IAM / SDK guidance."

Keep durable project *rules* in version-controlled steering; keep personal cross-project *preferences*
in Memory. Never store secrets in Memory.

## Kiroween category

**Costume Contest** — the submission is framed around a polished, haunting UI (the themed Stage 3
"Kiroween" result view). QuestionDoctor is the app; the themed frontend is the showcase.

## Pending user actions (agent could not do these — guardrails / UI-only)

These are blocked for the agent by permission rules or are UI-only; do them yourself:

1. **Create `.kiroignore`** at the repo root (agent is denied writing it — it governs agent context).
   Contents:
   ```
   .gradle/
   build/
   .kotlin/
   .git/
   .vscode/
   .idea/
   .aws-sam/
   .env
   .env.*
   samconfig.local.toml
   *.class
   *.jar
   *.war
   *.log
   ```
   (Keep `!gradle/wrapper/gradle-wrapper.jar` out of scope — that exclusion belongs in `.gitignore`,
   already handled; `.kiroignore` only shapes what the agent sees.)

2. **Create `.kiro/settings/mcp.json`** (agent is denied writing `.kiro/settings/`). Contents:
   ```json
   {
     "mcpServers": {
       "aws-docs": {
         "command": "uvx",
         "args": ["awslabs.aws-documentation-mcp-server@latest"],
         "env": { "FASTMCP_LOG_LEVEL": "ERROR" },
         "disabled": false,
         "autoApprove": ["read_documentation", "search_documentation"]
       }
     }
   }
   ```
   Note: `aws-docs` needs `uvx` (install `uv`) and does NOT touch your AWS account (docs only).

3. **Install Powers via the Powers panel** (UI-only; no install tool). Four powers total — see the
   "Powers to install" section below for exact steps, sources, cost, and AWS-access notes.

4. **Enable Memory** — DONE (enabled in "use and learn" mode; see the Memory section above).

AWS profile/region confirmed available: profile `default`, region `eu-west-1` (matches steering).

## Powers to install (4 total)

Install all via the Powers panel: `action=configure` (or click the Powers icon in the sidebar) → "Add
Custom Power". There is no agent install tool; this is UI-only. Install only from trusted sources —
there was a Kiro CVE where a malicious repo could repoint the Powers registry, so be on a patched Kiro.

Final chosen set — six powers:

| # | Power | Source | Cost | AWS access | Why |
|---|-------|--------|------|------------|-----|
| 1 | kotlin-sam-least-privilege (our own) | Local dir: `powers/kotlin-sam-least-privilege` (not in any registry) | free | none | Kotlin→SAM least-privilege IAM review |
| 2 | aws-serverless-kiro-power (Gunnar Grosch) | Powers **registry** if present, else GitHub gunnargrosch/aws-serverless-kiro-power | free | none to install | Lambda / SAM / API Gateway serverless dev |
| 3 | AWS SAM Kiro Power (official) | Powers **registry** (search "SAM") | free | none to install | SAM template authoring + `sam` workflows |
| 4 | power-builder | already installed | free | none | building/maintaining our own powers (used to scaffold #1) |
| 5 | AWS Security Agent (AWS Continuum) | Powers **registry** (install from registry, not GitHub) | **BILLS PER SCAN** | yes — scans run against your AWS account | Milestone code + design security scans (NOT the "AWS Security Analyzer", which audits deployed resources — deferred to Stage 2+) |
| 6 | Postman | already installed | free | none | Installed, but NOT used for this project's API testing — do NOT document in the Kiroween write-up |

Prefer the registry over a GitHub URL whenever the power is listed there — it is the Kiro-vetted source
and avoids the untrusted-repo registry-repoint CVE. Only #1 must come from the local directory.
Note: chose **AWS Security Agent** (scans source code + design docs, pre-deploy) over **AWS Security
Analyzer** (audits deployed AWS resources) — the latter is a Stage 2+ posture concern once there is
stateful infra to audit.

Steps for each:
1. Open Powers panel (`action=configure` or the Powers sidebar icon).
2. Click "Add Custom Power".
3. For #1 choose "Local Directory" and paste the absolute path
   `/Users/e.maslova/Kiro/question-doctor/powers/kotlin-sam-least-privilege`.
   For #2–#4 add from the registry/repo source in the table.
4. Confirm it appears under "Installed Powers" as Active.

Also required for the `aws-docs` MCP server (separate from powers): install `uv`/`uvx` so
`uvx awslabs.aws-documentation-mcp-server@latest` can run. VERIFIED `uvx` is currently MISSING on this
machine — install `uv` first: `curl -LsSf https://astral.sh/uv/install.sh | sh`.

### AWS Agent Toolkit — setup DONE (what the agent did vs. what is left for the user)

Status: the Agent Toolkit MCP (`aws-mcp`) is installed and verified working.

Done by the agent (all non-interactive, verified):
1. Installed `uv`/`uvx` (`curl -LsSf https://astral.sh/uv/install.sh | sh`).
2. Installed the official AWS CLI v2.40.3 to `~/.local/bin` (`curl -fsSL
   https://awscli.amazonaws.com/v2/install.sh | bash`). The pre-existing Homebrew CLI (2.34.56) lacked
   the `agent-toolkit` subcommand — that was the whole blocker. `~/.local/bin` is on PATH in `~/.zshrc`
   (already present), so new shells resolve the right CLI.
3. Ran the wizard non-interactively: `aws configure agent-toolkit --yes --region us-east-1 --profile
   default` (exit 0). It installed 25 AWS skills into `~/.kiro/skills` and wrote the `aws-mcp` entry
   into the USER-level `~/.kiro/settings/mcp.json`.
4. Verified: `aws agent-toolkit list-available-skills` returns the catalog, and `uvx
   mcp-proxy-for-aws@latest --help` resolves/runs (75 pkgs installed) — the server launches.

The real `aws-mcp` entry (written by the toolkit, confirming the earlier review comment's format):
`uvx mcp-proxy-for-aws@latest https://aws-mcp.us-east-1.api.aws/mcp --metadata INSTALL_SOURCE=aws-cli`.
NOTE: the us-east-1 endpoint is the toolkit *service* location, NOT the resource region — Lambda/Bedrock
stay eu-west-1, no steering conflict.

Earlier belief corrected: I had said the toolkit couldn't be installed and that the npx entry was
"wrong shape to guess." Reality: the blocker was purely PATH (Homebrew CLI shadowing the toolkit CLI),
and the toolkit's real entry is exactly the `mcp-proxy-for-aws` launcher.

Left for the user (both are `.kiro/settings/` edits — agent is permission-denied):
- WORKSPACE `question-doctor/.kiro/settings/mcp.json`: DELETE the dead `aws` (npx
  `@anthropic/agent-toolkit-for-aws` — 404 package) entry; keep `aws-docs`. The toolkit wrote to the
  USER-level file, so the workspace dead entry is still there.
- Optional, USER `~/.kiro/settings/mcp.json`: add `"env": { "AWS_MCP_PROXY_PROFILES": "default" }` to
  the `aws-mcp` entry to pin the profile explicitly (it currently falls back to `default`, which is your
  working static-key profile, so it likely works as-is).

Credentials note: you wanted to switch to the recommended SSO (`aws login`), but `aws login` is not
available for this account (errors), and the toolkit authenticates fine via the existing static-key
`default` profile — so SSO is not required here.

Step 7 (AWS rules into `.kiro/steering/`) was NOT performed — review before adding always-on AWS
steering (keep steering lean).

### AWS Security Agent — cost-gated usage (power #4)

- **Do NOT tie it to deploys** (deploys are frequent; the scan bills per run). Run it when the
  **security surface** changes, not on every deploy.
- The `security-scan-advisor` hook (PostFileSave on `template.yaml` + handler/api files) watches for
  surface changes and, when it sees one, explains why and **asks for approval** before any scan —
  it never scans on its own.
- Recommended milestones:
  1. **One code scan** once the `ReviewHandler` + SAM IAM are implemented and the build is green
     (highest value: real IAM/endpoint/input surface, cheapest to fix). If you pay for only one, this.
  2. *(optional)* **Threat-model scan of the design doc** once the Stage 1 design exists (different
     scan type; good breadth for the write-up).
  3. *(optional)* **Differential scan** right before going public / submitting (cheap final gate on
     what changed).
- Record each scan's real findings here (what it caught, what was fixed) — that is the honest material
  for the article's layered-security section.

## Useful references

- Kiro real-project lessons (lean steering, `.kiroignore`, narrow hooks, Auto model, story-sized
  features): https://builder.aws.com/content/3K6miOMYmYwrUz4TudaPcMOtqKs/kiro-in-a-real-project-things-i-wish-i-knew-before-i-started
- Testing AI apps / evals & judge calibration: https://builder.aws.com/content/3KfiN7tGSyq1cAznvcG1d8Hhg3t/testing-production-ai-applications-on-aws

## Known gaps / TODO in the implementation

- `BedrockReviewAdapter.assess` — implemented (Converse invocation, output-schema validation, bounded
  self-correction, size caps, kill switch, fail-safe) and now wired into `reviewModule` as the real
  `AiReviewPort` binding.
- Deterministic structural validation — implemented: `QuestionStructure.validate` (domain,
  Bedrock-free) collecting all violations, with the use-case short-circuit in place.
- Tests — the `reviewModule` wiring example test (task 10.2) is still pending; several adapter
  property tests (tasks 9.5–9.11) remain to be written.

## Prompt rendering — omit-don't-default, fencing, positional reference ids (section 5/6)
- `PromptBuilderService.render(dimension, question)` returns a `RenderedPrompt(system, user)`. A
  successfully returned prompt is the hard precondition the adapter relies on before any Bedrock call —
  rendering performs no interpretation of supplied content.
- **Omit, don't default (Req 3.1):** every exam-context placeholder sits alone on its line in the
  template. A supplied field renders as a full labelled line (`Exam name: …`); an unsupplied field
  renders as an empty string, and the blank line it leaves is collapsed away — so there are never empty
  `Exam name:` / `Exam code:` stubs. Context blocks are conditional, not a fixed skeleton with holes.
- **Evidence-based reference handling (Req 4.1/4.2):** `referenceMaterial` entries get positional ids
  `ref-1, ref-2, …` in supplied order, rendered as `[ref-N] <text>`, and truncated to the first
  `maxReferenceEntries` (server-owned config) with ids staying positional over the retained set. These
  positional ids are the only identifiers the model is told it may cite.
- **Prompt-injection defence (Req 8.3/8.4):** supplied reference material and style guidelines are
  rendered inside the `<<<BEGIN …>>> / <<<END …>>>` data fences the system prompt declares as untrusted
  data. The builder fences but never obeys supplied content.

## Harness and HarnessEndpoint (task 8.3)

- **Resources.** `AWS::BedrockAgentCore::Harness` (`ExamSpectorHarness`, name `examspector_agent`) and the
  separate `AWS::BedrockAgentCore::HarnessEndpoint` (`examspector_live`) exist in the CloudFormation
  reference (read during this task); property names in the template are taken from those pages.
- **Open decision D4 (agent model).** `AgentModelId` has **no default on purpose**: a deploy without
  `--parameter-overrides AgentModelId=<id>` fails rather than choosing a model silently. Requirement 14
  still needs, when D4 closes: (1) set the chosen id as the parameter `Default` (14.8), (2) verify it with
  `aws bedrock list-inference-profiles` / `list-foundation-models` in the deployment region and record the
  result (14.3), (3) record the model, the inherited review model and the reasons in `docs/architecture.md`
  (14.9), (4) scope the execution role's Bedrock grant to that model and its inference-profile ARNs (8.10,
  task 8.4). The judge model is not chosen here (14.10).
- **Limits chosen (Feature 1, not measured).** `maxIterations 20`, `maxTokens 16000` per invocation,
  per-call model `maxTokens 4096`, `temperature 0.1`, `timeoutSeconds 240`. The runner Lambda timeout
  (task 9) must exceed 240 s (planned 300 s). Truncation: `summarization`, `summaryRatio 0.3`,
  `preserveRecentMessages 4`. Memory `Disabled`. No skills, remote MCP, browser or code interpreter.
- **allowedTools selectors, NOT verified against a live harness.** The docs list `@server/tool` for MCP
  tools, `@server` for all of a server's tools, and plain names. The template assumes the harness tool
  `name` (`examspector-tools`) is the `server` and the Gateway tool name is `<target>___<tool>` (the Gateway
  convention also used by the Cedar actions), giving `@examspector-tools/review-question___review_question`
  etc. The docs do not state this combination explicitly, and the plain name `request_repair_approval`
  for an inline function is likewise assumed. Verify at first deploy (Feature 4); a selector that matches
  nothing would silently remove a tool, so check the tool list the model actually receives.
- **System prompt.** Feature-1 placeholder in `deployment/aws/sam/agent/system-prompt.md`, embedded
  verbatim in the template (SAM cannot include files). Keep the two identical.
- **Execution role.** `HarnessExecutionRole` is named `examspector-harness-role` (the Cedar policies name
  that principal). It has trust for `bedrock-agentcore.amazonaws.com` with `aws:SourceAccount` and an
  `aws:SourceArn` of `harness/*` in this account/region, and **no permissions yet**; task 8.4 adds model
  invocation, `InvokeGateway`, and tightens the source ARN.
- **Lint.** The cfn-lint bundled in SAM CLI 1.160.1 (1.51.0) does not know the two Harness types, so E3006 is
  ignored on those two resources only (resource `Metadata`). Those two resources therefore get no schema
  validation from lint; remove the ignore once the bundled cfn-lint is updated.

## Harness lifecycle hooks — second enforcement seam? (task 11.1, Req 13.2)

Investigated from the current AgentCore docs (not from memory). Full write-up with links in
`docs/architecture.md` ("Harness lifecycle hooks — an additional enforcement seam?").

- **Found:** harness hooks (`before_invocation`, `before_tool_call`, `after_tool_call`,
  `after_invocation`) exist, configured on the harness via `CreateHarness`/`UpdateHarness` (CFN `Hooks`,
  max 20), not as an `InvokeHarness` override. Only a Lambda target decides (`allow`/`deny`); SNS and
  EventBridge only notify. `failureMode` defaults to `deny`.
- **Block, not modify.** `deny` on `before_tool_call` skips the tool and the loop continues; there is no
  documented way to rewrite tool input or model requests, and no before-model-call hook.
- **Article angle:** the Gateway Policy is the primary tool gate, but a hook is a second, customer-code
  gate that could do the per-inspection check Cedar cannot (look up the session in the store). The
  honest part: the payload carries `sessionId` but no inspection id, and it is **unverified** whether that
  `sessionId` equals our `runtimeSessionId`. So no claim is made; nothing in Feature 1 uses hooks.
- **Caveat worth quoting:** `after_tool_call` for an inline function does not attest the client did the
  action, so it cannot replace the approval-record lookup (Rule 9).
- **Follow-up (Feature 2/4):** deploy a throwaway hook that only logs, confirm the `sessionId`
  equivalence and the `hookEvent` visibility, then decide. Measure latency before claiming any number.
- **Doc links:** https://docs.aws.amazon.com/bedrock-agentcore/latest/devguide/harness-lifecycle-hooks.html ,
  https://docs.aws.amazon.com/bedrock-agentcore-control/latest/APIReference/API_HarnessHook.html

## Offline Cedar/Dogwood testing (task 11.2, D7, Req 13)
Full write-up with sources in `docs/architecture.md` ("Can Cedar/Dogwood decisions be unit tested offline
from the JVM?"). Throwaway spike, deleted afterwards; no dependency added.
- **Verified (ran it):** `com.cedarpolicy:cedar-java:4.11.0` parsed all six `policies/*.cedar` and
  decided correctly with no AWS: harness role + `fetch_reference_chunk` Allow; `chunkId=a#b` Deny (forbid);
  `publish_repair_proposal` Deny (forbid); other role Deny (default-deny). Schema-less, with
  `AgentCore::IamEntity` / `AgentCore::Action` / `AgentCore::Gateway` names and `context.input` built by hand.
- **Gotcha:** the uber jar carries the native libs but not its Java deps; it needed Jackson 2.20.0, Guava,
  `com.fizzed:jne` 4.5.3 and `slf4j-api` 1.7.36 or it dies with `NoClassDefFoundError`.
- **Verified negative:** a `when temporal { ... }` policy is rejected by cedar-java's parser. Dogwood is not Cedar.
- **Documented, unverified:** Dogwood ships a Rust CLI (`replay` over a trace) and Rust API; offline
  temporal testing looks possible there but not from the JVM, and I did not run it. No JVM binding found.
- **Not established:** that AgentCore's service evaluates identically to the open-source engine, or that
  `cedar-for-agents` reproduces AgentCore's exact schema (no Java wrapper exists either way).
- **Article angle:** "we could test our permits and forbids offline in a unit test, but the two policies
  that matter most (approval gate, retry budget) are the temporal ones, and those we could not."
