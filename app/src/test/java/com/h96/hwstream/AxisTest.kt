package com.h96.hwstream

import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class AxisTest {
    private var t = 10_000_000_000L
    private val dt = 1 / 30f

    @Before fun setUp() { CamPose.clock = { t }; CamPose.reset(0.0, 0.0, 8192.0) }
    @After fun tearDown() { CamPose.clock = System::nanoTime }

    /** Soggetto visto per [s] secondi a [v] gradi/s da [da]; ritorna dove e' finito. */
    private fun Axis.segui(da: Double, v: Double, s: Double = 2.0, fov: Double = 60.0): Double {
        var p = da
        repeat((s * 30).toInt()) { p += v * dt; coast(dt); see(p, dt, fov) }
        return p
    }
    private fun Axis.assente(s: Double) = repeat((s * 30).toInt()) { coast(dt) }

    @Test fun maiVistoNonSiMuove() {
        val a = Axis(); a.assente(2.0)
        assertFalse(a.known); assertEquals(0.0, a.pos, 0.0)
    }

    @Test fun laPrimaVistaDaLaPosizioneSenzaVelocita() {
        val a = Axis(); a.see(-42.0, dt, 60.0)
        assertTrue(a.known); assertEquals(-42.0, a.pos, 1e-9); assertEquals(0.0, a.speed, 1e-9)
    }

    @Test fun inUnaBreveAssenzaProsegue() {
        val a = Axis(); val p = a.segui(0.0, 5.0); a.assente(0.3)
        assertEquals(p + 1.5, a.pos, 0.2)
    }

    @Test fun inUnaLungaAssenzaNonSiAllontanaAllInfinito() {
        val a = Axis(); a.segui(0.0, 5.0); a.assente(4.0)
        val p = a.pos; a.assente(20.0)
        assertEquals(p, a.pos, 0.05)
    }

    @Test fun seInverteLaVelocitaCambiaVerso() {
        val a = Axis(); val p = a.segui(0.0, 5.0); a.segui(p, -5.0, 1.5)
        assertEquals(-5.0, a.speed, 0.3)
    }

    @Test fun conDtIrregolariLaVelocitaEGiusta() {
        val a = Axis(); var p = 0.0
        repeat(80) { i -> val d = floatArrayOf(0.01f, 0.12f, 0.033f, 0.25f)[i % 4]; p += 4.0 * d; a.coast(d); a.see(p, d, 60.0) }
        assertEquals(4.0, a.speed, 0.2); assertEquals(p, a.pos, 0.3)
    }

    @Test fun conLaCameraInAbsIlSoggettoFermoHaVelocitaZero() {
        val a = Axis(); CamPose.onAbs(40 * 3600, 0)
        repeat(60) {
            t += 33_333_333L; val cam = CamPose.now().pan; val nelQuadro = 10.0 - cam
            a.coast(dt); a.see(cam + nelQuadro, dt, 31.0)
        }
        assertEquals(0.0, a.speed, 0.01); assertEquals(10.0, a.pos, 0.01)
    }

    @Test fun riapparsoLontanoSiPrendeLaPosizioneSenzaVelocita() {
        val a = Axis(); a.segui(0.0, 0.0); a.assente(1.0); a.see(20.0, dt, 60.0)
        assertEquals(20.0, a.pos, 1e-9); assertEquals(0.0, a.speed, 0.01)
    }

    @Test fun riapparsoVicinoLaVelocitaEQuellaMediaDellAssenza() {
        val a = Axis(); val p = a.segui(0.0, 3.0); a.assente(1.0); a.coast(dt)
        a.see(p + 3.0 * (1.0 + dt), dt, 60.0)
        assertEquals(3.0, a.speed, 0.3)
    }

    @Test fun shiftSpostaSenzaCreareVelocita() {
        val a = Axis(); val p = a.segui(0.0, 3.0); val v = a.speed
        a.shift(2.0); a.segui(p + 2.0, 3.0, 0.1)
        assertEquals(v, a.speed, 0.05); assertEquals(p + 2.3, a.pos, 0.1)
    }

    @Test fun shiftDuranteLAssenzaNonCreaVelocitaAllaRicomparsa() {
        val a = Axis(); a.segui(10.0, 0.0); a.assente(0.5); a.shift(-3.0); a.assente(0.5)
        a.see(7.0, dt, 60.0)
        assertEquals(0.0, a.speed, 0.01); assertEquals(7.0, a.pos, 0.01)
    }

    @Test fun roomLasciaSpazioDavantiMaNonOltreIlDodiciPerCento() {
        val a = Axis(); a.segui(0.0, 10.0)
        assertEquals(5.0 * 0.12, a.room(5.0), 1e-9)
        assertTrue(a.room(80.0) > 0 && a.room(80.0) < 80.0 * 0.12)
        val b = Axis(); b.segui(0.0, -10.0)
        assertEquals(-5.0 * 0.12, b.room(5.0), 1e-9)
    }

    @Test fun ancheUnBalzoPiccoloNonEVelocita() {
        val a = Axis(); a.segui(0.0, 0.0, fov = 80.0)
        a.coast(dt); a.see(5.6, dt, 80.0)
        assertEquals(0.0, a.speed, 2.0)
    }

    @Test fun unAssenzaInUnSoloPassoValeComeATantiPassi() {
        val a = Axis(); a.segui(0.0, 5.0); val b = Axis(); b.segui(0.0, 5.0)
        a.assente(2.0); b.coast(2f)
        assertEquals(a.speed, b.speed, 0.3); assertEquals(a.pos, b.pos, 1.0)
    }

    @Test fun unPesceVeloceATeleVieneRiconosciutoInFretta() {
        val a = Axis(); a.segui(0.0, 0.0, fov = 8.0)
        repeat(20) { i -> a.coast(dt); a.see(7.0 * (i + 1) * dt, dt, 8.0) }
        assertTrue("velocita' stimata ${a.speed}", a.speed > 4.0)
    }
}
