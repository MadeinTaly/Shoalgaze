package com.h96.hwstream

import android.util.Log
import java.util.concurrent.ConcurrentHashMap

/** Riceve un'unita' Annex-B, il flag keyframe e il numero del frame camera. */
typealias Sink = (ByteArray, Boolean, Long) -> Unit

/**
 * UN SOLO encoder HW condiviso da tutti i client `/video`: parte col primo, si ferma con l'ultimo.
 */
object VideoHub {
    private const val TAG = "VideoHub"
    private const val HEVC = "video/hevc"
    private const val AVC = "video/avc"
    private const val FPS = 25

    /** Client connessi -> azione che ne chiude il WS. */
    private val clients = ConcurrentHashMap<Sink, () -> Unit>()
    @Volatile private var enc: VideoEncoder? = null

    // ABR: un client che non regge (coda piena) abbassa il bitrate dell'encoder condiviso;
    // senza congestione per UP_MS risale verso il tetto della risoluzione.
    // ponytail: encoder unico -> il client piu' lento detta la qualita' per tutti.
    private const val FLOOR = 300_000
    private const val UP_MS = 6000L
    @Volatile private var cap = 0
    @Volatile private var cur = 0
    @Volatile private var lastCongest = 0L
    @Volatile private var lastUp = 0L

    fun congested() {
        val now = System.currentTimeMillis()
        if (now - lastCongest < 1000) return   // un passo al secondo al massimo
        lastCongest = now
        val nb = maxOf(FLOOR, (cur * 0.6).toInt())
        if (nb != cur) { cur = nb; enc?.setBitrate(nb); Log.i(TAG, "ABR giu': ${nb / 1000}kbps") }
    }

    private fun maybeRaise() {
        val now = System.currentTimeMillis()
        if (cur >= cap || now - lastCongest < UP_MS || now - lastUp < 2500) return
        lastUp = now
        cur = minOf(cap, (cur * 1.35).toInt()); enc?.setBitrate(cur); Log.i(TAG, "ABR su: ${cur / 1000}kbps")
    }

    fun bitrateKbps() = cur / 1000

    /** Cambio risoluzione: l'encoder e' dimensionato sul vecchio frame -> chiudi i WS video;
     *  il FE si ricollega da solo (~2s) e riparte un encoder alle dimensioni nuove. */
    @Synchronized
    fun kickAll() {
        if (clients.isEmpty()) return
        val kicks = clients.values.toList()
        clients.clear(); stopEncoder()   // subito: un client nuovo riparte da un encoder fresco
        Thread { kicks.forEach { it() } }.start()
    }

    @Synchronized
    fun add(sink: Sink, kick: () -> Unit) {
        clients[sink] = kick
        if (enc == null) startEncoder()
        enc?.requestKeyframe()
        Log.i(TAG, "client +1 (tot=${clients.size})")
    }

    @Synchronized
    fun remove(sink: Sink) {
        clients.remove(sink)
        Log.i(TAG, "client -1 (tot=${clients.size})")
        if (clients.isEmpty()) stopEncoder()
    }

    fun mime(): String = enc?.mime ?: HEVC
    fun clientCount(): Int = clients.size

    private fun startEncoder() {
        // dopo boot/idle lo stream e' appena ripartito: attendi il primo frame (dimensioni reali)
        var tries = 0
        while ((UvcNative.width() <= 0 || UvcNative.frames() == 0L) && tries++ < 30) Thread.sleep(100)
        val w = UvcNative.width(); val h = UvcNative.height()
        if (w <= 0 || h <= 0) { Log.w(TAG, "stream non pronto, encoder non avviato"); return }
        val bitrate = when {
            w * h >= 1920 * 1080 -> 6_000_000
            w * h >= 1280 * 720  -> 3_000_000
            else                 -> 1_500_000
        }
        cap = bitrate; cur = bitrate; lastCongest = 0
        // HEVC se c'e' l'encoder HW (es. VPU Rockchip), altrimenti H264 (HW se disponibile)
        for (mime in listOf(HEVC, AVC)) {
            val e = VideoEncoder(mime, w, h, FPS, bitrate) { data, key, seq ->
                if (key) maybeRaise()
                // anche chi guarda via /video e' un viewer: senza, lo stop idle scatterebbe
                // al primo drop transitorio del WS (tunnel, tab in background)
                StreamGate.touch()
                clients.keys.forEach { sink -> try { sink(data, key, seq) } catch (_: Exception) {} }
            }
            if (e.start()) { enc = e; return }
        }
        Log.e(TAG, "encoder start fallito (resta il fallback MJPEG)")
    }

    private fun stopEncoder() {
        enc?.stop(); enc = null
        Log.i(TAG, "encoder fermato (nessun client)")
    }
}
