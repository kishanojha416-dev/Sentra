# SENTRA Local Prototype Backend (Ubuntu 26.04 + Python 3.12)

Temporary LAN backend for live 3-phone hackathon demonstrations while AWS activation is pending.
Preserves real Firebase Cloud Messaging HTTP v1 notifications (via Firebase Admin SDK), adds offline Local Wi-Fi WebSocket delivery, and tracks real student safety acknowledgements in SQLite.

## 1. Setup on Ubuntu 26.04 (Python 3.12)

```bash
unzip local-backend.zip -d ~/sentra-local
cd ~/sentra-local/local-backend

python3.12 -m venv .venv
source .venv/bin/activate
pip install --upgrade pip
pip install -r requirements.txt
cp .env.example .env
```

## 2. Configure Firebase Service Account Credentials Securely

1. In **Firebase Console** -> Project **`sentra-e9135`** -> **Project settings** -> **Service accounts** -> click **Generate new private key**.
2. Move the downloaded JSON file to a private folder outside the repository:
   ```bash
   mkdir -p ~/.sentra-secrets
   mv ~/Downloads/sentra-e9135-firebase-adminsdk-*.json ~/.sentra-secrets/firebase-admin.json
   chmod 600 ~/.sentra-secrets/firebase-admin.json
   ```
3. Edit `.env` and set the absolute path:
   ```bash
   GOOGLE_APPLICATION_CREDENTIALS=/home/<your-username>/.sentra-secrets/firebase-admin.json
   ```

## 3. Restrict Port 8000 to Private LAN Only (Ubuntu UFW Firewall)

Do **NOT** expose port 8000 to the public internet or configure router port forwarding:

```bash
sudo ufw allow from 192.168.0.0/16 to any port 8000 proto tcp
sudo ufw allow from 10.0.0.0/8 to any port 8000 proto tcp
sudo ufw allow from 172.16.0.0/12 to any port 8000 proto tcp
sudo ufw status
```

## 4. Start Server (One Command)

```bash
chmod +x start_server.sh
./start_server.sh
```

On startup, the terminal prints:
- Your laptop LAN IP and port (`http://<LAN_IP>:8000`)
- Randomly generated **ADMIN Pairing Code** (`ADM-XXXX-XXXX`)
- Randomly generated **STUDENT Pairing Code** (`STU-XXXX-XXXX`)

## 5. Verify Server Health

```bash
hostname -I
curl http://127.0.0.1:8000/health
```

## Transport Security Note

- Release Android builds enforce `usesCleartextTraffic="false"` (HTTPS-only).
- The `debug` build variant includes a debug-only private LAN network configuration allowing `http://` and `ws://` strictly to RFC1918 private LAN IPs (`192.168.x.x`, `10.x.x.x`, `172.16-31.x.x`) for this offline hackathon demo.
- Foreground WebSocket delivery works while the Android app is open on the same Wi-Fi/hotspot; background OS delivery relies on Firebase Cloud Messaging (online) or SIM SMS fallback (offline).
