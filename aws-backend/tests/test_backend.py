"""
Automated unit tests for SENTRA AWS Backend (handler.py, dispatch_worker.py, fcm_client.py).

Uses strictly mocked DynamoDB, SQS, Secrets Manager, and FCM HTTP v1 calls:
- Never sends real FCM notifications or SMS messages.
- Never connects to live AWS accounts.
- Validates Cognito JWT sub/RBAC enforcement, malformed JSON handling, idempotency,
  backend-enforced TEST MODE (max 5 approved test devices), kill switch, expiration/resolution
  guards, unregistered token cleanup, partial SQS batch retries, and Android payload parity.
"""
import importlib
import json
import os
import sys
import time
import types
import unittest
from pathlib import Path

SRC_DIR = str(Path(__file__).resolve().parent.parent / "src")
if SRC_DIR not in sys.path:
    sys.path.insert(0, SRC_DIR)


# Provide lightweight stubs only if third-party cloud libraries are not installed in the local test environment.
class FakeClientError(Exception):
    def __init__(self, code: str, message: str = ""):
        super().__init__(message or code)
        self.response = {"Error": {"Code": code, "Message": message or code}}


def _install_stubs_if_needed():
    if "botocore.exceptions" not in sys.modules:
        try:
            import botocore.exceptions  # noqa: F401
        except ImportError:
            botocore_mod = types.ModuleType("botocore")
            exc_mod = types.ModuleType("botocore.exceptions")
            exc_mod.ClientError = FakeClientError
            sys.modules["botocore"] = botocore_mod
            sys.modules["botocore.exceptions"] = exc_mod

    if "boto3" not in sys.modules:
        try:
            import boto3  # noqa: F401
        except ImportError:
            boto3_mod = types.ModuleType("boto3")
            boto3_mod.resource = lambda *a, **k: None
            boto3_mod.client = lambda *a, **k: None
            ddb_mod = types.ModuleType("boto3.dynamodb")
            cond_mod = types.ModuleType("boto3.dynamodb.conditions")

            class _FakeKey:
                def __init__(self, name):
                    self.name = name

                def eq(self, value):
                    return (self.name, value)

            cond_mod.Key = _FakeKey
            sys.modules["boto3"] = boto3_mod
            sys.modules["boto3.dynamodb"] = ddb_mod
            sys.modules["boto3.dynamodb.conditions"] = cond_mod

    if "requests" not in sys.modules:
        try:
            import requests  # noqa: F401
        except ImportError:
            req_mod = types.ModuleType("requests")

            class RequestException(Exception):
                pass

            class Session:
                pass

            class Response:
                status_code = 200

                def json(self):
                    return {}

            req_mod.RequestException = RequestException
            req_mod.Session = Session
            req_mod.Response = Response
            sys.modules["requests"] = req_mod

    if "google.oauth2.service_account" not in sys.modules:
        try:
            import google.oauth2.service_account  # noqa: F401
        except ImportError:
            google_mod = types.ModuleType("google")
            auth_mod = types.ModuleType("google.auth")
            transport_mod = types.ModuleType("google.auth.transport")
            req_mod = types.ModuleType("google.auth.transport.requests")
            oauth2_mod = types.ModuleType("google.oauth2")
            sa_mod = types.ModuleType("google.oauth2.service_account")

            class FakeGoogleRequest:
                def __init__(self, session=None):
                    self.session = session

            class FakeCredentials:
                def __init__(self, info, scopes=None):
                    self.info = info
                    self.scopes = scopes
                    self.valid = False
                    self.token = None

                @classmethod
                def from_service_account_info(cls, info, scopes=None):
                    return cls(info, scopes)

                def refresh(self, request):
                    self.valid = True
                    self.token = "mock-oauth2-access-token"

            req_mod.Request = FakeGoogleRequest
            sa_mod.Credentials = FakeCredentials
            oauth2_mod.service_account = sa_mod
            sys.modules["google"] = google_mod
            sys.modules["google.auth"] = auth_mod
            sys.modules["google.auth.transport"] = transport_mod
            sys.modules["google.auth.transport.requests"] = req_mod
            sys.modules["google.oauth2"] = oauth2_mod
            sys.modules["google.oauth2.service_account"] = sa_mod


_install_stubs_if_needed()

from botocore.exceptions import ClientError  # noqa: E402
import fcm_client  # noqa: E402
import handler  # noqa: E402
import dispatch_worker  # noqa: E402


class InMemoryTable:
    """Minimal in-memory DynamoDB table simulator supporting keys & conditional writes."""

    def __init__(self, pk_name: str, sk_name: str = None):
        self.pk_name = pk_name
        self.sk_name = sk_name
        self.items = {}

    def _key(self, item_or_key: dict):
        if self.sk_name:
            return (item_or_key[self.pk_name], item_or_key[self.sk_name])
        return item_or_key[self.pk_name]

    def put_item(self, Item, ConditionExpression=None, ExpressionAttributeNames=None, ExpressionAttributeValues=None):
        k = self._key(Item)
        existing = self.items.get(k)
        if ConditionExpression:
            if ConditionExpression == "attribute_not_exists(emergencyId)" and existing is not None:
                raise ClientError({"Error": {"Code": "ConditionalCheckFailedException"}}, "PutItem") if ClientError is not FakeClientError else FakeClientError("ConditionalCheckFailedException")
            if "attribute_not_exists(logId)" in ConditionExpression and existing is not None:
                retry_val = (ExpressionAttributeValues or {}).get(":retryable")
                if not (retry_val and existing.get("status") == retry_val):
                    raise ClientError({"Error": {"Code": "ConditionalCheckFailedException"}}, "PutItem") if ClientError is not FakeClientError else FakeClientError("ConditionalCheckFailedException")
        self.items[k] = dict(Item)

    def get_item(self, Key):
        item = self.items.get(self._key(Key))
        return {"Item": dict(item)} if item is not None else {}

    def scan(self, **kwargs):
        return {"Items": [dict(v) for v in self.items.values()]}

    def query(self, KeyConditionExpression):
        if isinstance(KeyConditionExpression, tuple):
            attr, val = KeyConditionExpression
            return {"Items": [dict(v) for v in self.items.values() if v.get(attr) == val]}
        return {"Items": [dict(v) for v in self.items.values()]}

    def update_item(self, Key, UpdateExpression, ExpressionAttributeNames=None, ExpressionAttributeValues=None):
        k = self._key(Key)
        item = dict(self.items.get(k, dict(Key)))
        names = ExpressionAttributeNames or {}
        values = ExpressionAttributeValues or {}
        expr = UpdateExpression.strip()
        if expr.upper().startswith("SET "):
            expr = expr[4:]
        # Split on top-level commas only (preserving commas inside if_not_exists(...))
        clauses = []
        depth = 0
        buf = []
        for ch in expr:
            if ch == "(":
                depth += 1
            elif ch == ")":
                depth -= 1
            if ch == "," and depth == 0:
                clauses.append("".join(buf).strip())
                buf = []
            else:
                buf.append(ch)
        if buf:
            clauses.append("".join(buf).strip())

        for clause in clauses:
            lhs, rhs = [p.strip() for p in clause.split("=", 1)]
            attr_name = names.get(lhs, lhs)
            if rhs.startswith("if_not_exists(") and rhs.endswith(")"):
                inner = rhs[len("if_not_exists("):-1]
                existing_field, fallback_placeholder = [p.strip() for p in inner.split(",", 1)]
                if existing_field not in item:
                    item[attr_name] = values[fallback_placeholder]
            else:
                item[attr_name] = values[rhs]
        self.items[k] = item


class FakeDynamoDb:
    def __init__(self):
        self.tables = {
            "sentra-emergencies-test": InMemoryTable("emergencyId"),
            "sentra-recipients-test": InMemoryTable("recipientId"),
            "sentra-delivery-logs-test": InMemoryTable("emergencyId", "logId"),
            "sentra-acknowledgements-test": InMemoryTable("emergencyId", "acknowledgementId"),
            "sentra-devices-test": InMemoryTable("userId"),
        }

    def Table(self, name):
        return self.tables[name]


class FakeSqs:
    def __init__(self):
        self.messages = []

    def send_message(self, QueueUrl, MessageBody):
        self.messages.append({"QueueUrl": QueueUrl, "MessageBody": MessageBody})
        return {"MessageId": f"msg-{len(self.messages)}"}


class FakeHttpResponse:
    def __init__(self, status_code: int, payload: dict):
        self.status_code = status_code
        self._payload = payload

    def json(self):
        return self._payload


class FakeHttpSession:
    def __init__(self, responses):
        self.responses = list(responses)
        self.calls = []

    def post(self, url, headers=None, json=None, timeout=None):
        self.calls.append({"url": url, "headers": headers, "json": json, "timeout": timeout})
        if self.responses:
            return self.responses.pop(0)
        return FakeHttpResponse(200, {"name": "projects/sentra-e9135/messages/default-ok"})


class FakeSecretsManager:
    def __init__(self, secret_string: str):
        self.secret_string = secret_string
        self.fetch_count = 0

    def get_secret_value(self, SecretId):
        self.fetch_count += 1
        return {"SecretString": self.secret_string}


def _api_event(method, resource, body=None, sub="user-sub-1", groups="STUDENT", name="Test User", path_params=None):
    ev = {
        "httpMethod": method,
        "resource": resource,
        "pathParameters": path_params or {},
        "body": json.dumps(body) if isinstance(body, dict) else body,
    }
    if sub is not None:
        ev["requestContext"] = {
            "authorizer": {
                "claims": {
                    "sub": sub,
                    "cognito:groups": groups,
                    "name": name,
                }
            }
        }
    return ev


class SentraBackendTests(unittest.TestCase):
    def setUp(self):
        self.ddb = FakeDynamoDb()
        self.sqs = FakeSqs()
        handler._dynamodb = self.ddb
        handler._sqs = self.sqs
        dispatch_worker._dynamodb = self.ddb
        dispatch_worker._fcm_client = None

        os.environ["EMERGENCIES_TABLE"] = "sentra-emergencies-test"
        os.environ["RECIPIENTS_TABLE"] = "sentra-recipients-test"
        os.environ["DELIVERY_LOGS_TABLE"] = "sentra-delivery-logs-test"
        os.environ["ACKS_TABLE"] = "sentra-acknowledgements-test"
        os.environ["DEVICES_TABLE"] = "sentra-devices-test"
        os.environ["ALERT_QUEUE_URL"] = "https://sqs.ap-south-1.amazonaws.com/123456789012/sentra-alert-queue-test"
        os.environ["BACKEND_TEST_MODE"] = "true"
        os.environ["MAX_TEST_DEVICES"] = "5"
        os.environ["DISPATCH_KILL_SWITCH"] = "false"
        os.environ["FIREBASE_PROJECT_ID"] = "sentra-e9135"
        os.environ["FIREBASE_SECRET_ARN"] = "arn:aws:secretsmanager:ap-south-1:123456789012:secret:sentra/firebase-service-account-test"

    def test_health_endpoint_unauthenticated(self):
        resp = handler.lambda_handler(_api_event("GET", "/health", sub=None), None)
        self.assertEqual(resp["statusCode"], 200)
        data = json.loads(resp["body"])
        self.assertEqual(data["status"], "OK")
        self.assertTrue(data["testMode"])
        self.assertEqual(data["firebaseProjectId"], "sentra-e9135")

    def test_malformed_json_returns_400(self):
        resp = handler.lambda_handler(_api_event("POST", "/devices/register", body="{not-json"), None)
        self.assertEqual(resp["statusCode"], 400)

    def test_student_cannot_create_or_resolve_emergency(self):
        create_resp = handler.lambda_handler(
            _api_event(
                "POST",
                "/emergencies",
                body={
                    "emergencyId": "SNT10001",
                    "emergencyType": "FIRE",
                    "instructions": "Evacuate now",
                    "targetZones": ["IIST Block A"],
                },
                sub="student-sub-1",
                groups="STUDENT",
            ),
            None,
        )
        self.assertEqual(create_resp["statusCode"], 403)
        self.assertEqual(len(self.sqs.messages), 0)

        resolve_resp = handler.lambda_handler(
            _api_event("POST", "/emergencies/{id}/resolve", body={}, sub="student-sub-1", groups="STUDENT", path_params={"id": "SNT10001"}),
            None,
        )
        self.assertEqual(resolve_resp["statusCode"], 403)

    def test_device_registration_uses_jwt_sub_and_preserves_test_approval(self):
        # Student tries to spoof userId="other-user" and role="ADMIN"
        reg_resp = handler.lambda_handler(
            _api_event(
                "POST",
                "/devices/register",
                body={
                    "userId": "spoofed-other-user",
                    "fcmToken": "fcm_token_real_length_1234567890",
                    "role": "ADMIN",
                    "campusZone": "IIST Block A",
                },
                sub="student-sub-1",
                groups="STUDENT",
                name="Student One",
            ),
            None,
        )
        self.assertEqual(reg_resp["statusCode"], 200)
        devices = self.ddb.Table("sentra-devices-test")
        self.assertIsNone(devices.get_item(Key={"userId": "spoofed-other-user"}).get("Item"))
        stored = devices.get_item(Key={"userId": "student-sub-1"})["Item"]
        self.assertEqual(stored["role"], "STUDENT")
        self.assertFalse(stored["isApprovedTestDevice"])

        # Admin approves student-sub-1 as a test device
        approve_resp = handler.lambda_handler(
            _api_event(
                "POST",
                "/admin/test-devices",
                body={"userId": "student-sub-1", "approved": True},
                sub="admin-sub-1",
                groups="ADMIN",
            ),
            None,
        )
        self.assertEqual(approve_resp["statusCode"], 200)
        self.assertTrue(devices.get_item(Key={"userId": "student-sub-1"})["Item"]["isApprovedTestDevice"])

        # Token refresh via POST /devices/register MUST preserve isApprovedTestDevice=True
        refresh_resp = handler.lambda_handler(
            _api_event(
                "POST",
                "/devices/register",
                body={"fcmToken": "fcm_token_refreshed_9876543210", "campusZone": "IIST Block B"},
                sub="student-sub-1",
                groups="STUDENT",
            ),
            None,
        )
        self.assertEqual(refresh_resp["statusCode"], 200)
        refreshed = devices.get_item(Key={"userId": "student-sub-1"})["Item"]
        self.assertEqual(refreshed["fcmToken"], "fcm_token_refreshed_9876543210")
        self.assertTrue(refreshed["isApprovedTestDevice"])

        # Sign-out unregister deactivates device
        unreg_resp = handler.lambda_handler(
            _api_event("POST", "/devices/unregister", body={}, sub="student-sub-1", groups="STUDENT"),
            None,
        )
        self.assertEqual(unreg_resp["statusCode"], 200)
        unreg = devices.get_item(Key={"userId": "student-sub-1"})["Item"]
        self.assertFalse(unreg["active"])
        self.assertEqual(unreg["fcmToken"], "")

    def test_duplicate_emergency_is_idempotent_and_enforces_backend_test_mode(self):
        payload = {
            "emergencyId": "SNTDUP01",
            "emergencyType": "FIRE",
            "severity": "CRITICAL",
            "instructions": "Evacuate IIST Block A immediately.",
            "targetZones": ["IIST Block A"],
            "isPrototypeTest": False,  # Client attempts to disable test mode
        }
        r1 = handler.lambda_handler(_api_event("POST", "/emergencies", body=payload, sub="admin-1", groups="ADMIN", name="Admin"), None)
        self.assertEqual(r1["statusCode"], 201)
        self.assertTrue(json.loads(r1["body"])["testMode"])  # Backend forced TEST MODE
        self.assertEqual(len(self.sqs.messages), 1)

        # Duplicate POST returns 200 without enqueueing a second SQS message
        r2 = handler.lambda_handler(_api_event("POST", "/emergencies", body=payload, sub="admin-1", groups="ADMIN", name="Admin"), None)
        self.assertEqual(r2["statusCode"], 200)
        self.assertTrue(json.loads(r2["body"])["duplicate"])
        self.assertEqual(len(self.sqs.messages), 1)

    def test_sync_rejects_student_admin_ops_into_failed_ids(self):
        sync_body = {
            "operations": [
                {
                    "operationId": "CREATE_EMERGENCY_SNT999",
                    "operationType": "CREATE_EMERGENCY",
                    "entityId": "SNT999",
                    "payloadJson": json.dumps({"emergencyId": "SNT999", "instructions": "Spoofed"}),
                },
                {
                    "operationId": "ACKNOWLEDGE_SAFE_ack1",
                    "operationType": "ACKNOWLEDGE_SAFE",
                    "entityId": "ack1",
                    "payloadJson": json.dumps({"emergencyId": "SNT123", "userId": "spoofed"}),
                },
            ]
        }
        resp = handler.lambda_handler(_api_event("POST", "/sync", body=sync_body, sub="student-sub-2", groups="STUDENT", name="Student 2"), None)
        self.assertEqual(resp["statusCode"], 200)
        data = json.loads(resp["body"])
        self.assertIn("CREATE_EMERGENCY_SNT999", data["failedIds"])
        self.assertNotIn("CREATE_EMERGENCY_SNT999", data["processedIds"])
        self.assertIn("ACKNOWLEDGE_SAFE_ack1", data["processedIds"])
        # Verify acknowledgement was written under JWT sub, not spoofed userId
        ack = self.ddb.Table("sentra-acknowledgements-test").get_item(
            Key={"emergencyId": "SNT123", "acknowledgementId": "ack_SNT123_student-sub-2"}
        )["Item"]
        self.assertEqual(ack["userId"], "student-sub-2")

    def test_dispatch_worker_test_mode_cap_idempotency_and_payload_parity(self):
        # Seed 7 devices: 6 approved + 1 unapproved
        devices_table = self.ddb.Table("sentra-devices-test")
        for i in range(1, 7):
            devices_table.put_item(
                Item={
                    "userId": f"test-user-{i}",
                    "fcmToken": f"token_for_user_{i}_0123456789abcdef",
                    "campusZone": "IIST Block A",
                    "active": True,
                    "isApprovedTestDevice": True,
                    "updatedAt": 1000 + i,
                }
            )
        devices_table.put_item(
            Item={
                "userId": "unapproved-user",
                "fcmToken": "token_unapproved_0123456789abcdef",
                "campusZone": "IIST Block A",
                "active": True,
                "isApprovedTestDevice": False,
                "updatedAt": 9999,
            }
        )

        # Create emergency through API Lambda
        handler.lambda_handler(
            _api_event(
                "POST",
                "/emergencies",
                body={
                    "emergencyId": "SNT3PHONE",
                    "emergencyType": "FIRE",
                    "severity": "CRITICAL",
                    "instructions": "Proceed to Assembly Point.",
                    "targetZones": ["IIST Block A"],
                    "isPrototypeTest": False,
                },
                sub="admin-1",
                groups="ADMIN",
                name="Campus Admin",
            ),
            None,
        )
        sqs_body = self.sqs.messages[0]["MessageBody"]

        fake_secret = json.dumps({
            "type": "service_account",
            "project_id": "sentra-e9135",
            "private_key": "-----BEGIN PRIVATE KEY-----\nMOCK\n-----END PRIVATE KEY-----\n",
            "client_email": "firebase-adminsdk@sentra-e9135.iam.gserviceaccount.com",
            "token_uri": "https://oauth2.googleapis.com/token",
        })
        fake_session = FakeHttpSession([FakeHttpResponse(200, {"name": f"projects/sentra-e9135/messages/{i}"}) for i in range(5)])
        dispatch_worker._fcm_client = fcm_client.FcmHttpV1Client(
            secret_arn=os.environ["FIREBASE_SECRET_ARN"],
            project_id="sentra-e9135",
            secrets_client=FakeSecretsManager(fake_secret),
            http_session=fake_session,
        )

        # Dispatch SQS event
        result = dispatch_worker.lambda_handler({"Records": [{"messageId": "m1", "body": sqs_body}]}, None)
        self.assertEqual(result["batchItemFailures"], [])
        # Hard-capped at MAX_TEST_DEVICES=5 (even though 6 approved + 1 unapproved existed)
        self.assertEqual(len(fake_session.calls), 5)

        # Validate FCM HTTP v1 payload parity with SentraMessagingService.kt
        sent_msg = fake_session.calls[0]["json"]["message"]
        self.assertEqual(fake_session.calls[0]["url"], "https://fcm.googleapis.com/v1/projects/sentra-e9135/messages:send")
        self.assertEqual(sent_msg["android"]["priority"], "HIGH")
        self.assertEqual(sent_msg["android"]["notification"]["channel_id"], "sentra_emergency_alerts")
        for key, val in sent_msg["data"].items():
            self.assertIsInstance(val, str, f"FCM v1 data[{key}] must be string")
        self.assertEqual(sent_msg["data"]["eventType"], "EMERGENCY")
        self.assertEqual(sent_msg["data"]["emergencyId"], "SNT3PHONE")
        self.assertEqual(sent_msg["data"]["isPrototypeTest"], "true")
        self.assertTrue(sent_msg["data"]["instructions"].startswith("[SENTRA TEST]"))

        # Re-delivering the exact same SQS message MUST be idempotent (0 additional FCM sends!)
        result2 = dispatch_worker.lambda_handler({"Records": [{"messageId": "m1-dup", "body": sqs_body}]}, None)
        self.assertEqual(result2["batchItemFailures"], [])
        self.assertEqual(len(fake_session.calls), 5)

    def test_dispatch_worker_kill_switch_and_placeholder_secret_fail_safely(self):
        devices_table = self.ddb.Table("sentra-devices-test")
        devices_table.put_item(
            Item={
                "userId": "u1",
                "fcmToken": "token_u1_12345678901234567890",
                "campusZone": "Entire Campus",
                "active": True,
                "isApprovedTestDevice": True,
                "updatedAt": 1000,
            }
        )
        job = json.dumps({
            "eventType": "EMERGENCY",
            "emergencyId": "SNTKILL1",
            "emergencyType": "SECURITY",
            "instructions": "Test kill switch",
            "targetZones": ["Entire Campus"],
            "createdAt": int(time.time() * 1000),
        })

        # 1. Kill switch enabled -> 0 FCM calls
        os.environ["DISPATCH_KILL_SWITCH"] = "true"
        fake_session = FakeHttpSession([])
        dispatch_worker._fcm_client = fcm_client.FcmHttpV1Client(
            secret_arn=os.environ["FIREBASE_SECRET_ARN"],
            project_id="sentra-e9135",
            secrets_client=FakeSecretsManager('{"_placeholder": true}'),
            http_session=fake_session,
        )
        res_kill = dispatch_worker.lambda_handler({"Records": [{"messageId": "mkill", "body": job}]}, None)
        self.assertEqual(res_kill["batchItemFailures"], [])
        self.assertEqual(len(fake_session.calls), 0)

        # 2. Kill switch disabled, placeholder secret -> fails safely without infinite SQS retry
        os.environ["DISPATCH_KILL_SWITCH"] = "false"
        res_cfg = dispatch_worker.lambda_handler({"Records": [{"messageId": "mcfg", "body": job}]}, None)
        self.assertEqual(res_cfg["batchItemFailures"], [])
        log = self.ddb.Table("sentra-delivery-logs-test").get_item(
            Key={"emergencyId": "SNTKILL1", "logId": "fcm_emergency_u1"}
        )["Item"]
        self.assertEqual(log["status"], "FAILED")
        self.assertEqual(log["failureReason"], "FIREBASE_SECRET_NOT_CONFIGURED")

    def test_dispatch_worker_unregistered_token_cleanup_and_transient_retry(self):
        devices_table = self.ddb.Table("sentra-devices-test")
        devices_table.put_item(
            Item={
                "userId": "dead-device",
                "fcmToken": "dead_token_0123456789abcdef",
                "campusZone": "IIST Block A",
                "active": True,
                "isApprovedTestDevice": True,
                "updatedAt": 2000,
            }
        )
        devices_table.put_item(
            Item={
                "userId": "flaky-device",
                "fcmToken": "flaky_token_0123456789abcdef",
                "campusZone": "IIST Block A",
                "active": True,
                "isApprovedTestDevice": True,
                "updatedAt": 1000,
            }
        )

        fake_secret = json.dumps({
            "type": "service_account",
            "project_id": "sentra-e9135",
            "private_key": "MOCK",
            "client_email": "sa@sentra-e9135.iam.gserviceaccount.com",
            "token_uri": "https://oauth2.googleapis.com/token",
        })
        fake_session = FakeHttpSession([
            FakeHttpResponse(404, {"error": {"status": "NOT_FOUND", "details": [{"errorCode": "UNREGISTERED"}]}}),
            FakeHttpResponse(503, {"error": {"status": "UNAVAILABLE"}}),
        ])
        dispatch_worker._fcm_client = fcm_client.FcmHttpV1Client(
            secret_arn=os.environ["FIREBASE_SECRET_ARN"],
            project_id="sentra-e9135",
            secrets_client=FakeSecretsManager(fake_secret),
            http_session=fake_session,
        )

        job = json.dumps({
            "eventType": "EMERGENCY",
            "emergencyId": "SNTRETRY",
            "emergencyType": "MEDICAL",
            "instructions": "Medical response needed",
            "targetZones": ["IIST Block A"],
            "createdAt": int(time.time() * 1000),
        })
        res = dispatch_worker.lambda_handler({"Records": [{"messageId": "m-retry", "body": job}]}, None)
        # Transient 503 causes SQS partial batch failure for retry
        self.assertEqual(res["batchItemFailures"], [{"itemIdentifier": "m-retry"}])
        # Unregistered device was automatically marked inactive
        self.assertFalse(devices_table.get_item(Key={"userId": "dead-device"})["Item"]["active"])

        # On retry, only flaky-device is attempted and succeeds!
        fake_session.responses.append(FakeHttpResponse(200, {"name": "projects/sentra-e9135/messages/ok"}))
        res_retry = dispatch_worker.lambda_handler({"Records": [{"messageId": "m-retry", "body": job}]}, None)
        self.assertEqual(res_retry["batchItemFailures"], [])
        flaky_log = self.ddb.Table("sentra-delivery-logs-test").get_item(
            Key={"emergencyId": "SNTRETRY", "logId": "fcm_emergency_flaky-device"}
        )["Item"]
        self.assertEqual(flaky_log["status"], "CLOUD_ACCEPTED")

    def test_dispatch_worker_skips_expired_and_resolved_but_sends_all_clear(self):
        devices_table = self.ddb.Table("sentra-devices-test")
        devices_table.put_item(
            Item={
                "userId": "u1",
                "fcmToken": "token_u1_12345678901234567890",
                "campusZone": "Entire Campus",
                "active": True,
                "isApprovedTestDevice": True,
                "updatedAt": 1000,
            }
        )
        fake_secret = json.dumps({
            "type": "service_account",
            "project_id": "sentra-e9135",
            "private_key": "MOCK",
            "client_email": "sa@sentra-e9135.iam.gserviceaccount.com",
            "token_uri": "https://oauth2.googleapis.com/token",
        })
        fake_session = FakeHttpSession([FakeHttpResponse(200, {"name": "projects/sentra-e9135/messages/ac1"})])
        dispatch_worker._fcm_client = fcm_client.FcmHttpV1Client(
            secret_arn=os.environ["FIREBASE_SECRET_ARN"],
            project_id="sentra-e9135",
            secrets_client=FakeSecretsManager(fake_secret),
            http_session=fake_session,
        )

        now_ms = int(time.time() * 1000)
        # Expired emergency -> skipped
        expired_job = json.dumps({
            "eventType": "EMERGENCY",
            "emergencyId": "SNTOLD",
            "createdAt": now_ms - 90_000_000,
            "expiresAt": now_ms - 1000,
        })
        dispatch_worker.lambda_handler({"Records": [{"messageId": "m-old", "body": expired_job}]}, None)
        self.assertEqual(len(fake_session.calls), 0)

        # Already RESOLVED emergency -> EMERGENCY skipped, ALL_CLEAR sent!
        self.ddb.Table("sentra-emergencies-test").put_item(
            Item={"emergencyId": "SNTRES", "status": "RESOLVED", "createdAt": now_ms, "expiresAt": now_ms + 3600_000}
        )
        resolved_em_job = json.dumps({"eventType": "EMERGENCY", "emergencyId": "SNTRES", "createdAt": now_ms})
        dispatch_worker.lambda_handler({"Records": [{"messageId": "m-res", "body": resolved_em_job}]}, None)
        self.assertEqual(len(fake_session.calls), 0)

        all_clear_job = json.dumps({
            "eventType": "ALL_CLEAR",
            "emergencyId": "SNTRES",
            "instructions": "All clear now.",
            "createdAt": now_ms,
        })
        dispatch_worker.lambda_handler({"Records": [{"messageId": "m-ac", "body": all_clear_job}]}, None)
        self.assertEqual(len(fake_session.calls), 1)
        self.assertEqual(fake_session.calls[0]["json"]["message"]["data"]["eventType"], "ALL_CLEAR")


if __name__ == "__main__":
    unittest.main()
