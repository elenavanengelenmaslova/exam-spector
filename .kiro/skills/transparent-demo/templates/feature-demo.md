# Feature demo: <NN> <Feature title>

Spec: [`.kiro/specs/<NN-feature>/`](../../../.kiro/specs/<NN-feature>/). Every scene is a real terminal recording made
with the `transparent-demo` skill: every command shown exactly as it ran, no credentials, and no pre-written results.
Each scene has its own plan, video and a markdown quoted from its transcript.

**What this feature delivers:** <one paragraph, from the spec's requirements; name the requirement numbers>

## Scenes

| # | Scene | Shows | Requirement | Status | Cost |
|---|---|---|---|---|---|
| 1 | <scene title> | <what a viewer sees happen, without stating a result> | Req <n> | not recorded | free / <estimate, labelled> |

Status is real: a scene is "recorded" only when its video, plan, SHA-256s and scene markdown exist in this folder.

## Scene <n>: <title> (recorded)

<Key values quoted from the scene transcript, naming the command that printed them. Link the scene markdown.>

## Scene <n>: <title>, before and after

Both recordings run the same plan commands (`record.sh` checks this). Values are quoted from each transcript.

| Field | Before ([`<scene>-before.md`](<scene>-before.md)) | After ([`<scene>-after.md`](<scene>-after.md)) |
|---|---|---|
| Inspection | `<id>` | `<id>` |
| <field> | `<quoted>` | `<quoted>` |

<One sentence on what changed between the two, only as far as the two transcripts show it.>

## Recording the remaining scenes

```bash
# setup, before recording, off screen; the variables are never printed
eval "$(aws configure export-credentials --format env)"
export API="$(aws cloudformation describe-stacks --stack-name <stack> --query "Stacks[0].Outputs[?OutputKey=='<key>'].OutputValue" --output text)"
bash .kiro/skills/transparent-demo/scripts/record.sh <NN-feature> <scene> [before|after]
```

A before/after pair is also published as one video: before, a title card, after. The card marks the cut only.

```bash
bash .kiro/skills/transparent-demo/scripts/concat.sh <NN-feature> <scene>-before <scene>-after <scene>-before-after
```
