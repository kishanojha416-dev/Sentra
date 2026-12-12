"""
SENTRA Local Prototype Backend Server (FastAPI + SQLite + Firebase Admin SDK + WebSockets).

Designed to run on a local Ubuntu laptop over private LAN Wi-Fi when AWS cloud
activation is temporarily unavailable. Does not replace or interfere with AWS mode.

Security safeguards:
- Randomly generates separate Admin & Student pairing credentials on first startup
  (stored locally with 0600 permissions; never hardcoded in source code).
- Enforces timing-safe pairing credential verification on every sensitive HTTP and WebSocket route.
- Role is assigned strictly from the authenticated pairing credential, never trusted from client JSON.
- Caps approved test devices at max 5 and prefixes all prototype alerts with [SENTRA TEST].
"""
import hmac
import json
import logging
import os
import secrets
import socket
import stat
import time
from contextlib import asynccontextmanager
from typing import Any, Dict, List, Optional, Tuple

from dotenv import load_dotenv
from fastapi import Depends, FastAPI, Header, HTTPException, Query, WebSocket, WebSocketDisconnect
from pydantic import BaseModel, Field

from database import DeviceLimitExceededError, SentraLocalDatabase
from firebase_service import LocalFirebaseService, build_sentra_fcm_data

load_dotenv()

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s [%(levelname)s] %(name)s: %(message)s",
)
logger = logging.getLogger("sentra.local")

ID_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"


def _generate_incident_id() -> str:
    return "SNT" + "".join(secrets.choice(ID_ALPHABET) for _ in range(5))


def _generate_pairing_code(prefix: str) -> str:
    part1 = secrets.token_hex(2).upper()
    part2 = secrets.token_hex(2).upper()
    return f"{prefix}-{part1}-{part2}"


def _detect_lan_ip() -> str:
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect(("192.0.2.1", 80))
            return s.getsockname()[0]
    except Exception:
        return "127.0.0.1"


class PairingCredentialStore:
    """
    Generates and persists random Admin & Student pairing codes locally (chmod 600).
    Never hardcodes credentials.
    """

    def __init__(self, file_path: str):
        self.file_path = file_path
        self.admin_code, self.student_code = self._load_or_create()

    def _load_or_create(self) -> Tuple[str, str]:
        if os.path.isfile(self.file_path):
            try:
                with open(self.file_path, "r", encoding="utf-8") as f:
                    data = json.load(f)
                adm = str(data.get("admin_pairing_code", "")).strip()
                stu = str(data.get("student_pairing_code", "")).strip()
                if len(adm) >= 10 and len(stu) >= 10 and adm != stu:
                    return adm, stu
            except Exception:
                logger.warning("Pairing credentials file unreadable; regenerating fresh random codes.")

        adm = _generate_pairing_code("ADM")
        stu = _generate_pairing_code("STU")
        payload = {
            "admin_pairing_code": adm,
            "student_pairing_code": stu,
            "created_at": int(time.time()),
        }
        with open(self.file_path, "w", encoding="utf-8") as f:
            json.dump(payload, f, indent=2)
        try:
            os.chmod(self.file_path, stat.S_IRUSR | stat.S_IWUSR)
        except OSError:
            pass
        return adm, stu

    def resolve_role(self, provided_code: Optional[str]) -> Optional[str]:
        if not provided_code:
            return None
        candidate = provided_code.strip()
        if hmac.compare_digest(candidate, self.admin_code):
            return "ADMIN"
        if hmac.compare_digest(candidate, self.student_code):
            return "STUDENT"
        return None


class WebSocketHub:
    """Manages active foreground WebSocket connections on the private LAN."""

    def __init__(self):
        self._connections: Dict[str, Dict[str, Any]] = {}

    async def connect(self, device_id: str, role: str, campus_zone: str, websocket: WebSocket) -> None:
        await websocket.accept()
        self._connections[device_id] = {
            "ws": websocket,
            "role": role,
            "campusZone": campus_zone,
            "connectedAt": int(time.time() * 1000),
        }
        logger.info("WebSocket connected: device=%s role=%s zone=%s (total=%d)", device_id, role, campus_zone, len(self._connections))

    def disconnect(self, device_id: str) -> None:
        if device_id in self._connections:
            del self._connections[device_id]
            logger.info("WebSocket disconnected: device=%s (total=%d)", device_id, len(self._connections))

    def connected_device_ids(self) -> List[str]:
        return list(self._connections.keys())

    @property
    def active_count(self) -> int:
        return len(self._connections)

    async def broadcast_alert(
        self,
        message: Dict[str, Any],
        target_zones: Optional[List[str]] = None,
        roles: Optional[set] = None,
    ) -> List[str]:
        """
        Sends JSON message to matching connected WebSocket clients.
        Returns list of deviceIds successfully pushed over WebSocket.
        """
        normalized_zones = {z.strip().lower() for z in (target_zones or []) if z.strip()}
        entire_campus = not normalized_zones or "entire campus" in normalized_zones

        delivered_ids: List[str] = []
        dead_ids: List[str] = []

        for device_id, info in list(self._connections.items()):
            if roles and info["role"] not in roles:
                continue
            dev_zone = str(info.get("campusZone", "")).strip().lower()
            if not entire_campus and dev_zone and dev_zone not in normalized_zones:
                continue
            try:
                await info["ws"].send_json(message)
                delivered_ids.append(device_id)
            except Exception:
                dead_ids.append(device_id)

        for dead in dead_ids:
            self.disconnect(dead)
        return delivered_ids


# --- Pydantic Request Schemas ---

class DeviceRegisterRequest(BaseModel):
    deviceId: str = Field(..., min_length=3, max_length=120)
    userName: str = Field(default="", max_length=100)
    campusZone: str = Field(default="IIST Block A", max_length=100)
    fcmToken: str = Field(default="", max_length=4096)


class CreateAlertRequest(BaseModel):
    incidentId: Optional[str] = Field(default=None, max_length=64)
    emergencyType: str = Field(default="FIRE", max_length=40)
    severity: str = Field(default="CRITICAL", max_length=20)
    targetZones: List[str] = Field(default_factory=lambda: ["IIST Block A"])
    instructions: str = Field(..., min_length=1, max_length=1000)
    createdBy: str = Field(default="Campus Admin", max_length=100)
    createdAt: Optional[int] = None
    # AUTO = Firebase Push + WebSocket LAN | FCM_ONLY = Real Firebase Push test | WEBSOCKET_ONLY = Local LAN test
    deliveryPreference: str = Field(default="AUTO", max_length=30)


class AcknowledgeAlertRequest(BaseModel):
    incidentId: str = Field(..., min_length=3, max_length=64)
    deviceId: str = Field(..., min_length=3, max_length=120)
    userName: str = Field(default="Student", max_length=100)
    acknowledgedAt: Optional[int] = None


class ResolveAlertRequest(BaseModel):
    incidentId: str = Field(..., min_length=3, max_length=64)
    resolvedBy: str = Field(default="Campus Admin", max_length=100)
    resolvedAt: Optional[int] = None


# --- Application Factory (allows isolated test instances cleanly) ---

def create_app(
    db_path: Optional[str] = None,
    pairing_file: Optional[str] = None,
    firebase_service: Optional[LocalFirebaseService] = None,
    max_test_devices: Optional[int] = None,
) -> FastAPI:
    resolved_db = db_path or os.environ.get("SENTRA_DB_PATH", "sentra_local.db")
    resolved_pairing = pairing_file or os.environ.get("SENTRA_PAIRING_FILE", ".sentra_pairing_credentials.json")
    resolved_max = max_test_devices or int(os.environ.get("SENTRA_MAX_TEST_DEVICES", "5"))

    db = SentraLocalDatabase(db_path=resolved_db, max_test_devices=resolved_max)
    pairing = PairingCredentialStore(file_path=resolved_pairing)
    fcm = firebase_service or LocalFirebaseService()
    ws_hub = WebSocketHub()

    @asynccontextmanager
    async def lifespan(_app: FastAPI):
        lan_ip = _detect_lan_ip()
        port = os.environ.get("SENTRA_PORT", "8000")
        banner = (
            "\n"
            "====================================================================\n"
            "  SENTRA LOCAL PROTOTYPE BACKEND SERVER (HACKATHON LAN MODE)\n"
            "====================================================================\n"
            f"  Local LAN URL      : http://{lan_ip}:{port}\n"
            f"  Health Check       : http://{lan_ip}:{port}/health\n"
            f"  WebSocket URL      : ws://{lan_ip}:{port}/ws\n"
            f"  Firebase Status    : {fcm.status_detail}\n"
            f"  Max Test Devices   : {db.max_test_devices}\n"
            "--------------------------------------------------------------------\n"
            f"  ADMIN Pairing Code   : {pairing.admin_code}\n"
            f"  STUDENT Pairing Code : {pairing.student_code}\n"
            "--------------------------------------------------------------------\n"
            "  Enter the ADMIN code on the Admin phone and STUDENT code on\n"
            "  Student phones under Settings -> Backend Mode -> Local Prototype.\n"
            "====================================================================\n"
        )
        print(banner, flush=True)
        yield
        db.close()

    app = FastAPI(
        title="SENTRA Local Prototype Backend",
        version="1.0.0",
        lifespan=lifespan,
    )
    app.state.db = db
    app.state.pairing = pairing
    app.state.fcm = fcm
    app.state.ws_hub = ws_hub

    def _extract_code(
        x_sentra_pairing_code: Optional[str] = Header(default=None, alias="X-Sentra-Pairing-Code"),
        authorization: Optional[str] = Header(default=None, alias="Authorization"),
    ) -> Optional[str]:
        if x_sentra_pairing_code:
            return x_sentra_pairing_code.strip()
        if authorization and authorization.lower().startswith("bearer "):
            return authorization[7:].strip()
        return None

    def require_authenticated_role(code: Optional[str] = Depends(_extract_code)) -> str:
        role = pairing.resolve_role(code)
        if not role:
            raise HTTPException(status_code=401, detail="Invalid or missing SENTRA pairing credential.")
        return role

    def require_admin_role(role: str = Depends(require_authenticated_role)) -> str:
        if role != "ADMIN":
            raise HTTPException(status_code=403, detail="Forbidden: Admin pairing credential required.")
        return role

    # 1. GET /health (Unauthenticated reachability & diagnostics check)
    @app.get("/health")
    async def get_health():
        total_devices, student_devices = db.count_registered_devices()
        return {
            "status": "OK",
            "mode": "LOCAL_PROTOTYPE",
            "firebaseReady": fcm.is_ready,
            "firebaseProjectId": fcm.project_id,
            "firebaseStatus": fcm.status_detail,
            "registeredDevices": total_devices,
            "registeredStudents": student_devices,
            "maxTestDevices": db.max_test_devices,
            "activeWsConnections": ws_hub.active_count,
        }

    # 2. POST /devices/register (Admin or Student pairing credential; role strictly derived from code)
    @app.post("/devices/register")
    async def register_device(
        req: DeviceRegisterRequest,
        role: str = Depends(require_authenticated_role),
    ):
        try:
            record = db.register_device(
                device_id=req.deviceId.strip(),
                user_name=req.userName,
                role=role,
                campus_zone=req.campusZone,
                fcm_token=req.fcmToken,
            )
        except DeviceLimitExceededError as exc:
            raise HTTPException(status_code=409, detail=str(exc))

        total_devices, student_devices = db.count_registered_devices()
        return {
            "status": "OK",
            "message": f"Registered as {role} test device",
            "deviceId": record["deviceId"],
            "role": record["role"],
            "approved": record["approved"],
            "hasFcmToken": record["hasFcmToken"],
            "registeredDevices": total_devices,
            "registeredStudents": student_devices,
            "maxTestDevices": db.max_test_devices,
        }

    # 3. GET /devices (Admin only)
    @app.get("/devices")
    async def list_devices(_role: str = Depends(require_admin_role)):
        connected = set(ws_hub.connected_device_ids())
        devices = db.list_devices(include_tokens=False)
        for d in devices:
            d["wsConnected"] = d["deviceId"] in connected
        total_devices, student_devices = db.count_registered_devices()
        return {
            "registeredDevices": total_devices,
            "registeredStudents": student_devices,
            "maxTestDevices": db.max_test_devices,
            "devices": devices,
        }

    # 4. POST /alerts/create (Admin only)
    @app.post("/alerts/create")
    async def create_alert(
        req: CreateAlertRequest,
        _role: str = Depends(require_admin_role),
    ):
        now_ms = int(time.time() * 1000)
        incident_id = (req.incidentId or "").strip().upper() or _generate_incident_id()
        zones = [z.strip() for z in req.targetZones if z.strip()] or ["Entire Campus"]
        pref = req.deliveryPreference.strip().upper()
        if pref not in ("AUTO", "FCM_ONLY", "WEBSOCKET_ONLY"):
            pref = "AUTO"

        instructions = req.instructions.strip()
        if not instructions.startswith("[SENTRA TEST]"):
            instructions = f"[SENTRA TEST] {instructions}"

        alert, created_new = db.create_alert(
            incident_id=incident_id,
            emergency_type=req.emergencyType,
            severity=req.severity,
            target_zones=zones,
            instructions=instructions,
            created_by=req.createdBy,
            created_at_ms=req.createdAt or now_ms,
            dispatch_channel=pref,
        )
        if not created_new:
            return {
                "accepted": True,
                "duplicate": True,
                "incidentId": incident_id,
                "message": "Duplicate incident ID ignored; already persisted and dispatched.",
                "alert": alert,
            }

        target_students = db.get_approved_student_devices(zones)
        fcm_accepted = 0
        fcm_failed = 0
        ws_delivered_ids: List[str] = []

        # Real Firebase Push delivery (when preference allows)
        if pref in ("AUTO", "FCM_ONLY"):
            fcm_results = fcm.send_to_devices(
                devices=target_students,
                incident_id=incident_id,
                event_type="EMERGENCY",
                emergency_type=alert["emergencyType"],
                severity=alert["severity"],
                target_zones=zones,
                instructions=instructions,
                created_at_ms=alert["createdAt"],
                created_by=alert["createdBy"],
            )
            for res in fcm_results:
                if res.accepted:
                    fcm_accepted += 1
                    db.record_delivery_attempt(incident_id, res.device_id, "FCM", "FCM_ACCEPTED", res.message_id or "")
                else:
                    fcm_failed += 1
                    db.record_delivery_attempt(incident_id, res.device_id, "FCM", "FAILED", res.error or "UNKNOWN")
                    if res.unregistered:
                        db.mark_fcm_token_invalid(res.device_id)

        # Real Local Wi-Fi WebSocket LAN delivery (when preference allows)
        if pref in ("AUTO", "WEBSOCKET_ONLY"):
            ws_data = build_sentra_fcm_data(
                incident_id=incident_id,
                event_type="EMERGENCY",
                emergency_type=alert["emergencyType"],
                severity=alert["severity"],
                target_zones=zones,
                instructions=instructions,
                created_at_ms=alert["createdAt"],
                created_by=alert["createdBy"],
                is_prototype_test=True,
            )
            ws_delivered_ids = await ws_hub.broadcast_alert(
                message={"type": "EMERGENCY", "payload": ws_data},
                target_zones=zones,
                roles={"STUDENT"},
            )
            for dev_id in ws_delivered_ids:
                db.record_delivery_attempt(incident_id, dev_id, "WEBSOCKET", "WS_SENT", "Local Wi-Fi WebSocket pushed")

        effective_channel = (
            "FCM_PUSH" if pref == "FCM_ONLY"
            else "LOCAL_WIFI_WS" if pref == "WEBSOCKET_ONLY"
            else ("FCM_AND_WS" if fcm_accepted > 0 and ws_delivered_ids else ("FCM_PUSH" if fcm_accepted > 0 else "LOCAL_WIFI_WS"))
        )
        db.update_alert_dispatch_stats(
            incident_id=incident_id,
            dispatch_channel=effective_channel,
            fcm_accepted=fcm_accepted,
            fcm_failed=fcm_failed,
            ws_delivered=len(ws_delivered_ids),
        )
        refreshed = db.get_alert(incident_id)

        summary_parts = [f"Incident {incident_id} saved."]
        if pref in ("AUTO", "FCM_ONLY"):
            summary_parts.append(f"Firebase accepted: {fcm_accepted} (failed: {fcm_failed}; awaiting device receipt).")
        if pref in ("AUTO", "WEBSOCKET_ONLY"):
            summary_parts.append(f"Local Wi-Fi WebSocket sent: {len(ws_delivered_ids)} connected foreground student(s).")

        return {
            "accepted": True,
            "duplicate": False,
            "incidentId": incident_id,
            "deliveryChannel": effective_channel,
            "targetedStudentsCount": len(target_students),
            "fcmAcceptedCount": fcm_accepted,
            "fcmFailedCount": fcm_failed,
            "wsDeliveredCount": len(ws_delivered_ids),
            "firebaseReady": fcm.is_ready,
            "message": " ".join(summary_parts),
            "alert": refreshed,
        }

    # 5. GET /alerts/active (Authenticated)
    @app.get("/alerts/active")
    async def get_active_alerts(_role: str = Depends(require_authenticated_role)):
        _, registered_students = db.count_registered_devices()
        return {
            "registeredStudents": registered_students,
            "alerts": db.list_active_alerts(),
        }

    # 6. GET /alerts/history (Authenticated)
    @app.get("/alerts/history")
    async def get_alert_history(
        limit: int = Query(default=50, ge=1, le=200),
        _role: str = Depends(require_authenticated_role),
    ):
        _, registered_students = db.count_registered_devices()
        return {
            "registeredStudents": registered_students,
            "alerts": db.list_alert_history(limit=limit),
        }

    # 7. POST /alerts/acknowledge (Authenticated — records genuine student I AM SAFE)
    @app.post("/alerts/acknowledge")
    async def acknowledge_alert(
        req: AcknowledgeAlertRequest,
        _role: str = Depends(require_authenticated_role),
    ):
        now_ms = int(time.time() * 1000)
        summary = db.record_acknowledgement(
            incident_id=req.incidentId.strip().upper(),
            device_id=req.deviceId.strip(),
            user_name=req.userName.strip() or "Student",
            acknowledged_at_ms=req.acknowledgedAt or now_ms,
        )
        # Notify connected Admin foreground apps in real time
        await ws_hub.broadcast_alert(
            message={"type": "ACK_UPDATE", "payload": summary},
            roles={"ADMIN"},
        )
        return {
            "status": "OK",
            "message": "Safety acknowledgement recorded.",
            **summary,
        }

    # 8. POST /alerts/resolve (Admin only — declares All Clear via FCM + WebSocket)
    @app.post("/alerts/resolve")
    async def resolve_alert(
        req: ResolveAlertRequest,
        _role: str = Depends(require_admin_role),
    ):
        now_ms = int(time.time() * 1000)
        incident_id = req.incidentId.strip().upper()
        resolved = db.resolve_alert(
            incident_id=incident_id,
            resolved_by=req.resolvedBy.strip() or "Campus Admin",
            resolved_at_ms=req.resolvedAt or now_ms,
        )
        if not resolved:
            raise HTTPException(status_code=404, detail=f"Incident {incident_id} not found.")

        zones = resolved["targetZones"]
        students = db.get_approved_student_devices(zones)
        all_clear_msg = "[SENTRA TEST] Campus administrator has declared ALL CLEAR. Drill complete."

        fcm_accepted = 0
        if fcm.is_ready and students:
            fcm_res = fcm.send_to_devices(
                devices=students,
                incident_id=incident_id,
                event_type="ALL_CLEAR",
                emergency_type=resolved["emergencyType"],
                severity=resolved["severity"],
                target_zones=zones,
                instructions=all_clear_msg,
                created_at_ms=now_ms,
                created_by=req.resolvedBy,
            )
            fcm_accepted = sum(1 for r in fcm_res if r.accepted)

        ws_data = build_sentra_fcm_data(
            incident_id=incident_id,
            event_type="ALL_CLEAR",
            emergency_type=resolved["emergencyType"],
            severity=resolved["severity"],
            target_zones=zones,
            instructions=all_clear_msg,
            created_at_ms=now_ms,
            created_by=req.resolvedBy,
            is_prototype_test=True,
        )
        ws_ids = await ws_hub.broadcast_alert(
            message={"type": "ALL_CLEAR", "payload": ws_data},
            target_zones=zones,
            roles={"STUDENT", "ADMIN"},
        )

        return {
            "status": "OK",
            "incidentId": incident_id,
            "fcmAcceptedCount": fcm_accepted,
            "wsDeliveredCount": len(ws_ids),
            "message": f"All Clear declared for {incident_id} (FCM accepted: {fcm_accepted}, Local Wi-Fi sent: {len(ws_ids)}).",
            "alert": resolved,
        }

    # 9. WebSocket /ws (Authenticated LAN real-time channel for foreground devices)
    @app.websocket("/ws")
    async def websocket_endpoint(
        websocket: WebSocket,
        code: str = Query(default=""),
        deviceId: str = Query(default=""),
        campusZone: str = Query(default="IIST Block A"),
    ):
        role = pairing.resolve_role(code)
        if not role or not deviceId.strip():
            await websocket.close(code=4401, reason="Unauthorized or missing deviceId")
            return

        clean_device_id = deviceId.strip()
        await ws_hub.connect(clean_device_id, role, campusZone.strip(), websocket)
        try:
            await websocket.send_json(
                {
                    "type": "CONNECTED",
                    "payload": {
                        "deviceId": clean_device_id,
                        "role": role,
                        "activeAlerts": db.list_active_alerts(),
                    },
                }
            )
            while True:
                raw = await websocket.receive_text()
                if raw.strip().upper() == "PING":
                    await websocket.send_json({"type": "PONG", "ts": int(time.time() * 1000)})
        except WebSocketDisconnect:
            ws_hub.disconnect(clean_device_id)
        except Exception:
            ws_hub.disconnect(clean_device_id)

    return app


app = create_app()
