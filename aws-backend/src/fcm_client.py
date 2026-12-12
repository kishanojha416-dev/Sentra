"""
SENTRA Firebase Cloud Messaging HTTP v1 Client.

Authenticates server-to-server using a Firebase Service Account JSON stored
exclusively in AWS Secrets Manager, exchanges it for short-lived OAuth 2.0
access tokens via google-auth, and sends structured Android high-priority
emergency messages via the FCM HTTP v1 REST API.

Security guarantees:
- Never hardcodes or logs private keys, service account JSON, or raw FCM tokens.
- Fails cleanly with FcmConfigurationError if the secret is missing or still a placeholder.
- Distinguishes permanent token failures (UNREGISTERED/INVALID_ARGUMENT) from
  transient errors (429/5xx/timeouts) so SQS retries safely without infinite loops.
"""
import json
import logging
import os
from dataclasses import dataclass
from typing import Any, Dict, Optional

import boto3
import requests
from google.auth.transport.requests import Request as GoogleAuthRequest
from google.oauth2 import service_account

logger = logging.getLogger(__name__)

FCM_SCOPES = ["https://www.googleapis.com/auth/firebase.messaging"]
FCM_ENDPOINT_TEMPLATE = "https://fcm.googleapis.com/v1/projects/{project_id}/messages:send"
ANDROID_EMERGENCY_CHANNEL_ID = "sentra_emergency_alerts"
DEFAULT_HTTP_TIMEOUT_SECONDS = 10


class FcmConfigurationError(Exception):
    """Raised when Firebase credentials in AWS Secrets Manager are unconfigured or invalid."""


@dataclass(frozen=True)
class FcmSendResult:
    accepted: bool
    message_name: Optional[str] = None
    error_code: Optional[str] = None
    http_status: int = 0
    retryable: bool = False
    unregistered: bool = False


def redact_token(token: str) -> str:
    """Returns a non-sensitive redacted fingerprint of an FCM token for safe logging."""
    if not token:
        return "<empty>"
    if len(token) <= 12:
        return "***"
    return f"{token[:6]}...{token[-4:]}"


def build_fcm_v1_message(
    fcm_token: str,
    emergency_id: str,
    event_type: str,
    emergency_type: str,
    severity: str,
    target_zones: str,
    instructions: str,
    created_at_ms: int,
    created_by: str,
    expires_at_ms: int,
    is_prototype_test: bool,
    custom_title: Optional[str] = None,
) -> Dict[str, Any]:
    """
    Constructs an FCM HTTP v1 payload fully compatible with Android's
    SentraMessagingService.kt and MainActivity.handleNotificationLaunchExtras().

    FCM HTTP v1 strictly requires every value inside message.data to be a string.
    Including both data and android.notification ensures reliable alert delivery
    and tapping behavior in foreground, background, and killed app states.
    """
    is_all_clear = event_type.upper() == "ALL_CLEAR"
    test_prefix = "[SENTRA TEST] " if is_prototype_test else ""

    safe_instructions = str(instructions or "").strip()
    if is_prototype_test and not safe_instructions.startswith("[SENTRA TEST]"):
        safe_instructions = f"{test_prefix}{safe_instructions}"

    if custom_title:
        title = custom_title.strip()
    elif is_all_clear:
        title = f"{test_prefix}ALL CLEAR — Alert {emergency_id}"
    else:
        title = f"{test_prefix}SENTRA ALERT: {emergency_type} ({target_zones})"

    if is_prototype_test and not title.startswith("[SENTRA TEST]"):
        title = f"{test_prefix}{title}"

    notification_body = (
        f"{safe_instructions} [ID: {emergency_id}]"
        if safe_instructions and f"[ID: {emergency_id}]" not in safe_instructions
        else (safe_instructions or f"Emergency Alert {emergency_id}")
    )

    # All FCM HTTP v1 data values MUST be strings
    data_map: Dict[str, str] = {
        "eventType": "ALL_CLEAR" if is_all_clear else "EMERGENCY",
        "emergencyId": str(emergency_id),
        "emergencyType": str(emergency_type or "OTHER"),
        "severity": str(severity or "HIGH"),
        "targetZones": str(target_zones or "Entire Campus"),
        "instructions": safe_instructions,
        "title": title,
        "createdAt": str(int(created_at_ms)),
        "createdBy": str(created_by or "Campus Control"),
        "expiresAt": str(int(expires_at_ms)),
        "isPrototypeTest": "true" if is_prototype_test else "false",
    }

    return {
        "message": {
            "token": fcm_token,
            "data": data_map,
            "notification": {
                "title": title,
                "body": notification_body,
            },
            "android": {
                "priority": "HIGH",
                "ttl": "3600s",
                "notification": {
                    "channel_id": ANDROID_EMERGENCY_CHANNEL_ID,
                    "title": title,
                    "body": notification_body,
                    "default_sound": True,
                    "default_vibrate_timings": True,
                    "notification_priority": "PRIORITY_MAX",
                    "visibility": "PUBLIC",
                },
            },
        }
    }


class FcmHttpV1Client:
    """
    Warm-container-cached FCM HTTP v1 client backed by AWS Secrets Manager.
    """

    def __init__(
        self,
        secret_arn: Optional[str] = None,
        project_id: Optional[str] = None,
        secrets_client: Any = None,
        http_session: Optional[requests.Session] = None,
        timeout_seconds: int = DEFAULT_HTTP_TIMEOUT_SECONDS,
    ):
        self.secret_arn = (secret_arn or os.environ.get("FIREBASE_SECRET_ARN", "")).strip()
        self.project_id = (project_id or os.environ.get("FIREBASE_PROJECT_ID", "")).strip()
        self._secrets_client = secrets_client
        self._session = http_session or requests.Session()
        self._timeout = timeout_seconds
        self._credentials: Optional[service_account.Credentials] = None
        self._resolved_project_id: str = self.project_id

    def _get_secrets_client(self):
        if self._secrets_client is None:
            self._secrets_client = boto3.client("secretsmanager")
        return self._secrets_client

    def _load_credentials(self) -> service_account.Credentials:
        if self._credentials is not None:
            return self._credentials

        if not self.secret_arn:
            raise FcmConfigurationError("FIREBASE_SECRET_ARN environment variable is not configured.")

        try:
            secret_resp = self._get_secrets_client().get_secret_value(SecretId=self.secret_arn)
        except Exception as exc:
            raise FcmConfigurationError(f"Unable to read Firebase secret from AWS Secrets Manager: {type(exc).__name__}") from exc

        secret_str = secret_resp.get("SecretString") or ""
        if not secret_str.strip():
            raise FcmConfigurationError("Firebase secret in AWS Secrets Manager is empty.")

        try:
            service_account_info = json.loads(secret_str)
        except json.JSONDecodeError as exc:
            raise FcmConfigurationError("Firebase secret is not valid JSON.") from exc

        if not isinstance(service_account_info, dict) or service_account_info.get("_placeholder"):
            raise FcmConfigurationError(
                "Firebase service account secret still holds the initial placeholder. "
                "Update it in AWS Secrets Manager Console with the real Firebase service account JSON."
            )

        required_fields = ("type", "project_id", "private_key", "client_email", "token_uri")
        missing = [field for field in required_fields if not service_account_info.get(field)]
        if missing:
            raise FcmConfigurationError(f"Firebase service account JSON is missing required fields: {', '.join(missing)}")

        secret_project_id = str(service_account_info.get("project_id", "")).strip()
        if self.project_id and secret_project_id and self.project_id != secret_project_id:
            logger.warning(
                "Configured FIREBASE_PROJECT_ID (%s) differs from service account project_id (%s); using service account project_id",
                self.project_id,
                secret_project_id,
            )
        self._resolved_project_id = secret_project_id or self.project_id
        if not self._resolved_project_id:
            raise FcmConfigurationError("Firebase project_id could not be determined.")

        try:
            self._credentials = service_account.Credentials.from_service_account_info(
                service_account_info,
                scopes=FCM_SCOPES,
            )
        except Exception as exc:
            raise FcmConfigurationError(f"Failed to initialize Google service account credentials: {type(exc).__name__}") from exc

        return self._credentials

    def _get_access_token(self) -> str:
        creds = self._load_credentials()
        if not creds.valid or not creds.token:
            creds.refresh(GoogleAuthRequest(session=self._session))
        if not creds.token:
            raise FcmConfigurationError("OAuth 2.0 token refresh succeeded without returning an access token.")
        return creds.token

    def send_message(self, payload: Dict[str, Any]) -> FcmSendResult:
        access_token = self._get_access_token()
        endpoint = FCM_ENDPOINT_TEMPLATE.format(project_id=self._resolved_project_id)
        headers = {
            "Authorization": f"Bearer {access_token}",
            "Content-Type": "application/json; charset=UTF-8",
        }

        try:
            resp = self._session.post(
                endpoint,
                headers=headers,
                json=payload,
                timeout=self._timeout,
            )
        except requests.RequestException as exc:
            return FcmSendResult(
                accepted=False,
                error_code=f"NETWORK_ERROR:{type(exc).__name__}",
                http_status=0,
                retryable=True,
                unregistered=False,
            )

        if 200 <= resp.status_code < 300:
            try:
                body = resp.json()
            except ValueError:
                body = {}
            return FcmSendResult(
                accepted=True,
                message_name=body.get("name"),
                http_status=resp.status_code,
            )

        error_code = self._extract_fcm_error_code(resp)
        unregistered = resp.status_code == 404 or error_code in ("UNREGISTERED", "NOT_FOUND")
        retryable = resp.status_code in (429, 500, 502, 503, 504) or error_code in (
            "UNAVAILABLE",
            "INTERNAL",
            "QUOTA_EXCEEDED",
        )
        return FcmSendResult(
            accepted=False,
            error_code=error_code or f"HTTP_{resp.status_code}",
            http_status=resp.status_code,
            retryable=retryable,
            unregistered=unregistered,
        )

    @staticmethod
    def _extract_fcm_error_code(resp: requests.Response) -> str:
        try:
            body = resp.json()
        except ValueError:
            return f"HTTP_{resp.status_code}"
        err = body.get("error", {}) if isinstance(body, dict) else {}
        for detail in err.get("details", []):
            if isinstance(detail, dict) and detail.get("errorCode"):
                return str(detail["errorCode"]).upper()
        if err.get("status"):
            return str(err["status"]).upper()
        return f"HTTP_{resp.status_code}"
