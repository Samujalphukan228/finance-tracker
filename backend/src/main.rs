mod error;
mod routes;
mod state;

use std::env;

use axum::serve;
use tokio::net::TcpListener;
use tokio::signal;
use tokio::signal::unix::{signal as unix_signal, SignalKind};
use tracing_subscriber::EnvFilter;

use crate::routes::build_router;
use crate::state::AppState;

const DEFAULT_PORT: u16 = 8090;
const SERVICE_NAME: &str = "finance-backend";

fn init_tracing() {
    let filter = EnvFilter::try_from_default_env().unwrap_or_else(|_| EnvFilter::new("info"));

    tracing_subscriber::fmt()
        .with_env_filter(filter)
        .with_target(false)
        .init();
}

fn resolve_port() -> u16 {
    env::var("PORT")
        .ok()
        .and_then(|raw| raw.parse().ok())
        .unwrap_or(DEFAULT_PORT)
}

async fn shutdown_signal() {
    let ctrl_c = signal::ctrl_c();

    let mut sigterm = unix_signal(SignalKind::terminate());

    tokio::select! {
        _ = ctrl_c => {}
        _ = async {
            if let Ok(ref mut sig) = sigterm {
                let _ = sig.recv().await;
            }
        } => {}
    }
}

#[tokio::main]
async fn main() -> anyhow::Result<()> {
    dotenvy::dotenv().ok();

    init_tracing();

    let port = resolve_port();
    let addr = std::net::SocketAddr::from(([0, 0, 0, 0], port));

    let app = build_router(AppState::new());

    let listener = TcpListener::bind(addr).await?;
    tracing::info!(service = SERVICE_NAME, %addr, "starting finance backend");

    serve(listener, app)
        .with_graceful_shutdown(shutdown_signal())
        .await?;

    tracing::info!(
        service = SERVICE_NAME,
        "finance backend shut down gracefully"
    );

    Ok(())
}
