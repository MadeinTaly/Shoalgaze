package com.h96.hwstream

import org.json.JSONObject

/** Camera simulata in tempo reale col comportamento misurato del firmware. Posizioni in gradi. */
class FakeCam : PtzPort {
    class Cmd(val t: Long, val op: String, val a: Int, val b: Int = 0) {
        override fun toString() = "$op($a,$b)@$t"
    }

    @Volatile override var opened = true
    private var pan = 0.0; private var tilt = 0.0; private var zoom = 0.0
    private var dPan = 0; private var dTilt = 0; private var dZoom = 0
    private var absPt: DoubleArray? = null
    private var absZ: Double? = null
    @Volatile var sordi = 0                       // prossimi ABS che la camera accetta ma non esegue
    @Volatile var guasti = 0                      // prossimi comandi REL che l'USB rifiuta
    private var echo: IntArray? = null
    private var echoZ: Int? = null
    private var stopAt = 0L
    private var zoomFrom = 0L
    private var last = CamPose.clock()
    private val log = mutableListOf<Cmd>()

    private fun toward(v: Double, to: Double, step: Double) = if (Math.abs(to - v) <= step) to else v + Math.signum(to - v) * step

    private fun advance() {
        val now = CamPose.clock()
        while (last < now) {
            val dt = minOf(5_000_000L, now - last); last += dt
            val s = dt / 1e9
            val to = absPt
            if (to != null) {
                pan = toward(pan, to[0], 37 * s); tilt = toward(tilt, to[1], 37 * s)
                if (pan == to[0] && tilt == to[1]) absPt = null
            } else if (dPan == 0 || dTilt == 0) {
                val v = CamPose.relSpeed(zoom) * s
                pan = (pan + dPan * v).coerceIn(-170.0, 170.0); tilt = (tilt + dTilt * v).coerceIn(-30.0, 90.0)
            }
            val z = absZ
            if (z != null) { zoom = toward(zoom, z, 4300 * s); if (zoom == z) absZ = null }
            else if (last - zoomFrom >= CamPose.ZOOM_LAG) zoom = (zoom + dZoom * CamPose.zoomSpeed(zoom) * s).coerceIn(0.0, 16384.0)
        }
    }

    private fun rec(op: String, a: Int, b: Int = 0) { log.add(Cmd(System.currentTimeMillis(), op, a, b)) }

    @Synchronized
    override fun setPanTilt(pan: Int, tilt: Int): Boolean {
        if (!opened) return false
        advance(); rec("abs", pan, tilt)
        if (sordi > 0) { sordi--; rec("ignorato", pan, tilt) } else if (System.currentTimeMillis() - stopAt >= 350) {
            dPan = 0; dTilt = 0; absPt = doubleArrayOf(pan / 3600.0, tilt / 3600.0); echo = intArrayOf(pan, tilt)
        } else rec("ignorato", pan, tilt)
        CamPose.onAbs(pan, tilt)
        return true
    }

    @Synchronized
    override fun setZoom(zoom: Int): Boolean {
        if (!opened) return false
        advance(); rec("zabs", zoom)
        dZoom = 0; absZ = zoom.toDouble(); echoZ = zoom
        CamPose.onZoomAbs(zoom)
        return true
    }

    @Synchronized
    override fun rawSet(unit: Int, sel: Int, data: ByteArray): Int {
        if (!opened) return -1000
        if (guasti > 0) { guasti--; return -1 }
        advance()
        when (sel) {
            0x0E -> {
                val p = data[0].toInt(); val t = data[2].toInt()
                rec("rel", p, t)
                absPt = null; echo = null; dPan = p; dTilt = t
                if (p == 0 && t == 0) stopAt = System.currentTimeMillis()
                CamPose.onRel(p, t)
            }
            0x0C -> {
                val z = data[0].toInt()
                rec("zrel", z)
                if (z != dZoom) zoomFrom = last
                absZ = null; echoZ = null; dZoom = z
                CamPose.onZoomRel(z)
            }
            else -> rec("altro", sel)
        }
        return data.size
    }

    @Synchronized
    override fun readPtz(): JSONObject? {
        if (!opened) return null
        advance()
        val p = echo?.get(0) ?: (pan * 3600).toInt(); val t = echo?.get(1) ?: (tilt * 3600).toInt()
        val z = echoZ ?: zoom.toInt()
        CamPose.onRead(p, t, z)
        return JSONObject().put("pan", p).put("tilt", t).put("zoom", z)
    }

    /** Posizione fisica: pan, tilt, zoom. */
    @Synchronized fun pos(): DoubleArray { advance(); return doubleArrayOf(pan, tilt, zoom) }
    @Synchronized fun still(): Boolean { advance(); return absPt == null && absZ == null && dPan == 0 && dTilt == 0 && dZoom == 0 }
    @Synchronized fun cmds(vararg ops: String): List<Cmd> = log.filter { ops.isEmpty() || it.op in ops }

    /** Ferma in un punto noto, registro vuoto. */
    @Synchronized
    fun place(p: Double, t: Double, z: Double) {
        pan = p; tilt = t; zoom = z; dPan = 0; dTilt = 0; dZoom = 0
        absPt = null; absZ = null; echo = null; echoZ = null; stopAt = 0; last = CamPose.clock()
        log.clear(); CamPose.reset(p, t, z)
    }
}
