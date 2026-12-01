---
name: architecture-diagrams
description: Draw AWS architecture and rule-enforcement diagrams as PlantUML source with the official AWS icon set (awslib20, bundled in PlantUML), render to SVG and PNG, and keep the .puml in the repo. Rule numbers go on the arrows, trust boundaries are grouped boxes, and the diagram never claims more than the code, IAM or policy does. Activate when asked to draw, update, redraw or explain an architecture diagram, a "how each rule is enforced" diagram, a solution design, or any diagram for an article, README or hackathon submission. Use this instead of Mermaid or hand-drawn images.
---

# Architecture diagrams

One way to draw diagrams in this repository, so they always look the same, are reviewable as text, and can be
regenerated. The reference example is `docs/architecture/exam-spector-architecture.puml`. Start from
`templates/aws-architecture.puml` (it renders as shipped).

## Rules

1. **PlantUML with the AWS icon set, never Mermaid and never a picture drawn by hand.** The source (`.puml`) is the
   deliverable. SVG is the file articles embed; PNG is for places that do not take SVG. Keep all three in
   `docs/architecture/`, named `<system>-<what>.puml/.svg/.png`.
2. **Real services get real icons. Everything else is a plain labelled box.** Use an icon only when an official one
   exists in the library. Do not substitute a lookalike icon for a service that has none (for example, Amazon Bedrock
   AgentCore has no icon in `awslib20`, so the harness and Gateway are plain boxes). Your own code is a plain box that
   names its components, for example the Kotlin decision core.
3. **Trust boundaries are grouped boxes.** One `rectangle` per boundary or layer (the account, the runner, the agent
   runtime, the tool Lambdas). Light fills, a different tint per layer.
4. **Rule numbers (R1, R2, ...) go on the arrows or boxes where that rule is enforced.** The table in the document the
   diagram sits in must use the same numbers. A label states the mechanism ("R6 store key + GetItem"), not a hope.
5. **Solid arrows are calls, dashed arrows are observability.** Dashed for logs, spans and metrics. A dotted line
   without an arrowhead (`..`) is an association, such as a table and its key.
6. **Never claim more than exists.** Label a control by what it does: a detect-only Guardrail is "a signal only",
   not a control. A control that is written but not deployed is not drawn as live. If an enforcement is "by
   construction" (no write tool exists), say so instead of drawing a check. Read the code, the SAM template or the
   policy before drawing; do not draw from memory of the design.
7. **No secrets or account-specific values in a diagram.** No account id, ARN, API hostname, role name with an account
   id, or key id. Use generic labels ("API Gateway", "Inspections table").
8. **Left to right, readable at article width.** `left to right direction`, short labels, at most about 15 nodes. If it
   needs more, split into two diagrams (for example runtime flow and observability) rather than shrinking the text.

## Icon library

PlantUML bundles `awslib20` from the open-source `awslabs/aws-icons-for-plantuml` project. Nothing is installed or
downloaded. Check what is available with `plantuml -stdlib` (the `awslib`, `awslib10`, `awslib14` and `awslib20`
entries all name that repository). **Use `awslib20`** (newest); the older `awslib` lacks the Bedrock icon.

Include paths verified to work with `awslib20` (2026-12-01, PlantUML 1.2026.2):

| Icon | Include |
|---|---|
| Common macros (always first) | `<awslib20/AWSCommon>` |
| User | `<awslib20/General/User>` |
| API Gateway | `<awslib20/NetworkingContentDelivery/APIGateway>` |
| Lambda | `<awslib20/Compute/Lambda>` |
| DynamoDB | `<awslib20/Database/DynamoDB>` |
| CloudWatch | `<awslib20/ManagementGovernance/CloudWatch>` |
| KMS | `<awslib20/SecurityIdentityCompliance/KeyManagementService>` |
| Bedrock | `<awslib20/ArtificialIntelligence/Bedrock>` |

Not found in `awslib20`: `ApplicationIntegration/APIGateway`, `MachineLearning/Bedrock`, any AgentCore icon.

**To find a new icon.** The group folder names differ from the console's, so guess-and-render. For a service `X` and a
candidate group `G`, write a three-line file and render it; an icon exists if there is no error:

```bash
printf '@startuml\n!include <awslib20/AWSCommon>\n!include <awslib20/G/X>\nX(x, "x", "")\n@enduml\n' > /tmp/t.puml && plantuml -tsvg /tmp/t.puml
```

Group folders seen: `General`, `Compute`, `Database`, `NetworkingContentDelivery`, `ManagementGovernance`,
`SecurityIdentityCompliance`, `ArtificialIntelligence`. A probe that only includes a file (no macro call) reports a
false miss, so always call the macro. Add any new working path to the table above.

**Licence and usage.** The icons are AWS marks, used under the AWS Architecture Icons guidelines. Keep them unaltered
and use them only to depict AWS services. The licence of the library itself was not checked here: read the repository's
licence and the AWS guidelines before publishing outside the project.

## Workflow

1. **Read what is real.** Open the SAM template, the IAM statements, the Cedar policies, the code of the decision core
   and the doc table the diagram supports. List the components and the rule each one enforces.
2. **Copy the template** to `docs/architecture/<name>.puml`, rename the title and the nodes, and add the arrows with
   their rule numbers. Keep the `skinparam` block unchanged so every diagram looks the same.
3. **Render** from `docs/architecture/`:

   ```bash
   plantuml -tsvg <name>.puml
   plantuml -tpng <name>.puml
   ```

   PlantUML and Graphviz must be installed (`brew install plantuml graphviz`). If PlantUML is missing, deliver the
   `.puml` and ask the owner to render it; never fall back to a hand-made image.
4. **Look at the PNG.** Check: every arrow has a target, no label overlaps a node, rule numbers match the table, no
   text is cut off, no account-specific value shows. Fix and re-render.
5. **Embed** the SVG in the document with a relative path and one line naming the `.puml` source. Do not add notes to
   the owner (such as "redraw by hand if you prefer") in the published text.
6. **Re-render whenever the design changes.** A diagram that disagrees with the template or the code is worse than none:
   update it in the same change that alters the architecture.

## Troubleshooting

- `Error line N in file`: `N` is a line of the include list or a macro call. An unknown include path is the usual cause.
  Test the path with the three-line probe above.
- A very large diagram is cut off in PNG: set `-DPLANTUML_LIMIT_SIZE=12000`, or split the diagram.
- Arrows crossing everything: group nodes into fewer boxes, reduce arrows, or change the order of declarations (PlantUML
  lays out in declaration order).
- Fonts differ between machines: `skinparam defaultFontName Helvetica` is set in the template; leave it.

## What this skill does not allow

- Mermaid, ASCII art or a hand-drawn image as the main architecture diagram.
- Icons that stand for a service they do not depict.
- Drawing a control as enforced when it is detect-only, undeployed, or only stated in a prompt.
- Account ids, ARNs, hostnames or key ids in the diagram.
- A diagram delivered as an image only, without its `.puml` source.
