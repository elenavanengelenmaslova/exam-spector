#!/usr/bin/env bash
# deploy.sh — Build and deploy the QuestionDoctor backend to AWS (Stage 1, no pipeline).
# Run from the project root: ./deploy.sh
#
# Prerequisites:
#   - AWS CLI configured with credentials (profile/SSO or environment)
#   - SAM CLI installed
#   - JDK 25 (for the Gradle build)
#
# Usage:
#   ./deploy.sh                 # clean build, then sam build + sam deploy (confirms the changeset)
#   ./deploy.sh --skip-build    # skip the Gradle build, reuse the existing fat JAR
#   ./deploy.sh --yes           # deploy without the interactive changeset confirmation
#   ./deploy.sh --guided        # run sam deploy --guided (first-time / reconfigure)
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
SAM_DIR="${SCRIPT_DIR}/deployment/aws/sam"
REGION="eu-west-1"

SKIP_BUILD=false
AUTO_APPROVE=false
GUIDED=false

for arg in "$@"; do
  case $arg in
    --skip-build) SKIP_BUILD=true ;;
    --yes|-y)     AUTO_APPROVE=true ;;
    --guided)     GUIDED=true ;;
    *) echo "Unknown argument: $arg"; exit 1 ;;
  esac
done

echo "━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━"
echo "  QuestionDoctor Deploy (Stage 1, manual)"
echo "━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━"

# Step 1: Build the Lambda fat JAR (shadowJar → questiondoctor-api.jar, the CodeUri in template.yaml)
if [ "$SKIP_BUILD" = false ]; then
  echo ""
  echo "▶ Building the review Lambda JAR..."
  cd "$SCRIPT_DIR"
  ./gradlew clean :software:infra:aws:api:shadowJar --no-build-cache
  echo ""
  echo "  Review JAR:"
  ls -lh software/infra/aws/api/build/libs/questiondoctor-api.jar
else
  echo ""
  echo "▶ Skipping build (--skip-build)"
fi

# Step 2: SAM deploy
# The function is a PREBUILT fat JAR (shadowJar → questiondoctor-api.jar, the CodeUri in
# template.yaml), so we do NOT run `sam build` — SAM's Java build workflow expects a
# build.gradle/pom.xml manifest next to the CodeUri and fails on a bare JAR. `sam deploy`
# packages and uploads the prebuilt JAR directly from the template.
cd "$SAM_DIR"
echo ""
echo "▶ sam deploy (region: ${REGION})..."
DEPLOY_ARGS=(--template-file template.yaml)
if [ "$GUIDED" = true ]; then
  DEPLOY_ARGS+=(--guided)
elif [ "$AUTO_APPROVE" = true ]; then
  DEPLOY_ARGS+=(--no-confirm-changeset)
fi
sam deploy "${DEPLOY_ARGS[@]}"

# Step 3: Show stack outputs (API base URL + review endpoint)
echo ""
echo "▶ Deployment outputs:"
STACK_NAME=$(python3 -c "
import tomllib
cfg = tomllib.load(open('samconfig.toml', 'rb'))
print(cfg['default']['global']['parameters']['stack_name'])
")
aws cloudformation describe-stacks \
  --stack-name "$STACK_NAME" \
  --query 'Stacks[0].Outputs[*].[OutputKey,OutputValue]' \
  --output table \
  --region "$REGION"

echo ""
echo "✓ Deploy complete."
echo "  The review endpoint is protected by IAM (SigV4). Callers sign requests with their AWS"
echo "  credentials and need execute-api:Invoke on the API ARN. Smoke-test the deployment with:"
echo "    ./scripts/post-deploy-test.sh"
