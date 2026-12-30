package com.example.screenshotbookkeeping

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class NotificationRecoveryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        PaymentNotificationBridge.reconnectIfNeeded(context)
    }
}
