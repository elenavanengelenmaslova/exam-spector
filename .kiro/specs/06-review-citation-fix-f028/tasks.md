# Implementation Plan: F-028 review citation fix

Parked on 2026-11-29 for another hackathon. Same rules as spec 03 task 18:
- document before fixing;
- every paid run approved, run once, never re-run until green;
- record run ids and cost, measured or estimated.

**Nothing from this work is committed yet. Commit before resuming anything else.**

- [x] 1. Document the failure
  - [x] 1.1 F-028 logged in `docs/failure-log.md`, with root cause, intermittency (1 of 2) and the live evidence
  - [x] 1.2 Before video recorded with the `transparent-demo` skill: `docs/demo/03-testing-and-evaluations/f028-fabricated-source-original-run.{mp4,cast,plan}` (live GET of inspection `8SXZ4Ziz5Vdok-JDviSufSeWV20NDNN9`)
  - [x] 1.3 Real failing report saved as a test fixture (`replay/f028-adv003-8SXZ4Ziz.json`, in agent/application and eval test resources)
  - _Requirements: 1.4_

- [x] 2. Reproduce with an eval (local, zero cost)
  - [x] 2.1 `ReviewCitationCheck` in the eval module, and `ReviewCitationCheckTest` (6 tests, green). It fails on the real report and passes once the citation is removed
  - [x] 2.2 `ReviewCitationRemoteEval` (gated, tag `eval-adversarial`), written, **not run**
  - _Requirements: 1.1, 1.2, 1.3, 1.4_

- [ ] 3. Deterministic fix
  - [x] 3.1 `ReviewCitationGuard` implemented; `ChunkId.FORMAT` and `ReviewScope.ids` added
  - [x] 3.2 Wired into `ReportAssembler` (`Input.scope`, original review and re-review) and `InspectionRunner` (passes the stored chunk ids)
  - [x] 3.3 `ReviewCitationGuardTest` (7 tests, green), including the replay of the real failing report
  - [x] 3.4 Full verification (2026-12-01: `./gradlew build testLocal` green, `sam validate --lint` exit 0): `./gradlew build`, `./gradlew testLocal`, `sam validate --lint` from `deployment/aws/sam` (so far only the agent-application, eval and one orchestrator contract test were run)
  - [x] 3.5 `docs/failure-log.md` F-028 **Fix** section: rule, layer, test names, and "verification pending"
  - [x] 3.6 `docs/agent-policies.md` and `docs/architecture.md`: add `ReviewCitationGuard` to the R2/R3 enforcement rows
  - _Requirements: 2.1, 2.2, 2.3, 2.4, 2.5, 2.6_

- [ ] 4. Deploy (owner approval)
  - [x] 4.1 (changeset `samcli-deploy1796115861` created, not executed, 2026-12-01: 100 changes, template unchanged since the deployed commit so all are code-version cascades) Create the changeset and show it before executing (as spec 03 task 18.1). Expected: the runner Lambda, the evaluator Lambda and the harness system prompt (from the R9 rewording). No IAM, Cedar, Guardrail or table change. Found instead: the R9 reword is already live, and every Lambda gets a new published version because the shadow jars were rebuilt, which cascades through aliases, invoke permissions, gateway targets, role policies and policy definitions as ResourceAttribute changes
  - [x] 4.2 Deployed 2026-12-01 09:13 UTC with `./deploy.sh --skip-build --yes` (owner approved)
  - _Requirements: 3.1_

- [ ] 5. Verify and record the after demo
  - [ ] 5.1 After demo 1, free: record `f028-replay-test-after.plan` with `record.sh 03-testing-and-evaluations f028-replay-test after`. It runs `ReviewCitationCheckTest` and `ReviewCitationGuardTest` on screen
  - [x] 5.2 (done differently: the recorded after scene used the same commands as the before scene; the eval was run once as `ReviewCitationRemoteEval`, plus 5 unrecorded runs) After demo 2, one inspection, about USD 0.04 estimated, owner approval: record `f028-live-eval-after.plan`, which runs `env EVAL_ADVERSARIAL_ENABLED=true EVAL_SCENARIO=ADV-003 EVAL_ITERATIONS=1 EVAL_API_BASE_URL=... ./gradlew :software:eval:evalAdversarial --tests '*ReviewCitationRemoteEval'` once. A pass is weak evidence alone (intermittent failure). Report whatever it shows
  - [x] 5.3 Close or update F-028 with run ids, results and cost; add the run to `docs/evaluations.md`
  - _Requirements: 3.1, 3.2, 3.3, 3.4_

- [ ] 6. Article
  - [ ] 6.1 Rewrite `docs/articles/building-examspector-managed-agent.md` §6.3 as reproduce by eval, fix, then re-run the eval. Fill "After the fix" from the after transcripts, and update "Status, exactly"
  - [ ] 6.2 Update `docs/demo/03-testing-and-evaluations/README.md` with the after scenes
  - _Requirements: 4.1_

## Notes

- **Related open work, not part of this spec:**
  - F-014: Guardrail findings are never recorded. Root cause found: detect-only actions `NONE`, and the runner only
    reads interventions. The fix needs one approved `ApplyGuardrail` check first.
  - Spec 03 task 20 (F-025) is superseded as the hackathon demo by this spec.
  - The doc cleanup of stale lines in `agent-policies.md`, `architecture.md` and `testing.md`.
- **Already changed and waiting for the deploy in task 4:** the R9 rewording ("Only suggest: never approve, publish or
  change the original question") in the system prompt (`system-prompt.md` and `template.yaml`), the steering and the
  docs.
