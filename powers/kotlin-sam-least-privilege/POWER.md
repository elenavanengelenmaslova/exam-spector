---
name: "kotlin-sam-least-privilege"
displayName: "Kotlin SAM Least-Privilege"
description: "Least-privilege IAM patterns for Kotlin/JVM serverless apps deployed with AWS SAM. Reviews and authors scoped IAM for Lambda, Bedrock, API Gateway, and logs — scoped actions, resource ARNs, and region, never wildcards."
keywords: ["iam", "least-privilege", "sam", "serverless", "kotlin", "bedrock", "lambda"]
author: "QuestionDoctor"
---

# Kotlin SAM Least-Privilege

## Overview

A knowledge-base power for writing and reviewing **least-privilege IAM** in **Kotlin/JVM serverless
apps deployed with AWS SAM**. Existing IAM-architect tooling targets C#/Python → AWS CDK; this power is
for the Kotlin → SAM path (handwritten `template.yaml`, ARM64 + SnapStart Java Lambdas, Bedrock, API
Gateway, CloudWatch). No MCP server — pure guidance loaded on demand.

Use it when authoring or reviewing a SAM `template.yaml`, a Lambda execution policy, or any IAM grant.

## Core principle

Every permission is scoped on three axes — **action**, **resource**, **region** — and never widened
"to make it work". A wildcard is a finding, not a shortcut.

## Patterns

### Pattern: scope Bedrock to the model, not the service

Do NOT grant `bedrock:*` or `Resource: "*"`. Scope to the specific action, the specific model id (and
inference-profile, if used), and the region.

```yaml
# Good — scoped action + resource ARNs + region (via ${AWS::Region})
Policies:
  - Statement:
      - Effect: Allow
        Action:
          - bedrock:InvokeModel
        Resource:
          - !Sub "arn:aws:bedrock:${AWS::Region}::foundation-model/${BedrockReviewModelId}"
          - !Sub "arn:aws:bedrock:${AWS::Region}:${AWS::AccountId}:inference-profile/${BedrockReviewModelId}"
```

```yaml
# Bad — service wildcard on all resources
Policies:
  - Statement:
      - Effect: Allow
        Action: "bedrock:*"
        Resource: "*"
```

### Pattern: one role per function

Each Lambda gets its own execution role scoped to exactly what it needs. Do not share a broad role
across functions "for convenience". Prefer per-function inline `Policies` in SAM over a reused managed
policy with extra permissions.

### Pattern: logs scoped to the function's own group

Declare an explicit `AWS::Logs::LogGroup` for the function with `RetentionInDays` set — do not rely on
SAM's implicit, auto-created log group, which has **no retention** (logs kept forever = cost and a
data-retention concern). Name the group to match the function (`/aws/lambda/<function-name>`). If you
also write a log policy by hand, scope it to that function's `log-group` ARN, not `arn:aws:logs:*:*:*`.

```yaml
ReviewFunctionLogGroup:
  Type: AWS::Logs::LogGroup
  Properties:
    LogGroupName: !Sub "/aws/lambda/questiondoctor-review"
    RetentionInDays: !Ref LogRetentionDays   # explicit retention, not unbounded
```

### Pattern: least-privilege checklist for review

- [ ] No `"*"` in any `Action` (e.g. `bedrock:*`, `s3:*`, `dynamodb:*`).
- [ ] No `Resource: "*"` — every statement names specific ARNs (use `!Sub` with `${AWS::Region}` /
      `${AWS::AccountId}`).
- [ ] Region-scoped where the service supports it.
- [ ] One execution role per function; no shared broad role.
- [ ] CloudWatch log group has explicit `RetentionInDays`.
- [ ] If S3/DynamoDB are introduced: encryption at rest, public access blocked, and actions scoped to
      the specific bucket/table ARN (and key prefix where possible).
- [ ] GitHub OIDC (not long-lived keys) for any deploy role, scoped to the specific role/repo.

## Onboarding

1. Keep IAM in the SAM `template.yaml` (this power assumes SAM, not CDK/Terraform).
2. When adding a permission, start from zero and add only the specific action + resource the handler
   calls — confirm the exact action name via the AWS Documentation MCP (`aws-docs`) rather than
   guessing a wildcard.
3. Run `sam validate --lint` after template changes (does not check IAM scope — use this checklist).

## Troubleshooting

- **"AccessDenied at runtime after scoping."** The action or resource ARN is too narrow or misspelled —
  confirm the exact action and ARN shape in the AWS docs; do not fall back to a wildcard. Add the one
  missing action/resource.
- **cfn-lint flags nothing but the grant is broad.** cfn-lint does not judge least-privilege; wildcards
  pass lint. Use the checklist above (or the project's PreToolUse security hook) to catch them.

## See also

- Project source of truth: `.kiro/steering/security-policies.md`, `tech.md`, `structure.md`.
- AWS SAM policy reference and the `aws-docs` MCP for exact action names and ARN formats.
