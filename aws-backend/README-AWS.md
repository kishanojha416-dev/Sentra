# SENTRA AWS Backend — Deployment & 3-Phone Testing Guide

Target Region: **`ap-south-1` (Mumbai)**
Test Stack Name: **`sentra-backend-test`**
Firebase Project ID: **`sentra-e9135`**
Android Package Name (`applicationId`): **`com.sentinelsquad.sentra`**

## Architecture

```
Authorized Admin Android App (Cognito JWT)
  -> Amazon API Gateway (Cognito Authorizer + 10 req/s throttling)
  -> SentraApiFunction (Python 3.12, JWT sub & RBAC checks, idempotent writes)
  -> Amazon DynamoDB (Emergencies, Devices, DeliveryLogs, Acknowledgements, Recipients)
  -> Amazon SQS (AlertDispatchQueue + AlertDispatchDLQ)
  -> SentraDispatchWorkerFunction (Python 3.12, partial batch retries)
  -> AWS Secrets Manager (Firebase Service Account JSON, read-only for worker)
  -> Firebase Cloud Messaging HTTP v1 (OAuth 2.0)
  -> Approved Student & Admin Android Devices (max 5 in Backend TEST MODE)
```

## 1. Deploy from AWS CloudShell (`ap-south-1`)

```bash
unzip aws-backend.zip -d sentra-aws-backend
cd sentra-aws-backend/aws-backend
sam validate --lint
sam build
sam deploy --guided
```

Recommended `sam deploy --guided` answers:
- Stack Name: `sentra-backend-test`
- AWS Region: `ap-south-1`
- `EnvironmentName`: `test`
- `FirebaseProjectId`: `sentra-e9135`
- `BackendTestMode`: `true`
- `MaxTestDevices`: `5`
- `DispatchKillSwitch`: `false`
- Confirm changes before deploy: `Y`
- Allow SAM CLI IAM role creation: `Y`
- Disable rollback: `N`
- `SentraApiFunction has no authentication. Is this okay?` (for `GET /health` only): `y`
- Save arguments to configuration file: `Y`

## 2. Configure Firebase Service Account in AWS Secrets Manager

1. Open **Firebase Console** -> Project **`sentra-e9135`** -> **Project settings** -> **Service accounts** -> **Generate new private key** (downloads a `.json` file).
2. Open **AWS Console** -> **Secrets Manager** (region `ap-south-1`).
3. Open secret **`sentra/firebase-service-account-test`**.
4. Click **Retrieve secret value** -> **Edit** -> **Plaintext**.
5. Replace the placeholder JSON with the exact contents of the Firebase service account `.json` file and click **Save**.
6. Delete the local copy of the private key `.json` file after saving. Never commit it to Git or put it in the Android app.

## 3. Create 1 Admin & 2 Student Accounts in Cognito

```bash
chmod +x scripts/*.sh
./scripts/create-cognito-users.sh
```

## 4. Connect Android App & Approve 3 Test Devices

1. Copy `ApiBaseUrl` and `CognitoClientId` from the `sam deploy` outputs.
2. On all 3 physical phones:
   - Open **SENTRA** -> **Settings & Diagnostics** -> **AWS Backend Configuration**.
   - Enter `ApiBaseUrl`, Region `ap-south-1`, and `CognitoClientId`, then tap **Save**.
   - Sign in with Cognito (`admin_sentra` on Phone 1, `student_1` on Phone 2, `student_2` on Phone 3).
   - Signing in automatically registers each phone's real FCM token in `sentra-devices-test`.
3. In AWS CloudShell, list registered devices and approve the 3 consenting test devices:

```bash
./scripts/approve-test-device.sh --list
./scripts/approve-test-device.sh <userId-1>
./scripts/approve-test-device.sh <userId-2>
./scripts/approve-test-device.sh <userId-3>
```

## 5. Emergency Kill Switch & Cleanup

To immediately halt all server-side push dispatches without deleting the stack:
```bash
sam deploy --parameter-overrides EnvironmentName=test FirebaseProjectId=sentra-e9135 BackendTestMode=true MaxTestDevices=5 DispatchKillSwitch=true
```

To delete all AWS resources after testing:
```bash
./scripts/cleanup-stack.sh
```
