# SENTRA — Connectivity-Resilient Campus Emergency Alert System

**Developed by:** Team Sentinel Squad  
**Tagline:** *Every Second Matters.*  
**Application Package ID:** `com.sentinelsquad.sentra`  
**Minimum SDK:** Android 8.0 (API 26) | **Target SDK:** API 36

> **Prototype Disclaimer:** SENTRA is an institutional emergency communication prototype built for live hackathon demonstration. In Prototype Demo Mode, SMS alerts include the `[SENTRA TEST]` prefix and are limited to a maximum of 5 manually registered, consenting test recipients. It is not a certified replacement for official institutional life-safety systems.

---

## Core Capabilities

- **3-Mode Connectivity-Aware Engine**:
  - **Mode A (Online):** Sends alert to Amazon API Gateway -> AWS Lambda -> DynamoDB -> Amazon SNS / FCM Push, monitors real app receipt events, and offers SIM SMS fallback for unconfirmed recipients after a configurable interval (default 20s).
  - **Mode B (Offline Internet — Cellular SIM Available):** Detects unavailable internet, queries local Room DB recipients filtered by affected campus zone(s), requests explicit admin confirmation, and dispatches **real physical SIM SMS** via Android `SmsManager` (dual-SIM & multipart support, real `SENT`/`DELIVERED` broadcast callbacks, automatic transition to `Delivery Unconfirmed` when carrier receipts are unavailable).
  - **Mode C (No Communication Network):** Explicitly displays *"Communication network unavailable"*, preserves the emergency in the local Room pending queue without false delivery claims, keeps offline safety guides accessible, and advises physical campus emergency procedures.
- **Role-Based Access Control (RBAC):** Admin/Operator (PIN-protected in Demo Mode, Cognito Group `ADMIN` in Production), Faculty/Staff (Evacuation Warden checklist & emergency directory; no broadcast access), and Student (Active alert banner, **I AM SAFE** button with honest Local Queued vs Synchronized status, and manual SMS Alert ID acknowledgement).
- **Offline Room Database (7 Tables):** `users`, `recipients`, `emergencies`, `delivery_logs`, `acknowledgements`, `pending_sync`, `emergency_templates` (English & Hindi administrator-approved instructions).
- **Automatic Reconciliation:** Android `WorkManager` (`SyncWorker`) syncs offline emergencies, All-Clear resolutions, and safety acknowledgements to AWS once internet connectivity returns—without duplicating alerts or resending SMS.
- **Security:** Android Keystore AES-256-GCM vault, salted PBKDF2 Demo Admin PIN hashing, HTTPS-only AWS Retrofit client, Indian `+91` phone validation, masked diagnostic logs, and least-privilege permissions (never requests SMS inbox, call logs, contacts, or precise GPS).

---

## Download Android APK

A pre-built, installable debug APK (`22 MB`, signed with the project debug keystore) is included in this repository:

- **APK File:** [`releases/sentra-debug.apk`](releases/sentra-debug.apk)

---

## Building the Debug APK

Run from the project root:

```bash
./gradlew assembleDebug
```

Expected APK output location:

```text
app/build/outputs/apk/debug/app-debug.apk
```

Run local JVM & Robolectric unit tests:

```bash
./gradlew :app:testDebugUnitTest
```

> The app compiles and runs in **Prototype Demo Mode** (including real physical SIM SMS fallback and offline Room storage) **without** requiring `google-services.json` or AWS credentials.

---

## 3-Phone Hackathon Live Demo Setup

1. Install `app-debug.apk` on Phone 1 (Admin) and optionally Phone 2 & Phone 3 (Student/Faculty).
2. On **Phone 1 (Admin)**:
   - Open **Prototype Demo** -> Tap **Set Admin PIN & Enter** -> configure a 4–8 digit PIN.
   - Open **Recipients** -> Edit `Test Student 1` (`IIST Block A`), `Test Student 2` (`IIST Block A`), and `Test Faculty 1` (`Block B`) with consenting teammates' real `+91` numbers and enable **Test SMS Consent**.
   - Open **Settings & Diagnostics** -> verify `SMS Permission: Granted` and `Cellular Service: Available`.
3. **Offline SMS Demonstration (Test Cases 1 & 2)**:
   - Turn OFF Wi-Fi and Mobile Data on Phone 1 (keep Cellular SIM signal active).
   - Tap **INITIATE EMERGENCY ALERT** -> Select **Fire Emergency** -> Select **IIST Block A** -> Confirm & Transmit.
   - Verify Phone 2 & Phone 3 (if in `IIST Block A`) physically receive `[SENTRA TEST] ... Alert ID: SNT...` via carrier SMS, while the `Block B` recipient does NOT receive it.
4. **Complete Network Failure (Test Case 3)**:
   - Enable Airplane Mode on Phone 1 and attempt a broadcast -> verify Mode C warning, zero false delivery claims, and persistence in Room DB after app restart.

---

## AWS Backend Integration

See [`aws-backend/README-AWS.md`](aws-backend/README-AWS.md) for the AWS SAM template (`template.yaml`), Lambda handler (`src/handler.py`), JSON API schemas, IAM policy, and Cognito + SNS/FCM setup steps.
