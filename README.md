# Finance

A minimal personal finance app:

- **Backend** (`backend/`) — Rust + Axum API with env-based login, wallet balance,
  expense tracking, payment initiation, and an idempotent Google Pay webhook.
- **Frontend** (`frontend/`) — React + Vite UI for login, balance, expenses, and a
  Google Pay flow with a confirmation popup.
- **Android app** (`android/`) — sideloadable app that asks what a GPay/PhonePe/
  Paytm payment was for on the payment screen (before the PIN), records it, and
  syncs it to the backend automatically.

## Run it

### 1. Backend

```bash
cd backend
cargo build --release
./target/release/finance-backend
```

The server reads `backend/.env` (must be started from the `backend/` directory so
the file is found) and listens on `PORT` (default `8090`).

> This machine already uses `8080`/`8081` (CockroachDB admin UI and other local
> services), so the app defaults to `8090`. Change `PORT` in `backend/.env` and
> `VITE_API_URL` on the frontend if you prefer another port.

```dotenv
PORT=8090
FINANCE_USER_EMAIL=admin@finance.com
FINANCE_USER_PASSWORD=SuperSecret123!
FINANCE_API_TOKEN=<random token for the web UI/API>
FINANCE_DEVICE_TOKEN=<random token for the Android app>
FINANCE_WEBHOOK_SECRET=<random secret for payment webhooks>
FINANCE_DATA_FILE=finance-data.json
```

All API routes except `/health` and `/auth/login` require either
`Authorization: Bearer $FINANCE_API_TOKEN` (web UI) or `X-Device-Token:
$FINANCE_DEVICE_TOKEN` (Android). Leave both empty only on a trusted network.

### 2. Frontend

```bash
cd frontend
npm install
npm run dev
```

Open http://localhost:5173 and sign in with the credentials from `.env`.

To point at a different backend, set `VITE_API_URL` (default
`http://localhost:8090/api/v1`):

```bash
VITE_API_URL=http://localhost:8099/api/v1 npm run dev
```

### 3. Android app (automatic tracking)

The APK is sideloaded, not published. Full setup is in
[`android/README.md`](android/README.md).

1. Build with `cd android && ./build.sh` (uses the local toolchain), via GitHub
   Actions (`.github/workflows/android.yml`), or open `android/` in Android Studio.
2. Install `app-debug.apk`.
3. Grant **Accessibility** (the payment reader), **Notification access**,
   **Display over other apps**, and **Battery unrestricted**. The reader asks for
   the purpose before you pay and switches itself off before the PIN so UPI apps
   do not block the payment.
   - To re-arm it automatically after each payment, run once from a PC:
     `adb shell pm grant com.financetracker android.permission.WRITE_SECURE_SETTINGS`
4. In the app, set:
   - **Backend URL** — `http://<your-PC-LAN-IP>:8090/api/v1`, or
     `https://finance-tracker-api-samujal.fly.dev/api/v1` after deploying
   - **Device token** — the value of `FINANCE_DEVICE_TOKEN` in `backend/.env`
   - **Wallet balance** — e.g. `5000`
5. Pay with GPay/PhonePe. The purpose popup appears on the payment screen before
   the PIN:

   > ₹450 to Sharma Store — what was this for?

6. Type the purpose (or tap a chip) and save, then finish the payment. It is
   recorded and synced; the confirmation notification completes the row.

If the popup does not appear (for example, the payment app hides overlays), the
payment is still recorded from the notification and the purpose is asked after
you pay.

## Hosting it (so the phone works anywhere)

You do **not** need a separate database. The backend persists everything to a
single JSON file, so the host only needs a persistent volume for it.
`backend/fly.toml` is ready for [Fly.io](https://fly.io): HTTPS, health check,
and a volume mounted at `/data`.

```bash
cd backend
fly auth signup                       # or: fly auth login
# edit `app` in fly.toml to a unique name first
fly volumes create finance_data --region sin --size 1
fly secrets set \
  FINANCE_USER_EMAIL=admin@finance.com \
  FINANCE_USER_PASSWORD='...' \
  FINANCE_API_TOKEN='...' \
  FINANCE_DEVICE_TOKEN='...' \
  FINANCE_WEBHOOK_SECRET='...'
fly deploy
```

The API is then at `https://finance-tracker-api-samujal.fly.dev/api/v1`. Use that URL in the Android
app and for the web build. Full details (logs, backups, costs) are in
[`backend/README.md`](backend/README.md#deploy-to-flyio).

The dashboard is a static build; deploy `frontend/dist/` to Cloudflare Pages,
Netlify, GitHub Pages, or any web server:

```bash
cd frontend
VITE_API_URL=https://finance-tracker-api-samujal.fly.dev/api/v1 npm run build
```

CORS is permissive, and the API token protects the data, so a static host is fine.

## Test it end-to-end

The smoke script exercises the exact API flow the UI uses: auth, wallet, manual
expense, Google Pay initiation + webhook, duplicate-webhook idempotency,
overdraft rejection, and 404 handling.

```bash
# terminal 1 — throwaway data file so the smoke run never touches real state
cd backend
FINANCE_DATA_FILE=/tmp/finance-smoke.json PORT=8099 ./target/release/finance-backend

# terminal 2
cd frontend
SMOKE_API_URL=http://localhost:8099/api/v1 npm run smoke
rm -f /tmp/finance-smoke.json
```

Expected output ends with `14 passed, 0 failed`. The script asserts exactly two
transactions, so always point it at a fresh data file.

The Android sync endpoint is idempotent per `client_id`:

```bash
curl -X POST http://localhost:8090/api/v1/device/transactions \
  -H 'Content-Type: application/json' \
  -H "X-Device-Token: $FINANCE_DEVICE_TOKEN" \
  -d '{"client_id":"manual-1","amount":75,"date":"2026-11-30T10:00:00Z","reason":"groceries — Sharma Store"}'
```

## Google Pay flow

1. User enters amount, recipient, and purpose.
2. Confirmation popup asks **Yes / No**.
3. On **Yes**, the app calls `POST /api/v1/payments` to create a pending payment,
   then `POST /api/v1/webhooks/payments` to simulate Google Pay's capture event.
4. The webhook records the transaction, reduces the balance, and marks the payment
   completed. Duplicate webhooks (same `transaction_id`/`payment_id`) are ignored.

In production the webhook call is made by Google Pay, not the browser — the
frontend's `confirmPayment` call is a demo stand-in until real merchant
credentials and signature verification are added.
