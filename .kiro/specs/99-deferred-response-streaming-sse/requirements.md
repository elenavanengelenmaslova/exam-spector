# Requirements Document

> **PLACEHOLDER — DEFERRED.** Not scheduled. Captured so the design is not lost. The inspection
> endpoint ships as buffered JSON in Feature 2; this is picked up afterwards. Blocked on D10 (the
> streaming library version to pin).

## Introduction

Add progressive Server-Sent Events to the inspection endpoint. An agent run makes several tool calls
and several model calls, so a buffered response leaves the caller waiting with no feedback for the
whole run.

The technique is already proven and published in `aws-lambda-streaming-jvm-runtime`: a `-javaagent`
that suppresses the runtime interface client's duplicate response post, leaving AWS's invocation loop
and its CRaC/SnapStart coordination intact. This feature **integrates that library**; it does not
reinvent the technique.

## Requirements

### Requirement 1: Stream inspection progress as it happens

**User Story:** As an integrator, I want to show progress during a long agent run, so that my users
are not staring at a spinner.

#### Acceptance Criteria

_TBD. Must cover: SSE events for per-dimension review assessments, investigation progress, the
proposal and the final verdict; event ordering; and a terminal event that distinguishes completion
from truncation._

### Requirement 2: Integrate the published streaming libraries

**User Story:** As the maintainer, I want the proven implementation reused, so that the known traps
stay solved.

#### Acceptance Criteria

_TBD — blocked on D10. Must cover: pinned `streaming-sse` and `streaming-core` versions; the
`-javaagent` flag in `JAVA_TOOL_OPTIONS`; a Gradle `Zip` package carrying `lib/<jar>` (a bare-jar
`CodeUri` cannot work); and no Lambda layer, custom runtime or exec wrapper._

### Requirement 3: Fail safe when the patch does not apply

**User Story:** As an operator, I want a runtime change to degrade rather than break, so that an AWS
update cannot take the endpoint down.

#### Acceptance Criteria

_TBD. Must cover: checking whether the patch applied; refusing to stream when it did not; falling
back to the buffered response; and never risking a duplicate response post._

### Requirement 4: Commit the status only after validation

**User Story:** As an integrator, I want errors to arrive as proper HTTP errors, so that my client can
handle them normally.

#### Acceptance Criteria

_TBD. Must cover: all validation completing before the stream opens; 400/413/500 on the buffered path
with the uniform error shape; and the fact that the status is committed once metadata reaches the
wire._

### Requirement 5: Preserve SnapStart priming

**User Story:** As an operator, I want streaming not to cost me the cold-start work, so that the two
optimisations coexist.

#### Acceptance Criteria

_TBD. Must cover: CRaC hooks still firing with the agent in place; priming the SSE encoder and the
metadata serializer; and the fact that the transport itself cannot be primed because there is no
invocation id during the snapshot phase._

### Requirement 6: No response padding, ever

**User Story:** As the maintainer, I want the superseded workaround kept out, so that a known-worse
approach cannot creep back in.

#### Acceptance Criteria

_TBD. Must cover: no padding or pacing classes; and a test or review check that none are introduced.
Rationale: padding was measured at roughly 1,280 times more bytes on the wire for a first byte about
44 times later, and the padding classes were deleted upstream rather than deprecated._
