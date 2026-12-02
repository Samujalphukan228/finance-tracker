package com.financetracker

import android.content.Context
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

object SyncManager {
    private val executor = Executors.newSingleThreadExecutor()
    private val running = AtomicBoolean(false)
    private val lock = Any()

    /// Fire-and-forget sync, used by the notification listener.
    fun sync(context: Context) {
        if (!running.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        executor.execute {
            try {
                syncBlocking(appContext)
            } finally {
                running.set(false)
            }
        }
    }

    /// Pushes local payments, then downloads the backend's list so a fresh
    /// install (or a phone whose app data was cleared) still shows the full
    /// history. Returns false when the backend could not be reached.
    fun syncBlocking(context: Context): Boolean {
        val appContext = context.applicationContext
        synchronized(lock) {
            val db = Db(appContext)
            var reached = false
            try {
                // Send a report first, while the local database still holds any
                // payment that the upload below is about to mark as synced.
                Diagnostics.upload(appContext, db)
                for (payment in db.unsynced()) {
                    if (!ApiClient.postTransaction(appContext, payment)) break
                    db.markSynced(payment.clientId)
                    reached = true
                }
                val fetch = ApiClient.fetchTransactions(appContext)
                Prefs.setLastSync(appContext, fetch.detail)
                if (fetch.transactions != null) {
                    reached = true
                    importRemote(db, fetch.transactions)
                }
            } finally {
                db.close()
            }
            return reached
        }
    }

    private fun importRemote(db: Db, remote: List<ApiClient.RemoteTransaction>) {
        for (transaction in remote) {
            val (purpose, payee) = PaymentParser.splitReason(transaction.reason)
            val occurredAt =
                if (transaction.occurredAt > 0) transaction.occurredAt
                else System.currentTimeMillis()

            // Already recorded on this phone? Keep the local row, but adopt a
            // purpose that was set elsewhere (web UI or an older install).
            val local = db.findLocalNear(
                transaction.amountPaise,
                occurredAt - 60_000,
                occurredAt + 60_000,
            )
            if (local != null) {
                if (local.purpose.isBlank() && purpose.isNotBlank()) {
                    db.updatePurpose(local.clientId, purpose)
                    db.markSynced(local.clientId)
                }
                continue
            }

            db.insert(
                Payment(
                    clientId = "remote-${transaction.id}",
                    amountPaise = transaction.amountPaise,
                    payee = payee.ifBlank { "Unknown" },
                    purpose = purpose,
                    occurredAt = occurredAt,
                    status = PaymentStatus.COMPLETED,
                    source = "backend",
                    synced = true,
                ),
            )
        }
    }
}
