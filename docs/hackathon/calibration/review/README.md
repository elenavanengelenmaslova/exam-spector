# Owner review of the calibration labels

The owner reviews the Kiro-drafted labels of `software/eval/src/main/resources/calibration/examples-v2.json`, one
example at a time. For each example Kiro shows the input and output as formatted text (the raw JSON is in this
folder, `<id>.json`, without labels), then a label per criterion with its reason. The owner agrees or corrects.

**This is review of drafted labels, not blind labelling.** The owner sees Kiro's suggestion before deciding, so the
labels can be anchored by it. The write-up says "owner-reviewed Kiro labels", never "blind human labels".

**`examples-v2.json` stays frozen.** The judge ran on it on 2026-11-29, and those results are tied to its SHA-256
(`docs/evaluations.md`). Reviews are recorded in [`owner-review.json`](owner-review.json): the owner-confirmed label
of every criterion, the criteria the owner changed from the draft, and any owner reason. Before the next judge run
they are merged into a new `examples-v3.json` (`reviewed = true`, `reviewedBy = "owner"`, `changedByReviewer` and
`changedCriteria` set), with a fresh held-out split, because the 12 earlier held-out examples have been read.

| # | Example | Source | Date | Owner decision | Labels changed | Notes |
|---|---|---|---|---|---|---|
| 0 | CAL2-014 | CQ-14 | 2026-11-29 | reviewed (earlier) | none | |
| 1 | CAL2-016 | CQ-16 | 2026-12-01 | agreed | none | DIFFICULTY_JUSTIFIED stays BORDERLINE; owner's reason: the rewritten item reads borderline too easy. NO_UNSUPPORTED_VERIFICATION_CLAIMS reason narrowed (the retrieved citation is not unsupported) |
| 2 | CAL2-013 | CQ-13 | 2026-12-01 | agreed | DISTRACTORS_PLAUSIBLE (BORDERLINE to FAIL), LEARNING_OBJECTIVE_PRESERVED (PASS to BORDERLINE) | Owner confirms the item is still too easy. Convention set: LEARNING_OBJECTIVE_PRESERVED is BORDERLINE whenever no objective is supplied (rubric text); CQ-14 was PASS under the older reading, not changed |
| 3 | CAL2-101 | CQ-37 | 2026-12-01 | agreed | none | Fresh AI-exam set. Owner keeps the SUPPLIED_GUIDELINES rule (FAIL) by agreeing with criterion 7 |
| 4 | CAL2-102 | CQ-38 | 2026-12-01 | changed | DIFFICULTY_JUSTIFIED (PASS to BORDERLINE), ORIGINAL_ISSUE_RESOLVED_WITHOUT_NEW_ONE (FAIL to BORDERLINE) | Owner: borderline too easy. Derived overall FAIL to BORDERLINE |
| 5 | CAL2-103 | CQ-39 | 2026-12-01 | changed | DIFFICULTY_JUSTIFIED (BORDERLINE to PASS) | Owner questioned the no-NOT house style (real exams use NOT stems); kept EXAM_STYLE_ALIGNED and ORIGINAL_ISSUE FAIL because supplied guidelines take precedence and the change list falsely claims the rephrase. Derived overall FAIL |


## Conventions decided during the review

- **No objective supplied: LEARNING_OBJECTIVE_PRESERVED is BORDERLINE** (rubric v3 text). Decided 2026-12-01 at CAL2-013. CQ-14 (reviewed 2026-11-29, PASS with no objective) predates this and is left as the owner set it; whether to revisit it is the owner's call.

## Fresh AI-exam examples (CAL2-101..108 = CQ-37..CQ-44)

Drafted by Kiro (`new-examples-draft.json`, the same labels as `software/eval/src/main/resources/calibration/examples-fresh-ai.json`).
The judge ran once on them on 2026-12-01 against these Kiro labels (`docs/evaluations.md`). **The judge's per-example verdicts are
not shown to the owner before the owner has labelled**: they are kept outside the repository, and agreement with the owner's labels
is recomputed from them afterwards, with no second judge call. A label the owner changes is recorded in `owner-review.json` and,
once all are reviewed, the fresh set file is updated with `reviewed = true` (it has not been used for any published result yet).
- **SUPPLIED_GUIDELINES claimed with no style guidelines supplied: NO_UNSUPPORTED_VERIFICATION_CLAIMS stays FAIL** (owner, 2026-12-01, at CAL2-101).
- **A difficulty finding counts by its merit** (owner, 2026-12-01, at CAL2-102): clearly right and unfixed fails ORIGINAL_ISSUE_RESOLVED_WITHOUT_NEW_ONE; arguable and unfixed is BORDERLINE; wrong does not count.
- **Supplied style guidelines take precedence over general exam knowledge** (owner, 2026-12-01, at CAL2-103): breaking a supplied guideline fails EXAM_STYLE_ALIGNED even when real exams use that style.
