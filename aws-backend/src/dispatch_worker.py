"""
SENTRA Dedicated SQS Dispatch Worker Lambda.

Consumes emergency and all-clear jobs from Amazon SQS (AlertDispatchQueue),
enforces backend-controlled TEST MODE and Kill Switch safeguards, verifies
incident freshness/status in DynamoDB, guarantees idempotency per device,
and dispatches real push alerts via Firebase Cloud Messaging HTTP v1.

Status progression guarantees (never claims premature delivery):
- API Lambda: EMERGENCY_CREATED / QUEUED (in EmergenciesTable + SQS)
- Dispatch Worker: CLOUD_ACCEPTED (FCM accepted push request) or FAILED
- Android App: PUSH_RECEIPT_CONFIRMED (via POST /emergencies/{id}/receipts)
- Android App: SAFE (via POST /emergencies/{id}/acknowledge)
"""
import json
import logging
import os
import time
from typing import Any, Dict, List, Optional

import boto3
from botocore.exceptions import ClientError

from fcm_client import (
    FcmConfigurationError,
    FcmHttpV1Client,
    build_fcm_v1_message,
    redact_token,
)

logger = logging.getLogger()
logger.setLevel(logging.INFO)

ENTIRE_CAMPUS_ZONE = "Entire Campus"
DEFAULT_EXPIRATION_MS = 24 * 60 * 60 * 1000  # 24 hours
HARD_MAX_TEST_DEVICES = 5

_dynamodb = None
_fcm_client: Optional[FcmHttpV1Client] = None


def _get_dynamodb():
    global _dynamodb
    if _dynamodb is None:
        _dynamodb = boto3.resource("dynamodb")
    return _dynamodb


def _get_fcm_client() -> FcmHttpV1Client:
    global _fcm_client
    if _fcm_client is None:
        _fcm_client = FcmHttpV1Client()
    return _fcm_client


def _is_env_true(name: str, default: str = "false") -> bool:
    return os.environ.get(name, default).strip().lower() in ("1", "true", "yes", "on")


def _max_test_devices() -> int:
    try:
        configured = int(os.environ.get("MAX_TEST_DEVICES", str(HARD_MAX_TEST_DEVICES)))
    except ValueError:
        configured = HARD_MAX_TEST_DEVICES
    return max(1, min(configured, HARD_MAX_TEST_DEVICES))


def _scan_all_devices(devices_table) -> List[Dict[str, Any]]:
    items: List[Dict[str, Any]] = []
    scan_kwargs: Dict[str, Any] = {}
    while True:
        resp = devices_table.scan(**scan_kwargs)
        items.extend(resp.get("Items", []))
        last_key = resp.get("LastEvaluatedKey")
        if not last_key:
            break
        scan_kwargs["ExclusiveStartKey"] = last_key
    return items


def _device_matches_zones(device: Dict[str, Any], target_zones: List[str]) -> bool:
    if not target_zones:
        return True
    normalized_targets = {str(z).strip().lower() for z in target_zones if str(z).strip()}
    if not normalized_targets or ENTIRE_CAMPUS_ZONE.lower() in normalized_targets:
        return True
    device_zone = str(device.get("campusZone", "")).strip().lower()
    if not device_zone:
        return True
    return device_zone in normalized_targets


def _select_target_devices(
    all_devices: List[Dict[str, Any]],
    target_zones: List[str],
    backend_test_mode: bool,
    max_test_devices: int,
) -> List[Dict[str, Any]]:
    eligible: List[Dict[str, Any]] = []
    for dev in all_devices:
        if not dev.get("active", True):
            continue
        token = str(dev.get("fcmToken", "")).strip()
        if not token:
            continue
        if backend_test_mode and not bool(dev.get("isApprovedTestDevice", False)):
            continue
        if not _device_matches_zones(dev, target_zones):
            continue
        eligible.append(dev)

    # Sort deterministically by most recently updated device
    eligible.sort(key=lambda d: int(d.get("updatedAt", 0)), reverse=True)
    if backend_test_mode:
        return eligible[:max_test_devices]
    return eligible


def _claim_delivery_log(
    delivery_logs_table,
    emergency_id: str,
    log_id: str,
    user_id: str,
    now_ms: int,
) -> bool:
    """
    Conditionally claims a per-device dispatch slot in DynamoDB.
    Returns True if this worker should dispatch to the device; False if already
    dispatched/accepted/confirmed/permanently failed by an earlier execution.
    """
    try:
        delivery_logs_table.put_item(
            Item={
                "emergencyId": emergency_id,
                "logId": log_id,
                "recipientId": user_id,
                "channel": "CLOUD_PUSH",
                "status": "DISPATCHING",
                "attemptedAt": now_ms,
                "updatedAt": now_ms,
            },
            ConditionExpression="attribute_not_exists(logId) OR #s = :retryable",
            ExpressionAttributeNames={"#s": "status"},
            ExpressionAttributeValues={":retryable": "RETRY_PENDING"},
        )
        return True
    except ClientError as exc:
        if exc.response.get("Error", {}).get("Code") == "ConditionalCheckFailedException":
            return False
        raise


def _update_delivery_log(
    delivery_logs_table,
    emergency_id: str,
    log_id: str,
    status: str,
    now_ms: int,
    failure_reason: Optional[str] = None,
    fcm_message_name: Optional[str] = None,
):
    update_parts = ["#s = :status", "updatedAt = :ts"]
    attr_names = {"#s": "status"}
    attr_values: Dict[str, Any] = {":status": status, ":ts": now_ms}

    if failure_reason is not None:
        update_parts.append("failureReason = :reason")
        attr_values[":reason"] = failure_reason
    if fcm_message_name is not None:
        update_parts.append("fcmMessageName = :msgName")
        attr_values[":msgName"] = fcm_message_name

    delivery_logs_table.update_item(
        Key={"emergencyId": emergency_id, "logId": log_id},
        UpdateExpression="SET " + ", ".join(update_parts),
        ExpressionAttributeNames=attr_names,
        ExpressionAttributeValues=attr_values,
    )


def _deactivate_unregistered_device(devices_table, user_id: str, now_ms: int):
    try:
        devices_table.update_item(
            Key={"userId": user_id},
            UpdateExpression="SET active = :inactive, unregisteredAt = :ts, updatedAt = :ts",
            ExpressionAttributeValues={":inactive": False, ":ts": now_ms},
        )
    except Exception as exc:
        logger.warning("Failed to mark unregistered device inactive for user %s: %s", user_id, type(exc).__name__)


def _process_sqs_record(
    record: Dict[str, Any],
    emergencies_table,
    delivery_logs_table,
    devices_table,
    fcm_client: FcmHttpV1Client,
) -> bool:
    """
    Processes a single SQS message.
    Returns True if the message is complete (acknowledge/delete from SQS),
    or False if a transient error occurred and SQS should retry this message.
    """
    now_ms = int(time.time() * 1000)

    try:
        job = json.loads(record.get("body") or "{}")
    except json.JSONDecodeError:
        logger.error("Discarding malformed SQS dispatch job JSON")
        return True

    if not isinstance(job, dict):
        logger.error("Discarding non-object SQS dispatch job")
        return True

    emergency_id = str(job.get("emergencyId", "")).strip()
    event_type = str(job.get("eventType", "EMERGENCY")).strip().upper()
    if not emergency_id:
        logger.error("Discarding SQS dispatch job missing emergencyId")
        return True

    # 1. Server-side Kill Switch check
    if _is_env_true("DISPATCH_KILL_SWITCH", "false"):
        logger.warning("DISPATCH_KILL_SWITCH is active; aborting FCM dispatch for %s (%s)", emergency_id, event_type)
        delivery_logs_table.put_item(
            Item={
                "emergencyId": emergency_id,
                "logId": f"system_killswitch_{event_type.lower()}",
                "recipientId": "SYSTEM",
                "channel": "CLOUD_PUSH",
                "status": "FAILED",
                "failureReason": "DISPATCH_KILL_SWITCH_ACTIVE",
                "updatedAt": now_ms,
            }
        )
        return True

    # 2. Verify incident record in DynamoDB (expiration & lifecycle guard)
    db_item = emergencies_table.get_item(Key={"emergencyId": emergency_id}).get("Item") or {}
    created_at = int(db_item.get("createdAt") or job.get("createdAt") or now_ms)
    expires_at = int(db_item.get("expiresAt") or job.get("expiresAt") or (created_at + DEFAULT_EXPIRATION_MS))

    if now_ms > expires_at:
        logger.info("Skipping expired %s alert %s (expiresAt=%s)", event_type, emergency_id, expires_at)
        return True

    if event_type == "EMERGENCY" and db_item.get("status") == "RESOLVED":
        logger.info("Skipping EMERGENCY dispatch for already RESOLVED alert %s", emergency_id)
        return True

    # 3. Backend-enforced TEST MODE (cannot be disabled by Android client payload)
    backend_test_mode = _is_env_true("BACKEND_TEST_MODE", "true")
    effective_test_mode = True if backend_test_mode else bool(db_item.get("isPrototypeTest", job.get("isPrototypeTest", False)))
    max_test_devices = _max_test_devices()

    target_zones = db_item.get("targetZones") or job.get("targetZones") or [ENTIRE_CAMPUS_ZONE]
    if isinstance(target_zones, str):
        target_zones = [z.strip() for z in target_zones.split(",") if z.strip()] or [ENTIRE_CAMPUS_ZONE]

    all_devices = _scan_all_devices(devices_table)
    target_devices = _select_target_devices(
        all_devices=all_devices,
        target_zones=target_zones,
        backend_test_mode=backend_test_mode,
        max_test_devices=max_test_devices,
    )

    if not target_devices:
        reason = "NO_APPROVED_TEST_DEVICES" if backend_test_mode else "NO_REGISTERED_DEVICES"
        logger.warning("No eligible target devices for %s (%s): %s", emergency_id, event_type, reason)
        delivery_logs_table.put_item(
            Item={
                "emergencyId": emergency_id,
                "logId": f"system_dispatch_{event_type.lower()}",
                "recipientId": "SYSTEM",
                "channel": "CLOUD_PUSH",
                "status": "FAILED",
                "failureReason": reason,
                "updatedAt": now_ms,
            }
        )
        return True

    zones_display = ", ".join(str(z) for z in target_zones)
    emergency_type = str(db_item.get("emergencyType") or job.get("emergencyType") or "OTHER")
    severity = str(db_item.get("severity") or job.get("severity") or "HIGH")
    created_by = str(db_item.get("createdBy") or job.get("createdBy") or "Campus Control")
    instructions = (
        str(job.get("instructions") or "Campus administrator has declared ALL CLEAR.")
        if event_type == "ALL_CLEAR"
        else str(db_item.get("instructions") or job.get("instructions") or "Follow official campus safety instructions.")
    )

    any_retryable_failure = False
    accepted_count = 0
    failed_count = 0

    for dev in target_devices:
        user_id = str(dev.get("userId", "")).strip()
        fcm_token = str(dev.get("fcmToken", "")).strip()
        if not user_id or not fcm_token:
            continue

        log_id = f"fcm_{event_type.lower()}_{user_id}"
        claimed = _claim_delivery_log(delivery_logs_table, emergency_id, log_id, user_id, now_ms)
        if not claimed:
            logger.info("Skipping already processed delivery %s for user %s", log_id, user_id)
            continue

        payload = build_fcm_v1_message(
            fcm_token=fcm_token,
            emergency_id=emergency_id,
            event_type=event_type,
            emergency_type=emergency_type,
            severity=severity,
            target_zones=zones_display,
            instructions=instructions,
            created_at_ms=created_at,
            created_by=created_by,
            expires_at_ms=expires_at,
            is_prototype_test=effective_test_mode,
        )

        try:
            result = fcm_client.send_message(payload)
        except FcmConfigurationError as cfg_err:
            logger.error("FCM configuration error during dispatch for %s: %s", emergency_id, cfg_err)
            _update_delivery_log(
                delivery_logs_table,
                emergency_id,
                log_id,
                status="FAILED",
                now_ms=int(time.time() * 1000),
                failure_reason="FIREBASE_SECRET_NOT_CONFIGURED",
            )
            # Non-retryable until admin configures AWS Secrets Manager
            return True

        finish_ms = int(time.time() * 1000)
        if result.accepted:
            accepted_count += 1
            _update_delivery_log(
                delivery_logs_table,
                emergency_id,
                log_id,
                status="CLOUD_ACCEPTED",
                now_ms=finish_ms,
                fcm_message_name=result.message_name or "",
            )
            logger.info(
                "FCM HTTP v1 accepted %s for user %s (token=%s)",
                emergency_id,
                user_id,
                redact_token(fcm_token),
            )
        elif result.unregistered:
            failed_count += 1
            _update_delivery_log(
                delivery_logs_table,
                emergency_id,
                log_id,
                status="FAILED",
                now_ms=finish_ms,
                failure_reason="FCM_TOKEN_UNREGISTERED",
            )
            _deactivate_unregistered_device(devices_table, user_id, finish_ms)
            logger.warning("Deactivated unregistered FCM token for user %s", user_id)
        elif result.retryable:
            failed_count += 1
            any_retryable_failure = True
            _update_delivery_log(
                delivery_logs_table,
                emergency_id,
                log_id,
                status="RETRY_PENDING",
                now_ms=finish_ms,
                failure_reason=result.error_code or "TRANSIENT_FCM_ERROR",
            )
            logger.warning(
                "Transient FCM error (%s) for %s user %s; scheduling SQS retry",
                result.error_code,
                emergency_id,
                user_id,
            )
        else:
            failed_count += 1
            _update_delivery_log(
                delivery_logs_table,
                emergency_id,
                log_id,
                status="FAILED",
                now_ms=finish_ms,
                failure_reason=result.error_code or "FCM_REJECTED",
            )
            logger.warning("Permanent FCM rejection (%s) for %s user %s", result.error_code, emergency_id, user_id)

    logger.info(
        "Dispatch pass complete for %s (%s): targets=%d accepted=%d failed=%d testMode=%s",
        emergency_id,
        event_type,
        len(target_devices),
        accepted_count,
        failed_count,
        backend_test_mode,
    )
    return not any_retryable_failure


def lambda_handler(event: Dict[str, Any], context: Any) -> Dict[str, Any]:
    ddb = _get_dynamodb()
    emergencies_table = ddb.Table(os.environ.get("EMERGENCIES_TABLE", "sentra-emergencies-test"))
    delivery_logs_table = ddb.Table(os.environ.get("DELIVERY_LOGS_TABLE", "sentra-delivery-logs-test"))
    devices_table = ddb.Table(os.environ.get("DEVICES_TABLE", "sentra-devices-test"))
    fcm_client = _get_fcm_client()

    batch_item_failures: List[Dict[str, str]] = []
    for record in event.get("Records", []):
        message_id = record.get("messageId", "")
        try:
            ok = _process_sqs_record(
                record=record,
                emergencies_table=emergencies_table,
                delivery_logs_table=delivery_logs_table,
                devices_table=devices_table,
                fcm_client=fcm_client,
            )
            if not ok and message_id:
                batch_item_failures.append({"itemIdentifier": message_id})
        except Exception as exc:
            logger.exception("Unhandled error processing SQS record %s: %s", message_id, type(exc).__name__)
            if message_id:
                batch_item_failures.append({"itemIdentifier": message_id})

    return {"batchItemFailures": batch_item_failures}
