package com.financetracker

import android.content.Context
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

object SyncManager {
    private val executor = Executors.newSingleThreadExecutor()
    private val running = AtomicBoolean(false)

    fun sync(context: Context) {
        if (!running.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        executor.execute {
            try {
                val db = Db(appContext)
                try {
                    for (payment in db.unsynced()) {
                        if (!ApiClient.postTransaction(appContext, payment)) break
                        db.markSynced(payment.clientId)
                    }
                } finally {
                    db.close()
                }
            } finally {
                running.set(false)
            }
        }
    }
}
