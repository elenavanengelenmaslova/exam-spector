# Implementation Plan: Response Streaming (SSE)

> **PLACEHOLDER — DEFERRED.** Not scheduled. Blocked on D10. Pick this up after the buffered
> inspection endpoint ships in Feature 2.

## Tasks

- [ ] 1. Dependency and packaging
  - [ ] 1.1 Confirm and pin the `streaming-sse` / `streaming-core` versions (D10)
  - [ ] 1.2 Gradle `Zip` task producing `lib/<jar>`
  - [ ] 1.3 Switch the function's `CodeUri` to the zip; update the build-artifact check
  - [ ] 1.4 Add the `-javaagent` flag to `JAVA_TOOL_OPTIONS`
    - _Requirements: TBD_

- [ ] 2. Streaming handler
  - [ ] 2.1 Validate fully before opening the stream
  - [ ] 2.2 Emit the inspection SSE event sequence
  - [ ] 2.3 Fail safe to buffered when the patch did not apply
  - [ ] 2.4 Keep 400/413/500 on the buffered path with the uniform error shape
    - _Requirements: TBD_

- [ ] 3. Priming
  - [ ] 3.1 Prime the SSE encoder and the metadata serializer
  - [ ] 3.2 Wiring test for the construction site, separate from the behaviour test
    - _Requirements: TBD_

- [ ] 4. Tests
  - [ ] 4.1 Wire-level assertions against a local HTTP server (streaming response mode, prelude
        content type, chunked transfer encoding)
  - [ ] 4.2 Assert no padding or pacing class exists
  - [ ] 4.3 API contract test for the SSE endpoint
    - _Requirements: TBD_

- [ ] 5. Measure and document _(costs money; requires approval)_
  - [ ] 5.1 Measure time-to-first-byte and total against the buffered baseline
  - [ ] 5.2 Confirm CRaC hooks still fire in the deployed function
  - [ ] 5.3 Record measured numbers; add the comparison to the article
    - _Requirements: TBD_
