package com.h96.hwstream

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Servizio foreground sempre attivo: apre la camera, tiene su il WebServer e il watchdog.
 * Riavviato dal sistema se ucciso (START_STICKY).
 */
class StreamingService : Service() {

    companion object {
        const val TAG = "HwStream"
        const val PORT = 8080
        private const val SOCKET_READ_TIMEOUT_MS = 10_000
        private const val CH_ID = "hwstream"
        private const val NOTIF_ID = 1
        private const val STOP_HANG_MS = 8_000L   // uno stop normale dura meno di 2 s, i trasferimenti USB scadono dopo 5
        private const val HANG_MS = 45_000L   // un giro normale, reset USB compreso, sta sotto i 20 s

        /** Perche' il processo va riavviato, null = tutto bene. [stop] = inizio dello stop in corso, 0 = nessuno. */
        internal fun hung(now: Long, stop: Long, beat: Long) = when {
            stop > 0 && now - stop > STOP_HANG_MS -> "stop del video appeso"
            now - beat > HANG_MS -> "camera bloccata"
            else -> null
        }

        fun start(ctx: Context) {
            val svc = Intent(ctx, StreamingService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(svc) else ctx.startService(svc)
        }
    }

    private var server: WebServer? = null
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile private var watchdogRunning = false
    @Volatile private var beat = 0L   // ultimo giro del watchdog, SystemClock.elapsedRealtime
    private var watchdog: Thread? = null

    override fun onCreate() {
        super.onCreate()
        startForeground(NOTIF_ID, buildNotification("avvio..."))
        acquireWakeLock()
        startServer()
        startWatchdog()
    }

    /**
     * Ogni ~3s: ferma lo stream se non c'e' nessun viewer, lo riavvia se `seq` non avanza
     * (restart leggero, poi reset USB), riprova ad aprire la camera assente, tiene spenti i LED.
     */
    private fun startWatchdog() {
        if (watchdogRunning) return
        watchdogRunning = true; beat = SystemClock.elapsedRealtime()
        watchdog = Thread {
            var lastSeq = -1L
            var stall = 0
            var tick = 0; var round = 0
            while (watchdogRunning) {
                beat = SystemClock.elapsedRealtime()
                try {
                    val idle = VideoHub.clientCount() == 0 && StreamGate.idleMs() > StreamGate.IDLE_MS && !StreamGate.kept()
                    if (UvcNative.streaming) {
                        if (idle) {
                            Log.i(TAG, "idle >3min senza viewer: stop stream (risparmio)")
                            UvcNative.stop(); lastSeq = -1; stall = 0
                        } else {
                            val seq = UvcNative.seq()
                            if (seq == lastSeq) {
                                stall++
                                when (stall) {
                                    3 -> {
                                        Log.w(TAG, "stream stallo: restart leggero")
                                        // restart fallito -> streaming=false e questo ramo non girerebbe piu': reset subito
                                        lastSeq = 0L   // il conto dei frame riparte: se resta a zero, lo stallo prosegue
                                        if (!UvcNative.restart()) { Log.w(TAG, "restart fallito: reset USB"); UvcNative.resetCamera(); stall = 0 }
                                    }
                                    10 -> { Log.w(TAG, "stream stallo persistente: reset USB"); UvcNative.resetCamera(); stall = 0 }
                                }
                            } else { stall = 0; lastSeq = seq }
                        }
                    } else {
                        lastSeq = -1
                        if (UvcNative.failed && idle) UvcNative.stop()   // nessuno guarda: basta tentativi
                        if (!UvcNative.opened || !UvcNative.failed) stall = 0
                        // il reset USB solo al primo tentativo e poi ogni 60 giri: blocca la camera per ~20 s
                        else if (++stall % 10 == 0) { Log.w(TAG, "avvio dello stream fallito: riprovo"); UvcNative.retry(reset = stall % 60 == 10) }
                    }
                    beat = SystemClock.elapsedRealtime()   // qui sotto puo' partire un secondo reset nello stesso giro
                    // camera assente al boot o persa dopo un reset fallito: riprova ogni ~30s
                    if (!UvcNative.opened && ++tick % 30 == 0) {
                        UvcControl.unbindKernelDriver(applicationContext)
                        if (UvcNative.openCamera(applicationContext)) {
                            Log.i(TAG, "camera trovata: libuvc aperto")
                            PtzController.restore()
                        } else if (tick % 60 == 0) UvcNative.resetCamera()   // firmware camera piantato: riattacco USB
                    }
                    if (++round % 3 == 0) LedControl.allOff()
                } catch (e: Exception) { Log.w(TAG, "watchdog: ${e.message}") }
                try { Thread.sleep(1000) } catch (_: InterruptedException) { break }
            }
        }.apply { name = "stream-watchdog"; isDaemon = true; start() }
        // Una chiamata libusb puo' non tornare mai (camera piantata) tenendo il lock di UvcNative: dall'interno
        // non si sblocca. Si chiude il processo, START_STICKY lo rialza in pochi secondi con la camera.
        Thread {
            while (watchdogRunning) {
                try { Thread.sleep(1000) } catch (_: InterruptedException) { break }
                val why = hung(SystemClock.elapsedRealtime(), UvcNative.stoppingSince, beat) ?: continue
                Log.e(TAG, "$why: riavvio il processo"); Process.killProcess(Process.myPid())
            }
        }.apply { name = "guardiano"; isDaemon = true; start() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // se per qualche motivo il server e' giu', rialzalo
        if (server == null) startServer()
        return START_STICKY
    }

    private fun startServer() {
        try {
            UvcControl.unbindKernelDriver(applicationContext)
            PtzController.attach(applicationContext)
            LumaControl.attach(applicationContext)
            AccessControl.attach(applicationContext)
            Tracker.attach(applicationContext)
            FishBook.attach(applicationContext)
            if (UvcNative.openCamera(applicationContext)) {
                Log.i(TAG, "camera aperta (libuvc)")
                PtzController.restore()
            } else {
                Log.w(TAG, "apertura camera fallita (loaded=${UvcNative.loaded})")
            }

            server = WebServer(applicationContext, PORT).also {
                it.start(SOCKET_READ_TIMEOUT_MS, false)
            }
            val ip = localIp()
            Log.i(TAG, "WebServer up: http://$ip:$PORT")
            updateNotification("UI: http://$ip:$PORT")
        } catch (e: Exception) {
            Log.e(TAG, "startServer failed", e)
            updateNotification("errore: ${e.message}")
        }
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$TAG:wl").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    @Suppress("DEPRECATION")
    private fun localIp(): String {
        return try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val ipInt = wm.connectionInfo.ipAddress
            if (ipInt != 0) {
                "%d.%d.%d.%d".format(
                    ipInt and 0xff, ipInt shr 8 and 0xff,
                    ipInt shr 16 and 0xff, ipInt shr 24 and 0xff
                )
            } else ethernetIp() ?: "0.0.0.0"
        } catch (e: Exception) {
            ethernetIp() ?: "0.0.0.0"
        }
    }

    /** Le TV box di solito sono in ethernet: cerca l'IPv4 non-loopback. */
    private fun ethernetIp(): String? {
        return try {
            NetworkInterface.getNetworkInterfaces().toList()
                .flatMap { it.inetAddresses.toList() }
                .firstOrNull { !it.isLoopbackAddress && it is Inet4Address }
                ?.hostAddress
        } catch (e: Exception) { null }
    }

    private fun buildNotification(text: String): Notification {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CH_ID, "HW Stream", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val builder = if (Build.VERSION.SDK_INT >= 26)
            Notification.Builder(this, CH_ID) else
            @Suppress("DEPRECATION") Notification.Builder(this)
        return builder
            .setContentTitle("H96 HW Stream")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    override fun onDestroy() {
        watchdogRunning = false
        watchdog?.interrupt()
        LedControl.allOff()
        server?.stop()
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

/**
 * Registro attivita' viewer: ogni client web (MJPEG/video WS/snapshot/start, e UI PTZ) chiama
 * [touch]. Se nessun viewer per > [IDLE_MS] il watchdog ferma lo stream (risparmio); alla
 * riattivazione (nuovo client) lo stream riparte.
 */
object StreamGate {
    const val IDLE_MS = 180_000L   // 3 minuti
    @Volatile private var lastTouch = System.currentTimeMillis()
    fun touch() { lastTouch = System.currentTimeMillis() }
    fun idleMs() = System.currentTimeMillis() - lastTouch
    @Volatile private var keepUntil = 0L
    /** Il box stesso usa le immagini (appello, censimento): lo stream resta acceso senza contare come spettatore. */
    fun keep(ms: Long) { keepUntil = System.currentTimeMillis() + ms }
    fun kept() = System.currentTimeMillis() < keepUntil
}
