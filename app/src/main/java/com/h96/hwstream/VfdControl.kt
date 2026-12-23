package com.h96.hwstream

import android.util.Log

/**
 * Diagnostica del display VFD frontale: ioctl raw `_IOW('T', nr, int)` su `/dev/digital_dis`.
 * L'encoding del contenuto non e' risolto, quindi il display resta spento.
 */
object VfdControl {
    private const val NODE = "/dev/digital_dis"
    private var chmodDone = false

    /** Il nodo e' root-only: va aperto all'uid dell'app. */
    private fun chmod() {
        if (chmodDone) return
        try {
            su("chmod", "666", NODE).waitFor()
            chmodDone = true
        } catch (e: Exception) { Log.w("HwStream", "chmod $NODE: ${e.message}") }
    }

    /** Invia gli ioctl in sequenza (valore mancante = 0) e ritorna i rispettivi codici. */
    @Synchronized
    fun raw(nrs: List<Int>, vals: List<Int>): String {
        chmod()
        return nrs.withIndex().joinToString(" ") { (i, nr) ->
            val v = vals.getOrElse(i) { 0 }
            "ioctl(0x${(0x40045400 or (nr and 0xff)).toString(16)},$v)=${UvcNative.vfdIoctl(nr, v)}"
        }
    }
}
