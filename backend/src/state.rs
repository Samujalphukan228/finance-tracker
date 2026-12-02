use std::collections::HashMap;
use std::env;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, MutexGuard};

use rust_decimal::Decimal;
use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct Wallet {
    pub balance: Decimal,
    pub initialized: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Transaction {
    pub id: String,
    pub amount: Decimal,
    pub date: String,
    pub reason: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Payment {
    pub id: String,
    pub amount: Decimal,
    pub recipient: String,
    pub reason: String,
    pub status: String,
}

/// Everything that survives a restart. Written as one JSON file so a crash
/// can never leave a half-applied balance behind.
#[derive(Debug, Default, Serialize, Deserialize)]
struct Snapshot {
    wallet: Wallet,
    transactions: Vec<Transaction>,
    payments: Vec<Payment>,
    processed_events: Vec<String>,
    device_transactions: HashMap<String, Transaction>,
    /// Last diagnostic report uploaded by the Android app. Purely for
    /// debugging why a payment was or was not recorded; never used for money.
    #[serde(default)]
    diagnostics: Option<serde_json::Value>,
}

#[derive(Clone)]
pub struct AppState {
    pub wallet: Arc<Mutex<Wallet>>,
    pub transactions: Arc<Mutex<Vec<Transaction>>>,
    pub payments: Arc<Mutex<Vec<Payment>>>,
    pub processed_events: Arc<Mutex<Vec<String>>>,
    pub device_transactions: Arc<Mutex<HashMap<String, Transaction>>>,
    pub diagnostics: Arc<Mutex<Option<serde_json::Value>>>,
    data_file: Arc<PathBuf>,
    persist_lock: Arc<Mutex<()>>,
}

impl AppState {
    pub fn new() -> Self {
        let data_file = resolve_data_file();
        let snapshot = load_snapshot(&data_file);

        Self {
            wallet: Arc::new(Mutex::new(snapshot.wallet)),
            transactions: Arc::new(Mutex::new(snapshot.transactions)),
            payments: Arc::new(Mutex::new(snapshot.payments)),
            processed_events: Arc::new(Mutex::new(snapshot.processed_events)),
            device_transactions: Arc::new(Mutex::new(snapshot.device_transactions)),
            diagnostics: Arc::new(Mutex::new(snapshot.diagnostics)),
            data_file: Arc::new(data_file),
            persist_lock: Arc::new(Mutex::new(())),
        }
    }

    /// Write the whole state to disk atomically. Called after every mutation.
    /// Failures are logged, never fatal: a sync should not break because the
    /// disk is momentarily full.
    pub fn save(&self) {
        let _guard = lock(&self.persist_lock);

        let snapshot = Snapshot {
            wallet: lock(&self.wallet).clone(),
            transactions: lock(&self.transactions).clone(),
            payments: lock(&self.payments).clone(),
            processed_events: lock(&self.processed_events).clone(),
            device_transactions: lock(&self.device_transactions).clone(),
            diagnostics: lock(&self.diagnostics).clone(),
        };

        let path = self.data_file.as_path();
        if let Some(parent) = path.parent() {
            if !parent.as_os_str().is_empty() {
                if let Err(error) = fs::create_dir_all(parent) {
                    tracing::error!(%error, path = %path.display(), "could not create data directory");
                    return;
                }
            }
        }

        let serialized = match serde_json::to_vec_pretty(&snapshot) {
            Ok(value) => value,
            Err(error) => {
                tracing::error!(%error, "could not serialize state");
                return;
            }
        };

        let tmp = path.with_extension("json.tmp");
        if let Err(error) = fs::write(&tmp, serialized) {
            tracing::error!(%error, path = %tmp.display(), "could not write state file");
            return;
        }
        if let Err(error) = fs::rename(&tmp, path) {
            tracing::error!(%error, path = %path.display(), "could not replace state file");
        }
    }
}

fn resolve_data_file() -> PathBuf {
    match env::var("FINANCE_DATA_FILE") {
        Ok(value) if !value.trim().is_empty() => PathBuf::from(value.trim()),
        _ => PathBuf::from("finance-data.json"),
    }
}

fn load_snapshot(path: &Path) -> Snapshot {
    let raw = match fs::read(path) {
        Ok(value) => value,
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
            tracing::info!(path = %path.display(), "no state file yet, starting fresh");
            return Snapshot::default();
        }
        Err(error) => {
            tracing::error!(%error, path = %path.display(), "could not read state file, starting fresh");
            return Snapshot::default();
        }
    };

    match serde_json::from_slice(&raw) {
        Ok(snapshot) => {
            tracing::info!(path = %path.display(), "state restored");
            snapshot
        }
        Err(error) => {
            tracing::error!(%error, path = %path.display(), "state file is corrupt, starting fresh");
            Snapshot::default()
        }
    }
}

pub fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(|e| e.into_inner())
}
