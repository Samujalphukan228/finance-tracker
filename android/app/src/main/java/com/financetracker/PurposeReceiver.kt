package com.financetracker

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput

/// Handles the purpose actions on the payment notification: the quick chips
/// and the inline reply field.
class PurposeReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val clientId = intent.getStringExtra(PurposeNotifications.EXTRA_CLIENT_ID) ?: return

        val purpose = when (intent.action) {
            PurposeNotifications.ACTION_CHIP ->
                intent.getStringExtra(PurposeNotifications.EXTRA_PURPOSE).orEmpty()
            PurposeNotifications.ACTION_REPLY ->
                RemoteInput.getResultsFromIntent(intent)
                    ?.getCharSequence(PurposeNotifications.EXTRA_REPLY)
                    ?.toString()
                    ?.trim()
                    .orEmpty()
            else -> return
        }

        val db = Db(context)
        val payment = try {
            db.updatePurpose(clientId, purpose)
            db.findById(clientId)
        } finally {
            db.close()
        }
        SyncManager.sync(context)

        // The prompt was shown as a foreground notification; stop the service
        // but keep the notification so it can be replaced by the confirmation.
        PurposePromptService.stop(context)

        if (payment != null) {
            PurposeNotifications.showSaved(context, payment, purpose)
        } else {
            PurposeNotifications.cancel(context, clientId)
        }
    }
}
