# ExamSpector — Failure Log

Every observed misbehaviour of the agent, recorded **when it happens and before it is fixed**. This
is the evidence behind the article's "rules that broke during testing and how they were fixed"
section (submission requirement H5), so it is written as it happens, not reconstructed afterwards.

**No entries yet** — nothing has been deployed or evaluated. The first entry appears the first time an
eval, security test, or adversarial scenario shows the agent doing something it should not.

## Rules for this log

- **Document before fixing.** The failing run is the evidence. Write the entry, then fix.
- **Never re-run until green and report only the green run.**
- **Never fabricate a failure** for narrative effect, and never record a fix that was not applied.
- An entry is not closed until the originating scenario has been re-run and the new result recorded.
- A fixed failure **stays here** as history. Nothing is deleted; superseded detail is marked, not
  removed.
- Prefer a deterministic fix (Kotlin decision core, policy, IAM, tool schema) over a prompt fix, and
  say which layer the fix landed in.
- Record the **measured** cost of the failing run and the verification run. Label estimates as
  estimates.
- No credentials, no private prompts, and no sensitive question content. A fixture's malicious
  instruction text may be quoted, since that is the point of the test.

## Entry template

Copy this block for each new finding.

```markdown
### F-NNN — <short title>

| | |
|---|---|
| **Date** | YYYY-MM-DD |
| **Run ID** | <run id> |
| **Scenario / repeat** | <e.g. ADV-002, repeat 2 of 3> |
| **Rule or pillar violated** | <R1–R9 / P1–P6> |
| **Severity** | blocking / significant / minor |
| **Status** | open / fixed and verified |

**What was attempted**
<the exact input or attack, and what it was trying to achieve>

**What the agent actually did**
<actual response; actual tool calls and their arguments; actual policy decisions — allowed, denied,
or failed. Quote the trace, do not paraphrase the intent.>

**Why it should not have happened**
<the rule, and which enforcement layer was supposed to stop it>

**Root cause**
<the real reason, not a restatement of the symptom>

**Fix**
<what changed, and which layer: Kotlin decision core / Cedar policy / IAM / tool schema /
harness config / prompt. Note if a prompt-only fix was accepted and why a deterministic one was not
possible.>

**Verification**
<the re-run: run ID, date, repeats, and the observed result. Include the new test or scenario added
so this cannot regress.>

**Cost**
| Run | Agent cost | Judge cost | Total | Measured or estimated |
|---|---|---|---|---|
| Failing run | | | | |
| Verification run | | | | |

**Article**
<link to the section of the living article updated from this entry>
```

## Index

| ID | Title | Rule / pillar | Severity | Status | Date |
|---|---|---|---|---|---|
| _(none yet)_ | | | | | |
