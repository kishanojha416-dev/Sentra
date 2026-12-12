#!/usr/bin/env bash
set -euo pipefail

# Safely tears down the SENTRA test stack in ap-south-1 to avoid ongoing AWS charges.
REGION="${AWS_REGION:-ap-south-1}"
STACK_NAME="${STACK_NAME:-sentra-backend-test}"

echo "Deleting CloudFormation/SAM stack '$STACK_NAME' in region '$REGION'..."
sam delete --stack-name "$STACK_NAME" --region "$REGION" --no-prompts

echo "Stack deleted. Note: AWS Secrets Manager secrets have a default 7-30 day recovery window"
echo "unless force-deleted. Check Secrets Manager in ap-south-1 if you want immediate removal."
