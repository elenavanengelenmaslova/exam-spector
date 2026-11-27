# Design Document

> **PLACEHOLDER — DEFERRED.** Not scheduled. The inspection endpoint ships as buffered JSON first;
> this spec is picked up afterwards.

## Overview

Add progressive Server-Sent Events to `POST /v1/inspections` so a caller sees review assessments,
investigation progress, the proposal and the final verdict as they happen rather than after the whole
agent run.

Authoritative inputs:

- `#[[file:../../../docs/architecture.md]]` — §6 "Streaming", which records the technique and its
  consequences
- `.kiro/steering/tech.md` — the "Response streaming (SSE)" conventions
- The upstream implementation and measurements in `aws-lambda-streaming-jvm-runtime`

## The constraint this design exists to solve

The managed JVM runtime emits a response only when the handler returns, so no handler-side library
can stream. The shipped solution is a `-javaagent` that suppresses the runtime interface client's
duplicate response post, leaving AWS's invocation loop — and therefore CRaC/SnapStart coordination —
intact. Reuse `nl.vintik:streaming-sse` and `nl.vintik:streaming-core` rather than reimplementing it.

## Sections to write

- **Library integration** — dependency pinning (D10), the `-javaagent` flag, and the `isPatched()`
  fail-safe that refuses to stream when the patch did not apply.
- **Packaging** — the Gradle `Zip` task producing `lib/<jar>`, and the `CodeUri` change it forces.
- **Event model** — the SSE event types the inspection flow emits and their ordering.
- **Validation before commit** — keeping 400/413/500 on the buffered path, since the status commits
  when metadata reaches the wire.
- **Priming** — what can be primed (SSE encoder, metadata serializer) and what cannot (the transport,
  which needs a real invocation id).
- **Testing** — wire-level assertions against a local HTTP server; bytecode-transform verification
  through a real class load.
- **Hard exclusion** — no response padding. It was measured as strictly worse and deleted upstream.
