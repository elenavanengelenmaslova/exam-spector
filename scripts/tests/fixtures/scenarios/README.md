# Shared scenario fixtures

Used by both the Kotlin Contract_Test and `run-scenarios.sh --validate-only`. All content is synthetic; the
access-key, ARN, account-id and URL strings are deliberately fake.

- `valid/*.json`: every file must be accepted. `minimal.json`, one `kind-<kind>.json` per assertion kind,
  `reviews-path.json` and `explicit-get-step.json`.
- `invalid/<rule>.json`: a single file, minimal scenario plus exactly one mutation, named for the rule it breaks.
  Both validators must reject it and name the file and the offending field. Single files are not subject to the
  `NN-name.json` file-name rule.
- `invalid/<rule>/`: a directory is one Spec_Folder-like unit, loaded together, for rules that need several files:
  `duplicate-id`, `duplicate-nn`, `bad-file-name`, `more-than-six-scenarios`, and `unmatched-spec-folder`
  (the directory name is taken literally as a Spec_Folder with no match under `.kiro/specs`).
  Files inside follow `NN-name.json`, except in `bad-file-name`.
