package com.h96.hwstream

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * Stato PTZ assoluto condiviso tra HTTP (/ptz) e WebSocket (/ws).
 * Unita': pan/tilt in arcsec (gradi*3600), zoom in unita' camera.
 *
 * Lo stato e' la posizione COMANDATA (GET_CUR la riecheggia subito, non e' la posizione fisica);
 * dopo un movimento continuo [move] viene riallineato con la lettura del firmware.
 *
 * FUOCO: nessun codice, di proposito. Qualunque SET UVC sul fuoco disattiva l'autofocus di fabbrica.
 */
object PtzController {
    internal var cam: PtzPort = UvcNative

    // Limiti assoluti (arcsec / unita' zoom). Esposti per far frazionare il movimento al FE.
    const val PAN_MIN = -612000;  const val PAN_MAX = 612000      // +-170 deg
    const val TILT_MIN = -108000; const val TILT_MAX = 324000     // -30..90 deg
    const val ZOOM_MIN = 0;       const val ZOOM_MAX = 16384

    private const val PT_STEP = 5 * 3600   // 5 gradi, per i pulsanti legacy
    private const val Z_STEP = 1024

    @Volatile var pan = 0;  private set
    @Volatile var tilt = 0; private set
    @Volatile var zoom = 0; private set

    @Volatile private var prefs: SharedPreferences? = null

    /** Collega il context e carica l'ultima posizione salvata nello stato logico. */
    fun attach(ctx: Context) {
        val p = ctx.getSharedPreferences("ptz", Context.MODE_PRIVATE)
        prefs = p
        pan = p.getInt("pan", 0); tilt = p.getInt("tilt", 0); zoom = p.getInt("zoom", 0)
        tPan = pan; tTilt = tilt; tZoom = zoom
        loadPresets()
    }

    /** Ri-applica al motore la posizione salvata (chiamare dopo openCamera). */
    @Synchronized
    fun restore(): Boolean {
        if (!cam.opened) return false
        return cam.setPanTilt(pan, tilt) and cam.setZoom(zoom)
    }

    private fun save() {
        prefs?.edit()?.putInt("pan", pan)?.putInt("tilt", tilt)?.putInt("zoom", zoom)?.apply()
    }

    // --- Coalescenza WS -> USB ---------------------------------------------
    // Ogni SET_CUR contende col bulk video (frame strappati): il joystick aggiorna solo un
    // target e un thread invia il primo SET subito, poi al massimo uno ogni SEND_MS.
    private const val SEND_MS = 100L
    private val wake = Object()
    @Volatile private var tPan = 0
    @Volatile private var tTilt = 0
    @Volatile private var tZoom = 0
    @Volatile private var dirty = false
    @Volatile private var stale = false   // c'e' stato un moto REL: pan/tilt/zoom qui non sono ancora quelli veri
    @Volatile private var sender: Thread? = null

    private fun clamp(v: Int, lo: Int, hi: Int) = maxOf(lo, minOf(hi, v))

    /** Aggiorna il target assoluto dal joystick (NON tocca l'USB qui: coalescato). */
    @Synchronized
    fun setTarget(p: Int, t: Int, z: Int) {
        if (!cam.opened) return
        // un tap o un preset durante lo stick: prima si ferma il moto analogico, poi l'ABS parte
        // quando il firmware lo accetta
        haltRel()
        tPan = clamp(p, PAN_MIN, PAN_MAX)
        tTilt = clamp(t, TILT_MIN, TILT_MAX)
        tZoom = clamp(z, ZOOM_MIN, ZOOM_MAX)
        dirty = true
        ensureSender()
        synchronized(wake) { wake.notify() }
    }

    private fun ensureSender() {
        if (sender?.isAlive == true) return
        sender = Thread {
            while (cam.opened) {
                if (dirty) {
                    waitStop()
                    synchronized(this) {   // dentro il lock: un home arrivato nell'attesa ha gia' annullato il target
                        if (dirty && !justStopped()) { dirty = false; sendAbs(tPan, tTilt, tZoom) }
                    }
                    try { Thread.sleep(SEND_MS) } catch (_: InterruptedException) { break }
                } else try { synchronized(wake) { if (!dirty) wake.wait(1000) } } catch (_: InterruptedException) { break }
            }
            sender = null
        }.apply { name = "ptz-sender"; isDaemon = true; start() }
    }

    /** Applica una posizione assoluta IMMEDIATA (clampata). Usato dai pulsanti legacy/home. */
    @Synchronized
    fun setAbsolute(p: Int, t: Int, z: Int): Boolean {
        if (!cam.opened) return false
        haltRel(); waitStop()
        dirty = false                      // l'ultimo comando vince su un target ancora in coda
        tPan = clamp(p, PAN_MIN, PAN_MAX); tTilt = clamp(t, TILT_MIN, TILT_MAX); tZoom = clamp(z, ZOOM_MIN, ZOOM_MAX)
        return sendAbs(tPan, tTilt, tZoom)
    }

    /** Sempre tutti e tre i valori: confrontarli con lo stato salvato fa saltare comandi se e' vecchio. */
    private fun sendAbs(p: Int, t: Int, z: Int): Boolean {
        // un ABS riuscito prende il posto del REL: uno stop rimasto da ripetere lo interromperebbe
        val a = cam.setPanTilt(p, t); if (a) { pan = p; tilt = t; sentPan = 0; sentTilt = 0; fastDir = null }
        val b = cam.setZoom(z); if (b) { zoom = z; sentZoom = 0 }
        stale = !(a && b)
        save()
        return a && b
    }

    fun home(): Boolean = setAbsolute(0, 0, ZOOM_MIN)

    // --- Stick analogico (joystick / leva zoom) -------------------------------------
    // Vincoli del firmware (misurati col video): ogni SET ABS riparte da fermo (un flusso di
    // target = stop-go); REL ha UNA sola velocita' (~6 gradi/s, byte speed ignorato) e con pan e
    // tilt insieme non si muove. Quindi velocita' e angolo si emulano a divisione di tempo: ogni
    // TICK_MS un sigma-delta sceglie tra pan, tilt e fermo in proporzione alla deflessione, e si
    // manda un REL solo se cambia. Dritto pieno = un solo comando, moto continuo.
    // Dead-man: il FE ripete il comando ogni 250ms; senza notizie per DEADMAN_MS (WS caduto,
    // tunnel) il motore si ferma, altrimenti girerebbe fino al finecorsa.
    private const val CT_ZOOM_REL = 0x0C
    private const val CT_PANTILT_REL = 0x0E
    private const val DEADMAN_MS = 1000L
    private const val DEADMAN_FAST_MS = 500L   // a corsa veloce 1 s sono ~36 gradi di troppo
    private const val STOP_MS = 350L   // lo stop REL dura ~0,3 s: un ABS mandato prima viene ignorato
    private const val TICK_MS = 20L
    private var vx = 0.0
    private var vy = 0.0
    private var vz = 0.0
    private var accPan = 0.0
    private var accTilt = 0.0
    private var accIdle = 0.0
    private var accZoom = 0.0
    private var sentPan = 0
    private var sentTilt = 0
    private var sentZoom = 0
    @Volatile private var lastMove = 0L
    @Volatile private var lastZoom = 0L   // dead-man separato: il tracker tiene vivo solo pan/tilt
    @Volatile private var driver: Thread? = null

    // Stick a fondo corsa: il REL ha una sola velocita' (~6 gradi/s), troppo lenta. Si manda un ABS
    // verso il limite nella direzione dello stick (~6x piu' veloce); lo stop REL al rilascio lo
    // interrompe. GET_CUR riecheggia il target ABS, la posizione la sa CamPose.
    private var boost = false
    private var fastDir: Pair<Int, Int>? = null
    private var fastTo = intArrayOf(0, 0)
    @Volatile private var fastEcho: IntArray? = null   // target dell'ultimo ABS veloce, per riconoscere l'eco

    private fun at() = CamPose.now().let { intArrayOf((it.pan * 3600).toInt(), (it.tilt * 3600).toInt()) }

    private fun fastTick(ax: Double, ay: Double) {
        // 8 direzioni: un asse conta se supera sin(22,5 gradi)
        val m = Math.hypot(ax, ay)
        val d = Pair(if (ax / m > 0.38) sign(vx) else 0, if (ay / m > 0.38) sign(vy) else 0)
        val steps = CamPose.now().hfov < STEP_HFOV
        if (fastDir != null && steps != stepping) { endFast(); if (fastDir != null) return }   // lo zoom ha cambiato modo: si riparte pulito
        val now = System.currentTimeMillis()
        if (fastDir == null) {
            sendPanTilt(0, 0)
            stepping = steps; fastDir = Pair(0, 0); fastTo = at(); stepAt = maxOf(now, relStop + STOP_MS)
        }
        if (now < stepAt) return
        if (steps) { stepTick(d, now); return }
        if (d == fastDir) return
        val from = at()
        fastTo = intArrayOf(
            when (d.first) { 1 -> PAN_MAX; -1 -> PAN_MIN; else -> from[0] },
            when (d.second) { 1 -> TILT_MAX; -1 -> TILT_MIN; else -> from[1] })
        cam.setPanTilt(fastTo[0], fastTo[1])
        fastDir = d
        stale = true
        sentPan = d.first; sentTilt = d.second   // cosi' il prossimo sendPanTilt(0,0) manda lo stop
    }

    // A tele il REL e' quasi fermo e un ABS lungo attraversa il quadro in un attimo: passi regolari.
    private const val STEP_HFOV = 16.0
    private const val STEP_MS = 300L
    private const val STEP_FRAC = 0.25     // di quadro per passo
    private var stepAt = 0L

    private var stepping = false

    private fun stepTick(d: Pair<Int, Int>, now: Long) {
        fastDir = d
        val step = (CamPose.now().hfov * STEP_FRAC * 3600).toInt()
        fastTo = intArrayOf(clamp(fastTo[0] + d.first * step, PAN_MIN, PAN_MAX), clamp(fastTo[1] + d.second * step, TILT_MIN, TILT_MAX))
        stepAt = now + STEP_MS
        cam.setPanTilt(fastTo[0], fastTo[1])
        sentPan = d.first; sentTilt = d.second
    }

    private fun endFast() {
        if (fastDir == null) return
        val p = at()
        if (cam.rawSet(1, CT_PANTILT_REL, byteArrayOf(0, 1, 0, 1)) < 0) return   // si ripete al prossimo tick
        sentPan = 0; sentTilt = 0; relStop = System.currentTimeMillis()
        pan = clamp(p[0], PAN_MIN, PAN_MAX); tilt = clamp(p[1], TILT_MIN, TILT_MAX)
        tPan = pan; tTilt = tilt
        fastEcho = fastTo; fastDir = null
    }

    /** Notifica lo stato a tutti i client (impostato da WebServer). */
    @Volatile var onState: ((JSONObject) -> Unit)? = null

    private fun active() = vx != 0.0 || vy != 0.0 || vz != 0.0
    private fun moving() = sentPan != 0 || sentTilt != 0 || sentZoom != 0 || fastDir != null
    private fun dir(v: Int): Byte = when { v > 0 -> 1; v < 0 -> -1; else -> 0 }
    private fun sign(v: Double) = if (v > 0) 1 else if (v < 0) -1 else 0

    // Un ABS mandato entro STOP_MS da uno stop REL viene ignorato dal firmware
    @Volatile private var relStop = 0L
    private fun justStopped() = System.currentTimeMillis() - relStop < STOP_MS
    private fun waitStop() {
        val ms = relStop + STOP_MS - System.currentTimeMillis()
        if (ms > 0) try { Thread.sleep(ms) } catch (_: InterruptedException) {}
    }

    private fun sendPanTilt(p: Int, t: Int) {
        if (p == sentPan && t == sentTilt) return
        if (cam.rawSet(1, CT_PANTILT_REL, byteArrayOf(dir(p), 1, dir(t), 1)) < 0) return   // uno stop perso lascerebbe girare il motore: si ripete al prossimo tick
        sentPan = p; sentTilt = t; stale = true
        if (p == 0 && t == 0) relStop = System.currentTimeMillis()
    }

    private fun sendZoom(z: Int) {
        if (z == sentZoom) return
        if (cam.rawSet(1, CT_ZOOM_REL, byteArrayOf(dir(z), 0, 1)) < 0) return
        sentZoom = z; stale = true
    }

    /** Deflessioni -1..1: x + = destra, y + = su, z + = tele (null = zoom invariato). */
    @Synchronized
    fun move(x: Double, y: Double, z: Double?, fast: Boolean = false) {
        if (!cam.opened || x.isNaN() || y.isNaN() || z?.isNaN() == true) return
        lastMove = System.currentTimeMillis()
        boost = fast
        vx = x.coerceIn(-1.0, 1.0); vy = y.coerceIn(-1.0, 1.0)
        if (z != null) { vz = z.coerceIn(-1.0, 1.0); lastZoom = lastMove }
        if (active()) ensureDriver()
    }

    /** Solo zoom: pan/tilt restano a chi li sta pilotando (es. il tracker). */
    @Synchronized
    fun zoom(z: Double) {
        if (!cam.opened || z.isNaN()) return
        lastZoom = System.currentTimeMillis()
        vz = z.coerceIn(-1.0, 1.0)
        if (active()) ensureDriver()
    }

    /** Un tick: sceglie l'asse (o il fermo) piu' "in debito" rispetto alla quota richiesta. */
    private fun tick() {
        val now = System.currentTimeMillis()
        if (now - lastMove > (if (fastDir != null) DEADMAN_FAST_MS else DEADMAN_MS)) { vx = 0.0; vy = 0.0 }
        if (now - lastZoom > DEADMAN_MS) vz = 0.0
        val ax = Math.abs(vx); val ay = Math.abs(vy)
        val m = minOf(1.0, Math.hypot(ax, ay))
        if (boost && m > 0.0) fastTick(ax, ay)
        else if (m == 0.0) {
            endFast()
            accPan = 0.0; accTilt = 0.0; accIdle = 0.0
            sendPanTilt(0, 0)
        } else {
            endFast()
            accPan += m * ax / (ax + ay); accTilt += m * ay / (ax + ay); accIdle += 1 - m
            when (maxOf(accPan, accTilt, accIdle)) {
                accPan -> { accPan -= 1; sendPanTilt(sign(vx), 0) }
                accTilt -> { accTilt -= 1; sendPanTilt(0, sign(vy)) }
                else -> { accIdle -= 1; sendPanTilt(0, 0) }
            }
        }
        accZoom += Math.abs(vz)
        if (accZoom >= 1) { accZoom -= 1; sendZoom(sign(vz)) } else sendZoom(0)
        if (vz == 0.0) accZoom = 0.0
    }

    private fun ensureDriver() {
        if (driver?.isAlive == true) return
        driver = Thread {
            while (true) {
                try { Thread.sleep(TICK_MS) } catch (_: InterruptedException) { break }
                val done = synchronized(this) {
                    tick()
                    if (!cam.opened) { sentPan = 0; sentTilt = 0; sentZoom = 0; fastDir = null }   // niente da fermare
                    !active() && !moving()
                }
                if (done) { resyncLater(); break }
            }
            driver = null
        }.apply { name = "ptz-drive"; isDaemon = true; start() }
    }

    /** Dopo lo stop rilegge la posizione dal firmware e la propaga ai client. */
    private fun resyncLater() = Thread {
        do {
            try { Thread.sleep(100) } catch (_: InterruptedException) {}
            if (!cam.opened || active() || moving()) return@Thread
        } while (!CamPose.settled())
        val s = synchronized(this) {
            // ricontrollato nel lock: un ABS partito ora farebbe leggere il suo target, non la posizione
            if (active() || moving() || dirty || !CamPose.settled()) return@Thread
            val real = cam.readPtz() ?: return@Thread
            val echo = fastEcho; fastEcho = null
            if (echo == null || real.optInt("pan") != echo[0] || real.optInt("tilt") != echo[1]) {
                pan = clamp(real.optInt("pan"), PAN_MIN, PAN_MAX)
                tilt = clamp(real.optInt("tilt"), TILT_MIN, TILT_MAX)
            }
            zoom = clamp(real.optInt("zoom"), ZOOM_MIN, ZOOM_MAX)
            tPan = pan; tTilt = tilt; tZoom = zoom; stale = false
            save()
            stateJson()
        }
        onState?.invoke(s)
    }.apply { isDaemon = true; start() }

    /** Prima di un comando ABS: un movimento analogico in corso va fermato. */
    private fun haltRel() {
        vx = 0.0; vy = 0.0; vz = 0.0; boost = false
        endFast(); sendPanTilt(0, 0); sendZoom(0)
    }

    /**
     * Un solo movimento ABS di (dPan, dTilt) gradi dalla posizione vera, a motori fermi. Ritorna i ms
     * stimati del tragitto, -1 se la camera si muove o si e' appena fermata (il firmware lo ignorerebbe).
     */
    @Synchronized
    fun aim(dPan: Double, dTilt: Double, wanted: () -> Boolean = { true }): Long {
        // [wanted] si controlla qui dentro: un comando dell'utente arrivato nel frattempo vince
        if (!cam.opened || !wanted() || vx != 0.0 || vy != 0.0 || sentPan != 0 || sentTilt != 0 || justStopped()) return -1
        cam.readPtz()                     // da fermi riallinea CamPose
        val a = at(); val p0 = a[0]; val t0 = a[1]
        val p = clamp(p0 + (dPan * 3600).toInt(), PAN_MIN, PAN_MAX)
        val t = clamp(t0 + (dTilt * 3600).toInt(), TILT_MIN, TILT_MAX)
        if (!cam.setPanTilt(p, t)) return -1
        val z = sentZoom; if (z != 0) { sentZoom = 0; sendZoom(z) }   // uno zoom in corso prosegue
        pan = p; tilt = t; tPan = p; tTilt = t; fastEcho = null; dirty = false
        save()
        return (maxOf(Math.abs(p - p0), Math.abs(t - t0)) / 3600.0 / CamPose.ABS_SPEED * 1000).toLong()
    }

    /**
     * Sposta l'inquadratura di (fx, fy) quadri (+ = destra, su) dalla posizione vera, fermando prima un
     * moto in corso, e ingrandisce di [r] volte. Il calcolo sta qui: la pagina, da remoto, conosce posizione e zoom in ritardo.
     */
    fun nudge(fx: Double, fy: Double, r: Double = 1.0) {
        if (fx.isNaN() || fy.isNaN() || !(r > 0)) return
        Thread {
            val h = if (UvcNative.width() > 0) UvcNative.height().toDouble() / UvcNative.width() else 9.0 / 16
            fun go(): Long = synchronized(PtzController) {
                val c = CamPose.now(); val f = c.hfov
                if (r != 1.0) { vz = 0.0; sendZoom(0) }
                // a testa inclinata un grado di pan sposta l'immagine solo di cos(tilt)
                val ms = aim(fx.coerceIn(-20.0, 20.0) * f / maxOf(0.3, Math.cos(Math.toRadians(c.tilt))), fy.coerceIn(-20.0, 20.0) * f * h)
                if (ms >= 0 && r != 1.0) { val z = CamPose.zoomFor(f / r); if (cam.setZoom(z)) { zoom = z; tZoom = z; sentZoom = 0; save() } }
                ms
            }
            if (go() < 0) { move(0.0, 0.0, 0.0); Thread.sleep(STOP_MS + 100); go() }
            onState?.invoke(stateJson())
        }.apply { name = "ptz-nudge"; isDaemon = true; start() }
    }

    /** Movimento a passo fisso per i pulsanti legacy (HTTP /ptz?op=). */
    @Synchronized
    fun step(op: String): Boolean {
        if (!cam.opened) return false
        if (op == "stop") { haltRel(); return true }
        if (stale) { haltRel(); val a = at(); pan = a[0]; tilt = a[1]; zoom = CamPose.now().zoom.toInt() }
        return when (op) {
            "pan_left"  -> setAbsolute(pan - PT_STEP, tilt, zoom)
            "pan_right" -> setAbsolute(pan + PT_STEP, tilt, zoom)
            "tilt_up"   -> setAbsolute(pan, tilt + PT_STEP, zoom)
            "tilt_down" -> setAbsolute(pan, tilt - PT_STEP, zoom)
            "zoom_in"   -> setAbsolute(pan, tilt, zoom + Z_STEP)
            "zoom_out"  -> setAbsolute(pan, tilt, zoom - Z_STEP)
            "home"      -> home()
            else        -> false
        }
    }

    /** Snapshot stato corrente (per echo verso il client). */
    fun stateJson(): JSONObject = JSONObject().apply {
        put("pan", pan); put("tilt", tilt); put("zoom", zoom)
    }

    /** Limiti, inviati al FE una volta per configurare joystick e leva zoom. */
    fun limitsJson(): JSONObject = JSONObject().apply {
        put("panMin", PAN_MIN);   put("panMax", PAN_MAX)
        put("tiltMin", TILT_MIN); put("tiltMax", TILT_MAX)
        put("zoomMin", ZOOM_MIN); put("zoomMax", ZOOM_MAX)
    }

    // ===== Preset di posizione ("multi-home") =====================================
    // Inquadrature {id,name,pan,tilt,zoom}, persistite nella chiave "presets".
    private val presets = mutableListOf<JSONObject>()
    private var presetSeq = 1

    private fun loadPresets() {
        presets.clear()
        val s = prefs?.getString("presets", null) ?: return
        try {
            val a = JSONArray(s)
            for (i in 0 until a.length()) presets.add(a.getJSONObject(i))
            presetSeq = (presets.maxOfOrNull { it.optInt("id") } ?: 0) + 1
        } catch (_: Exception) {}
    }

    private fun savePresets(): JSONArray =
        presetsJson().also { prefs?.edit()?.putString("presets", it.toString())?.apply() }

    @Synchronized
    fun presetsJson() = JSONArray(presets)

    private fun find(id: Int) = presets.firstOrNull { it.optInt("id") == id }

    /** Dove punta adesso: dopo un moto analogico [pan], [tilt] e [zoom] non sono ancora quelli veri. */
    private fun here() = if (stale) at() + CamPose.now().zoom.toInt() else intArrayOf(pan, tilt, zoom)

    /** Salva l'inquadratura corrente come nuovo preset. Ritorna la lista aggiornata. */
    fun presetAdd(name: String?): JSONArray = here().let { presetAdd(name, it[0], it[1], it[2]) }
    @Synchronized
    fun presetAdd(name: String?, p: Int, t: Int, z: Int): JSONArray {
        val id = presetSeq++
        val nm = if (name.isNullOrBlank()) "P$id" else name.trim()
        presets.add(JSONObject().apply {
            put("id", id); put("name", nm)
            put("pan", clamp(p, PAN_MIN, PAN_MAX)); put("tilt", clamp(t, TILT_MIN, TILT_MAX)); put("zoom", clamp(z, ZOOM_MIN, ZOOM_MAX))
        })
        return savePresets()
    }

    /** Sposta un preset (la vasca e' stata ritrovata altrove). */
    @Synchronized
    fun presetMove(id: Int, p: Int, t: Int, z: Int): JSONArray {
        find(id)?.apply { put("pan", clamp(p, PAN_MIN, PAN_MAX)); put("tilt", clamp(t, TILT_MIN, TILT_MAX)); put("zoom", clamp(z, ZOOM_MIN, ZOOM_MAX)) }
        return savePresets()
    }

    @Synchronized
    fun presetDel(id: Int): JSONArray {
        presets.removeAll { it.optInt("id") == id }
        return savePresets()
    }

    @Synchronized
    fun presetRename(id: Int, name: String?): JSONArray {
        if (!name.isNullOrBlank()) find(id)?.put("name", name.trim())
        return savePresets()
    }

    /** Muove la camera all'inquadratura del preset id. */
    @Synchronized
    fun presetGo(id: Int): Boolean {
        val p = find(id) ?: return false
        return setAbsolute(p.optInt("pan"), p.optInt("tilt"), p.optInt("zoom"))
    }
}
