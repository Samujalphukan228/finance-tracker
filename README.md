# Finance

A minimal personal finance app:

- **Backend** (`backend/`) — Rust + Axum API with env-based login, wallet balance,
  expense tracking, payment initiation, and an idempotent Google Pay webhook.
- **Frontend** (`frontend/`) — React + Vite UI for login, balance, expenses, and a
  Google Pay flow with a confirmation popup.
- **Android app** (`android/`) — sideloadable app that watches GPay/PhonePe/Paytm,
  asks what the payment was for, and syncs it to the backend automatically.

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
FINANCE_DEVICE_TOKEN=<random token for the Android app>
FINANCE_DATA_FILE=finance-data.json
```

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
3. Grant Accessibility, Display-over-other-apps, and Notification access.
4. In the app, set:
   - **Backend URL** — `http://<your-PC-LAN-IP>:8090/api/v1`
   - **Device token** — the value of `FINANCE_DEVICE_TOKEN` in `backend/.env`
   - **Wallet balance** — e.g. `5000`
5. Open GPay, enter a payee and amount. Before you tap Pay, the app shows:

   > ₹450 to Sharma Store — what was this for?

6. Type the purpose (or tap a chip), save, and pay. The payment notification marks
   it completed and syncs it.

If the popup does not appear on your phone (GPay hid the screen), the notification
listener still records the payment; open the app to add the purpose.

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
