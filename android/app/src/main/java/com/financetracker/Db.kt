package com.financetracker

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class Payment(
    val clientId: String,
    val amountPaise: Long,
    val payee: String,
    val purpose: String,
    val occurredAt: Long,
    val status: String,
    val source: String,
    val synced: Boolean,
)

object PaymentStatus {
    const val PENDING = "PENDING"
    const val COMPLETED = "COMPLETED"
    const val FAILED = "FAILED"
    const val ABANDONED = "ABANDONED"
}

class Db(context: Context) :
    SQLiteOpenHelper(context.applicationContext, NAME, null, VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE payments (
                client_id TEXT PRIMARY KEY,
                amount_paise INTEGER NOT NULL,
                payee TEXT NOT NULL,
                purpose TEXT NOT NULL,
                occurred_at INTEGER NOT NULL,
                status TEXT NOT NULL,
                source TEXT NOT NULL,
                synced INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX idx_payments_time ON payments(occurred_at DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS payments")
        onCreate(db)
    }

    fun insert(payment: Payment) {
        val values = ContentValues().apply {
            put("client_id", payment.clientId)
            put("amount_paise", payment.amountPaise)
            put("payee", payment.payee)
            put("purpose", payment.purpose)
            put("occurred_at", payment.occurredAt)
            put("status", payment.status)
            put("source", payment.source)
            put("synced", if (payment.synced) 1 else 0)
        }
        writableDatabase.insertWithOnConflict(
            "payments",
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    fun updateStatus(clientId: String, status: String) {
        val values = ContentValues().apply {
            put("status", status)
            put("synced", 0)
        }
        writableDatabase.update(
            "payments",
            values,
            "client_id = ?",
            arrayOf(clientId),
        )
    }

    fun updatePurpose(clientId: String, purpose: String) {
        val values = ContentValues().apply {
            put("purpose", purpose)
            put("synced", 0)
        }
        writableDatabase.update(
            "payments",
            values,
            "client_id = ?",
            arrayOf(clientId),
        )
    }

    fun findById(clientId: String): Payment? {        readableDatabase.query(
            "payments",
            null,
            "client_id = ?",
            arrayOf(clientId),
            null,
            null,
            null,
            "1",
        ).use { cursor ->
            if (cursor.moveToFirst()) return cursor.toPayment()
        }
        return null
    }

    fun markSynced(clientId: String) {
        val values = ContentValues().apply { put("synced", 1) }
        writableDatabase.update(
            "payments",
            values,
            "client_id = ?",
            arrayOf(clientId),
        )
    }

    fun recent(limit: Int = 100): List<Payment> {
        val result = mutableListOf<Payment>()
        readableDatabase.query(
            "payments",
            null,
            null,
            null,
            null,
            null,
            "occurred_at DESC",
            limit.toString(),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result.add(cursor.toPayment())
            }
        }
        return result
    }

    /// Only confirmed payments are synced. Pending/abandoned ones stay local
    /// so a cancelled payment never reaches the backend.
    fun unsynced(): List<Payment> = recent(500).filter {
        !it.synced && it.status == PaymentStatus.COMPLETED
    }

    fun expirePending(olderThan: Long) {
        val values = ContentValues().apply {
            put("status", PaymentStatus.ABANDONED)
            put("synced", 0)
        }
        writableDatabase.update(
            "payments",
            values,
            "status = ? AND occurred_at < ?",
            arrayOf(PaymentStatus.PENDING, olderThan.toString()),
        )
    }

    fun findNear(
        amountPaise: Long,
        fromMillis: Long,
        toMillis: Long,
        status: String? = null,
    ): Payment? {
        val selection = StringBuilder(
            "amount_paise = ? AND occurred_at BETWEEN ? AND ?",
        )
        val args = mutableListOf(
            amountPaise.toString(),
            fromMillis.toString(),
            toMillis.toString(),
        )
        if (status != null) {
            selection.append(" AND status = ?")
            args.add(status)
        }
        readableDatabase.query(
            "payments",
            null,
            selection.toString(),
            args.toTypedArray(),
            null,
            null,
            "occurred_at DESC",
            "1",
        ).use { cursor ->
            if (cursor.moveToFirst()) return cursor.toPayment()
        }
        return null
    }

    /// A payment recorded on this phone (not imported from the backend) near
    /// the given amount and time. Used to avoid importing a payment twice.
    fun findLocalNear(amountPaise: Long, fromMillis: Long, toMillis: Long): Payment? {
        readableDatabase.query(
            "payments",
            null,
            "amount_paise = ? AND occurred_at BETWEEN ? AND ? AND client_id NOT LIKE 'remote-%'",
            arrayOf(amountPaise.toString(), fromMillis.toString(), toMillis.toString()),
            null,
            null,
            "occurred_at DESC",
            "1",
        ).use { cursor ->
            if (cursor.moveToFirst()) return cursor.toPayment()
        }
        return null
    }

    private fun android.database.Cursor.toPayment(): Payment = Payment(
        clientId = getString(getColumnIndexOrThrow("client_id")),
        amountPaise = getLong(getColumnIndexOrThrow("amount_paise")),
        payee = getString(getColumnIndexOrThrow("payee")),
        purpose = getString(getColumnIndexOrThrow("purpose")),
        occurredAt = getLong(getColumnIndexOrThrow("occurred_at")),
        status = getString(getColumnIndexOrThrow("status")),
        source = getString(getColumnIndexOrThrow("source")),
        synced = getInt(getColumnIndexOrThrow("synced")) == 1,
    )

    companion object {
        private const val NAME = "finance_payments.db"
        private const val VERSION = 1
    }
}
