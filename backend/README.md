# finance-backend

Production-ready Axum + Rust backend for the finance service.

## Stack

- [Axum](https://crates.io/crates/axum) 0.8 (HTTP framework)
- [Tokio](https://crates.io/crates/tokio) async runtime
- [tower-http](https://crates.io/crates/tower-http) (CORS + request tracing)
- [tracing](https://crates.io/crates/tracing) + [tracing-subscriber](https://crates.io/crates/tracing-subscriber) (structured logs)

## Endpoints

All endpoints except `GET /health` and `POST /api/v1/auth/login` require
`Authorization: Bearer <FINANCE_API_TOKEN>` or `X-Device-Token:
<FINANCE_DEVICE_TOKEN>` once those variables are set (empty disables the check
for local development).

- `GET /health` -> `200 OK` with `{"status":"ok"}` (public)
- `POST /api/v1/auth/login` -> body `{"email": "...", "password": "..."}` (public; returns the API token)
- `POST /api/v1/wallet` -> body `{"amount": 1000}` (initialize/set total balance)
- `GET /api/v1/wallet` -> current balance
- `POST /api/v1/transactions` -> body `{"amount": 25.5, "date": "2026-12-02", "reason": "Groceries"}`
- `GET /api/v1/transactions` -> list all recorded transactions
- `POST /api/v1/payments` -> initiate a payment (`amount`, `recipient`, `reason`) → status `pending`
- `POST /api/v1/webhooks/payments` -> GPay payment webhook (auto transaction, idempotent)
- `POST /api/v1/device/transactions` -> Android sync (`client_id`, `amount`, `date`, `reason`), idempotent per `client_id`

## Finance flow

1. First user initializes their wallet: `POST /api/v1/wallet` with the total
   amount of money they have.
2. User records spending: `POST /api/v1/transactions` with `amount`, `date`
   and `reason`. The amount is subtracted from the wallet balance.
3. Overdrafts (amount greater than balance) are rejected with `400`.
4. `GET /api/v1/transactions` returns the stored list of usage records.

## Google Pay webhook (auto-transactions)

`POST /api/v1/webhooks/payments` accepts a payment event payload and, when an
`amount` is present, automatically records a transaction against the wallet
(balance is reduced; overdrafts rejected). Payload fields: `event_type`,
`amount`, `currency`, `description`, `transaction_id`, `payment_id` (camelCase
aliases accepted). Duplicate events (same `transaction_id`/`payment_id`) are
ignored, and a matching initiated payment is marked `completed`.

When `FINANCE_WEBHOOK_SECRET` is set, callers must send
`X-Webhook-Secret: <secret>` (the logged-in frontend may use its bearer token
instead). Leave it empty only for local development.

## Environment variables

| Variable | Default | Description |
| --- | --- | --- |
| `PORT` | `8090` | Port the server listens on |
| `RUST_LOG` | `info` | Log level filter |
| `FINANCE_USER_EMAIL` | - | Email checked during login |
| `FINANCE_USER_PASSWORD` | - | Password checked during login |
| `FINANCE_DEVICE_TOKEN` | - | Shared token for the Android app (`X-Device-Token`); empty disables device auth |
| `FINANCE_API_TOKEN` | - | Shared token for the web UI/API (`Authorization: Bearer`); empty disables API auth |
| `FINANCE_WEBHOOK_SECRET` | - | Secret for `/webhooks/payments` (`X-Webhook-Secret`); empty falls back to API auth |
| `FINANCE_DATA_FILE` | `finance-data.json` | Where wallet, transactions, payments, and dedup state are stored |

## Android device sync

The Android app (see `../android/`) sends completed payments to
`POST /api/v1/device/transactions` with an `X-Device-Token` header. Each payment
carries a `client_id` generated on the phone; retrying the same `client_id`
returns the original transaction instead of subtracting twice. The endpoint also
rejects overdrafts like the normal transaction endpoint.

> The device-token check is a simple shared secret for personal/LAN use. Put the
> backend behind HTTPS before exposing it beyond your own network.

## Persistence

State is saved to `FINANCE_DATA_FILE` (default `finance-data.json` in the working
directory) after every change. Writes go to a temporary file first and are then
renamed over the real one, so a crash cannot leave a half-written balance. Set
the variable to an absolute path if you run the binary from elsewhere:

```dotenv
FINANCE_DATA_FILE=/var/lib/finance/finance-data.json
```

If the file is missing the server starts fresh; if it is corrupt it logs an
error and starts fresh rather than refusing to boot.

## Auth

Login is checked against `FINANCE_USER_EMAIL` / `FINANCE_USER_PASSWORD` with a
constant-time comparison. On success it returns `FINANCE_API_TOKEN`, which the
web UI sends as `Authorization: Bearer ...` on every request.

The Android app does not use login; it sends `X-Device-Token` with
`FINANCE_DEVICE_TOKEN`. Either credential is accepted on every protected route.

Leave both tokens empty only on a trusted network — with them empty the API is
open, as before.

## Run

```bash
cargo run
```

Set the port via `PORT` (default `8090`) and log verbosity via `RUST_LOG` (default `info`).

## Docker

```bash
docker build -t finance-backend .
docker run -d --name finance-backend -p 8090:8090 \
  --env-file .env \
  -e FINANCE_DATA_FILE=/data/finance-data.json \
  -v "$PWD/data:/data" \
  finance-backend
```

The volume keeps `finance-data.json` across container restarts. `.dockerignore`
keeps `.env` and local state out of the image.

## Deploy to Fly.io

`fly.toml` is included: 256 MB shared machine, HTTPS, health check on `/health`,
and a `finance_data` volume mounted at `/data`. It currently deploys as
`finance-tracker-api-samujal` in the Singapore (`sin`) region — change `app` in
`fly.toml` if you fork this repo.

```bash
# one-time
curl -L https://fly.io/install.sh | sh
fly auth signup          # or: fly auth login

cd backend
# 1. Change `app` in fly.toml to a globally unique name, e.g. finance-yourname
# 2. Create the volume in the same region
fly volumes create finance_data --region sin --size 1

# 3. Set secrets (never commit these)
fly secrets set \
  FINANCE_USER_EMAIL=admin@finance.com \
  FINANCE_USER_PASSWORD='change-me' \
  FINANCE_API_TOKEN='change-me' \
  FINANCE_DEVICE_TOKEN='change-me' \
  FINANCE_WEBHOOK_SECRET='change-me'

# 4. Deploy
fly deploy
fly open /health
```

The API is then at `https://finance-tracker-api-samujal.fly.dev/api/v1`. Point the frontend
(`VITE_API_URL`) and the Android app's **Backend URL** at it. State survives
deploys because `FINANCE_DATA_FILE=/data/finance-data.json` is on the volume.

Useful commands:

```bash
fly logs
fly status
fly ssh console -C "cat /data/finance-data.json" > backup.json
```

A shared-cpu-1x/256 MB machine plus a 1 GB volume costs a few dollars a month;
`auto_stop_machines` stops it while idle.

## Production notes

- Async graceful shutdown on `SIGINT` and `SIGTERM`.
- Structured JSON-ish logs via `tracing`.
- CORS enabled, request tracing via `tower-http`.
- Release profile: `opt-level = 3`, `lto`, `codegen-units = 1`, `panic = "abort"`.
- No `unwrap()` / `expect()` / `panic!` in the source; errors flow through typed `AppError` with proper HTTP status codes.
