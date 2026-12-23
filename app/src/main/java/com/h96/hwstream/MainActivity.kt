package com.h96.hwstream

import android.Manifest.permission.CAMERA
import android.app.Activity
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.os.Bundle
import android.widget.TextView

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        StreamingService.start(this)

        // Device rootati: il service apre la cam via root-fd, nessun dialog.
        // Altrimenti serve CAMERA (Android 9+ la richiede per le UVC); il permesso USB lo chiede il service.
        if (checkSelfPermission(CAMERA) != PERMISSION_GRANTED) requestPermissions(arrayOf(CAMERA), 1)

        setContentView(TextView(this).apply {
            textSize = 22f
            setPadding(48, 48, 48, 48)
            text = "UVC PTZ Stream attivo.\n\n" +
                    "Apri da un browser in rete:\n" +
                    "http://<IP-dispositivo>:${StreamingService.PORT}\n\n" +
                    "Il servizio riparte da solo a ogni avvio."
        })
    }
}
