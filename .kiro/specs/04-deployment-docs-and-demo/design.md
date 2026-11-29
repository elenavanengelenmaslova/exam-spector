# Design Document

> **PLACEHOLDER.** Written once Features 1–3 land and there are real results to document.

## Overview

Feature 4 deploys the stack, verifies enforcement against the live agent, and produces the
documentation and demonstration material. Authoritative inputs:

- `#[[file:../../../docs/hackathon-requirements.md]]` — the H1–H7 traceability matrix
- `#[[file:../../../docs/agent-policies.md]]` — the rule set to verify against reality
- `#[[file:../../../docs/failure-log.md]]` — the failure evidence the article draws on

**Nothing in this feature runs without explicit approval.** Deployment creates billable resources and
the remote eval batches cost money.

## Sections to write

- **Deployment** — `deploy.sh` adaptation, stack isolation verification, first-deploy checklist.
- **Enforcement validation** — running the adversarial suite against the live stack and confirming
  each block appears as a policy decision in telemetry, not a verbal refusal.
- **Guardrail threshold calibration** — collecting the `ConfidenceScore` distribution in `LOG_ONLY`
  and promoting the policy to `ACTIVE`.
- **Documentation** — bringing `architecture.md` and `testing.md` in line with the implementation;
  writing `evaluations.md` from real results; writing the hackathon write-up as `docs/articles/building-examspector-managed-agent.md` (replaces `hackathon-submission.md`).
- **Article completion** — filling the living article's TODOs from measured results.
- **Demonstration** — screenshots, optional recording, repository publication.
