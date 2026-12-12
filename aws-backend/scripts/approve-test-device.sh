#!/usr/bin/env bash
set -euo pipefail

# Lists registered SENTRA devices in DynamoDB and approves up to 5 consenting test devices
# for backend-enforced TEST MODE (ap-south-1 / sentra-backend-test).
#
# Usage:
#   ./scripts/approve-test-device.sh --list
#   ./scripts/approve-test-device.sh <cognito-sub-user-id>
#   ./scripts/approve-test-device.sh --revoke <cognito-sub-user-id>

REGION="${AWS_REGION:-ap-south-1}"
STACK_NAME="${STACK_NAME:-sentra-backend-test}"

TABLE_NAME="$(aws cloudformation describe-stacks \
  --region "$REGION" \
  --stack-name "$STACK_NAME" \
  --query "Stacks[0].Outputs[?OutputKey=='DevicesTableName'].OutputValue" \
  --output text)"

if [[ -z "$TABLE_NAME" || "$TABLE_NAME" == "None" ]]; then
  echo "ERROR: Could not find DevicesTableName output on stack $STACK_NAME in $REGION."
  exit 1
fi

if [[ "${1:-}" == "--list" || -z "${1:-}" ]]; then
  echo "Registered devices in $TABLE_NAME ($REGION):"
  aws dynamodb scan \
    --region "$REGION" \
    --table-name "$TABLE_NAME" \
    --projection-expression "userId, displayName, #r, campusZone, active, isApprovedTestDevice" \
    --expression-attribute-names '{"#r":"role"}' \
    --output table
  exit 0
fi

APPROVED="true"
TARGET_USER_ID="$1"
if [[ "$1" == "--revoke" ]]; then
  APPROVED="false"
  TARGET_USER_ID="${2:-}"
fi

if [[ -z "$TARGET_USER_ID" ]]; then
  echo "Usage: $0 [--list | <userId> | --revoke <userId>]"
  exit 1
fi

if [[ "$APPROVED" == "true" ]]; then
  APPROVED_COUNT="$(aws dynamodb scan \
    --region "$REGION" \
    --table-name "$TABLE_NAME" \
    --filter-expression "isApprovedTestDevice = :t AND userId <> :u" \
    --expression-attribute-values "{\":t\":{\"BOOL\":true},\":u\":{\"S\":\"$TARGET_USER_ID\"}}" \
    --select COUNT \
    --query "Count" \
    --output text)"
  if [[ "$APPROVED_COUNT" -ge 5 ]]; then
    echo "ERROR: Maximum of 5 approved test devices reached. Revoke one before approving another."
    exit 1
  fi
fi

aws dynamodb update-item \
  --region "$REGION" \
  --table-name "$TABLE_NAME" \
  --key "{\"userId\":{\"S\":\"$TARGET_USER_ID\"}}" \
  --condition-expression "attribute_exists(userId)" \
  --update-expression "SET isApprovedTestDevice = :val" \
  --expression-attribute-values "{\":val\":{\"BOOL\":$APPROVED}}"

echo "Updated userId=$TARGET_USER_ID -> isApprovedTestDevice=$APPROVED in $TABLE_NAME"
