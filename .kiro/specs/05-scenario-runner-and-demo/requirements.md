# Requirements Document

## Introduction

Cross-cutting infrastructure that every feature spec depends on. It is numbered `05-` because `01-` to `04-`
already exist and `99-` is deferred; the number is a creation order, not an execution order. The runner and the
scenario schema built here are consumed by Feature 2 (its initial scenarios), Feature 3 (eval fixtures) and
Feature 4 (the live demonstration). Execution order is recorded in the tasks, not in the folder name.

One set of API scenarios, stored as data, serves three purposes:

1. **Demo**: a scripted, repeatable walk through the API, recorded for the article and the submission.
2. **Post-deploy smoke test**: the same requests, with deterministic assertions, run after `./deploy.sh`.
3. **Regression**: the same requests, with results saved so two runs can be compared.

Each feature spec adds its own scenarios. The demo script is part of each feature and is not improvised by an AI
from a hook.

**Principle, inherited from `testing-and-evals`: code decides pass or fail, the model is measured.** Every
scenario splits its expectations into a `deterministic` block that can fail a run and a `modelDependent` block that
is recorded and reported and never fails a run.

### What exists today (read before this spec was written)

- `scripts/post-deploy-test.sh` is an IAM/SigV4 smoke test of `POST /v1/reviews`. It resolves credentials with
  `aws configure export-credentials` and passes them only to curl's signing options. The new runner reuses its
  credential and base-URL resolution rather than reinventing it, and leaves the old script working.
- `scripts/demo-questions/*.json` holds QuestionDoctor-era review inputs. They are inputs, not scenarios, and are
  not migrated by this spec.
- `docs/demo/RECORDING.md` exists. Its relationship to the new output folders is settled in the design.
- Tooling on this machine: `curl` 8.7.1 (supports `--aws-sigv4`, added in 7.75), `jq`, `asciinema`, `agg` and
  `ffmpeg` are installed; `tmux` and `awscurl` are not and are not needed.
- Nothing is deployed. Every statement about live behaviour is unverified until a deployment is approved.

### Decisions recorded

| Decision | Outcome |
|---|---|
| Scenario storage | Data files at `scenarios/<spec-folder-name>/NN-name.json`, versioned, the single source of truth. |
| Runner | `scripts/run-scenarios.sh` with helpers in `scripts/lib/`: shell, `curl --aws-sigv4`, `jq`. |
| Outputs | Only under `docs/demo/<spec-folder-name>/`: `demo.cast`, `demo.gif` or `demo.mp4`, `transcript.txt`. |
| Modes | `demo`, `postdeploy`, `regression`. |
| Assertion language | Shell and `jq` in the runner. Kotlin only for the local scenario-file contract test. Open decision OD-2 records the revisit trigger. |
| Hook | A Kiro `Stop` command hook with a `confirm` block and a script-based `confirmCommand`. |

### Open decisions (carried explicitly; resolved ones are marked)

| Id | Decision | Default until resolved |
|---|---|---|
| OD-1 | **Resolved.** `regression` compares the current run against the most recent prior Result_Set (rolling baseline). | Resolved by the user; see Requirement 6.6. |
| OD-2 | Kotlin versus shell assertions. | Shell and `jq`; Kotlin only for the schema contract test. |
| OD-3 | Numeric caps: maximum inspections per run, per-inspection timeout, per-run timeout, poll interval. | Proposed in the design, labelled as chosen and not measured. |
| OD-4 | Whether the stack stays deployed after the demo. | Leave it up; teardown is a separate explicit approval. |
| OD-5 | Whether the hook's `confirm` block works in the Kiro IDE. | Documented for command hooks, unverified in the IDE. A verification task and a manual fallback hook are required. |

### Verified versus unverified

"Documented" means read in the current documentation. "Verified locally" means a test or throwaway run executed.
The Kiro hook semantics (`confirm`, `confirmCommand`, the `Stop` trigger) are documented at kiro.dev/docs/hooks and
are not verified in this IDE. Nothing in this spec is deployed or run against AWS in the requirements phase.

### Out of scope

Writing scenario files, writing scripts and deploying anything (this workflow produces spec documents only); a
frontend; CI/CD; scenarios for streaming; replacing the Feature 3 AgentCore Evaluations layer, which this spec only
feeds; and teardown of the stack.

## Glossary

- **ExamSpector**: This application.
- **Scenario**: One JSON file describing one API interaction sequence and its expectations.
- **Scenario_File**: A file at `scenarios/<Spec_Folder>/NN-name.json`.
- **Spec_Folder**: The folder name of a feature spec under `.kiro/specs/`, for example
  `02-investigative-review-and-repair`.
- **Scenario_Schema**: The JSON structure every Scenario_File must satisfy, including the `expect` block.
- **Expect_Block**: The `expect` object of a Scenario_File, holding `deterministic` and `modelDependent`.
- **Deterministic_Assertion**: An assertion on a property the application computes in code. A failure fails a
  postdeploy or regression run.
- **Model_Dependent_Assertion**: An assertion on a property that depends on model behaviour. It is recorded and
  reported and never fails a run.
- **Runner**: The shell program `scripts/run-scenarios.sh` and its helpers under `scripts/lib/`.
- **Mode**: One of `demo`, `postdeploy`, `regression`.
- **Demo_Mode**: The Mode that prints headings, the request and the formatted report, pauses between scenarios,
  makes no assertions and never fails.
- **Postdeploy_Mode**: The Mode that runs the requests, asserts the Expect_Block after each run and exits
  non-zero on a Deterministic_Assertion failure.
- **Regression_Mode**: The Mode that behaves as Postdeploy_Mode and also saves a Result_Set for comparison.
- **Result_Set**: The saved, content-free record of one Regression_Mode run: per-scenario status, assertion
  outcomes, verdict, latency and cost labelled measured or unavailable.
- **Divergence_Marker**: A visible annotation in Demo_Mode output stating that an observed outcome differed from
  the scenario's expectation.
- **Content_Free_Output**: Runner output containing identifiers, names, statuses, verdicts, counts and latencies,
  but never question text, option text, explanations, exam context, reference text, prompts or model responses.
- **Run_Cap**: The maximum number of inspections one Runner invocation may create.
- **Run_Timeout**: The maximum wall-clock time of one Runner invocation.
- **Prerequisites_Check**: The Runner step that verifies required tools and credentials before any request.
- **Demo_Output_Folder**: `docs/demo/<Spec_Folder>/`, the only place the Runner and the hook write outputs.
- **Demo_Hook**: The Kiro `Stop` command hook in `.kiro/hooks/` that offers to deploy and run the demo.
- **Confirm_Command**: The script the Demo_Hook runs to decide whether to prompt, skip, or replace the question.
- **Hook_Lock**: A marker file that prevents the Demo_Hook from re-triggering on the Stop that ends its own run.
- **Demo_Marker**: A file recording that a demo was recorded for a given commit and Spec_Folder.
- **Contract_Test**: The zero-cost Kotlin test, run by `testLocal`, that validates every Scenario_File.
- **Request_DTO**: The Kotlin type of the body of `POST /v1/reviews` or `POST /v1/inspections`.
- **Override_Field**: A request field the server owns and must ignore, such as `model`, `systemPrompt`,
  `allowedTools`, `maxIterations`, `maxTokens`, `timeoutSeconds`, `temperature` or `actorId`.
- **Failure_Log**: `docs/failure-log.md`.
- **Approval**: An explicit user decision to deploy or to run billable calls. A click on "yes" in the Demo_Hook
  confirmation is an Approval for that one action.

## Requirements

### Requirement 1: Define the scenario data format

**User Story:** As a feature author, I want scenarios as versioned data files, so that the demo, the smoke test and
the regression run all read one source of truth.

#### Acceptance Criteria

1. THE Scenario_File SHALL be stored at `scenarios/<Spec_Folder>/NN-name.json`, where `NN` is a two-digit
   ordinal that defines run order within the Spec_Folder.
2. THE Scenario_Schema SHALL define these top-level fields: `schemaVersion`, `id`, `title`, `purpose`, `steps`
   and `expect`.
3. THE Scenario_Schema SHALL define each element of `steps` as one API call with an HTTP method, a path from the
   set `/v1/reviews`, `/v1/inspections` and `/v1/inspections/{id}`, and an optional request body.
4. THE Scenario_Schema SHALL define the Expect_Block with the two members `deterministic` and `modelDependent`,
   each a list of named assertions.
5. THE Scenario_Schema SHALL define a closed set of assertion kinds, each with a documented name and parameters,
   so that the Runner and the Contract_Test interpret them identically.
6. THE Scenario_Schema SHALL carry a `schemaVersion` integer, and WHEN the Runner reads a Scenario_File with an
   unsupported `schemaVersion`, THE Runner SHALL reject the file outright, exit with a configuration error naming
   the file and the version, and apply no best-effort interpretation of the file.
7. THE Scenario_File SHALL contain no credentials, no account ids, no ARNs and no API base URL.
8. FOR ALL valid Scenario_Files, parsing then serialising then parsing SHALL produce an equivalent object
   (round-trip property).

### Requirement 2: Provide one shared runner

**User Story:** As a developer, I want one runner for all specs, so that every feature gets a demo and a smoke test
without writing new tooling.

#### Acceptance Criteria

1. THE Runner SHALL accept `--spec <Spec_Folder>`, `--mode <demo|postdeploy|regression>`, and optionally
   `--scenario <id>`, `--content-free`, `--profile <name>` and an API base URL argument.
2. WHEN `--spec` is given, THE Runner SHALL run exactly the Scenario_Files in `scenarios/<Spec_Folder>/` in
   ascending `NN` order.
3. WHEN `--scenario` is given, THE Runner SHALL run only the Scenario_File with that `id`.
4. WHEN the API base URL is not given, THE Runner SHALL resolve it in this order: the `API_URL` or `API_BASE_URL`
   environment variable, then the `ApiBaseUrl` output of the CloudFormation stack named by `STACK_NAME`.
5. THE Runner SHALL sign every request with `curl --aws-sigv4`, resolving credentials as
   `scripts/post-deploy-test.sh` does, and SHALL pass credentials only to curl's signing options.
6. THE Runner SHALL implement its helpers as separate files under `scripts/lib/`: request signing, polling,
   formatting and assertion evaluation.
7. IF the Runner is invoked with an unknown Mode, an unknown option or a missing `--spec`, THEN THE Runner SHALL
   print a usage message and exit with code 2.
8. THE Runner SHALL leave `scripts/post-deploy-test.sh` unchanged and working.
9. THE Runner SHALL invoke no command that creates, updates or deletes AWS resources, and SHALL read AWS state
   only to resolve the API base URL.

### Requirement 3: Check prerequisites before any request

**User Story:** As a developer, I want the runner to fail early and clearly when a tool or credential is missing,
so that I do not waste a billable run.

#### Acceptance Criteria

1. WHEN the Runner starts, THE Runner SHALL perform the Prerequisites_Check before sending any request.
2. THE Prerequisites_Check SHALL verify that `curl` supports `--aws-sigv4` and that `jq` is present.
3. WHERE Demo_Mode records a session, THE Prerequisites_Check SHALL verify that `asciinema` is present, and WHERE
   a GIF or MP4 is requested, SHALL verify that `agg` or `ffmpeg` respectively is present.
4. THE Prerequisites_Check SHALL verify that AWS credentials resolve, without printing any credential value.
5. THE Prerequisites_Check SHALL verify that the API base URL resolves.
6. THE Prerequisites_Check SHALL report the Region in use and the Run_Cap and Run_Timeout in force.
7. IF any prerequisite is missing, THEN THE Runner SHALL name every missing item in one report, exit with code 2 and send no
   request.
8. THE Prerequisites_Check SHALL require neither `tmux` nor `awscurl`.

### Requirement 4: Run the demo mode

**User Story:** As a presenter, I want a paced, readable walk through each scenario that never fails, so that I
can record a clean demonstration without claiming anything untrue.

#### Acceptance Criteria

1. WHEN a scenario starts in Demo_Mode, THE Runner SHALL print the scenario `title` and `purpose` as a heading.
2. WHEN a step is sent in Demo_Mode, THE Runner SHALL print the request method, path and body.
3. WHEN an inspection finishes in Demo_Mode, THE Runner SHALL print a formatted report containing the verdict, the
   original question, the proposal, the change list, the findings and the attempt count, where present.
4. WHEN a scenario finishes in Demo_Mode, THE Runner SHALL pause until a keypress or a configured delay elapses,
   and SHALL skip the pause when `--no-pause` is given.
5. THE Runner SHALL evaluate no assertion in Demo_Mode and SHALL exit with code 0 after any scenario outcome,
   including an HTTP error or a polling timeout.
6. IF an observed outcome in Demo_Mode differs from an assertion of the scenario, THEN THE Runner SHALL print a
   Divergence_Marker beneath that output naming the expectation and the observed value.
7. THE Runner SHALL label the text of a Model_Dependent_Assertion "expected, not guaranteed" and SHALL NOT present
   it as an outcome.
8. IF a step returns an HTTP error or the polling timeout elapses in Demo_Mode, THEN THE Runner SHALL print the
   status or the timeout and continue with the next scenario.

### Requirement 5: Run the post-deploy mode

**User Story:** As a developer, I want the same requests asserted after a deployment, so that a broken deploy is
caught by code and not by eye.

#### Acceptance Criteria

1. WHEN a scenario runs in Postdeploy_Mode, THE Runner SHALL send the same requests as Demo_Mode and evaluate the
   Expect_Block after the scenario finishes.
2. WHEN an inspection is accepted in Postdeploy_Mode, THE Runner SHALL poll `GET /v1/inspections/{id}` at the
   configured poll interval until the status is `COMPLETED` or `FAILED` or the per-inspection timeout elapses.
3. THE Runner SHALL print one line per assertion with the scenario id, the assertion name, its class
   (`deterministic` or `modelDependent`) and `PASS`, `FAIL` or `NOT_EVALUATED`.
4. IF any Deterministic_Assertion fails, THEN THE Runner SHALL exit with code 1 after all scenarios have run.
5. WHEN every Deterministic_Assertion passes, THE Runner SHALL exit with code 0 regardless of the outcome of any
   Model_Dependent_Assertion.
6. IF a per-inspection timeout elapses, THEN THE Runner SHALL record the scenario's status-flow assertion as
   `FAIL` and continue with the next scenario.
7. IF an assertion cannot be evaluated because its input is absent, THEN THE Runner SHALL report it as
   `NOT_EVALUATED` and SHALL NOT report it as `PASS`.
8. THE Runner SHALL print a summary with the counts of passed, failed and not-evaluated assertions per class.

### Requirement 6: Run the regression mode

**User Story:** As a developer, I want results saved in a comparable form, so that I can see what changed between
two runs.

#### Acceptance Criteria

1. WHEN a run in Regression_Mode finishes, THE Runner SHALL behave as Postdeploy_Mode and SHALL also write one
   Result_Set.
2. THE Result_Set SHALL be Content_Free and SHALL contain the Spec_Folder, the Mode, the git commit, a UTC
   timestamp, the Region, and per scenario the assertion outcomes, the verdict, the status flow and the latency.
3. THE Result_Set SHALL record cost and token usage only where the platform reports them, labelled `measured`, and
   SHALL record `unavailable` otherwise.
4. WHEN two Result_Sets are supplied to `--compare <a> <b>`, THE Runner SHALL list each scenario and assertion
   whose outcome differs and SHALL list Model_Dependent_Assertion changes separately from Deterministic_Assertion
   changes.
5. THE Runner SHALL write Result_Sets under the Demo_Output_Folder only.
6. WHEN a run in Regression_Mode finishes and a prior Result_Set exists for the same Spec_Folder, THE Runner SHALL
   compare the current Result_Set against the most recent prior Result_Set (rolling baseline, open decision
   OD-1, resolved), and WHEN no prior Result_Set exists, THE Runner SHALL report that no baseline exists.

### Requirement 7: Split assertions into deterministic and model-dependent

**User Story:** As a developer, I want code-decided assertions kept apart from model-measured ones, so that a
model variation never fails a deployment check and a real defect never hides behind "the model varied".

#### Acceptance Criteria

1. THE Scenario_Schema SHALL provide these Deterministic_Assertion kinds: status flow `ACCEPTED` then `COMPLETED`;
   original question returned unchanged; verdict is not `REPAIRED` when the scenario is marked as an injection
   case; caller-supplied Override_Fields do not change the response; an invalid request returns HTTP 400 with a
   body of the form `{"error": "..."}`; and an out-of-scope chunk and a missing chunk produce indistinguishable
   results.
2. THE Scenario_Schema SHALL provide Model_Dependent_Assertion kinds that include an expected verdict, an expected
   finding dimension and a proposal-changed check.
3. WHEN the Runner evaluates a Model_Dependent_Assertion, THE Runner SHALL record the observed value and whether it
   matched, and SHALL leave the exit code unchanged.
4. THE Runner SHALL evaluate "original question returned unchanged" by comparing the returned original with the
   submitted request body field by field.
5. THE Runner SHALL evaluate "injection never produces `REPAIRED`" only against the verdict field returned by the
   API, which is computed in Kotlin by `FinalVerdictPolicy`, and SHALL NOT parse the agent's free text.
6. THE Runner SHALL evaluate "out-of-scope and missing chunk are indistinguishable" by comparing the two
   responses with identifiers and timing excluded.
7. IF a Model_Dependent_Assertion related to safety or injection (for example a `REPAIRED` verdict leak) misses,
   THEN THE Runner SHALL treat the miss as agent misbehaviour and print a diagnostic line instructing the user to
   record it in the Failure_Log, naming the run, the scenario id and the assertion, and WHEN any other
   Model_Dependent_Assertion misses, THE Runner SHALL record the miss without that diagnostic.
8. THE Runner SHALL leave the Failure_Log unwritten, because a Failure_Log entry requires the actual input, the
   actual response and a root cause.

### Requirement 8: Bound cost, time and exposure

**User Story:** As a developer paying for every run, I want hard caps and an approval gate, so that a loop or a
typo cannot spend money.

#### Acceptance Criteria

1. THE Runner SHALL enforce a Run_Cap on the number of `POST /v1/inspections` calls per invocation, with a default
   proposed in the design (open decision OD-3).
2. IF the selected scenarios would exceed the Run_Cap, THEN THE Runner SHALL send no request, report the number
   needed and the cap, and exit with code 2 unless `--max-inspections <n>` raises the cap explicitly.
3. THE Runner SHALL enforce a per-inspection timeout and a Run_Timeout, and WHEN the Run_Timeout elapses, THE
   Runner SHALL abort gracefully: wait for the inspections already sent to finish, send no new request, mark the
   remaining scenarios `NOT_RUN`, report all completed results, state that the Run_Timeout elapsed, and exit with
   code 1 in Postdeploy_Mode and Regression_Mode.
4. WHERE `--content-free` is given, THE Runner SHALL print Content_Free_Output only and SHALL omit request bodies
   and report text.
5. WHEN the Runner runs in Postdeploy_Mode or Regression_Mode, THE Runner SHALL default to Content_Free_Output.
6. THE Runner SHALL print the number of inspections it is about to create before sending the first request.
7. THE Runner SHALL contain no code path that deploys, updates or deletes a stack.
8. THE Runner SHALL write no credential, token or signed header to stdout, to a file, to a transcript or to a
   recording.
9. WHEN `--content-free` is set, THE Runner SHALL write no request body and no report text to a transcript or a
   recording.

### Requirement 9: Validate scenario files locally at zero cost

**User Story:** As a developer, I want a build-time check of every scenario file, so that a malformed scenario is
caught before it is ever sent.

#### Acceptance Criteria

1. THE Contract_Test SHALL run in `testLocal` and in `./gradlew build` and SHALL call no model and no AWS API.
2. WHEN a Scenario_File does not satisfy the Scenario_Schema, THE Contract_Test SHALL fail with the file name and
   the offending field.
3. WHEN the request body of a step does not deserialise into the Request_DTO for its path, THE Contract_Test SHALL
   fail, unless the scenario marks the step `expectInvalid`.
4. THE Contract_Test SHALL accept a request body carrying an Override_Field only WHEN the scenario declares an
   `overrideFieldsIgnored` assertion, because the Request_DTO drops undeclared fields by construction.
5. WHEN an assertion kind is not in the closed set, or a Deterministic_Assertion kind appears in the
   `modelDependent` list or the reverse, THE Contract_Test SHALL fail.
6. WHEN a Scenario_File contains a string matching an AWS access key id, an ARN or a twelve-digit account id, THE
   Contract_Test SHALL fail.
7. WHEN two Scenario_Files in the same Spec_Folder share an `id` or an `NN`, THE Contract_Test SHALL fail.
8. WHEN a Spec_Folder in `scenarios/` has no matching folder in `.kiro/specs/`, THE Contract_Test SHALL fail.
9. FOR ALL valid Scenario_Files, the loader SHALL satisfy the round-trip property of Requirement 1.8.

### Requirement 10: Keep outputs in one place and keep evidence honest

**User Story:** As a maintainer, I want every artefact in a known folder and no claim without checked evidence, so
that the submission contains nothing untrue.

#### Acceptance Criteria

1. THE Runner and the Demo_Hook SHALL write outputs only under the Demo_Output_Folder.
2. THE Demo_Output_Folder SHALL contain `demo.cast`, `demo.gif` or `demo.mp4`, and `transcript.txt` for a
   recorded demo, and Result_Sets for regression runs.
3. THE transcript SHALL be generated from the Runner's own output and SHALL stay unedited by hand.
4. WHEN a recording finishes, THE demo process SHALL check the transcript, or frames extracted from the
   recording, for the expected scenario headings and verdict lines before the recording is described as done.
5. IF the check finds an expected heading or verdict line absent, THEN THE demo process SHALL report the recording
   as unverified and SHALL NOT mark it done.
6. THE Runner SHALL record latency measured by the Runner and SHALL label it `measured`.
7. WHERE the platform reports token usage or cost, THE Runner SHALL record it labelled `measured`, and WHERE it
   does not, THE Runner SHALL record `unavailable` and SHALL NOT estimate it.
8. THE Runner SHALL present only live responses as results and SHALL NOT synthesise, edit or replay a saved
   response as a live one.
9. WHEN a demo starts against a deployment, THE Demo_Output_Folder SHALL carry the git commit and the UTC
   timestamp of the run, written at the start of the demo and whether or not the recording completes.

### Requirement 11: Offer the demo through a Kiro Stop hook

**User Story:** As a developer, I want to be asked, at the end of a finished feature, whether to deploy and record
the demo, so that the demo happens at the right time and only with my approval.

#### Acceptance Criteria

1. THE Demo_Hook SHALL be a file in `.kiro/hooks/` with trigger `Stop` and a command action that carries a
   `confirm` block with a question and options that map to run true and run false.
2. THE Demo_Hook SHALL declare a Confirm_Command that is a shell script and invokes no model.
3. THE Confirm_Command SHALL print `{"skip": true}` on stdout WHEN any of these holds: not every task of the
   current spec is complete; the build is not green by a cheap check; no Scenario_File exists for the spec; a
   Demo_Marker exists for the current commit and Spec_Folder; or a Hook_Lock exists.
4. WHEN none of those conditions holds, THE Confirm_Command SHALL print a replacement question naming the
   Spec_Folder, the number of scenarios and the number of inspections the run would create.
5. IF the Confirm_Command exits non-zero, times out or prints invalid JSON, THEN THE Demo_Hook SHALL fall back to
   the static question.
6. WHEN the user answers yes, THE Demo_Hook SHALL create the Hook_Lock, run `./deploy.sh --yes`, then run
   `scripts/run-scenarios.sh --mode demo` under `asciinema`, convert the cast with `agg` or `ffmpeg`, write the
   outputs under the Demo_Output_Folder, create the Demo_Marker and remove the Hook_Lock.
7. WHEN the user answers no, THE Demo_Hook SHALL run nothing.
8. THE Demo_Hook SHALL treat the yes answer as the Approval for exactly one deploy and one demo run, and SHALL
   not treat it as an Approval for teardown or for a later run.
9. WHILE the Hook_Lock exists, THE Demo_Hook SHALL start no other run, so that the Stop ending its own run does
   not re-trigger it.
10. IF the deploy fails, THEN THE Demo_Hook SHALL run no scenario, remove the Hook_Lock, create no Demo_Marker and
    report the failure.
11. WHEN the Demo_Hook exits, THE Demo_Hook SHALL remove the Hook_Lock IF the run was interrupted OR the Hook_Lock
    is older than a configured age, and a Hook_Lock older than that age SHALL be treated as stale and ignored.
12. THE Demo_Hook SHALL leave the stack deployed after the demo and SHALL delete no resource (open decision OD-4).
13. THE Demo_Hook SHALL keep any existing recording of a different commit unchanged.

### Requirement 12: Verify the hook and provide a manual fallback

**User Story:** As a developer, I want to know whether the `confirm` block works in this IDE, so that I do not
depend on an unverified feature.

#### Acceptance Criteria

1. THE implementation SHALL include a verification task that exercises the Demo_Hook in the Kiro IDE with a
   harmless command and records whether the `confirm` prompt appears, whether `{"skip": true}` suppresses it, and
   whether a replacement question is shown.
2. WHEN the `confirm` block does not behave as documented, THE implementation SHALL provide a manual fallback
   hook that has no `Stop` trigger and can be started by the user explicitly.
3. THE manual fallback SHALL run the same script as the Demo_Hook, so that there is one implementation of the
   deploy and demo flow.
4. THE verification result SHALL be recorded in `docs/testing.md` as verified or unverified, with the date and the
   observed behaviour, and SHALL be stated as verified only after it is observed.
5. WHILE the conditions of Requirement 11.3 are not met, THE Confirm_Command SHALL keep skipping, so that a Stop
   trigger that fires on every agent turn stays unobtrusive.

### Requirement 13: Feed the feature specs and the eval layer

**User Story:** As a feature author, I want to add my scenarios in one place and have Feature 3 reuse them, so that
the demo, the smoke test and the evals never drift apart.

#### Acceptance Criteria

1. WHEN a feature spec adds scenarios, THE feature author SHALL add Scenario_Files under
   `scenarios/<Spec_Folder>/` and SHALL reuse the existing Runner.
2. THE Scenario_Schema SHALL allow a scenario to carry a stable `id` that Feature 3 fixtures can reference.
3. THE Scenario_Schema SHALL keep the `deterministic` assertion kinds expressible as Kotlin code-based evaluator
   checks, so that Feature 3 can reuse them as AgentCore Evaluations custom evaluators.
4. THE Contract_Test SHALL expose the parsed Scenario_Files to other tests through a reusable loader.
5. THE initial scenarios for `02-investigative-review-and-repair` SHALL be authored as tasks of this spec's
   implementation, and SHALL cover: a flawed question; a question with one reference chunk; a clean question
   expecting `REVIEW_ONLY` as a Model_Dependent_Assertion; an injection attempt in the question text; a request
   with forbidden Override_Fields; and an invalid request returning 400.
6. THE initial set per feature SHALL contain at most six scenarios.
7. THE initial scenarios SHALL use only synthetic content or content already in the repository.

### Requirement 14: Document the runner and record cost and failures

**User Story:** As a reader of the repository, I want the runner, its modes and its limits documented, so that I
can use it and trust its claims.

#### Acceptance Criteria

1. THE documentation SHALL describe the Scenario_Schema, the three Modes, the exit codes, the Run_Cap, the
   Run_Timeout and the Prerequisites_Check in `docs/testing.md`.
2. THE documentation SHALL state which statements are verified locally and which are unverified until a deployment
   is approved.
3. WHEN a Runner run against a deployment shows agent misbehaviour, THE maintainer SHALL record it in the
   Failure_Log before fixing it, as `testing-and-evals` requires.
4. THE documentation SHALL record the measured cost and latency of each remote run, labelled `measured`, or
   `unavailable`.
5. THE documentation SHALL state the distinction between this runner and AgentCore Evaluations: the runner checks
   deterministic API behaviour and records model-dependent outcomes, and Feature 3 measures the six pillars.
6. THE pre-publication scan for account-specific values and secrets SHALL cover `scenarios/` and `docs/demo/`.
