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

pub async fn login(Json(req): Json<LoginRequest>) -> Result<Json<LoginResponse>> {
    let env_email = env::var("FINANCE_USER_EMAIL").unwrap_or_default();
    let env_password = env::var("FINANCE_USER_PASSWORD").unwrap_or_default();

    let credentials_valid = constant_time_eq(req.email.as_bytes(), env_email.as_bytes())
        && constant_time_eq(req.password.as_bytes(), env_password.as_bytes());

    if !credentials_valid {
        return Err(AppError::unauthorized("invalid email or password"));
    }

    let token = uuid::Uuid::new_v4().to_string();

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
    if !wallet.initialized {
        return Err(AppError::bad_request("wallet not initialized"));
    }
    if amount > wallet.balance {
        return Err(AppError::bad_request("insufficient funds"));
    }

    let balance_after = wallet.balance - amount;
    wallet.balance = balance_after;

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
    Json(req): Json<InitializeWalletRequest>,
) -> Result<Json<WalletResponse>> {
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

pub async fn get_wallet(State(state): State<AppState>) -> Result<Json<WalletResponse>> {
    let wallet = lock(&state.wallet);
    Ok(Json(WalletResponse {
        balance: decimal_to_f64(wallet.balance),
    }))
}

pub async fn create_transaction(
    State(state): State<AppState>,
    Json(req): Json<CreateTransactionRequest>,
) -> Result<(StatusCode, Json<TransactionResponse>)> {
    let transaction = apply_transaction(&state, req.amount, req.date, req.reason)?;
    state.save();

    Ok((StatusCode::OK, Json(transaction_response(transaction))))
}

/// Auth for the Android app. When `FINANCE_DEVICE_TOKEN` is set, requests
/// must carry a matching `X-Device-Token` header.
fn device_authorized(headers: &HeaderMap) -> Result<()> {
    let expected = env::var("FINANCE_DEVICE_TOKEN").unwrap_or_default();
    if expected.is_empty() {
        return Ok(());
    }

    let provided = headers
        .get("x-device-token")
        .and_then(|value| value.to_str().ok())
        .unwrap_or_default();

    if constant_time_eq(provided.as_bytes(), expected.as_bytes()) {
        Ok(())
    } else {
        Err(AppError::unauthorized("invalid device token"))
    }
}

/// Idempotent endpoint used by the Android app. The `client_id` is generated
/// on the device; retries with the same id return the original transaction
/// instead of charging twice.
pub async fn device_transaction(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(req): Json<DeviceTransactionRequest>,
) -> Result<Json<TransactionResponse>> {
    device_authorized(&headers)?;

    if let Some(existing) = lock(&state.device_transactions)
        .get(&req.client_id)
        .cloned()
    {
        return Ok(Json(transaction_response(existing)));
    }

    let transaction = apply_transaction(&state, req.amount, req.date, req.reason)?;
    lock(&state.device_transactions).insert(req.client_id, transaction.clone());
    state.save();

    Ok(Json(transaction_response(transaction)))
}

pub async fn list_transactions(
    State(state): State<AppState>,
) -> Result<Json<Vec<TransactionResponse>>> {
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

pub async fn initiate_payment(
    State(state): State<AppState>,
    Json(req): Json<InitiatePaymentRequest>,
) -> Result<Json<PaymentResponse>> {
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
    Json(payload): Json<PaymentWebhookRequest>,
) -> Result<Json<PaymentWebhookResponse>> {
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
        .route("/api/v1/payments", post(initiate_payment))
        .route("/api/v1/webhooks/payments", post(payment_webhook))
        .route("/{*rest}", get(not_found))
        .with_state(state)
        .layer(TraceLayer::new_for_http())
        .layer(CorsLayer::permissive())
}
