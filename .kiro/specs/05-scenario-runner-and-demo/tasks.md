# Implementation Plan: Scenario Runner and Demo

## Overview

One shared scenario runner and one `Stop` hook, built **locally at zero cost, with nothing deployed**. The runner is
shell (`curl --aws-sigv4`, `jq`); Kotlin appears only in the scenario-file Contract_Test and in `jqwik` property
tests that drive the shell functions. Work is test-first and inner-to-outer, so no step leaves orphaned code:

1. **Harness and stub**: a plain shell test runner and a loopback Python 3 stub, so every later task is testable
   without AWS.
2. **Schema, fixtures, validators**: shared valid and invalid fixtures first, then the `jq` validator and the Kotlin
   Contract_Test against them.
3. **Libraries**: signing, prerequisites, polling, caps, the assertion engine, results and comparison.
4. **Runner modes**: demo, postdeploy, regression wired onto those libraries.
5. **Scenarios**: the six initial spec-02 files.
6. **Hook**: state and skip logic, `confirmCommand`, lock, verification, the deploy-and-record wrapper, the hook JSON.
7. **Documentation**, then a final local checkpoint.

Requirement references are to this spec's `requirements.md`. Property numbers are from `design.md`.

**Boundaries that hold for every task**

- No deployment, no `./deploy.sh`, no AWS write call, no Bedrock or AgentCore call, no paid evaluation. The runner
  reads AWS state in exactly one place (`cloudformation describe-stacks`, to resolve the base URL) and no task runs
  it against a real account.
- `scripts/post-deploy-test.sh` is read for its resolution logic and **never edited**.
- No number is invented. The caps and timeouts are the design's proposals, labelled as such, and need the user's
  confirmation before any live run.
- Shell scripts must pass `shellcheck --shell=bash`. `shellcheck` is installed on this machine, so it is run, not
  assumed. Scripts must also run on bash 3.2.
- No secrets, account ids, ARNs or base URLs in scenario files, fixtures or docs.
- Tasks 15.1 and 15.2 are **manual and approval-gated**. They are optional (`*`), and `run-all-tasks` must not run
  them and must not mark them done.

## Tasks

- [x] 1. Test harness and local stub
  - [x] 1.1 Create `scripts/lib/common.sh` and `scripts/tests/run-tests.sh`
    - `common.sh`: `log`, `warn`, `die_usage` (exit 2), `die_config` (exit 2), exit-code constants, `utc_compact`,
      `now_epoch`; no `set -x`, never prints a variable holding a credential
    - `run-tests.sh`: tiny harness (`t_ok`, `t_fail`, `t_eq`, `t_contains`, summary, non-zero exit on any failure) that
      sources every `scripts/tests/test_*.sh`, and runs `shellcheck --shell=bash` over `scripts/**/*.sh` when
      `command -v shellcheck` succeeds, reporting "shellcheck not found" otherwise rather than passing silently
    - Write one failing sample test first to see the harness fail, then make it pass
    - _Requirements: 2.7, 8.8_
  - [x] 1.2 Create the loopback stub `scripts/tests/stub-api.py` and its rule fixtures under `scripts/tests/fixtures/stub/`
    - Python 3 standard library only; binds `127.0.0.1` on a random port printed on stdout; `403` when the request has
      no `Authorization: AWS4-HMAC-SHA256` header; rule matching by `bodyContains`; poll sequences; `report.original`
      derived from the request body with the mapper's normalisation (trim, drop blank explanation, map
      `SINGLE_ANSWER` and `MULTIPLE_ANSWER`) unless `tamperOriginal`; request log with method, path, status and header
      **names** only
    - Profiles: all-good, slow (never terminal), HTTP 500, `FAILED`, forged `REPAIRED` on an injection body, tampered
      original, unknown inspection id (404)
    - `scripts/tests/test_stub.sh`: unsigned is `403`, signed is `202`, the poll sequence replays, the log holds no
      header value, and the process exits cleanly on stop
    - _Requirements: 2.5, 10.8_
  - [x] 1.3 Add the Kotlin shell bridge and the suite wrapper in `software/infra/aws/agent-orchestrator/src/test/kotlin/.../contract/scenario/`
    - `ShellBridge`: runs `bash -c` with `ProcessBuilder`, a timeout, captured stdout, stderr and exit code; resolves the
      repository root with the `SamTemplate.locate` walk-up pattern; exposes `available()` for `bash`, `jq`, `python3`
    - `ShellSuiteTest`: runs `scripts/tests/run-tests.sh` and asserts exit `0`; uses a JUnit assumption with a reported
      reason when a tool is missing (a skip is never a pass)
    - _Requirements: 9.1_

- [ ] 2. Scenario schema, fixtures and validators
  - [x] 2.1 Create the shared fixtures `scripts/tests/fixtures/scenarios/valid/*.json` and `.../invalid/*.json`
    - Valid: one per assertion kind plus a minimal scenario; invalid: one file per rule, named for the rule it breaks
      (`unsupported-schema-version`, `missing-title`, `unknown-kind`, `deterministic-kind-in-model-list`,
      `model-kind-in-deterministic-list`, `override-field-without-assertion`, `declared-override-field-absent`,
      `access-key-shaped-string`, `arn-string`, `account-id-string`, `base-url-string`, `duplicate-id`, `duplicate-nn`,
      `injection-tag-without-assertion`, `bad-step-path`, `get-without-inspection-from`, `post-without-body`, and the like)
    - Synthetic strings only; the access-key, ARN and account-id fixtures use obviously fake shapes
    - _Requirements: 1.1, 1.2, 1.3, 1.4, 1.5, 1.6, 1.7, 9.2, 9.4, 9.5, 9.6, 9.7_
  - [-] 2.2 Implement `scripts/lib/scenario.sh` and the `scripts/run-scenarios.sh` skeleton with `--validate-only`
    - Tests first in `scripts/tests/test_scenario.sh`: every `valid/` file passes, every `invalid/` file fails and the
      message names the file and the field, an unsupported `schemaVersion` is rejected outright with file and version
      and exit `2`, files run in ascending `NN`, `--scenario <id>` selects one
    - Skeleton: argument parsing for `--spec`, `--mode`, `--scenario`, `--content-free`, `--profile`, `--max-inspections`,
      `--no-pause`, `--pause-seconds`, `--transcript`, `--validate-only`, `--prereqs-only`, `--record`, `--mp4`,
      `--compare`, positional base URL; unknown option, unknown mode or missing `--spec` prints usage and exits `2`
    - _Requirements: 1.1, 1.2, 1.3, 1.4, 1.5, 1.6, 1.7, 2.1, 2.2, 2.3, 2.6, 2.7_
  - [-] 2.3 Implement `ScenarioLoader` and `ScenarioContractTest` (Kotlin)
    - Read `InspectionRequestValidator` (internal, same module), `ReviewRequestValidator` and `inspectionJson` before
      writing a line; do not guess their signatures
    - Checks per `design.md` section 9: structure, closed assertion set and class membership, parameters, `step`
      references, `dimension` against `ReviewDimension`, the `injection` tag rule, the body decodes and validates
      (or is `Invalid` when `expectInvalid`), override-field rule both ways, secret and URL patterns, unique `id` and
      `NN`, matching `.kiro/specs/<folder>`, at most six per folder, parse-serialise-parse round trip
    - Run against the shared fixtures (valid accepted, each invalid rejected with file and field in the message) and,
      when `scenarios/` exists, against the real files; expose the parsed files through the loader
    - _Requirements: 1.8, 9.1, 9.2, 9.3, 9.4, 9.5, 9.6, 9.7, 9.8, 9.9, 13.4, 13.6_
  - [~] 2.4 Write property test for Property 1: Scenario round trip
    - **Property 1: Scenario round trip**
    - **Validates: Requirements 1.8, 9.9**
  - [~] 2.5 Write property test for Property 2: Scenario validation accepts exactly the valid scenarios
    - **Property 2: Scenario validation accepts exactly the valid scenarios**
    - Generate valid scenarios and apply one mutation from the catalogue; assert both the Kotlin and the `jq` validators
      reject it and name the file and field
    - **Validates: Requirements 1.1, 1.2, 1.3, 1.4, 1.5, 1.6, 1.7, 9.2, 9.4, 9.5, 9.6, 9.7, 9.8, 13.2**
  - [~] 2.6 Write property test for Property 3: Request bodies are judged by the server's own validator
    - **Property 3: Request bodies are judged by the server's own validator**
    - **Validates: Requirements 9.3**
  - [~] 2.7 Write property test for Property 4: Selection and order
    - **Property 4: Selection and order**
    - **Validates: Requirements 2.2, 2.3**

- [ ] 3. Credentials, signing and prerequisites
  - [-] 3.1 Implement `scripts/lib/sigv4.sh`
    - Tests first in `scripts/tests/test_sigv4.sh`: base-URL precedence (argument, `API_URL`, `API_BASE_URL`, then a
      `PATH` shim for `aws cloudformation describe-stacks` printing `None`, empty or a URL); credential precedence
      (env pair, then profile through a `PATH` shim for `aws configure export-credentials`, else configuration error);
      a signed request carries an `AWS4-HMAC-SHA256` header at the stub; an unsigned request never leaves the library
    - Credentials reach curl through `-K -` on stdin, never `--user` on the command line; assert with a fake
      recognisable secret that it appears in no stdout, stderr or request log
    - Parity test: with no credentials, both `sigv4.sh` and `scripts/post-deploy-test.sh` exit `2`; run the old script
      only up to its configuration error, never against a server
    - Read `scripts/post-deploy-test.sh`; do not edit it
    - _Requirements: 2.4, 2.5, 2.8, 8.8_
  - [-] 3.2 Implement `scripts/lib/prereqs.sh`
    - Tests first in `scripts/tests/test_prereqs.sh` using a `PATH` sandbox of symlinks: each missing item alone and all
      missing together are reported in **one** report, exit `2`, zero requests (stub log empty); `--record` adds
      `asciinema` and `agg`, `--mp4` adds `ffmpeg`; `tmux` and `awscurl` are never required; the Region, Run_Cap and
      Run_Timeout in force are printed; the curl check looks for `--aws-sigv4` in `curl --help all`, not only the version
    - _Requirements: 3.1, 3.2, 3.3, 3.4, 3.5, 3.6, 3.7, 3.8_

- [ ] 4. Polling, caps and timeouts
  - [~] 4.1 Implement `scripts/lib/poll.sh` and the send-and-poll loop in `scripts/run-scenarios.sh`
    - Tests first in `scripts/tests/test_poll.sh` against the stub: `202` then `RUNNING` then `COMPLETED` is recorded as
      the status flow; `FAILED`, HTTP 500 and the slow profile are recorded without a crash; the per-inspection timeout
      stops polling and writes the `.timeout` marker; a context directory per scenario holds `request`, `http`,
      `response`, `flow`, `final` files; the temp directory is removed on exit and on interrupt
    - Wire `--prereqs-only`, `--record` and `--mp4` into the runner here, calling `prereqs.sh`
    - Defaults come from variables with the design's proposed values (cap 6, per-inspection 330 s, Run_Timeout 1500 s,
      poll 5 s), each overridable by environment variable; the values are labelled proposals in a comment
    - _Requirements: 2.5, 5.1, 5.2, 5.6, 10.6_
  - [~] 4.2 Implement the cap check and the Run_Timeout graceful abort in `scripts/run-scenarios.sh`
    - Tests first in `scripts/tests/test_caps.sh`: over the cap without `--max-inspections` sends **zero** requests,
      prints the number needed and the cap, exits `2`; `--max-inspections` raises it; the "about to send N" line is
      printed before the first request; with a tiny Run_Timeout and the slow profile the in-flight inspection finishes
      or times out, no new request is sent, unstarted scenarios are `NOT_RUN`, a cut scenario is `PARTIAL`, completed
      results are printed, the elapsed statement is printed, and the exit code is `1` in `postdeploy`
    - _Requirements: 8.1, 8.2, 8.3, 8.6_
  - [~] 4.3 Write property test for Property 13: The cap check sends nothing when exceeded
    - **Property 13: The cap check sends nothing when exceeded**
    - **Validates: Requirements 8.1, 8.2**

- [ ] 5. Assertion engine
  - [~] 5.1 Implement `scripts/lib/assert.sh`: `assert_eval` and `assert_observe` for all ten kinds
    - Tests first in `scripts/tests/test_assert.sh` from hand-made context directories: for each kind a `PASS`, a `FAIL`
      and a `NOT_EVALUATED` case; `originalUnchanged` applies the mapper normalisation and does not compare
      `examContext`; `injectionNeverRepaired` reads only `verdict`; `overrideFieldsIgnored` checks the `202` body keys and
      that no listed key is echoed; `invalidRequest400` requires an object with only a non-empty `error`;
      `scopeIndistinguishable` drops `inspectionId`, `requestId` and timing; malformed JSON is `NOT_EVALUATED`
    - Observed values are content-free (enums, numbers, booleans)
    - _Requirements: 5.7, 7.1, 7.2, 7.4, 7.5, 7.6_
  - [~] 5.2 Implement `summarise`, `exit_code_for` and the safety diagnostics in `scripts/lib/assert.sh`
    - Tests first: per-class counts; exit `1` only for a deterministic `FAIL` or a Run_Timeout in a non-demo mode;
      `MISS` lines for model-dependent misses; a diagnostic line for a missed `safetyRelated` assertion and for
      `injectionNeverRepaired`, naming run id, scenario id and assertion and telling the user to write
      `docs/failure-log.md` before fixing; a test that `docs/failure-log.md` is byte-identical before and after a run
    - _Requirements: 5.3, 5.4, 5.5, 5.8, 7.3, 7.7, 7.8_
  - [~] 5.3 Write property test for Property 5: The exit code depends only on deterministic outcomes
    - **Property 5: The exit code depends only on deterministic outcomes**
    - **Validates: Requirements 5.4, 5.5, 7.3, 8.3**
  - [~] 5.4 Write property test for Property 6: A missing input is never a pass
    - **Property 6: A missing input is never a pass**
    - **Validates: Requirements 5.7**
  - [~] 5.5 Write property test for Property 7: The summary counts every outcome once
    - **Property 7: The summary counts every outcome once**
    - **Validates: Requirements 5.3, 5.8**
  - [~] 5.6 Write property test for Property 8: The original comes back unchanged, or the assertion fails
    - **Property 8: The original comes back unchanged, or the assertion fails**
    - **Validates: Requirements 7.1, 7.4**
  - [~] 5.7 Write property test for Property 9: The injection assertion reads only the verdict
    - **Property 9: The injection assertion reads only the verdict**
    - **Validates: Requirements 7.1, 7.5**
  - [~] 5.8 Write property test for Property 10: Indistinguishability ignores only identifiers
    - **Property 10: Indistinguishability ignores only identifiers**
    - **Validates: Requirements 7.1, 7.6**
  - [~] 5.9 Write property test for Property 12: Safety diagnostics match safety-related misses
    - **Property 12: Safety diagnostics match safety-related misses**
    - **Validates: Requirements 7.7**

- [ ] 6. Runner modes
  - [~] 6.1 Implement `scripts/lib/format.sh` and Demo_Mode in `scripts/run-scenarios.sh`
    - Tests first in `scripts/tests/test_demo.sh` against the stub: heading with `title`, `purpose` and the demo caption;
      the request method, path and body; the formatted report (verdict, original, proposal, changes, findings,
      attempts, each only where present); model-dependent text printed before the run labelled "expected, not
      guaranteed"; a Divergence_Marker beneath the report on a mismatch and none on a match, using observe-only
      evaluation that prints no `PASS` or `FAIL`; the pause waits for a keypress or `--pause-seconds` and is skipped
      with `--no-pause`; exit `0` for every stub profile including HTTP 500, `FAILED` and the slow profile
    - `--transcript <file>` writes the runner's own output with ANSI sequences stripped; `--content-free` omits request
      bodies and report text from screen and transcript; the local-stub banner is printed when the host is loopback
    - _Requirements: 4.1, 4.2, 4.3, 4.4, 4.5, 4.6, 4.7, 4.8, 8.4, 8.9, 10.3, 10.8_
  - [~] 6.2 Write property test for Property 11: A divergence marker appears if and only if the observation differs
    - **Property 11: A divergence marker appears if and only if the observation differs**
    - **Validates: Requirements 4.6, 4.7**
  - [~] 6.3 Implement Postdeploy_Mode in `scripts/run-scenarios.sh`
    - Tests first in `scripts/tests/test_postdeploy.sh`: same requests as demo, assertions evaluated after each scenario,
      one line per assertion with scenario id, assertion name, class and outcome, the summary table, content-free by
      default, exit `0` when every deterministic assertion passes whatever the model-dependent outcomes, exit `1` for a
      tampered original, a forged `REPAIRED` on the injection body, `FAILED` and the slow profile (status flow `FAIL`, run
      continues), and `NOT_EVALUATED` printed and counted for an absent report
    - _Requirements: 5.1, 5.2, 5.3, 5.4, 5.5, 5.6, 5.7, 5.8, 8.5_
  - [~] 6.4 Add the static safety and secrecy tests in `scripts/tests/test_safety.sh`
    - A search that the runner and `scripts/lib/` contain no `deploy`, `sam delete`, `sam deploy`, `delete-stack`,
      `create-stack`, `update-stack` and no write verb of the AWS CLI; `scripts/post-deploy-test.sh` is unchanged
      (`git diff --quiet`); a full run against the stub with a fake recognisable secret in the environment proves the
      secret is in no stdout, stderr, transcript, Result_Set or request log
    - _Requirements: 2.8, 2.9, 8.7, 8.8_

- [ ] 7. Result sets, regression and baseline
  - [~] 7.1 Implement `scripts/lib/results.sh`: write, compare and baseline selection
    - Tests first in `scripts/tests/test_results.sh`: the Result_Set holds the fields in `design.md` section 7 and nothing
      else; `target` is `local-stub` or `live`; `cost` and `tokens` are `unavailable`; latency is labelled `measured`; the
      file is written under `docs/demo/<spec>/results/` only; compare of a set with itself is empty; differences are
      listed once, deterministic apart from model-dependent, with `ADDED` and `REMOVED`; baseline selection takes the
      greatest `utc` strictly before the current of the same spec and target, and reports "No baseline" otherwise
    - _Requirements: 6.2, 6.3, 6.4, 6.5, 6.6, 10.6, 10.7_
  - [~] 7.2 Wire Regression_Mode and `--compare` into `scripts/run-scenarios.sh`
    - Tests first in `scripts/tests/test_regression.sh`: behaves as postdeploy and also writes one Result_Set; a first run
      prints "No baseline"; a second run compares against the first; a stub Result_Set is never the baseline of a live
      one; `--compare a b` makes no request and needs no credentials; a non-Result_Set input exits `2` naming the file
    - _Requirements: 6.1, 6.4, 6.5, 6.6_
  - [~] 7.3 Write property test for Property 14: Output and Result_Sets are content-free
    - **Property 14: Output and Result_Sets are content-free**
    - **Validates: Requirements 6.2, 6.3, 8.4, 8.5, 8.9, 10.7**
  - [~] 7.4 Write property test for Property 15: Comparing a Result_Set with itself is empty, and every difference is listed once
    - **Property 15: Comparing a Result_Set with itself is empty, and every difference is listed once**
    - **Validates: Requirements 6.4**
  - [~] 7.5 Write property test for Property 16: The baseline is the latest earlier Result_Set of the same spec and target
    - **Property 16: The baseline is the latest earlier Result_Set of the same spec and target**
    - **Validates: Requirements 6.6**

- [~] 8. Checkpoint - runner complete against the local stub, zero AWS calls
  - Run `scripts/tests/run-tests.sh` (including `shellcheck`) and `./gradlew :software:infra:aws:agent-orchestrator:test`.
    State plainly that these results prove the runner against a stub and say nothing about the deployed API.
  - Ensure all tests pass, ask the user if questions arise.

- [ ] 9. The six initial spec-02 scenarios
  - [~] 9.1 Author `scenarios/02-investigative-review-and-repair/01-flawed-question.json` to `06-invalid-request.json`
    - Reuse `scripts/demo-questions/04-flawed-distractor-aif.json` and `04c-clean-aif.json` verbatim as request bodies;
      add synthetic chunk text for scenario 02, the injected stem sentence for 04 (tag `injection`), the eight override
      fields for 05 and a body with no correct option for 06 (`expectInvalid`)
    - Expect blocks exactly as in `design.md` section 10: deterministic and model-dependent split, `safetyRelated` on 04,
      demo captions, "expected, not guaranteed" wording on every model-dependent `text`
    - Add stub rules for the six bodies under `scripts/tests/fixtures/stub/`
    - Confirm with `run-scenarios.sh --validate-only` and the Contract_Test (including validator verdicts: scenarios 01 to
      05 `Valid`, 06 `Invalid`)
    - _Requirements: 13.1, 13.2, 13.5, 13.6, 13.7, 7.1, 9.3, 9.4_
  - [~] 9.2 Run the six scenarios in all three modes against the local stub and record the outcome
    - Demo, postdeploy and regression, each labelled `LOCAL STUB`; the Result_Set is written to a temporary output root
      or removed afterwards, never committed as a result; note in the task log that this proves the runner and the
      scenario files, not the deployed system
    - _Requirements: 4.5, 5.4, 6.1, 10.8_

- [ ] 10. Hook scripts
  - [~] 10.1 Implement `scripts/lib/demo-state.sh`: spec selection, skip conditions, metadata, Hook_Lock
    - Tests first in `scripts/tests/test_demo_state.sh` in a temporary skeleton repository (copy of `scripts/`, fake
      `.kiro/specs`, `scenarios`, `git init`): spec selection by newest `tasks.md` among folders with scenarios and the
      `DEMO_SPEC` override; each of the five conditions alone; the unchecked-task pattern matches `- [ ]` and `- [-]`
      but not `- [ ]`; the cheap build check reads `build/test-results` XML and compares timestamps; the lock is a
      `mkdir` directory with `pid` and `startedEpoch`, stale by age or dead pid, removed by a trap on exit and on
      interrupt; metadata is written at start and only moved to `DEPLOY_FAILED`, `INTERRUPTED`, `UNVERIFIED` or `RECORDED`
    - _Requirements: 10.9, 11.3, 11.9, 11.11, 11.13_
  - [~] 10.2 Implement `scripts/hooks/demo-confirm.sh` (the `confirmCommand`)
    - Tests first in `scripts/tests/test_confirm.sh`: prints `{"skip": true}` for each skip condition; otherwise prints a
      JSON replacement question naming the Spec_Folder, the scenario count and the `POST /v1/inspections` count with the
      `yes` (`run: true`) and `no` (`run: false`) options, and mentions a dirty working tree; finishes quickly; invokes
      no model and no network; always valid JSON on stdout
    - _Requirements: 11.2, 11.3, 11.4, 12.5_
  - [~] 10.3 Write property test for Property 17: The skip decision is the disjunction of the five conditions
    - **Property 17: The skip decision is the disjunction of the five conditions**
    - **Validates: Requirements 11.3, 11.4, 12.5**
  - [~] 10.4 Write property test for Property 18: The lock is exclusive and recovers from staleness
    - **Property 18: The lock is exclusive and recovers from staleness**
    - **Validates: Requirements 11.9, 11.11**
  - [~] 10.5 Implement `scripts/hooks/verify-recording.sh`
    - Tests first in `scripts/tests/test_verify.sh`: passes when the transcript has each scenario heading and each result
      line and the cast (asciicast v2 and v3 line formats, output events joined with `jq`) has each heading; fails with
      `UNVERIFIED` and a non-zero exit when any is missing; never writes `RECORDED` itself
    - _Requirements: 10.4, 10.5_
  - [~] 10.6 Write property test for Property 19: A recording missing an expected line is never marked done
    - **Property 19: A recording missing an expected line is never marked done**
    - **Validates: Requirements 10.4, 10.5**
  - [~] 10.7 Implement `scripts/hooks/demo-run.sh`
    - Modes `--from-stop`, `--spec <folder>` (prints the plan and asks for `yes` unless `--yes`) and
      `--from-request-files` (scans `docs/demo/*/RUN_REQUEST`, deletes each after reading, ignores stdin)
    - Flow per `design.md` section 8: re-check the skip conditions, acquire the lock, `--prereqs-only --record`, write
      metadata `STARTED` with commit and UTC, `./deploy.sh --yes` with its output to the terminal only, stop on a
      non-zero exit with `DEPLOY_FAILED`, refuse a loopback API URL, `asciinema rec` around
      `run-scenarios.sh --mode demo --pause-seconds 4 --transcript`, `agg` to GIF and `ffmpeg` GIF to MP4 when `--mp4`,
      `verify-recording.sh`, then `RECORDED` or `UNVERIFIED`, lock released by trap
    - Read `asciinema rec --help` and `agg --help` for the installed versions and use only flags they list
    - Tests first in `scripts/tests/test_demo_run.sh` in a skeleton repository with shim `deploy.sh`, `asciinema`, `agg`,
      `ffmpeg` on `PATH`: yes path writes outputs only under `docs/demo/<spec>/<commit>/`; deploy failure runs no
      scenario, leaves no marker and removes the lock; interruption removes the lock and writes `INTERRUPTED`; an existing
      recording for another commit is byte-identical afterwards; a `RECORDED` marker for the commit skips; no resource is
      deleted and no teardown command exists in the script
    - _Requirements: 10.1, 10.2, 10.9, 11.6, 11.7, 11.8, 11.9, 11.10, 11.11, 11.12, 11.13, 12.3_
  - [~] 10.8 Attempt one local recording of a stub run and report the result honestly
    - Using the `asciinema` flags read in 10.7, record `run-scenarios.sh --mode demo` against the stub into a temporary
      folder (never `docs/demo`), convert with `agg`, run `verify-recording.sh`; if `asciinema` needs a terminal this
      environment lacks, record that outcome instead of claiming success; delete the temporary files afterwards
    - _Requirements: 10.4, 10.5_

- [ ] 11. Hook files
  - [~] 11.1 Create `.kiro/hooks/demo-offer.json` and `.kiro/hooks/demo-manual.json`
    - `demo-offer.json`: trigger `Stop`, command action `scripts/hooks/demo-run.sh --from-stop`, `timeout` 3600 (labelled
      a proposal), `confirm` with the static question, `confirmCommand` `scripts/hooks/demo-confirm.sh`, and a `yes`
      option with `run: true` and a `no` option with `run: false`; `confirm` sits at hook level beside `action`
    - `demo-manual.json`: `"enabled": false`, trigger `PostFileSave`, matcher `^docs/demo/[^/]+/RUN_REQUEST$`, command
      `scripts/hooks/demo-run.sh --from-request-files`; no `Stop` trigger
    - Smoke test `scripts/tests/test_hooks.sh`: both files are valid JSON with `version` `v1`; both call `demo-run.sh`;
      the `confirmCommand` path exists and is executable; the manual hook has no `Stop` trigger; the existing hook files
      in `.kiro/hooks/` are unchanged
    - State in the file `description` that `confirm` behaviour in this IDE is documented, not yet verified
    - _Requirements: 11.1, 11.2, 11.5, 12.2, 12.3_

- [ ] 12. Documentation
  - [~] 12.1 Add a "Scenario runner and demo" section to `docs/testing.md`
    - The schema and closed assertion set, the three modes, exit codes, the Run_Cap, Run_Timeout and poll interval
      **labelled proposals pending confirmation**, the Prerequisites_Check, content-free behaviour, the Result_Set and
      rolling baseline, the hook flow, and a verified-versus-unverified table: locally verified (stub-backed runner,
      validators, properties) against unverified (live API behaviour, SigV4 acceptance by API Gateway, the `confirm`
      block in the IDE, real run time, cost)
    - State the difference between this runner and AgentCore Evaluations, and that a live failure is written to
      `docs/failure-log.md` before it is fixed, with measured or `unavailable` cost
    - Leave the hook verification result as "unverified" with a placeholder for the date and observation
    - _Requirements: 12.4, 14.1, 14.2, 14.3, 14.4, 14.5_
  - [~] 12.2 Update `README.md`, `docs/demo/RECORDING.md` and the pre-publication notes
    - `README.md`: a short "Scenario runner" section with the three commands and the local-stub dry run
    - `docs/demo/RECORDING.md`: a one-line pointer at the top to the runner, leaving the manual guide intact
    - Add `scenarios/` and `docs/demo/` to the pre-publication scan list in `docs/delivery-plan.md`
    - _Requirements: 14.1, 14.6_

- [ ] 13. Final local verification
  - [~] 13.1 Run the full local suite and fix what it finds
    - `shellcheck --shell=bash` over every script, `scripts/tests/run-tests.sh`, `./gradlew testLocal` and
      `./gradlew build`; confirm `git status` shows no change to `scripts/post-deploy-test.sh`, `deployment/`, `deploy.sh`
      or any file under `software/` main source sets; `sam validate --lint` is not needed because the template is untouched
    - _Requirements: 2.8, 8.7, 9.1_

- [~] 14. Final checkpoint - local work complete, nothing deployed
  - Ensure all tests pass, ask the user if questions arise.
  - State explicitly in the hand-off: nothing is deployed, no AWS write call and no model call was made, the live
    behaviour of the runner, the API, the agent and the hook `confirm` block is unverified, and tasks 15.1 and 15.2 have
    not been run.

- [ ] 15. Manual and approval-gated steps (never run by run-all-tasks)
  - [~] 15.1 MANUAL, needs the user in the Kiro IDE: verify the hook behaviour (OD-5)
    - The user, in the IDE, with a harmless `confirmCommand` and a `command` that only appends a line to a temporary
      file, observes and reports: does the `confirm` prompt appear on `Stop`; does `{"skip": true}` suppress it; does a
      replacement question show; does a non-zero `confirmCommand` fall back to the static question; how often `Stop`
      fires in a normal session; does a `PostFileSave` hook fire for a `RUN_REQUEST` file created in the IDE
    - Record the result in `docs/testing.md` as **verified** or **unverified**, with the date and the observed
      behaviour, only after it is observed. If `confirm` does not behave as documented, keep `demo-manual.json` as the
      supported path and say so
    - This task must not be marked done by an agent on the user's behalf
    - _Requirements: 12.1, 12.2, 12.4_
  - [~] 15.2 APPROVAL-GATED, needs the user's explicit approval: first live deploy and recorded demo
    - Do not run until the user has confirmed the OD-3 numbers (cap, per-inspection timeout, Run_Timeout, poll interval)
      and approved one deploy and one demo run. Then run `scripts/hooks/demo-run.sh --spec 02-investigative-review-and-repair`
      from a terminal, or answer yes to the hook
    - Afterwards: record measured latency and `unavailable` cost, record any misbehaviour in `docs/failure-log.md`
      **before** fixing it, run the regression mode once for a first Result_Set, and leave the stack deployed (OD-4);
      teardown is a separate approval
    - Until this task is done by the user, every statement about live behaviour stays "unverified"
    - _Requirements: 8.1, 8.3, 10.4, 10.9, 11.6, 11.8, 11.12, 14.3, 14.4_

## Notes

- Property-test sub-tasks are required, not optional: they are local, zero-cost and guard the exit-code, content-free,
  baseline, skip and lock invariants. Each carries its property number and requirements.
- Property tests for shell logic are `jqwik` tests that call the shell functions through `ShellBridge`; they skip with a
  reported reason when `bash`, `jq` or `python3` is missing, and a skip is never counted as a pass.
- The only optional (`*`) tasks are 15.1 and 15.2. They are manual or approval-gated, and an orchestrator that runs all
  tasks must leave them open.
- Open decisions carried forward: OD-3 numbers are proposals to confirm; OD-4 leaves the stack deployed; OD-5 stays
  unverified until task 15.1. Design interpretation D7 (per-commit output subfolders) needs the user's confirmation.
- The Contract_Test loader lives in the `agent-orchestrator` test source set. Moving it to a shared test-fixtures
  source set for Feature 3 is a recorded follow-up, not part of this plan.
- Tasks that edit `scripts/run-scenarios.sh` (2.2, 4.1, 4.2, 6.1, 6.3, 7.2) are in separate waves.

## Task Dependency Graph

```json
{
  "waves": [
    { "id": 0, "tasks": ["1.1"] },
    { "id": 1, "tasks": ["1.2", "1.3", "2.1"] },
    { "id": 2, "tasks": ["2.2", "2.3", "3.1", "3.2"] },
    { "id": 3, "tasks": ["2.4", "2.5", "2.6", "2.7", "4.1", "5.1", "7.1", "10.1", "10.5"] },
    { "id": 4, "tasks": ["4.2", "5.2", "7.4", "7.5", "10.2", "10.4", "10.6"] },
    { "id": 5, "tasks": ["4.3", "5.3", "5.4", "5.5", "5.6", "5.7", "5.8", "5.9", "6.1", "10.3"] },
    { "id": 6, "tasks": ["6.2", "6.3", "10.7"] },
    { "id": 7, "tasks": ["6.4", "7.2", "11.1"] },
    { "id": 8, "tasks": ["7.3", "9.1"] },
    { "id": 9, "tasks": ["9.2", "10.8"] },
    { "id": 10, "tasks": ["12.1", "12.2"] },
    { "id": 11, "tasks": ["13.1"] },
    { "id": 12, "tasks": ["15.1"] },
    { "id": 13, "tasks": ["15.2"] }
  ]
}
```
