package com.h96.hwstream

import android.util.Log
import java.io.File

/**
 * Tiene SEMPRE SPENTI i LED del pannello frontale (scelta voluta): nessun pilotaggio.
 * `power-green` (l'unica luce visibile, blu) ha polarita' INVERTITA: 255 = spento.
 */
object LedControl {
    private const val BASE = "/sys/class/leds"
    private val OFF = mapOf("power-green" to 255, "power-red" to 0)

    /** Idempotente, ri-affermato dal watchdog. */
    fun allOff() {
        for ((name, value) in OFF) {
            if (!File("$BASE/$name").exists()) continue   // device non H96: LED assenti
            try {
                su("sh", "-c", "echo $value > $BASE/$name/brightness").waitFor()
            } catch (e: Exception) { Log.w("HwStream", "led $name=$value: ${e.message}") }
        }
    }
}
