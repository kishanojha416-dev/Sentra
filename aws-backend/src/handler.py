"""
SENTRA AWS Lambda API Handler — Team Sentinel Squad.

Implements authenticated REST API contracts with strict Amazon Cognito JWT identity
and RBAC enforcement, DynamoDB persistence, conditional idempotency, backend-enforced
TEST MODE, and Amazon SQS dispatch queueing (consumed by dispatch_worker.py for
real Firebase Cloud Messaging HTTP v1 delivery).

Security & reliability guarantees:
- Extracts verified user identity strictly from Cognito JWT claims (`sub`, `cognito:groups`).
  Never trusts client-supplied userId or role for device registration, receipts,
  acknowledgements, or authorization checks.
- Defensive JSON parsing with HTTP 400 responses on malformed payloads.
- Conditional DynamoDB put on POST /emergencies prevents duplicate SQS dispatch jobs.
- Does NOT publish directly to SNS on alert creation/resolution (prevents duplicate delivery).
- Unauthenticated GET /health allows Android connectivity probes without faking authenticated status.
"""
import json
import logging
import os
import time
from decimal import Decimal
from typing import Any, Dict, List, Optional, Tuple

import boto3
from boto3.dynamodb.conditions import Key
from botocore.exceptions import ClientError

logger = logging.getLogger()
logger.setLevel(logging.INFO)

DEFAULT_EXPIRATION_MS = 24 * 60 * 60 * 1000  # 24 hours
HARD_MAX_TEST_DEVICES = 5

_dynamodb = None
_sqs = None


def _get_dynamodb():
    global _dynamodb
    if _dynamodb is None:
        _dynamodb = boto3.resource("dynamodb")
    return _dynamodb


def _get_sqs():
    global _sqs
    if _sqs is None:
        _sqs = boto3.client("sqs")
    return _sqs


def _tables():
    ddb = _get_dynamodb()
    return {
        "emergencies": ddb.Table(os.environ.get("EMERGENCIES_TABLE", "sentra-emergencies-test")),
        "recipients": ddb.Table(os.environ.get("RECIPIENTS_TABLE", "sentra-recipients-test")),
        "delivery_logs": ddb.Table(os.environ.get("DELIVERY_LOGS_TABLE", "sentra-delivery-logs-test")),
        "acks": ddb.Table(os.environ.get("ACKS_TABLE", "sentra-acknowledgements-test")),
        "devices": ddb.Table(os.environ.get("DEVICES_TABLE", "sentra-devices-test")),
    }


def _is_env_true(name: str, default: str = "false") -> bool:
    return os.environ.get(name, default).strip().lower() in ("1", "true", "yes", "on")


def _max_test_devices() -> int:
    try:
        configured = int(os.environ.get("MAX_TEST_DEVICES", str(HARD_MAX_TEST_DEVICES)))
    except ValueError:
        configured = HARD_MAX_TEST_DEVICES
    return max(1, min(configured, HARD_MAX_TEST_DEVICES))


def _json_default(obj: Any):
    if isinstance(obj, Decimal):
        if obj % 1 == 0:
            return int(obj)
        return float(obj)
    return str(obj)


def _response(status_code: int, body: dict):
    return {
        "statusCode": status_code,
        "headers": {"Content-Type": "application/json"},
        "body": json.dumps(body, default=_json_default),
    }


def _parse_json_body(event: dict) -> Tuple[Optional[dict], Optional[dict]]:
    raw_body = event.get("body")
    if raw_body is None or raw_body == "":
        return {}, None
    try:
        parsed = json.loads(raw_body)
    except (json.JSONDecodeError, TypeError):
        return None, _response(400, {"message": "Malformed JSON request body"})
    if not isinstance(parsed, dict):
        return None, _response(400, {"message": "Request body must be a JSON object"})
    return parsed, None


def _extract_claims(event: dict) -> dict:
    return (
        event.get("requestContext", {})
        .get("authorizer", {})
        .get("claims", {})
        or {}
    )


def _extract_groups(event: dict) -> set:
    claims = _extract_claims(event)
    raw = claims.get("cognito:groups", "")
    if isinstance(raw, list):
        return {str(g).strip().upper() for g in raw if str(g).strip()}
    # Cognito API Gateway REST authorizer passes groups as comma-separated string or "[ADMIN]"
    cleaned = str(raw).strip().strip("[]")
    return {g.strip().strip('"').strip("'").upper() for g in cleaned.split(",") if g.strip()}


def _is_admin(event: dict) -> bool:
    groups = _extract_groups(event)
    return "ADMIN" in groups or "OPERATOR" in groups


def _extract_caller_role(event: dict) -> str:
    groups = _extract_groups(event)
    if "ADMIN" in groups or "OPERATOR" in groups:
        return "ADMIN"
    if "FACULTY" in groups or "STAFF" in groups:
        return "FACULTY"
    return "STUDENT"


def _extract_caller_identity(event: dict) -> Tuple[Optional[str], str]:
    claims = _extract_claims(event)
    user_id = str(claims.get("sub") or claims.get("cognito:username") or "").strip()
    display_name = str(
        claims.get("name")
        or claims.get("cognito:username")
        or claims.get("email")
        or user_id
        or "Campus User"
    ).strip()
    return (user_id or None), display_name


def _enqueue_dispatch_job(job: Dict[str, Any]) -> bool:
    queue_url = os.environ.get("ALERT_QUEUE_URL", "").strip()
    if not queue_url:
        logger.warning("ALERT_QUEUE_URL is not configured; skipping SQS enqueue")
        return False
    _get_sqs().send_message(QueueUrl=queue_url, MessageBody=json.dumps(job, default=_json_default))
    return True


def _upsert_device_for_caller(
    devices_table,
    caller_sub: str,
    caller_name: str,
    caller_role: str,
    fcm_token: str,
    campus_zone: str,
    platform: str,
    now_ms: int,
):
    """
    Registers/updates the caller's FCM token keyed strictly by verified Cognito sub.
    Preserves any existing `isApprovedTestDevice` flag so FCM token refreshes never
    wipe an admin's test-device approval.
    """
    devices_table.update_item(
        Key={"userId": caller_sub},
        UpdateExpression=(
            "SET fcmToken = :token, #r = :role, displayName = :name, "
            "campusZone = :zone, platform = :plat, active = :active, "
            "updatedAt = :ts, isApprovedTestDevice = if_not_exists(isApprovedTestDevice, :false)"
        ),
        ExpressionAttributeNames={"#r": "role"},
        ExpressionAttributeValues={
            ":token": fcm_token,
            ":role": caller_role,
            ":name": caller_name,
            ":zone": campus_zone,
            ":plat": platform,
            ":active": True,
            ":ts": now_ms,
            ":false": False,
        },
    )


def _count_approved_test_devices(devices_table) -> List[Dict[str, Any]]:
    items: List[Dict[str, Any]] = []
    scan_kwargs: Dict[str, Any] = {}
    while True:
        resp = devices_table.scan(**scan_kwargs)
        items.extend(resp.get("Items", []))
        last_key = resp.get("LastEvaluatedKey")
        if not last_key:
            break
        scan_kwargs["ExclusiveStartKey"] = last_key
    return [d for d in items if bool(d.get("isApprovedTestDevice", False))]


def lambda_handler(event: dict, context: Any):
    method = (event.get("httpMethod") or "").upper()
    resource = event.get("resource") or ""
    path_params = event.get("pathParameters") or {}

    logger.info("SENTRA API request: %s %s", method, resource)

    # 0. GET /health (Unauthenticated reachability probe — never implies Cognito login)
    if resource == "/health" and method == "GET":
        return _response(
            200,
            {
                "status": "OK",
                "service": "sentra-backend",
                "testMode": _is_env_true("BACKEND_TEST_MODE", "true"),
                "firebaseProjectId": os.environ.get("FIREBASE_PROJECT_ID", ""),
            },
        )

    body, parse_error = _parse_json_body(event)
    if parse_error is not None:
        return parse_error

    caller_sub, caller_name = _extract_caller_identity(event)
    if not caller_sub:
        return _response(401, {"message": "Unauthorized: Verified Cognito identity required"})

    caller_role = _extract_caller_role(event)
    tables = _tables()
    now_ms = int(time.time() * 1000)

    # 1. POST /devices/register (Keyed strictly by verified Cognito JWT sub)
    if resource == "/devices/register" and method == "POST":
        fcm_token = str(body.get("fcmToken") or "").strip()
        if not fcm_token or len(fcm_token) < 20:
            return _response(400, {"message": "Valid fcmToken is required"})

        campus_zone = str(body.get("campusZone") or "").strip()[:100]
        platform = str(body.get("platform") or "ANDROID").strip().upper()[:20]

        _upsert_device_for_caller(
            devices_table=tables["devices"],
            caller_sub=caller_sub,
            caller_name=caller_name,
            caller_role=caller_role,
            fcm_token=fcm_token,
            campus_zone=campus_zone,
            platform=platform,
            now_ms=now_ms,
        )
        return _response(
            200,
            {
                "status": "OK",
                "message": "Device registered",
                "userId": caller_sub,
            },
        )

    # 1b. POST /devices/unregister (Clears/deactivates caller's FCM token on sign-out)
    if resource == "/devices/unregister" and method == "POST":
        tables["devices"].update_item(
            Key={"userId": caller_sub},
            UpdateExpression="SET active = :inactive, fcmToken = :empty, updatedAt = :ts",
            ExpressionAttributeValues={":inactive": False, ":empty": "", ":ts": now_ms},
        )
        return _response(200, {"status": "OK", "message": "Device unregistered"})

    # 1c. GET /admin/test-devices (Admin only — lists registered devices and test approval status)
    if resource == "/admin/test-devices" and method == "GET":
        if not _is_admin(event):
            return _response(403, {"message": "Forbidden: Admin role required"})
        resp = tables["devices"].scan()
        sanitized = []
        for d in resp.get("Items", []):
            token = str(d.get("fcmToken") or "")
            sanitized.append(
                {
                    "userId": d.get("userId", ""),
                    "displayName": d.get("displayName", ""),
                    "role": d.get("role", ""),
                    "campusZone": d.get("campusZone", ""),
                    "active": bool(d.get("active", True)),
                    "hasFcmToken": bool(token),
                    "isApprovedTestDevice": bool(d.get("isApprovedTestDevice", False)),
                    "updatedAt": d.get("updatedAt", 0),
                }
            )
        return _response(
            200,
            {
                "backendTestMode": _is_env_true("BACKEND_TEST_MODE", "true"),
                "maxTestDevices": _max_test_devices(),
                "devices": sanitized,
            },
        )

    # 1d. POST /admin/test-devices (Admin only — approve/revoke registered test device, capped at max 5)
    if resource == "/admin/test-devices" and method == "POST":
        if not _is_admin(event):
            return _response(403, {"message": "Forbidden: Admin role required"})
        target_user_id = str(body.get("userId") or "").strip()
        approved = bool(body.get("approved", True))
        if not target_user_id:
            return _response(400, {"message": "userId is required"})

        existing = tables["devices"].get_item(Key={"userId": target_user_id}).get("Item")
        if not existing:
            return _response(404, {"message": "Device not registered yet. Sign in on that device first."})

        if approved and not bool(existing.get("isApprovedTestDevice", False)):
            currently_approved = _count_approved_test_devices(tables["devices"])
            max_allowed = _max_test_devices()
            if len(currently_approved) >= max_allowed:
                return _response(
                    409,
                    {"message": f"Maximum of {max_allowed} approved test devices reached. Revoke an existing device first."},
                )

        tables["devices"].update_item(
            Key={"userId": target_user_id},
            UpdateExpression="SET isApprovedTestDevice = :approved, approvedBy = :admin, updatedAt = :ts",
            ExpressionAttributeValues={
                ":approved": approved,
                ":admin": caller_sub,
                ":ts": now_ms,
            },
        )
        return _response(
            200,
            {
                "status": "OK",
                "userId": target_user_id,
                "isApprovedTestDevice": approved,
            },
        )

    # 2. GET /recipients (Admin only)
    if resource == "/recipients" and method == "GET":
        if not _is_admin(event):
            return _response(403, {"message": "Forbidden: Admin role required"})
        items = tables["recipients"].scan().get("Items", [])
        return _response(200, {"recipients": items})

    # 3. POST /emergencies (Admin only — idempotent create + SQS dispatch queue)
    if resource == "/emergencies" and method == "POST":
        if not _is_admin(event):
            return _response(403, {"message": "Forbidden: Only authorized Administrators may create emergencies"})
        emergency_id = str(body.get("emergencyId") or "").strip()
        if not emergency_id or len(emergency_id) > 64:
            return _response(400, {"message": "Valid emergencyId is required"})

        instructions = str(body.get("instructions") or "").strip()
        if not instructions:
            return _response(400, {"message": "Emergency instructions are required"})

        target_zones = body.get("targetZones") or ["Entire Campus"]
        if not isinstance(target_zones, list) or not target_zones:
            return _response(400, {"message": "targetZones must be a non-empty list"})
        clean_zones = [str(z).strip() for z in target_zones if str(z).strip()]
        if not clean_zones:
            clean_zones = ["Entire Campus"]

        backend_test_mode = _is_env_true("BACKEND_TEST_MODE", "true")
        effective_test_mode = True if backend_test_mode else bool(body.get("isPrototypeTest", False))
        created_at = int(body.get("createdAt") or now_ms)
        expires_at = created_at + DEFAULT_EXPIRATION_MS

        item = {
            "emergencyId": emergency_id,
            "emergencyType": str(body.get("emergencyType") or "OTHER").strip().upper(),
            "severity": str(body.get("severity") or "HIGH").strip().upper(),
            "instructions": instructions,
            "targetZones": clean_zones,
            "createdBy": caller_name,
            "createdByUserId": caller_sub,
            "createdAt": created_at,
            "expiresAt": expires_at,
            "status": "ACTIVE",
            "dispatchState": "QUEUED",
            "deliveryMode": str(body.get("deliveryMode") or "ONLINE").strip().upper(),
            "isPrototypeTest": effective_test_mode,
        }

        try:
            tables["emergencies"].put_item(
                Item=item,
                ConditionExpression="attribute_not_exists(emergencyId)",
            )
        except ClientError as exc:
            if exc.response.get("Error", {}).get("Code") == "ConditionalCheckFailedException":
                return _response(
                    200,
                    {
                        "emergencyId": emergency_id,
                        "accepted": True,
                        "duplicate": True,
                        "message": "Emergency already accepted and queued",
                    },
                )
            raise

        # Single dispatch path: API Lambda -> SQS -> Dispatch Worker Lambda -> FCM HTTP v1
        # (No direct SNS publish, avoiding duplicate delivery)
        queued = _enqueue_dispatch_job(
            {
                "eventType": "EMERGENCY",
                "emergencyId": emergency_id,
                "emergencyType": item["emergencyType"],
                "severity": item["severity"],
                "instructions": item["instructions"],
                "targetZones": item["targetZones"],
                "createdBy": item["createdBy"],
                "createdAt": item["createdAt"],
                "expiresAt": item["expiresAt"],
                "isPrototypeTest": effective_test_mode,
            }
        )

        return _response(
            201,
            {
                "emergencyId": emergency_id,
                "accepted": True,
                "dispatchState": "QUEUED" if queued else "SAVED_NO_QUEUE",
                "testMode": effective_test_mode,
                "message": "Emergency persisted and queued for FCM HTTP v1 dispatch",
            },
        )

    # 4. GET /emergencies
    if resource == "/emergencies" and method == "GET":
        items = tables["emergencies"].scan().get("Items", [])
        return _response(200, {"emergencies": items})

    # 5. GET /emergencies/{id}
    if resource == "/emergencies/{id}" and method == "GET":
        em_id = str(path_params.get("id") or "").strip()
        res = tables["emergencies"].get_item(Key={"emergencyId": em_id})
        item = res.get("Item")
        if not item:
            return _response(404, {"message": "Emergency not found"})
        return _response(200, item)

    # 6. POST /emergencies/{id}/receipts (Caller identity enforced from Cognito JWT sub)
    if resource == "/emergencies/{id}/receipts" and method == "POST":
        em_id = str(path_params.get("id") or "").strip()
        if not em_id:
            return _response(400, {"message": "emergencyId path parameter required"})

        tables["delivery_logs"].put_item(
            Item={
                "emergencyId": em_id,
                "logId": f"receipt_{caller_sub}",
                "recipientId": caller_sub,
                "channel": str(body.get("channel") or "CLOUD_PUSH").strip().upper(),
                "status": "PUSH_RECEIPT_CONFIRMED",
                "updatedAt": int(body.get("receivedAt") or now_ms),
            }
        )
        return _response(200, {"status": "OK", "message": "Push receipt confirmed"})

    # 7. POST /emergencies/{id}/acknowledge (Caller identity enforced from Cognito JWT sub)
    if resource == "/emergencies/{id}/acknowledge" and method == "POST":
        em_id = str(path_params.get("id") or "").strip()
        if not em_id:
            return _response(400, {"message": "emergencyId path parameter required"})

        ack_id = f"ack_{em_id}_{caller_sub}"
        tables["acks"].put_item(
            Item={
                "emergencyId": em_id,
                "acknowledgementId": ack_id,
                "userId": caller_sub,
                "userName": caller_name,
                "status": "SAFE",
                "acknowledgedAt": int(body.get("acknowledgedAt") or now_ms),
            }
        )
        return _response(200, {"status": "OK", "message": "Safety acknowledgement recorded"})

    # 8. POST /emergencies/{id}/resolve (Admin only — marks RESOLVED and queues ALL_CLEAR via SQS)
    if resource == "/emergencies/{id}/resolve" and method == "POST":
        if not _is_admin(event):
            return _response(403, {"message": "Forbidden: Admin role required to declare All Clear"})
        em_id = str(path_params.get("id") or "").strip()
        if not em_id:
            return _response(400, {"message": "emergencyId path parameter required"})

        existing = tables["emergencies"].get_item(Key={"emergencyId": em_id}).get("Item")
        if not existing:
            return _response(404, {"message": "Emergency not found"})

        resolved_at = int(body.get("resolvedAt") or now_ms)
        tables["emergencies"].update_item(
            Key={"emergencyId": em_id},
            UpdateExpression="SET #s = :resolved, resolvedAt = :ts, resolvedBy = :admin",
            ExpressionAttributeNames={"#s": "status"},
            ExpressionAttributeValues={":resolved": "RESOLVED", ":ts": resolved_at, ":admin": caller_name},
        )

        backend_test_mode = _is_env_true("BACKEND_TEST_MODE", "true")
        effective_test_mode = True if backend_test_mode else bool(existing.get("isPrototypeTest", False))
        _enqueue_dispatch_job(
            {
                "eventType": "ALL_CLEAR",
                "emergencyId": em_id,
                "emergencyType": existing.get("emergencyType", "OTHER"),
                "severity": existing.get("severity", "HIGH"),
                "targetZones": existing.get("targetZones", ["Entire Campus"]),
                "instructions": "Campus administrator has declared ALL CLEAR. You may resume normal activity.",
                "createdBy": caller_name,
                "createdAt": resolved_at,
                "expiresAt": resolved_at + DEFAULT_EXPIRATION_MS,
                "isPrototypeTest": effective_test_mode,
            }
        )
        return _response(200, {"status": "OK", "message": "Emergency declared ALL CLEAR and queued for push dispatch"})

    # 9. GET /emergencies/{id}/delivery-status (Admin only)
    if resource == "/emergencies/{id}/delivery-status" and method == "GET":
        if not _is_admin(event):
            return _response(403, {"message": "Forbidden: Admin role required"})
        em_id = str(path_params.get("id") or "").strip()
        logs = tables["delivery_logs"].query(KeyConditionExpression=Key("emergencyId").eq(em_id)).get("Items", [])
        acks = tables["acks"].query(KeyConditionExpression=Key("emergencyId").eq(em_id)).get("Items", [])
        return _response(
            200,
            {
                "emergencyId": em_id,
                "cloudAcceptedCount": sum(1 for x in logs if x.get("status") == "CLOUD_ACCEPTED"),
                "pushReceiptCount": sum(1 for x in logs if x.get("status") == "PUSH_RECEIPT_CONFIRMED"),
                "failedCount": sum(1 for x in logs if x.get("status") == "FAILED"),
                "acknowledgedSafeCount": len(acks),
                "items": logs,
            },
        )

    # 10. POST /sync (Idempotent offline reconciliation — strict RBAC & JWT sub enforcement)
    if resource == "/sync" and method == "POST":
        operations = body.get("operations", [])
        if not isinstance(operations, list):
            return _response(400, {"message": "operations must be a list"})

        processed: List[str] = []
        failed: List[str] = []
        caller_is_admin = _is_admin(event)
        backend_test_mode = _is_env_true("BACKEND_TEST_MODE", "true")

        for op in operations:
            if not isinstance(op, dict):
                continue
            op_id = str(op.get("operationId") or "").strip()
            op_type = str(op.get("operationType") or "").strip().upper()
            try:
                payload = json.loads(op.get("payloadJson") or "{}")
                if not isinstance(payload, dict):
                    raise ValueError("Sync operation payloadJson must be a JSON object")

                if op_type == "CREATE_EMERGENCY":
                    if not caller_is_admin:
                        raise PermissionError("Admin role required for CREATE_EMERGENCY sync")
                    em_id = str(payload.get("emergencyId") or "").strip()
                    if not em_id:
                        raise ValueError("emergencyId required")
                    created_at = int(payload.get("createdAt") or now_ms)
                    # Record offline-created incident without resending SMS or re-triggering expired pushes
                    try:
                        tables["emergencies"].put_item(
                            Item={
                                "emergencyId": em_id,
                                "emergencyType": str(payload.get("emergencyType") or "OTHER").upper(),
                                "severity": str(payload.get("severity") or "HIGH").upper(),
                                "instructions": str(payload.get("instructions") or ""),
                                "targetZones": payload.get("targetZones") or ["Entire Campus"],
                                "createdBy": caller_name,
                                "createdByUserId": caller_sub,
                                "createdAt": created_at,
                                "expiresAt": created_at + DEFAULT_EXPIRATION_MS,
                                "status": str(payload.get("status") or "ACTIVE"),
                                "deliveryMode": str(payload.get("deliveryMode") or "OFFLINE_CELLULAR_SMS"),
                                "isPrototypeTest": True if backend_test_mode else bool(payload.get("isPrototypeTest", False)),
                            },
                            ConditionExpression="attribute_not_exists(emergencyId)",
                        )
                    except ClientError as exc:
                        if exc.response.get("Error", {}).get("Code") != "ConditionalCheckFailedException":
                            raise
                elif op_type == "RESOLVE_EMERGENCY":
                    if not caller_is_admin:
                        raise PermissionError("Admin role required for RESOLVE_EMERGENCY sync")
                    em_id = str(payload.get("emergencyId") or "").strip()
                    if not em_id:
                        raise ValueError("emergencyId required")
                    tables["emergencies"].update_item(
                        Key={"emergencyId": em_id},
                        UpdateExpression="SET #s = :r, resolvedAt = :ts, resolvedBy = :admin",
                        ExpressionAttributeNames={"#s": "status"},
                        ExpressionAttributeValues={
                            ":r": "RESOLVED",
                            ":ts": int(payload.get("resolvedAt") or now_ms),
                            ":admin": caller_name,
                        },
                    )
                elif op_type == "ACKNOWLEDGE_SAFE":
                    em_id = str(payload.get("emergencyId") or "").strip()
                    if not em_id:
                        raise ValueError("emergencyId required")
                    tables["acks"].put_item(
                        Item={
                            "emergencyId": em_id,
                            "acknowledgementId": f"ack_{em_id}_{caller_sub}",
                            "userId": caller_sub,
                            "userName": caller_name,
                            "status": "SAFE",
                            "acknowledgedAt": int(payload.get("acknowledgedAt") or now_ms),
                        }
                    )
                elif op_type == "DELIVERY_RECEIPT":
                    em_id = str(payload.get("emergencyId") or "").strip()
                    if not em_id:
                        raise ValueError("emergencyId required")
                    tables["delivery_logs"].put_item(
                        Item={
                            "emergencyId": em_id,
                            "logId": f"receipt_{caller_sub}",
                            "recipientId": caller_sub,
                            "channel": "CLOUD_PUSH",
                            "status": "PUSH_RECEIPT_CONFIRMED",
                            "updatedAt": int(payload.get("receivedAt") or now_ms),
                        }
                    )
                elif op_type == "REGISTER_DEVICE":
                    fcm_token = str(payload.get("fcmToken") or "").strip()
                    if not fcm_token or len(fcm_token) < 20:
                        raise ValueError("Valid fcmToken required")
                    _upsert_device_for_caller(
                        devices_table=tables["devices"],
                        caller_sub=caller_sub,
                        caller_name=caller_name,
                        caller_role=caller_role,
                        fcm_token=fcm_token,
                        campus_zone=str(payload.get("campusZone") or "").strip()[:100],
                        platform="ANDROID",
                        now_ms=now_ms,
                    )
                else:
                    raise ValueError(f"Unsupported sync operationType: {op_type}")

                processed.append(op_id)
            except Exception as exc:
                logger.warning("Sync op failed %s (%s): %s", op_id, op_type, exc)
                failed.append(op_id)

        return _response(200, {"processedIds": processed, "failedIds": failed})

    return _response(404, {"message": "Route not found"})
