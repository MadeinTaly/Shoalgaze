package com.h96.hwstream

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/** Avvia il servizio all'accensione della box. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        Log.i(StreamingService.TAG, "boot: ${intent?.action}")
        StreamingService.start(context)
    }
}
