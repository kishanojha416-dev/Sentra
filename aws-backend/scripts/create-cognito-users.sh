#!/usr/bin/env bash
set -euo pipefail

# Creates 1 Admin + 2 Student accounts in Amazon Cognito for SENTRA 3-phone testing.
# Prompts securely for passwords so no secrets are stored in scripts or shell history.

REGION="${AWS_REGION:-ap-south-1}"
STACK_NAME="${STACK_NAME:-sentra-backend-test}"

USER_POOL_ID="$(aws cloudformation describe-stacks \
  --region "$REGION" \
  --stack-name "$STACK_NAME" \
  --query "Stacks[0].Outputs[?OutputKey=='CognitoUserPoolId'].OutputValue" \
  --output text)"

if [[ -z "$USER_POOL_ID" || "$USER_POOL_ID" == "None" ]]; then
  echo "ERROR: Could not find CognitoUserPoolId output on stack $STACK_NAME in $REGION."
  exit 1
fi

echo "Using Cognito User Pool: $USER_POOL_ID ($REGION)"

create_user() {
  local username="$1"
  local email="$2"
  local full_name="$3"
  local zone="$4"
  local group="$5"

  read -r -s -p "Enter permanent password for $username ($group) [min 8 chars, upper+lower+digit]: " password
  echo ""

  aws cognito-idp admin-create-user \
    --region "$REGION" \
    --user-pool-id "$USER_POOL_ID" \
    --username "$username" \
    --user-attributes \
      "Name=email,Value=$email" \
      "Name=email_verified,Value=true" \
      "Name=name,Value=$full_name" \
      "Name=custom:campus_zone,Value=$zone" \
    --message-action SUPPRESS >/dev/null

  aws cognito-idp admin-set-user-password \
    --region "$REGION" \
    --user-pool-id "$USER_POOL_ID" \
    --username "$username" \
    --password "$password" \
    --permanent >/dev/null

  aws cognito-idp admin-add-user-to-group \
    --region "$REGION" \
    --user-pool-id "$USER_POOL_ID" \
    --username "$username" \
    --group-name "$group" >/dev/null

  echo "Created and assigned $username -> group $group (zone: $zone)"
}

create_user "admin_sentra" "admin@sentra.local" "Campus Admin" "IIST Block A" "ADMIN"
create_user "student_1" "student1@sentra.local" "Student Tester 1" "IIST Block A" "STUDENT"
create_user "student_2" "student2@sentra.local" "Student Tester 2" "IIST Block A" "STUDENT"

echo "Done! All 3 test accounts are ready for Cognito sign-in."
