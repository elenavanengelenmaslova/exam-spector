# QuestionDoctor

A second opinion on every exam question — correctness, clarity, difficulty, and exam fit.

QuestionDoctor is a Kotlin/AWS serverless service that reviews exam questions. Given a question
(stem, options, marked answer(s), explanations) and an optional target-exam context, it returns a
structured, multi-dimensional quality report powered by Amazon Bedrock. It reviews not just *is the
answer right*, but *is this the right question for this exam* — across independent dimensions, each
with an explicit evidence basis that separates verified assessments from model judgment.

> **Stage 1** — a working, manually deployed serverless review service. No CI/CD pipelines yet
> (deploy from a developer machine with AWS SAM). See `.kiro/steering/roadmap.md` for the stages.

## Architecture

Clean architecture, Gradle multi-module, dependencies pointing inward only:

```
software/
├── domain/              # Pure review model + honesty/consistency rules (no infra deps)
├── application/         # Use cases + ports (AiReviewPort, ReviewQuestionUseCase)
└── infra/aws/
    ├── core/            # Shared Koin/Bedrock config, kill switches
    ├── api/             # API Gateway Lambda handler, validation, mapping, serialization
    └── review/          # Bedrock review adapter + prompt loading
```

The request path: API Gateway (API key) → review Lambda (ARM64 Graviton, SnapStart L1, Java 25) →
Amazon Bedrock. Stateless — nothing is persisted.

## Build and test

```bash
./gradlew build        # compile + run all unit/property tests
./gradlew test         # tests only
```

## Deploy (Stage 1, manual)

No pipeline in Stage 1 — deploy from your machine with the `deploy.sh` wrapper.

**Prerequisites:** AWS CLI configured with credentials, the SAM CLI, and JDK 25.

```bash
./deploy.sh              # clean build → sam build → sam deploy (confirms the changeset)
./deploy.sh --skip-build # reuse the existing fat JAR, skip the Gradle build
./deploy.sh --yes        # deploy without the interactive changeset confirmation
./deploy.sh --guided     # sam deploy --guided (use this for the first-ever deploy)
```

The script builds the review Lambda fat JAR (`:software:infra:aws:api:shadowJar`), runs `sam build`
and `sam deploy` from `deployment/aws/sam/`, then prints the stack outputs (API base URL and review
endpoint). Credentials and region (default `eu-west-1`) come from your shell; the script does not
change your AWS config.

The review endpoint requires an `x-api-key` header. After deploying, fetch the key with:

```bash
aws apigateway get-api-keys --include-values --region eu-west-1 \
  --query 'items[?enabled].value' --output text
```

To validate infrastructure changes before deploying:

```bash
cd deployment/aws/sam && sam validate --lint
```

## API

The review endpoint is `POST /v1/reviews`. The request/response contract is documented in
[`docs/api/openapi.yaml`](docs/api/openapi.yaml).

## License

MIT — see [LICENSE](LICENSE).
