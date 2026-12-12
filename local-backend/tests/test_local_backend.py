"""
Automated unit tests for SENTRA Local Prototype Backend.

Tests SQLite persistence, strict 5-device cap, acknowledgement counting,
Firebase Admin SDK payload parity (with mocked messaging SDK — never sends
live FCM messages during automated tests), and FastAPI RBAC endpoints when
FastAPI is installed.
"""
import importlib.util
import os
import sys
import tempfile
import unittest
from pathlib import Path

BACKEND_DIR = str(Path(__file__).resolve().parents[1])
if BACKEND_DIR not in sys.path:
    sys.path.insert(0, BACKEND_DIR)

from database import DeviceLimitExceededError, SentraLocalDatabase
from firebase_service import (
    ANDROID_EMERGENCY_CHANNEL_ID,
    LocalFirebaseService,
    build_sentra_fcm_data,
    redact_token,
)


class _FakeUnregisteredError(Exception):
    pass


class _FakeMessaging:
    """In-memory stand-in for firebase_admin.messaging (no network calls)."""

    def __init__(self, fail_tokens=None):
        self.sent_messages = []
        self.fail_tokens = set(fail_tokens or [])

    class Notification:
        def __init__(self, title, body):
            self.title = title
            self.body = body

    class AndroidNotification:
        def __init__(self, **kwargs):
            self.kwargs = kwargs

    class AndroidConfig:
        def __init__(self, **kwargs):
            self.kwargs = kwargs

    class Message:
        def __init__(self, token=None, topic=None, data=None, notification=None, android=None):
            self.token = token
            self.topic = topic
            self.data = data
            self.notification = notification
            self.android = android

    def send(self, msg):
        if msg.topic is not None:
            raise AssertionError("Prototype backend must NEVER publish to global topics")
        if msg.token in self.fail_tokens:
            raise _FakeUnregisteredError("UNREGISTERED token")
        self.sent_messages.append(msg)
        return f"projects/sentra-e9135/messages/mock-{len(self.sent_messages)}"


class SentraLocalDatabaseTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.db_path = os.path.join(self._tmp.name, "test_sentra.db")
        self.db = SentraLocalDatabase(db_path=self.db_path, max_test_devices=5)

    def tearDown(self):
        self.db.close()
        self._tmp.cleanup()

    def test_strict_five_device_cap_enforced(self):
        for idx in range(1, 6):
            self.db.register_device(
                device_id=f"dev-{idx}",
                user_name=f"Tester {idx}",
                role="ADMIN" if idx == 1 else "STUDENT",
                campus_zone="IIST Block A",
                fcm_token=f"token_valid_{idx}_1234567890",
            )
        total, students = self.db.count_registered_devices()
        self.assertEqual(total, 5)
        self.assertEqual(students, 4)

        # Updating an existing approved device is allowed
        updated = self.db.register_device(
            device_id="dev-2",
            user_name="Tester 2 Updated",
            role="STUDENT",
            campus_zone="Block B",
            fcm_token="token_refreshed_2_1234567890",
        )
        self.assertEqual(updated["campusZone"], "Block B")

        # Registering a 6th distinct device must be rejected
        with self.assertRaises(DeviceLimitExceededError):
            self.db.register_device(
                device_id="dev-6",
                user_name="Unauthorized 6th Device",
                role="STUDENT",
                campus_zone="IIST Block A",
                fcm_token="token_6_1234567890",
            )

    def test_zone_filtering_and_real_acknowledgement_counts(self):
        self.db.register_device("admin-1", "Campus Admin", "ADMIN", "IIST Block A", "adm_tok_123456789")
        self.db.register_device("stu-1", "Student One", "STUDENT", "IIST Block A", "stu1_tok_123456789")
        self.db.register_device("stu-2", "Student Two", "STUDENT", "Block B", "stu2_tok_123456789")

        block_a_students = self.db.get_approved_student_devices(["IIST Block A"])
        self.assertEqual([d["deviceId"] for d in block_a_students], ["stu-1"])

        all_students = self.db.get_approved_student_devices(["Entire Campus"])
        self.assertEqual(len(all_students), 2)

        alert, created = self.db.create_alert(
            incident_id="SNT10001",
            emergency_type="FIRE",
            severity="HIGH",
            target_zones=["Entire Campus"],
            instructions="Evacuate to open assembly ground.",
            created_by="Campus Admin",
            created_at_ms=1700000000000,
            dispatch_channel="LOCAL_FIREBASE",
        )
        self.assertTrue(created)
        self.assertEqual(alert["registeredStudents"], 2)
        self.assertEqual(alert["acknowledgedSafe"], 0)
        self.assertEqual(alert["awaitingResponse"], 2)

        # Idempotent duplicate alert creation
        _, created_again = self.db.create_alert(
            incident_id="SNT10001",
            emergency_type="FIRE",
            severity="HIGH",
            target_zones=["Entire Campus"],
            instructions="Evacuate to open assembly ground.",
            created_by="Campus Admin",
            created_at_ms=1700000000000,
            dispatch_channel="LOCAL_FIREBASE",
        )
        self.assertFalse(created_again)

        # Student 1 acknowledges safe -> counts update accurately
        summary1 = self.db.record_acknowledgement("SNT10001", "stu-1", "Student One", 1700000010000)
        self.assertEqual(summary1["registeredStudents"], 2)
        self.assertEqual(summary1["acknowledgedSafe"], 1)
        self.assertEqual(summary1["awaitingResponse"], 1)

        # Duplicate ack from Student 1 must not double-count
        summary1_dup = self.db.record_acknowledgement("SNT10001", "stu-1", "Student One", 1700000015000)
        self.assertEqual(summary1_dup["acknowledgedSafe"], 1)
        self.assertEqual(summary1_dup["awaitingResponse"], 1)

        # Student 2 acknowledges safe -> awaiting reaches 0
        summary2 = self.db.record_acknowledgement("SNT10001", "stu-2", "Student Two", 1700000020000)
        self.assertEqual(summary2["acknowledgedSafe"], 2)
        self.assertEqual(summary2["awaitingResponse"], 0)

        resolved = self.db.resolve_alert("SNT10001", "Campus Admin", 1700000099000)
        self.assertIsNotNone(resolved)
        self.assertEqual(resolved["status"], "RESOLVED")
        self.assertEqual(self.db.list_active_alerts(), [])


class SentraFirebaseServiceTest(unittest.TestCase):
    def test_fcm_data_payload_matches_android_contract(self):
        data = build_sentra_fcm_data(
            incident_id="SNT20002",
            event_type="EMERGENCY",
            emergency_type="FIRE",
            severity="HIGH",
            target_zones=["IIST Block A"],
            instructions="Proceed to open assembly area.",
            created_at_ms=1700000000000,
            created_by="Campus Admin",
            is_prototype_test=True,
        )
        # All values must be strings for FCM data payloads
        for key, value in data.items():
            self.assertIsInstance(value, str, f"Key {key} must be str")
        self.assertEqual(data["eventType"], "EMERGENCY")
        self.assertEqual(data["emergencyId"], "SNT20002")
        self.assertEqual(data["targetZones"], "IIST Block A")
        self.assertTrue(data["title"].startswith("[SENTRA TEST]"))
        self.assertTrue(data["instructions"].startswith("[SENTRA TEST]"))
        self.assertEqual(data["isPrototypeTest"], "true")

    def test_token_redaction_never_exposes_full_token(self):
        token = "fcm_secret_token_abcdef1234567890"
        redacted = redact_token(token)
        self.assertNotIn("secret_token_abcdef", redacted)
        self.assertTrue(redacted.startswith("fcm_se"))
        self.assertTrue(redacted.endswith("7890"))

    def test_send_to_devices_uses_individual_tokens_and_detects_unregistered(self):
        fake_messaging = _FakeMessaging(fail_tokens={"bad_token_1234567890"})
        service = LocalFirebaseService(project_id="sentra-e9135", messaging_module=fake_messaging)

        devices = [
            {"deviceId": "stu-1", "fcmToken": "good_token_1234567890"},
            {"deviceId": "stu-2", "fcmToken": "bad_token_1234567890"},
            {"deviceId": "stu-3", "fcmToken": ""},
        ]
        results = service.send_to_devices(
            devices=devices,
            incident_id="SNT30003",
            event_type="EMERGENCY",
            emergency_type="MEDICAL",
            severity="HIGH",
            target_zones=["IIST Block A"],
            instructions="Clear corridor for medical team.",
            created_at_ms=1700000000000,
            created_by="Campus Admin",
        )
        self.assertEqual(len(results), 3)
        self.assertTrue(results[0].accepted)
        self.assertFalse(results[1].accepted)
        self.assertTrue(results[1].unregistered)
        self.assertFalse(results[2].accepted)
        self.assertEqual(results[2].error, "MISSING_FCM_TOKEN")
        self.assertEqual(len(fake_messaging.sent_messages), 1)
        sent_msg = fake_messaging.sent_messages[0]
        self.assertEqual(sent_msg.token, "good_token_1234567890")
        self.assertIsNone(sent_msg.topic)
        self.assertEqual(
            sent_msg.android.kwargs["notification"].kwargs["channel_id"],
            ANDROID_EMERGENCY_CHANNEL_ID,
        )


HAS_FASTAPI = (
    importlib.util.find_spec("fastapi") is not None
    and importlib.util.find_spec("httpx") is not None
)


@unittest.skipUnless(HAS_FASTAPI, "fastapi/httpx not installed in this environment")
class SentraFastApiIntegrationTest(unittest.TestCase):
    def setUp(self):
        from fastapi.testclient import TestClient
        from main import PairingCredentialStore, create_app

        self._tmp = tempfile.TemporaryDirectory()
        self.db = SentraLocalDatabase(os.path.join(self._tmp.name, "api_test.db"), max_test_devices=5)
        self.pairing = PairingCredentialStore(os.path.join(self._tmp.name, ".pairing.json"))
        self.fake_messaging = _FakeMessaging()
        self.firebase = LocalFirebaseService(project_id="sentra-e9135", messaging_module=self.fake_messaging)
        self.app = create_app(db=self.db, firebase_service=self.firebase, pairing_store=self.pairing)
        self.client = TestClient(self.app)

    def tearDown(self):
        self.db.close()
        self._tmp.cleanup()

    def test_pairing_rbac_and_end_to_end_alert_ack_flow(self):
        health = self.client.get("/health")
        self.assertEqual(health.status_code, 200)
        self.assertTrue(health.json()["firebaseReady"])

        # Register Admin & Student using separate generated pairing codes
        r_admin = self.client.post(
            "/devices/register",
            headers={"X-Sentra-Pairing-Code": self.pairing.admin_code},
            json={"deviceId": "adm-phone", "userName": "Admin", "campusZone": "IIST Block A", "fcmToken": "tok_a_1234567890"},
        )
        self.assertEqual(r_admin.status_code, 200)
        self.assertEqual(r_admin.json()["role"], "ADMIN")

        r_stu = self.client.post(
            "/devices/register",
            headers={"X-Sentra-Pairing-Code": self.pairing.student_code},
            json={"deviceId": "stu-phone", "userName": "Student 1", "campusZone": "IIST Block A", "fcmToken": "tok_s_1234567890"},
        )
        self.assertEqual(r_stu.status_code, 200)
        self.assertEqual(r_stu.json()["role"], "STUDENT")

        # Student must be blocked (403) from broadcasting emergencies
        forbidden = self.client.post(
            "/alerts/create",
            headers={"X-Sentra-Pairing-Code": self.pairing.student_code},
            json={
                "incidentId": "SNTBLOCK1",
                "emergencyType": "FIRE",
                "severity": "HIGH",
                "targetZones": ["IIST Block A"],
                "instructions": "Unauthorized attempt",
                "createdBy": "Student 1",
            },
        )
        self.assertEqual(forbidden.status_code, 403)

        # Admin creates alert -> dispatches to Student token
        created = self.client.post(
            "/alerts/create",
            headers={"X-Sentra-Pairing-Code": self.pairing.admin_code},
            json={
                "incidentId": "SNTLIVE01",
                "emergencyType": "FIRE",
                "severity": "HIGH",
                "targetZones": ["IIST Block A"],
                "instructions": "Evacuate to assembly ground.",
                "createdBy": "Admin",
            },
        )
        self.assertEqual(created.status_code, 200)
        self.assertEqual(created.json()["fcmAcceptedCount"], 1)

        # Student acknowledges safe -> counts reflect 1/1
        ack = self.client.post(
            "/alerts/acknowledge",
            headers={"X-Sentra-Pairing-Code": self.pairing.student_code},
            json={"incidentId": "SNTLIVE01", "deviceId": "stu-phone", "userName": "Student 1"},
        )
        self.assertEqual(ack.status_code, 200)
        self.assertEqual(ack.json()["acknowledgedSafe"], 1)
        self.assertEqual(ack.json()["awaitingResponse"], 0)


if __name__ == "__main__":
    unittest.main()
