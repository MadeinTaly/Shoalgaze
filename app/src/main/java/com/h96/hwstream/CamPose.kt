package com.h96.hwstream

/**
 * Stato fisico della camera: dove punta e quanto zooma, adesso e nell'ultimo secondo e mezzo.
 * E' l'unica fonte per chi ragiona sull'immagine (inseguimento, marcia veloce, spostamenti). Lo
 * aggiorna [UvcNative] a OGNI comando inviato, da qualunque parte arrivi: cosi' niente muove la
 * camera di nascosto. Il firmware non dice la posizione durante un moto: si integra con le velocita'
 * misurate (2026-12-17) e si riallinea alla lettura vera quando e' fermo.
 * Gradi (+ = destra/su) e unita' zoom.
 */
object CamPose {
    class Pose(val t: Long, var pan: Double, var tilt: Double, var zoom: Double) {
        val hfov get() = hfov(zoom)
        /** Direzione di un punto dell'immagine, in quote di quadro 0..1. */
        internal fun at(x: Double, y: Double) = Census.Pt(pan + (x - 0.5) * hfov, tilt + (0.5 - y) * hfov * 9 / 16)
    }

    internal var clock: () -> Long = System::nanoTime   // sostituito nei test

    const val ABS_SPEED = 37.0                 // gradi/s, due assi insieme, a ogni zoom
    // Zoom REL misurato sul box: parte in ritardo e accelera verso il tele. Con una velocita' media il primo piano
    // stringeva il 30% piu' del voluto e il pesce usciva dal quadro.
    internal const val ZOOM_LAG = 170_000_000L
    private val ZOOM_Z = doubleArrayOf(0.0, 5000.0, 6500.0, 8000.0, 10000.0, 12000.0, 16384.0)
    private val ZOOM_V = doubleArrayOf(3900.0, 3900.0, 3500.0, 3800.0, 4500.0, 5300.0, 5300.0)   // unita'/s
    private const val ZOOM_ABS_SPEED = 4300.0
    private const val ZOOM_MAX = 16384.0
    private const val KEEP = 1_500_000_000L
    private const val SETTLE = 300_000_000L       // dopo un moto, prima di credere alla lettura del firmware
    private const val ZOOM_SETTLE = 1_000_000_000L // quella dello zoom arriva piu' tardi
    // Il firmware rallenta il REL con lo zoom
    private val REL_Z = doubleArrayOf(0.0, 4096.0, 8192.0, 10240.0, 12288.0, 14336.0, 16384.0)
    private val REL_V = doubleArrayOf(24.7, 20.3, 13.2, 10.0, 6.5, 3.2, 1.0)
    // FOV orizzontale reale ogni 4096 unita', come hfovAt in index.html
    private val FOV = doubleArrayOf(80.0, 53.0, 31.0, 15.7, 6.15)

    private var pan = 0.0; private var tilt = 0.0; private var zoom = 0.0
    private var dPan = 0; private var dTilt = 0; private var dZoom = 0          // moti REL
    private var toPan = Double.NaN; private var toTilt = Double.NaN; private var toZoom = Double.NaN   // target ABS
    private var last = clock()
    private var stillSince = 0L
    private var zoomStill = 0L
    private var zoomFrom = 0L             // da quando gira lo zoom REL
    private val hist = ArrayDeque<Pose>()

    fun relSpeed(z: Double) = between(REL_Z, REL_V, z)
    fun zoomSpeed(z: Double) = between(ZOOM_Z, ZOOM_V, z)

    private fun between(xs: DoubleArray, ys: DoubleArray, x: Double): Double {
        val i = xs.indexOfLast { it <= x }.coerceIn(0, xs.size - 2)
        val t = ((x - xs[i]) / (xs[i + 1] - xs[i])).coerceIn(0.0, 1.0)
        return ys[i] + (ys[i + 1] - ys[i]) * t
    }

    fun hfov(z: Double): Double {
        val f = z.coerceIn(0.0, ZOOM_MAX) / 4096; val i = minOf(3, f.toInt()); val t = f - i
        return Math.exp(Math.log(FOV[i]) * (1 - t) + Math.log(FOV[i + 1]) * t)
    }

    fun zoomFor(deg: Double): Int {
        var z = 0; while (z < ZOOM_MAX && hfov(z.toDouble()) > deg) z += 64
        return minOf(z, ZOOM_MAX.toInt())
    }

    private fun toward(v: Double, to: Double, step: Double) =
        if (Math.abs(to - v) <= step) to else v + Math.signum(to - v) * step

    private fun busy() = dPan != 0 || dTilt != 0 || dZoom != 0 || !toPan.isNaN() || !toZoom.isNaN()

    /** Porta lo stato all'istante presente, a passi di 10 ms. */
    private fun advance() {
        val now = clock()
        if (!busy()) last = now
        while (last < now) {
            val dt = minOf(10_000_000L, now - last); last += dt
            val s = dt / 1e9
            if (!toPan.isNaN()) {
                pan = toward(pan, toPan, ABS_SPEED * s); tilt = toward(tilt, toTilt, ABS_SPEED * s)
                if (pan == toPan && tilt == toTilt) { toPan = Double.NaN; toTilt = Double.NaN }
            } else if (dPan == 0 || dTilt == 0) {        // i due assi insieme in REL non si muovono
                val v = relSpeed(zoom) * s
                pan = (pan + dPan * v).coerceIn(PAN_LO, PAN_HI); tilt = (tilt + dTilt * v).coerceIn(TILT_LO, TILT_HI)
            }
            if (!toZoom.isNaN()) { zoom = toward(zoom, toZoom, ZOOM_ABS_SPEED * s); if (zoom == toZoom) { toZoom = Double.NaN; zoomStill = last } }
            else if (last - zoomFrom >= ZOOM_LAG) zoom = (zoom + dZoom * zoomSpeed(zoom) * s).coerceIn(0.0, ZOOM_MAX)
            hist.addLast(Pose(last, pan, tilt, zoom))
            if (!busy()) { stillSince = last; last = now }
        }
        if (hist.isEmpty() || now - hist.last().t > 10_000_000L) hist.addLast(Pose(now, pan, tilt, zoom))
        while (hist.size > 2 && now - hist[1].t > KEEP) hist.removeFirst()
    }

    private val PAN_LO = PtzController.PAN_MIN / 3600.0; private val PAN_HI = PtzController.PAN_MAX / 3600.0
    private val TILT_LO = PtzController.TILT_MIN / 3600.0; private val TILT_HI = PtzController.TILT_MAX / 3600.0

    // --- comandi inviati (solo da UvcNative) ---
    @Synchronized fun onAbs(p: Int, t: Int) { advance(); dPan = 0; dTilt = 0; toPan = (p / 3600.0).coerceIn(PAN_LO, PAN_HI); toTilt = (t / 3600.0).coerceIn(TILT_LO, TILT_HI); last = clock() }
    @Synchronized fun onRel(p: Int, t: Int) {
        advance()
        val moved = !toPan.isNaN() || dPan != 0 || dTilt != 0 || p != 0 || t != 0   // uno stop ripetuto da fermi non conta
        toPan = Double.NaN; toTilt = Double.NaN; dPan = p; dTilt = t; last = clock(); if (moved) stillSince = last
    }
    @Synchronized fun onZoomAbs(z: Int) { advance(); dZoom = 0; toZoom = z.toDouble().coerceIn(0.0, ZOOM_MAX); last = clock() }
    @Synchronized fun onZoomRel(d: Int) {
        advance()
        val moved = !toZoom.isNaN() || dZoom != 0 || d != 0
        val turned = d != dZoom
        toZoom = Double.NaN; dZoom = d; last = clock(); if (turned) zoomFrom = last; if (moved) { stillSince = last; zoomStill = last }
    }

    private fun calm(): Boolean { val n = clock(); return !busy() && n - stillSince >= SETTLE && n - zoomStill >= ZOOM_SETTLE }
    /** Ferma da abbastanza perche' la lettura del firmware sia quella vera. */
    @Synchronized fun settled(): Boolean { advance(); return calm() }

    /** I moti comandati sono finiti: si puo' gia' guardare, la lettura del firmware arriva dopo ([settled]). */
    @Synchronized fun arrived(): Boolean { advance(); return !busy() }

    /** Somma delle correzioni fatte da [onRead]: chi conserva direzioni assolute deve seguirle. */
    @Volatile var fixPan = 0.0; private set
    @Volatile var fixTilt = 0.0; private set

    /** Posizione letta dal firmware: vale solo da fermi. Corregge anche il passato, che altrimenti farebbe un salto. */
    @Synchronized
    fun onRead(p: Int, t: Int, z: Int) {
        advance()
        if (busy() || clock() - stillSince < SETTLE) return
        val a = p / 3600.0 - pan; val b = t / 3600.0 - tilt; 
        val c = if (clock() - zoomStill < ZOOM_SETTLE) 0.0 else z.coerceIn(0, ZOOM_MAX.toInt()) - zoom
        pan += a; tilt += b; zoom += c; fixPan += a; fixTilt += b
        for (h in hist) { h.pan += a; h.tilt += b; h.zoom = (h.zoom + c).coerceIn(0.0, ZOOM_MAX) }
    }

    /** Solo per i test: camera ferma in un punto noto. */
    @Synchronized
    internal fun reset(p: Double, t: Double, z: Double) {
        pan = p; tilt = t; zoom = z; dPan = 0; dTilt = 0; dZoom = 0
        toPan = Double.NaN; toTilt = Double.NaN; toZoom = Double.NaN
        last = clock(); stillSince = last - KEEP; zoomStill = last - KEEP; hist.clear(); fixPan = 0.0; fixTilt = 0.0
    }

    // --- letture ---
    @Synchronized fun now(): Pose { advance(); return hist.last() }

    /** Verso dello zoom in corso: -1 largo, 0 fermo, 1 stretto. */
    @Synchronized
    fun zooming(): Int { advance(); return if (!toZoom.isNaN()) Math.signum(toZoom - zoom).toInt() else dZoom }

    /** Com'era la camera [ago] secondi fa. */
    @Synchronized
    fun ago(ago: Double): Pose {
        advance()
        val t = clock() - (ago * 1e9).toLong()
        return hist.lastOrNull { it.t <= t } ?: hist.first()
    }
}
