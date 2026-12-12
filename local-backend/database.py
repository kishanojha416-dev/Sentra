"""
SENTRA Local Prototype SQLite Data Layer.

Stores device registrations (strictly capped at max 5 approved test devices),
emergency incidents, per-device dispatch attempts, and student safety
acknowledgements using parameterized SQLite queries in WAL mode.
"""
import json
import sqlite3
import threading
import time
from typing import Any, Dict, List, Optional, Tuple

HARD_MAX_TEST_DEVICES = 5


class DeviceLimitExceededError(Exception):
    """Raised when registering a 6th distinct test device exceeds the prototype cap."""


class SentraLocalDatabase:
    def __init__(self, db_path: str = "sentra_local.db", max_test_devices: int = HARD_MAX_TEST_DEVICES):
        self.db_path = db_path
        self.max_test_devices = max(1, min(int(max_test_devices), HARD_MAX_TEST_DEVICES))
        self._lock = threading.RLock()
        self._conn = sqlite3.connect(self.db_path, check_same_thread=False)
        self._conn.row_factory = sqlite3.Row
        self._init_schema()

    def _init_schema(self) -> None:
        with self._lock:
            cur = self._conn.cursor()
            cur.execute("PRAGMA journal_mode=WAL;")
            cur.execute("PRAGMA foreign_keys=ON;")
            cur.execute(
                """
                CREATE TABLE IF NOT EXISTS devices (
                    device_id TEXT PRIMARY KEY,
                    user_name TEXT NOT NULL,
                    role TEXT NOT NULL CHECK(role IN ('ADMIN', 'STUDENT')),
                    campus_zone TEXT NOT NULL DEFAULT 'IIST Block A',
                    fcm_token TEXT NOT NULL DEFAULT '',
                    approved INTEGER NOT NULL DEFAULT 1,
                    active INTEGER NOT NULL DEFAULT 1,
                    registered_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL
                );
                """
            )
            cur.execute(
                """
                CREATE TABLE IF NOT EXISTS alerts (
                    incident_id TEXT PRIMARY KEY,
                    emergency_type TEXT NOT NULL,
                    severity TEXT NOT NULL,
                    target_zones TEXT NOT NULL,
                    instructions TEXT NOT NULL,
                    created_by TEXT NOT NULL,
                    created_at INTEGER NOT NULL,
                    status TEXT NOT NULL DEFAULT 'ACTIVE',
                    resolved_at INTEGER,
                    resolved_by TEXT,
                    dispatch_channel TEXT NOT NULL DEFAULT 'LOCAL_FIREBASE',
                    fcm_accepted_count INTEGER NOT NULL DEFAULT 0,
                    fcm_failed_count INTEGER NOT NULL DEFAULT 0,
                    ws_delivered_count INTEGER NOT NULL DEFAULT 0,
                    is_prototype_test INTEGER NOT NULL DEFAULT 1
                );
                """
            )
            cur.execute(
                """
                CREATE TABLE IF NOT EXISTS acknowledgements (
                    ack_id TEXT PRIMARY KEY,
                    incident_id TEXT NOT NULL,
                    device_id TEXT NOT NULL,
                    user_name TEXT NOT NULL,
                    status TEXT NOT NULL DEFAULT 'SAFE',
                    acknowledged_at INTEGER NOT NULL,
                    UNIQUE(incident_id, device_id)
                );
                """
            )
            cur.execute(
                """
                CREATE TABLE IF NOT EXISTS delivery_attempts (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    incident_id TEXT NOT NULL,
                    device_id TEXT NOT NULL,
                    channel TEXT NOT NULL,
                    status TEXT NOT NULL,
                    detail TEXT NOT NULL DEFAULT '',
                    created_at INTEGER NOT NULL
                );
                """
            )
            cur.execute("CREATE INDEX IF NOT EXISTS idx_alerts_status_created ON alerts(status, created_at DESC);")
            cur.execute("CREATE INDEX IF NOT EXISTS idx_acks_incident ON acknowledgements(incident_id);")
            cur.execute("CREATE INDEX IF NOT EXISTS idx_attempts_incident ON delivery_attempts(incident_id);")
            self._conn.commit()

    def close(self) -> None:
        with self._lock:
            self._conn.close()

    # --- Devices ---

    def register_device(
        self,
        device_id: str,
        user_name: str,
        role: str,
        campus_zone: str,
        fcm_token: str,
    ) -> Dict[str, Any]:
        now_ms = int(time.time() * 1000)
        clean_role = "ADMIN" if role.upper() == "ADMIN" else "STUDENT"
        clean_zone = campus_zone.strip() or "IIST Block A"
        clean_name = user_name.strip() or ("Campus Admin" if clean_role == "ADMIN" else "Student Tester")
        clean_token = fcm_token.strip()

        with self._lock:
            cur = self._conn.cursor()
            cur.execute("SELECT device_id, registered_at, approved FROM devices WHERE device_id = ?", (device_id,))
            existing = cur.fetchone()

            if existing is None:
                cur.execute("SELECT COUNT(*) AS cnt FROM devices WHERE active = 1 AND approved = 1")
                count = int(cur.fetchone()["cnt"])
                if count >= self.max_test_devices:
                    raise DeviceLimitExceededError(
                        f"Maximum of {self.max_test_devices} approved prototype test devices reached."
                    )
                cur.execute(
                    """
                    INSERT INTO devices (
                        device_id, user_name, role, campus_zone, fcm_token,
                        approved, active, registered_at, updated_at
                    ) VALUES (?, ?, ?, ?, ?, 1, 1, ?, ?)
                    """,
                    (device_id, clean_name, clean_role, clean_zone, clean_token, now_ms, now_ms),
                )
            else:
                cur.execute(
                    """
                    UPDATE devices
                    SET user_name = ?, role = ?, campus_zone = ?, fcm_token = ?, active = 1, updated_at = ?
                    WHERE device_id = ?
                    """,
                    (clean_name, clean_role, clean_zone, clean_token, now_ms, device_id),
                )
            self._conn.commit()
            return self.get_device(device_id) or {}

    def get_device(self, device_id: str) -> Optional[Dict[str, Any]]:
        with self._lock:
            cur = self._conn.cursor()
            cur.execute("SELECT * FROM devices WHERE device_id = ?", (device_id,))
            row = cur.fetchone()
            return self._device_row_to_dict(row) if row else None

    def list_devices(self, include_tokens: bool = False) -> List[Dict[str, Any]]:
        with self._lock:
            cur = self._conn.cursor()
            cur.execute("SELECT * FROM devices ORDER BY updated_at DESC")
            return [self._device_row_to_dict(row, include_token=include_tokens) for row in cur.fetchall()]

    def get_approved_student_devices(self, target_zones: List[str]) -> List[Dict[str, Any]]:
        """
        Returns active, approved STUDENT test devices matching target_zones (or all when
        'Entire Campus' is targeted), strictly capped at max_test_devices.
        """
        normalized_zones = {z.strip().lower() for z in target_zones if z.strip()}
        entire_campus = not normalized_zones or "entire campus" in normalized_zones

        with self._lock:
            cur = self._conn.cursor()
            cur.execute(
                """
                SELECT * FROM devices
                WHERE active = 1 AND approved = 1 AND role = 'STUDENT'
                ORDER BY updated_at DESC
                LIMIT ?
                """,
                (self.max_test_devices,),
            )
            rows = [self._device_row_to_dict(r, include_token=True) for r in cur.fetchall()]

        if entire_campus:
            return rows
        return [
            d for d in rows
            if not d["campusZone"].strip() or d["campusZone"].strip().lower() in normalized_zones
        ]

    def mark_fcm_token_invalid(self, device_id: str) -> None:
        now_ms = int(time.time() * 1000)
        with self._lock:
            self._conn.execute(
                "UPDATE devices SET fcm_token = '', updated_at = ? WHERE device_id = ?",
                (now_ms, device_id),
            )
            self._conn.commit()

    def count_registered_devices(self) -> Tuple[int, int]:
        """Returns (total_active_approved_devices, active_approved_students)."""
        with self._lock:
            cur = self._conn.cursor()
            cur.execute("SELECT COUNT(*) AS cnt FROM devices WHERE active = 1 AND approved = 1")
            total = int(cur.fetchone()["cnt"])
            cur.execute("SELECT COUNT(*) AS cnt FROM devices WHERE active = 1 AND approved = 1 AND role = 'STUDENT'")
            students = int(cur.fetchone()["cnt"])
            return total, students

    # --- Alerts ---

    def create_alert(
        self,
        incident_id: str,
        emergency_type: str,
        severity: str,
        target_zones: List[str],
        instructions: str,
        created_by: str,
        created_at_ms: int,
        dispatch_channel: str,
    ) -> Tuple[Dict[str, Any], bool]:
        """
        Idempotently inserts an alert by incident_id.
        Returns (alert_dict, created_new_bool).
        """
        zones_json = json.dumps(target_zones)
        with self._lock:
            cur = self._conn.cursor()
            cur.execute("SELECT * FROM alerts WHERE incident_id = ?", (incident_id,))
            existing = cur.fetchone()
            if existing is not None:
                return self._enrich_alert_row(existing), False

            cur.execute(
                """
                INSERT INTO alerts (
                    incident_id, emergency_type, severity, target_zones, instructions,
                    created_by, created_at, status, dispatch_channel, is_prototype_test
                ) VALUES (?, ?, ?, ?, ?, ?, ?, 'ACTIVE', ?, 1)
                """,
                (
                    incident_id,
                    emergency_type.upper(),
                    severity.upper(),
                    zones_json,
                    instructions,
                    created_by,
                    created_at_ms,
                    dispatch_channel,
                ),
            )
            self._conn.commit()
            cur.execute("SELECT * FROM alerts WHERE incident_id = ?", (incident_id,))
            return self._enrich_alert_row(cur.fetchone()), True

    def update_alert_dispatch_stats(
        self,
        incident_id: str,
        dispatch_channel: str,
        fcm_accepted: int,
        fcm_failed: int,
        ws_delivered: int,
    ) -> None:
        with self._lock:
            self._conn.execute(
                """
                UPDATE alerts
                SET dispatch_channel = ?, fcm_accepted_count = ?, fcm_failed_count = ?, ws_delivered_count = ?
                WHERE incident_id = ?
                """,
                (dispatch_channel, fcm_accepted, fcm_failed, ws_delivered, incident_id),
            )
            self._conn.commit()

    def record_delivery_attempt(
        self,
        incident_id: str,
        device_id: str,
        channel: str,
        status: str,
        detail: str = "",
    ) -> None:
        now_ms = int(time.time() * 1000)
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO delivery_attempts (incident_id, device_id, channel, status, detail, created_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """,
                (incident_id, device_id, channel, status, detail, now_ms),
            )
            self._conn.commit()

    def get_alert(self, incident_id: str) -> Optional[Dict[str, Any]]:
        with self._lock:
            cur = self._conn.cursor()
            cur.execute("SELECT * FROM alerts WHERE incident_id = ?", (incident_id,))
            row = cur.fetchone()
            return self._enrich_alert_row(row) if row else None

    def list_active_alerts(self) -> List[Dict[str, Any]]:
        with self._lock:
            cur = self._conn.cursor()
            cur.execute("SELECT * FROM alerts WHERE status = 'ACTIVE' ORDER BY created_at DESC LIMIT 20")
            return [self._enrich_alert_row(r) for r in cur.fetchall()]

    def list_alert_history(self, limit: int = 50) -> List[Dict[str, Any]]:
        with self._lock:
            cur = self._conn.cursor()
            cur.execute("SELECT * FROM alerts ORDER BY created_at DESC LIMIT ?", (max(1, min(limit, 200)),))
            return [self._enrich_alert_row(r) for r in cur.fetchall()]

    def resolve_alert(self, incident_id: str, resolved_by: str, resolved_at_ms: int) -> Optional[Dict[str, Any]]:
        with self._lock:
            cur = self._conn.cursor()
            cur.execute("SELECT * FROM alerts WHERE incident_id = ?", (incident_id,))
            if cur.fetchone() is None:
                return None
            cur.execute(
                """
                UPDATE alerts
                SET status = 'RESOLVED', resolved_at = ?, resolved_by = ?
                WHERE incident_id = ?
                """,
                (resolved_at_ms, resolved_by, incident_id),
            )
            self._conn.commit()
            cur.execute("SELECT * FROM alerts WHERE incident_id = ?", (incident_id,))
            return self._enrich_alert_row(cur.fetchone())

    # --- Acknowledgements ---

    def record_acknowledgement(
        self,
        incident_id: str,
        device_id: str,
        user_name: str,
        acknowledged_at_ms: int,
    ) -> Dict[str, Any]:
        ack_id = f"ack_{incident_id}_{device_id}"
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO acknowledgements (ack_id, incident_id, device_id, user_name, status, acknowledged_at)
                VALUES (?, ?, ?, ?, 'SAFE', ?)
                ON CONFLICT(incident_id, device_id) DO UPDATE SET
                    user_name = excluded.user_name,
                    acknowledged_at = excluded.acknowledged_at
                """,
                (ack_id, incident_id, device_id, user_name, acknowledged_at_ms),
            )
            self._conn.commit()
            return self.get_acknowledgement_summary(incident_id)

    def get_acknowledgement_summary(self, incident_id: str) -> Dict[str, Any]:
        with self._lock:
            cur = self._conn.cursor()
            cur.execute(
                "SELECT ack_id, incident_id, device_id, user_name, status, acknowledged_at "
                "FROM acknowledgements WHERE incident_id = ? ORDER BY acknowledged_at ASC",
                (incident_id,),
            )
            acks = [
                {
                    "ackId": r["ack_id"],
                    "incidentId": r["incident_id"],
                    "deviceId": r["device_id"],
                    "userName": r["user_name"],
                    "status": r["status"],
                    "acknowledgedAt": int(r["acknowledged_at"]),
                }
                for r in cur.fetchall()
            ]
            _, registered_students = self.count_registered_devices()
            ack_count = len(acks)
            awaiting = max(0, registered_students - ack_count)
            return {
                "incidentId": incident_id,
                "registeredStudents": registered_students,
                "acknowledgedSafe": ack_count,
                "awaitingResponse": awaiting,
                "acknowledgements": acks,
            }

    # --- Internal Helpers ---

    def _device_row_to_dict(self, row: sqlite3.Row, include_token: bool = False) -> Dict[str, Any]:
        token = str(row["fcm_token"] or "")
        result = {
            "deviceId": row["device_id"],
            "userName": row["user_name"],
            "role": row["role"],
            "campusZone": row["campus_zone"],
            "hasFcmToken": bool(token),
            "approved": bool(row["approved"]),
            "active": bool(row["active"]),
            "registeredAt": int(row["registered_at"]),
            "updatedAt": int(row["updated_at"]),
        }
        if include_token:
            result["fcmToken"] = token
        return result

    def _enrich_alert_row(self, row: sqlite3.Row) -> Dict[str, Any]:
        incident_id = row["incident_id"]
        summary = self.get_acknowledgement_summary(incident_id)
        try:
            zones = json.loads(row["target_zones"])
        except Exception:
            zones = ["Entire Campus"]

        return {
            "incidentId": incident_id,
            "emergencyType": row["emergency_type"],
            "severity": row["severity"],
            "targetZones": zones,
            "instructions": row["instructions"],
            "createdBy": row["created_by"],
            "createdAt": int(row["created_at"]),
            "status": row["status"],
            "resolvedAt": int(row["resolved_at"]) if row["resolved_at"] is not None else None,
            "resolvedBy": row["resolved_by"],
            "dispatchChannel": row["dispatch_channel"],
            "fcmAcceptedCount": int(row["fcm_accepted_count"]),
            "fcmFailedCount": int(row["fcm_failed_count"]),
            "wsDeliveredCount": int(row["ws_delivered_count"]),
            "isPrototypeTest": bool(row["is_prototype_test"]),
            "registeredStudents": summary["registeredStudents"],
            "acknowledgedSafe": summary["acknowledgedSafe"],
            "awaitingResponse": summary["awaitingResponse"],
            "acknowledgements": summary["acknowledgements"],
        }
