use std::env;

use axum::{
    extract::State,
    http::{HeaderMap, StatusCode},
    routing::{get, post},
    Json, Router,
};
use chrono::Utc;
use rust_decimal::prelude::ToPrimitive;
use rust_decimal::Decimal;
use serde::{Deserialize, Serialize};
use tower_http::cors::CorsLayer;
use tower_http::trace::TraceLayer;

use crate::error::{AppError, Result};
use crate::state::{lock, AppState, Payment, Transaction};

#[derive(Debug, Serialize)]
pub struct HealthResponse {
    pub status: String,
}

pub async fn health_check() -> Result<Json<HealthResponse>> {
    Ok(Json(HealthResponse {
        status: "ok".to_string(),
    }))
}

#[derive(Debug, Deserialize)]
pub struct LoginRequest {
    pub email: String,
    pub password: String,
}

#[derive(Debug, Serialize)]
pub struct LoginResponse {
    pub email: String,
    pub token: String,
}

/// Constant-time string comparison to avoid timing attacks.
fn constant_time_eq(a: &[u8], b: &[u8]) -> bool {
    if a.len() != b.len() {
        return false;
    }
    let mut diff: u8 = 0;
    for (x, y) in a.iter().zip(b.iter()) {
        diff |= x ^ y;
    }
    diff == 0
}

fn env_value(key: &str) -> String {
    env::var(key).unwrap_or_default().trim().to_string()
}

fn matches_token(provided: &str, expected: &str) -> bool {
    !expected.is_empty() && constant_time_eq(provided.as_bytes(), expected.as_bytes())
}

fn authorization_bearer(headers: &HeaderMap) -> &str {
    headers
        .get("authorization")
        .and_then(|value| value.to_str().ok())
        .and_then(|value| value.strip_prefix("Bearer "))
        .unwrap_or_default()
}

fn header_value<'a>(headers: &'a HeaderMap, name: &str) -> &'a str {
    headers
        .get(name)
        .and_then(|value| value.to_str().ok())
        .unwrap_or_default()
}

/// Every `/api/v1` call (except login and health) must prove it belongs to this
/// installation. The web UI sends `Authorization: Bearer <FINANCE_API_TOKEN>`;
/// the Android app sends `X-Device-Token: <FINANCE_DEVICE_TOKEN>`.
///
/// When both tokens are unset (local development) the check is disabled.
fn authorized(headers: &HeaderMap) -> Result<()> {
    let api_token = env_value("FINANCE_API_TOKEN");
    let device_token = env_value("FINANCE_DEVICE_TOKEN");
    if api_token.is_empty() && device_token.is_empty() {
        return Ok(());
    }

    if matches_token(authorization_bearer(headers), &api_token)
        || matches_token(header_value(headers, "x-device-token"), &device_token)
    {
        Ok(())
    } else {
        Err(AppError::unauthorized("missing or invalid credentials"))
    }
}

/// Webhooks may come from Google Pay rather than a logged-in user. Prefer a
/// dedicated shared secret; fall back to normal API auth for the demo frontend.
fn webhook_authorized(headers: &HeaderMap) -> Result<()> {
    let secret = env_value("FINANCE_WEBHOOK_SECRET");
    if secret.is_empty() {
        return authorized(headers);
    }

    if matches_token(header_value(headers, "x-webhook-secret"), &secret) {
        return Ok(());
    }

    let api_token = env_value("FINANCE_API_TOKEN");
    if matches_token(authorization_bearer(headers), &api_token) {
        return Ok(());
    }

    Err(AppError::unauthorized("missing or invalid webhook secret"))
}

pub async fn login(Json(req): Json<LoginRequest>) -> Result<Json<LoginResponse>> {
    let env_email = env::var("FINANCE_USER_EMAIL").unwrap_or_default();
    let env_password = env::var("FINANCE_USER_PASSWORD").unwrap_or_default();

    let credentials_valid = constant_time_eq(req.email.as_bytes(), env_email.as_bytes())
        && constant_time_eq(req.password.as_bytes(), env_password.as_bytes());

    if !credentials_valid {
        return Err(AppError::unauthorized("invalid email or password"));
    }

    // The web UI uses this token as its bearer credential. When a shared API
    // token is configured, hand it out instead of a throwaway UUID so the
    // session survives backend restarts.
    let api_token = env_value("FINANCE_API_TOKEN");
    let token = if api_token.is_empty() {
        uuid::Uuid::new_v4().to_string()
    } else {
        api_token
    };

    Ok(Json(LoginResponse {
        email: req.email,
        token,
    }))
}

#[derive(Debug, Deserialize)]
pub struct InitializeWalletRequest {
    pub amount: Decimal,
}

#[derive(Debug, Serialize)]
pub struct WalletResponse {
    pub balance: f64,
}

#[derive(Debug, Deserialize)]
pub struct CreateTransactionRequest {
    pub amount: Decimal,
    pub date: String,
    pub reason: String,
}

#[derive(Debug, Deserialize)]
pub struct DeviceTransactionRequest {
    pub client_id: String,
    pub amount: Decimal,
    pub date: String,
    pub reason: String,
}

#[derive(Debug, Serialize)]
pub struct TransactionResponse {
    pub id: String,
    pub amount: f64,
    pub date: String,
    pub reason: String,
}

#[derive(Debug, Deserialize)]
pub struct PaymentWebhookRequest {
    #[serde(default, alias = "eventType")]
    pub event_type: Option<String>,
    #[serde(default)]
    pub amount: Option<Decimal>,
    #[serde(default)]
    pub currency: Option<String>,
    #[serde(default)]
    pub description: Option<String>,
    #[serde(default, alias = "transactionId")]
    pub transaction_id: Option<String>,
    #[serde(default, alias = "paymentId")]
    pub payment_id: Option<String>,
}

#[derive(Debug, Serialize)]
pub struct PaymentWebhookResponse {
    pub received: bool,
}

#[derive(Debug, Deserialize)]
pub struct InitiatePaymentRequest {
    pub amount: Decimal,
    pub recipient: String,
    pub reason: String,
}

#[derive(Debug, Serialize)]
pub struct PaymentResponse {
    pub id: String,
    pub amount: f64,
    pub recipient: String,
    pub reason: String,
    pub status: String,
}

fn decimal_to_f64(d: Decimal) -> f64 {
    d.to_f64().unwrap_or_default()
}

fn transaction_response(transaction: Transaction) -> TransactionResponse {
    TransactionResponse {
        id: transaction.id,
        amount: decimal_to_f64(transaction.amount),
        date: transaction.date,
        reason: transaction.reason,
    }
}

fn apply_transaction(
    state: &AppState,
    amount: Decimal,
    date: String,
    reason: String,
) -> Result<Transaction> {
    let mut wallet = lock(&state.wallet);
    // A payment that already happened must never be rejected because the
    // ledger was never seeded or has run low. A fresh wallet starts at zero and
    // the balance is allowed to go negative until the user sets the real one.
    wallet.initialized = true;
    wallet.balance -= amount;

    let transaction = Transaction {
        id: uuid::Uuid::new_v4().to_string(),
        amount,
        date,
        reason,
    };
    lock(&state.transactions).push(transaction.clone());

    Ok(transaction)
}

pub async fn initialize_wallet(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(req): Json<InitializeWalletRequest>,
) -> Result<Json<WalletResponse>> {
    authorized(&headers)?;
    {
        let mut wallet = lock(&state.wallet);
        wallet.balance = req.amount;
        wallet.initialized = true;
    }
    state.save();

    Ok(Json(WalletResponse {
        balance: decimal_to_f64(req.amount),
    }))
}

pub async fn get_wallet(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<WalletResponse>> {
    authorized(&headers)?;
    let wallet = lock(&state.wallet);
    Ok(Json(WalletResponse {
        balance: decimal_to_f64(wallet.balance),
    }))
}

pub async fn create_transaction(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(req): Json<CreateTransactionRequest>,
) -> Result<(StatusCode, Json<TransactionResponse>)> {
    authorized(&headers)?;
    let transaction = apply_transaction(&state, req.amount, req.date, req.reason)?;
    state.save();

    Ok((StatusCode::OK, Json(transaction_response(transaction))))
}

/// Idempotent endpoint used by the Android app. The `client_id` is generated
/// on the device; retries with the same id return the original transaction
/// instead of charging twice.
pub async fn device_transaction(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(req): Json<DeviceTransactionRequest>,
) -> Result<Json<TransactionResponse>> {
    authorized(&headers)?;

    let existing = {
        let device_transactions = lock(&state.device_transactions);
        device_transactions.get(&req.client_id).cloned()
    };

    if let Some(mut existing) = existing {
        // The Android app may sync the payment first and learn its purpose a
        // moment later. Amounts and balance stay exactly as first recorded,
        // but the reason is allowed to change so the purpose is not lost.
        if existing.reason != req.reason {
            existing.reason = req.reason.clone();
            {
                let mut transactions = lock(&state.transactions);
                if let Some(stored) = transactions.iter_mut().find(|t| t.id == existing.id) {
                    stored.reason = existing.reason.clone();
                }
            }
            state.save();
        }
        return Ok(Json(transaction_response(existing)));
    }

    let transaction = apply_transaction(&state, req.amount, req.date, req.reason)?;
    lock(&state.device_transactions).insert(req.client_id, transaction.clone());
    state.save();

    Ok(Json(transaction_response(transaction)))
}

pub async fn list_transactions(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<Vec<TransactionResponse>>> {
    authorized(&headers)?;
    let transactions = lock(&state.transactions);
    let response: Vec<TransactionResponse> = transactions
        .iter()
        .map(|t| TransactionResponse {
            id: t.id.clone(),
            amount: decimal_to_f64(t.amount),
            date: t.date.clone(),
            reason: t.reason.clone(),
        })
        .collect();

    Ok(Json(response))
}

/// Stores the last diagnostic report from the Android app so the phone can be
/// debugged without the user copying text by hand. Auth-protected like every
/// other endpoint; the payload is opaque JSON and never touches money.
pub async fn put_diagnostics(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(body): Json<serde_json::Value>,
) -> Result<Json<serde_json::Value>> {
    authorized(&headers)?;
    {
        let mut diagnostics = lock(&state.diagnostics);
        *diagnostics = Some(body.clone());
    }
    state.save();
    Ok(Json(body))
}

pub async fn get_diagnostics(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>> {
    authorized(&headers)?;
    let value = lock(&state.diagnostics)
        .clone()
        .unwrap_or(serde_json::Value::Null);
    Ok(Json(value))
}

pub async fn initiate_payment(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(req): Json<InitiatePaymentRequest>,
) -> Result<Json<PaymentResponse>> {
    authorized(&headers)?;
    let payment = Payment {
        id: uuid::Uuid::new_v4().to_string(),
        amount: req.amount,
        recipient: req.recipient,
        reason: req.reason,
        status: "pending".to_string(),
    };
    lock(&state.payments).push(payment.clone());
    state.save();

    Ok(Json(PaymentResponse {
        id: payment.id,
        amount: decimal_to_f64(payment.amount),
        recipient: payment.recipient,
        reason: payment.reason,
        status: payment.status,
    }))
}

pub async fn payment_webhook(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(payload): Json<PaymentWebhookRequest>,
) -> Result<Json<PaymentWebhookResponse>> {
    webhook_authorized(&headers)?;
    let event_key = payload
        .transaction_id
        .clone()
        .or_else(|| payload.payment_id.clone())
        .unwrap_or_default();

    {
        let mut seen = lock(&state.processed_events);
        if !event_key.is_empty() && seen.iter().any(|e| e == &event_key) {
            return Ok(Json(PaymentWebhookResponse { received: true }));
        }
        seen.push(event_key);
    }

    if let Some(amount) = payload.amount {
        let reason = payload
            .description
            .clone()
            .unwrap_or_else(|| "Payment".to_string());

        let _ = apply_transaction(&state, amount, Utc::now().to_rfc3339(), reason)?;

        if let Some(payment_id) = &payload.payment_id {
            let mut payments = lock(&state.payments);
            if let Some(p) = payments.iter_mut().find(|p| &p.id == payment_id) {
                if p.status == "pending" {
                    p.status = "completed".to_string();
                }
            }
        }

        tracing::info!(
            provider = "google_pay",
            event_type = ?payload.event_type,
            amount = ?amount,
            currency = ?payload.currency,
            transaction_id = ?payload.transaction_id,
            "payment webhook received, transaction auto-created"
        );
    }

    state.save();

    Ok(Json(PaymentWebhookResponse { received: true }))
}

pub async fn not_found() -> Result<Json<serde_json::Value>> {
    Err(AppError::not_found("route not found"))
}

pub fn build_router(state: AppState) -> Router {
    Router::new()
        .route("/health", get(health_check))
        .route("/api/v1/auth/login", post(login))
        .route("/api/v1/wallet", post(initialize_wallet).get(get_wallet))
        .route(
            "/api/v1/transactions",
            post(create_transaction).get(list_transactions),
        )
        .route("/api/v1/device/transactions", post(device_transaction))
        .route(
            "/api/v1/diagnostics",
            post(put_diagnostics).get(get_diagnostics),
        )
        .route("/api/v1/payments", post(initiate_payment))
        .route("/api/v1/webhooks/payments", post(payment_webhook))
        .route("/{*rest}", get(not_found))
        .with_state(state)
        .layer(TraceLayer::new_for_http())
        .layer(CorsLayer::permissive())
}
