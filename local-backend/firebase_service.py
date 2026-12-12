"""
SENTRA Local Prototype Firebase Admin SDK Notification Service.

Uses Firebase Admin Python SDK initialized strictly from the
GOOGLE_APPLICATION_CREDENTIALS environment variable (never hardcoded keys).

Guarantees:
- Sends real FCM HTTP v1 notifications strictly to individual approved test device tokens.
- Never sends to global campus topics (such as sentra_campus_all).
- Matches exact data keys expected by Android's SentraMessagingService.kt.
- Treats Firebase acceptance as 'FCM_ACCEPTED' (never claims confirmed device delivery).
- Redacts tokens in all log statements and handles unregistered tokens safely.
"""
import logging
import os
from dataclasses import dataclass
from typing import Any, Dict, List, Optional

logger = logging.getLogger("sentra.firebase")

ANDROID_EMERGENCY_CHANNEL_ID = "sentra_emergency_alerts"
DEFAULT_PROJECT_ID = "sentra-e9135"
DEFAULT_EXPIRATION_MS = 24 * 60 * 60 * 1000


@dataclass(frozen=True)
class FirebaseDispatchItemResult:
    device_id: str
    accepted: bool
    message_id: Optional[str] = None
    error: Optional[str] = None
    unregistered: bool = False


def redact_token(token: str) -> str:
    if not token:
        return "<empty>"
    if len(token) <= 12:
        return "***"
    return f"{token[:6]}...{token[-4:]}"


def build_sentra_fcm_data(
    incident_id: str,
    event_type: str,
    emergency_type: str,
    severity: str,
    target_zones: List[str],
    instructions: str,
    created_at_ms: int,
    created_by: str,
    is_prototype_test: bool = True,
) -> Dict[str, str]:
    """
    Produces the exact all-string data map read by Android's SentraMessagingService.kt
    and MainActivity.handleNotificationLaunchExtras().
    """
    is_all_clear = event_type.upper() == "ALL_CLEAR"
    zones_text = ", ".join(target_zones) if target_zones else "Entire Campus"
    prefix = "[SENTRA TEST] " if is_prototype_test else ""

    safe_instructions = instructions.strip()
    if is_prototype_test and not safe_instructions.startswith("[SENTRA TEST]"):
        safe_instructions = f"{prefix}{safe_instructions}"

    title = (
        f"{prefix}ALL CLEAR — Alert {incident_id}"
        if is_all_clear
        else f"{prefix}SENTRA ALERT: {emergency_type} ({zones_text})"
    )

    return {
        "eventType": "ALL_CLEAR" if is_all_clear else "EMERGENCY",
        "emergencyId": str(incident_id),
        "emergencyType": str(emergency_type or "OTHER"),
        "severity": str(severity or "HIGH"),
        "targetZones": zones_text,
        "instructions": safe_instructions,
        "title": title,
        "createdAt": str(int(created_at_ms)),
        "createdBy": str(created_by or "Campus Admin"),
        "expiresAt": str(int(created_at_ms) + DEFAULT_EXPIRATION_MS),
        "isPrototypeTest": "true" if is_prototype_test else "false",
    }


class LocalFirebaseService:
    def __init__(self, project_id: Optional[str] = None, messaging_module: Any = None):
        self.project_id = (project_id or os.environ.get("FIREBASE_PROJECT_ID") or DEFAULT_PROJECT_ID).strip()
        self._messaging = messaging_module
        self._ready = messaging_module is not None
        self._init_error: Optional[str] = None

        if messaging_module is None:
            self._initialize_sdk()

    @property
    def is_ready(self) -> bool:
        return self._ready

    @property
    def status_detail(self) -> str:
        if self._ready:
            return f"Firebase Admin SDK ready (project {self.project_id})"
        return self._init_error or "Firebase credentials not configured"

    def _initialize_sdk(self) -> None:
        creds_path = os.environ.get("GOOGLE_APPLICATION_CREDENTIALS", "").strip()
        if not creds_path:
            self._init_error = "GOOGLE_APPLICATION_CREDENTIALS is not set; Firebase Push disabled (Local Wi-Fi WebSocket still works)."
            logger.warning(self._init_error)
            return
        if not os.path.isfile(creds_path):
            self._init_error = f"Firebase service account file not found at GOOGLE_APPLICATION_CREDENTIALS path."
            logger.warning(self._init_error)
            return

        try:
            import firebase_admin
            from firebase_admin import credentials, messaging

            if not firebase_admin._apps:
                cred = credentials.Certificate(creds_path)
                firebase_admin.initialize_app(cred, {"projectId": self.project_id})
            self._messaging = messaging
            self._ready = True
            self._init_error = None
            logger.info("Firebase Admin SDK initialized for project %s", self.project_id)
        except Exception as exc:
            self._ready = False
            self._init_error = f"Firebase Admin initialization failed: {type(exc).__name__}"
            logger.error("Firebase Admin initialization error: %s", type(exc).__name__)

    def send_to_devices(
        self,
        devices: List[Dict[str, Any]],
        incident_id: str,
        event_type: str,
        emergency_type: str,
        severity: str,
        target_zones: List[str],
        instructions: str,
        created_at_ms: int,
        created_by: str,
    ) -> List[FirebaseDispatchItemResult]:
        """
        Sends individual high-priority FCM messages to each approved device's token.
        Never publishes to global topics.
        """
        if not self._ready or self._messaging is None:
            return [
                FirebaseDispatchItemResult(
                    device_id=str(d.get("deviceId", "")),
                    accepted=False,
                    error=self._init_error or "FIREBASE_NOT_CONFIGURED",
                )
                for d in devices
            ]

        data_map = build_sentra_fcm_data(
            incident_id=incident_id,
            event_type=event_type,
            emergency_type=emergency_type,
            severity=severity,
            target_zones=target_zones,
            instructions=instructions,
            created_at_ms=created_at_ms,
            created_by=created_by,
            is_prototype_test=True,
        )
        title = data_map["title"]
        body = f"{data_map['instructions']} [ID: {incident_id}]"

        results: List[FirebaseDispatchItemResult] = []
        for dev in devices:
            device_id = str(dev.get("deviceId", ""))
            token = str(dev.get("fcmToken", "")).strip()
            if not token:
                results.append(
                    FirebaseDispatchItemResult(
                        device_id=device_id,
                        accepted=False,
                        error="MISSING_FCM_TOKEN",
                    )
                )
                continue

            try:
                msg = self._messaging.Message(
                    token=token,
                    data=data_map,
                    notification=self._messaging.Notification(title=title, body=body),
                    android=self._messaging.AndroidConfig(
                        priority="high",
                        ttl=3600,
                        notification=self._messaging.AndroidNotification(
                            channel_id=ANDROID_EMERGENCY_CHANNEL_ID,
                            title=title,
                            body=body,
                            priority="max",
                            default_sound=True,
                            default_vibrate_timings=True,
                        ),
                    ),
                )
                message_id = self._messaging.send(msg)
                logger.info(
                    "FCM accepted %s (%s) for device %s (token=%s)",
                    incident_id,
                    event_type,
                    device_id,
                    redact_token(token),
                )
                results.append(
                    FirebaseDispatchItemResult(
                        device_id=device_id,
                        accepted=True,
                        message_id=str(message_id),
                    )
                )
            except Exception as exc:
                err_name = type(exc).__name__
                err_text = str(exc)
                is_unregistered = "UnregisteredError" in err_name or "UNREGISTERED" in err_text.upper() or "NOT_FOUND" in err_text.upper()
                logger.warning(
                    "FCM send failed for device %s (token=%s): %s",
                    device_id,
                    redact_token(token),
                    err_name,
                )
                results.append(
                    FirebaseDispatchItemResult(
                        device_id=device_id,
                        accepted=False,
                        error="FCM_TOKEN_UNREGISTERED" if is_unregistered else err_name,
                        unregistered=is_unregistered,
                    )
                )

        return results
