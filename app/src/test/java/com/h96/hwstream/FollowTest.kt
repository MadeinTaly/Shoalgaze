package com.h96.hwstream

import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.Random

class FollowTest {
    private var t = 10_000_000_000L
    private fun wait(s: Double) { t += (s * 1e9).toLong() }

    @Before fun setUp() { CamPose.clock = { t }; CamPose.reset(0.0, 0.0, 8192.0) }
    @After fun tearDown() { CamPose.clock = System::nanoTime }

    // --- stato della camera ---

    @Test fun relSiMuoveAllaVelocitaDelloZoom() {
        CamPose.onRel(1, 0); wait(1.0); CamPose.onRel(0, 0)
        assertEquals(13.2, CamPose.now().pan, 0.2)
        CamPose.reset(0.0, 0.0, 16384.0)
        CamPose.onRel(0, -1); wait(1.0)
        assertEquals(-1.0, CamPose.now().tilt, 0.1)
    }

    @Test fun relSuDueAssiInsiemeNonMuove() {
        CamPose.onRel(1, 1); wait(1.0)
        assertEquals(0.0, CamPose.now().pan, 1e-6)
    }

    @Test fun absArrivaESiFerma() {
        CamPose.onAbs(20 * 3600, -10 * 3600); wait(0.25)
        assertEquals(9.25, CamPose.now().pan, 0.4)
        wait(2.0)
        assertEquals(20.0, CamPose.now().pan, 1e-6); assertEquals(-10.0, CamPose.now().tilt, 1e-6)
    }

    @Test fun laStoriaRicordaDoveGuardava() {
        CamPose.onRel(1, 0); wait(0.5)
        assertEquals(13.2 * 0.2, CamPose.ago(0.3).pan, 0.3)
    }

    @Test fun ogniZoomCambiaIlCampo() {
        val prima = CamPose.now().hfov
        CamPose.onZoomRel(1); wait(0.5); assertEquals(1, CamPose.zooming()); CamPose.onZoomRel(0)
        assertTrue(CamPose.now().hfov < prima); assertEquals(0, CamPose.zooming())
        CamPose.onZoomAbs(0); wait(5.0)
        assertEquals(80.0, CamPose.now().hfov, 0.01)
    }

    @Test fun letturaIgnorataInMotoEAccettataDaFermi() {
        CamPose.onRel(1, 0); wait(0.2); CamPose.onRead(50 * 3600, 0, 8192)
        assertTrue(CamPose.now().pan < 5)
        CamPose.onRel(0, 0); wait(1.1)
        assertTrue(CamPose.settled())
        val p = CamPose.now().pan; CamPose.onRead(5 * 3600, 0, 8192)
        assertEquals(5.0, CamPose.now().pan, 1e-6)
        assertEquals(5.0 - p, CamPose.fixPan, 1e-6)
        assertEquals("corregge anche il passato", 5.0, CamPose.ago(0.3).pan, 1e-6)
    }

    @Test fun zoomPerCampoEInverso() {
        for (deg in listOf(70.0, 40.0, 20.0, 10.0)) assertEquals(deg, CamPose.hfov(CamPose.zoomFor(deg).toDouble()), 0.6)
    }

    // --- soggetto ---

    @Test fun laVelocitaDelSoggettoNonDipendeDallaCamera() {
        val a = Axis(); CamPose.onRel(1, 0)
        repeat(60) { i -> wait(1 / 30.0); val cam = CamPose.now().pan; val vista = 3.0 * i / 30 - cam; a.coast(1 / 30f); a.see(cam + vista, 1 / 30f, 31.0) }
        assertEquals(3.0, a.speed, 0.3)
    }

    @Test fun unBalzoDelRiquadroNonEVelocita() {
        val a = Axis(); repeat(20) { a.coast(1 / 30f); a.see(0.0, 1 / 30f, 30.0) }
        a.coast(1 / 30f); a.see(4.0, 1 / 30f, 30.0)
        assertEquals(0.0, a.speed, 0.01)
    }

    @Test fun nonVistoRallentaESiFerma() {
        val a = Axis(); repeat(60) { i -> a.coast(1 / 30f); a.see(5.0 * i / 30, 1 / 30f, 60.0) }
        val v = a.speed; repeat(90) { a.coast(1 / 30f) }
        assertTrue(a.speed < v * 0.05)
    }

    // --- inseguimento completo: pesce e camera simulati, immagine in ritardo ---

    private class Esito(val fuori: Double, val comandi: Int, val finale: Double, val balzi: Int)

    private fun insegui(zoom: Double, speed: Double, seed: Long, s: Double = 30.0, da: Double = 0.3, zoomDir: Int = 0, delay: Double = 0.35): Esito {
        CamPose.reset(0.0, 0.0, zoom); t += 2_000_000_000L
        val r = Random(seed); val ax = Axis(); val ay = Axis(); val m = Recenter(); val dt = 1 / 30.0
        var fx = da * CamPose.hfov(zoom); var fy = 0.0; var vx = 0.0; var vy = 0.0; var next = 1.0
        var out = 0; var n = 0; var cmd = 0; var balzi = 0; var ux = 0.0; var uy = 0.0; var blind = 0.0; var relStop = -1.0
        val storia = ArrayDeque<Pair<Double, Double>>()
        if (zoomDir != 0) CamPose.onZoomRel(zoomDir)
        for (i in 0 until (s / dt).toInt()) {
            val now = i * dt
            if (now >= next) { val a = r.nextDouble() * 2 * Math.PI; val q = r.nextInt(4) / 3.0 * speed; vx = q * Math.cos(a); vy = q * 0.4 * Math.sin(a); next = now + 1 + r.nextDouble() * 3 }
            if (Math.abs(fx) > 25) vx = -Math.abs(vx) * Math.signum(fx)
            if (Math.abs(fy) > 8) vy = -Math.abs(vy) * Math.signum(fy)
            fx += vx * dt; fy += vy * dt; wait(dt); storia.addLast(fx to fy)
            val c = CamPose.now(); val hf = c.hfov; val vf = hf * 9 / 16
            if (now > 2) { n++; if (Math.abs(fx - c.pan) > hf / 2 || Math.abs(fy - c.tilt) > vf / 2) out++ }
            if (blind > 0) { blind -= dt; if (blind <= 0) m.arrived(); ax.coast(dt.toFloat()); ay.coast(dt.toFloat()); continue }
            ax.coast(dt.toFloat()); ay.coast(dt.toFloat())
            // l'immagine mostra soggetto e camera di 'delay' fa; il programma crede che il ritardo sia DELAY
            val vista = CamPose.ago(delay); val creduta = CamPose.ago(Recenter.DELAY)
            val (ox, oy) = storia[maxOf(0, storia.size - 1 - (delay / dt).toInt())]
            if (Math.abs(ox - vista.pan) < vista.hfov / 2 && Math.abs(oy - vista.tilt) < vista.hfov * 9 / 32) {
                ax.see(creduta.pan + ox - vista.pan + r.nextGaussian() * 0.004 * hf, dt.toFloat(), hf)
                ay.see(creduta.tilt + oy - vista.tilt + r.nextGaussian() * 0.004 * hf, dt.toFloat(), vf)
            }
            var a = m.step((now * 1000).toLong(), ax, ay, c, hf, vf, 0.15f, 0.15f, zoomDir > 0)
            if (a is Recenter.Abs) {
                if (ux == 0.0 && uy == 0.0 && now - relStop > 0.35) {
                    CamPose.onAbs(((c.pan + a.pan) * 3600).toInt(), ((c.tilt + a.tilt) * 3600).toInt()); cmd++; balzi++
                    blind = maxOf(Math.abs(a.pan), Math.abs(a.tilt)) / CamPose.ABS_SPEED + Recenter.LAND; continue
                }
                m.refused(); a = Recenter.Hold
            }
            val x = (a as? Recenter.Rel)?.x ?: 0.0; val y = (a as? Recenter.Rel)?.y ?: 0.0
            assertTrue("mai due assi insieme", x == 0.0 || y == 0.0)
            if (x != ux || y != uy) { CamPose.onRel(x.toInt(), y.toInt()); cmd++; if (x == 0.0 && y == 0.0) relStop = now; ux = x; uy = y }
        }
        val c = CamPose.now()
        return Esito(out.toDouble() / n, cmd, maxOf(Math.abs(fx - c.pan) / c.hfov, Math.abs(fy - c.tilt) / (c.hfov * 9 / 16)), balzi)
    }

    @Test fun alTapCentraESiFerma() {
        for (z in listOf(0.0, 4096.0, 8192.0, 12288.0, 15000.0)) {
            val e = insegui(z, 0.0, 1, 6.0)
            assertTrue("zoom $z: residuo ${e.finale}", e.finale < 0.1)
            assertTrue("zoom $z: ${e.comandi} comandi, non deve cercare di continuo", e.comandi <= 4)
        }
    }

    @Test fun nellaZonaDiComfortStaFerma() {
        val e = insegui(8192.0, 0.0, 1, 10.0, da = 0.02)
        assertEquals(0, e.comandi)
    }

    @Test fun nonPerdeIlSoggettoATuttiGliZoom() {
        for ((z, v) in listOf(0.0 to 8.0, 4096.0 to 8.0, 8192.0 to 6.0, 12288.0 to 4.0, 14300.0 to 3.0)) {
            val m = (1L..10L).map { insegui(z, v, it).fuori }.average()
            assertTrue("zoom $z, pesce $v gradi/s: fuori ${(m * 100).toInt()}%", m < 0.05)
        }
    }

    @Test fun unPesceTranquilloSiSegueSenzaBalzi() {
        for ((z, v) in listOf(4096.0 to 6.0, 8192.0 to 4.0, 12288.0 to 2.5)) {
            val m = (1L..10L).map { insegui(z, v, it, da = 0.1).balzi }.average()
            assertTrue("zoom $z: $m balzi in 30 s", m < 0.5)
        }
    }

    @Test fun reggeUnRitardoDiversoDalPrevisto() {
        for (d in listOf(0.2, 0.5)) {
            val m = (1L..10L).map { insegui(12288.0, 3.0, it, delay = d).fuori }.average()
            assertTrue("ritardo $d: fuori ${(m * 100).toInt()}%", m < 0.08)
            assertTrue("ritardo $d: fermo non oscilla", insegui(14300.0, 0.0, 1, 10.0, delay = d).comandi <= 8)
        }
    }

    @Test fun stringendoTieneIlSoggetto() {
        val m = (1L..10L).map { insegui(4096.0, 2.0, it, s = 5.0, da = 0.1, zoomDir = 1).fuori }.average()
        assertTrue("fuori ${(m * 100).toInt()}%", m < 0.1)
    }
}
