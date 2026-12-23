package com.h96.hwstream

import org.junit.Assert.*
import org.junit.Test

class RecenterTest {
    private val zoom = 8192.0                       // campo 31 gradi, REL 13,2 gradi/s
    private val hf = CamPose.hfov(zoom)
    private val vf = hf * 9 / 16

    private fun asse(p: Double, v: Double = 0.0) = Axis().apply {
        for (i in -90..0) { coast(1 / 30f); see(p + v * i / 30, 1 / 30f, 80.0) }
    }

    private fun Recenter.passo(now: Long, x: Axis, y: Axis = asse(0.0), pan: Double = 0.0, tilt: Double = 0.0,
                               bw: Float = 0.1f, stringe: Boolean = false) =
        step(now, x, y, CamPose.Pose(0, pan, tilt, zoom), hf, vf, bw, 0.1f, stringe)

    private fun fermo() = Recenter().apply { passo(0, asse(0.0)) }
    private fun versoX(m: Recenter.Move) = (m as Recenter.Rel).x

    @Test fun alTapCentraAncheDentroLaZona() {
        val m = Recenter()
        assertEquals(1.0, versoX(m.passo(0, asse(0.1 * hf))), 0.0)
        assertTrue(m.aiming)
    }

    @Test fun raggiuntoIlCentroLaMiraFinisce() {
        val m = Recenter(); m.passo(0, asse(4.0))
        assertSame(Recenter.Hold, m.passo(300, asse(4.0), pan = 4.05))
        assertFalse(m.aiming)
    }

    @Test fun fermaFinoAlBordoDellaZona() {
        for (p in listOf(-0.25, 0.25)) assertSame(Recenter.Hold, fermo().passo(5000, asse(p * hf)))
    }

    @Test fun oltreIlBordoVaVersoIlSoggetto() {
        for (s in listOf(-1.0, 1.0)) assertEquals(s, versoX(fermo().passo(5000, asse(s * 0.28 * hf))), 0.0)
    }

    @Test fun ilSoggettoGrandeRestringeLaZona() {
        val x = asse(0.23 * hf)
        assertSame(Recenter.Hold, fermo().passo(5000, x))
        assertEquals(1.0, versoX(fermo().passo(5000, x, bw = 0.5f)), 0.0)
    }

    @Test fun stringendoLaZonaEMinima() {
        val x = asse(0.15 * hf)
        assertSame(Recenter.Hold, fermo().passo(5000, x))
        assertEquals(1.0, versoX(fermo().passo(5000, x, stringe = true)), 0.0)
    }

    @Test fun inPausaIgnoraUnUscitaLieve() {
        val m = fermo(); val x = asse(0.30 * hf)
        assertSame(Recenter.Hold, m.passo(750, x))
        assertNotSame(Recenter.Hold, m.passo(850, x))
    }

    @Test fun inPausaReagisceAUnUscitaNetta() {
        assertNotSame(Recenter.Hold, fermo().passo(300, asse(0.38 * hf)))
    }

    @Test fun seStaRientrandoNonLoInsegue() {
        assertSame(Recenter.Hold, fermo().passo(5000, asse(0.29 * hf, -4.0)))
    }

    @Test fun siFermaDavantiAlSoggettoCheSiMuove() {
        val m = fermo(); val x = asse(0.27 * hf, 4.0)
        m.passo(5000, x)
        assertEquals("sopra il soggetto non basta", 1.0, versoX(m.passo(5400, x, pan = x.pos + 1)), 0.0)
        assertSame(Recenter.Hold, m.passo(5600, x, pan = x.pos + 6))
    }

    @Test fun superatoIlBersaglioNonTornaIndietro() {
        val m = fermo(); val x = asse(0.28 * hf)
        m.passo(5000, x)
        for (i in 0..60) assertSame(Recenter.Hold, m.passo(5700L + i * 33, x, pan = x.pos + 0.08 * hf))
    }

    @Test fun unAsseAllaVoltaFinoAlCentroDiEntrambi() {
        val m = Recenter(); val x = asse(5.0); val y = asse(-2.0)
        var pan = 0.0; var tilt = 0.0; val giri = mutableListOf<Pair<Double, Double>>()
        for (i in 0 until 60) {
            val a = m.passo(i * 33L, x, y, pan, tilt)
            if (a !is Recenter.Rel) break
            assertTrue(a.x == 0.0 || a.y == 0.0)
            if (giri.lastOrNull() != a.x to a.y) giri.add(a.x to a.y)
            pan += a.x * 13.2 / 30; tilt += a.y * 13.2 / 30
        }
        assertEquals(listOf(1.0 to 0.0, 0.0 to -1.0), giri)
        assertEquals(5.0, pan, 0.5); assertEquals(-2.0, tilt, 0.5)
    }

    @Test fun lontanoFaUnBalzoEVicinoNo() {
        assertTrue(Recenter().passo(0, asse(0.7 * 13.2)) is Recenter.Rel)
        val a = Recenter().passo(0, asse(0.9 * 13.2), asse(3.0)) as Recenter.Abs
        assertEquals(0.9 * 13.2, a.pan, 0.1); assertEquals(3.0, a.tilt, 0.1)
    }

    @Test fun soggettoVeloceBalzoInAnticipo() {
        assertTrue(Recenter().passo(0, asse(3.0, 0.45 * 13.2)) is Recenter.Rel)
        val a = Recenter().passo(0, asse(3.0, 0.7 * 13.2)) as Recenter.Abs
        assertTrue("balzo ${a.pan}", a.pan > 3.0 + 0.7 * 13.2 * Recenter.DELAY)
    }

    @Test fun balzoRifiutatoRiprovaPoiUsaIlRel() {
        val m = Recenter(); val x = asse(13.0)
        repeat(20) { assertTrue("tentativo $it", m.passo(it * 33L, x) is Recenter.Abs); m.refused() }
        assertEquals(1.0, versoX(m.passo(700, x)), 0.0)
    }

    @Test fun dopoIlRipiegoIlBalzoTornaDisponibile() {
        val m = Recenter(); val x = asse(13.0)
        repeat(20) { m.passo(it * 33L, x); m.refused() }
        m.passo(700, x); m.passo(1700, x, pan = 13.1)
        assertTrue(m.passo(5000, asse(13.0, 13.0)) is Recenter.Abs)
    }

    @Test fun dopoIlBalzoLaCameraRestaFerma() {
        val m = Recenter(); m.passo(0, asse(13.0)); m.arrived()
        assertFalse(m.aiming)
        assertSame(Recenter.Hold, m.passo(800, asse(13.0), pan = 13.0))
        assertSame(Recenter.Hold, m.passo(900, asse(13.0), pan = 13.0 - 0.2 * hf))
    }

    @Test fun dueAssiLunghiUnSoloBalzo() {
        assertTrue(Recenter().passo(0, asse(8.0), asse(8.0)) is Recenter.Abs)
    }

    @Test fun inseguendoUnPesceRaggiungibileNonBalza() {
        for (v in listOf(0.0, 4.0, 8.0)) assertEquals("pesce a $v", 1.0, versoX(fermo().passo(5000, asse(0.28 * hf, v))), 0.0)
    }

    @Test fun inseguendoUnPesceIrraggiungibileBalza() {
        assertTrue(fermo().passo(5000, asse(0.28 * hf, 13.0)) is Recenter.Abs)
    }

    @Test fun unoScartoLieveSullAltroAsseNonFaRipartire() {
        val m = fermo(); val x = asse(0.28 * hf); val y = asse(0.1 * vf)
        assertEquals(1.0, versoX(m.passo(5000, x, y)), 0.0)
        assertSame(Recenter.Hold, m.passo(5700, x, y, pan = x.pos + 0.1))
    }

    @Test fun nonVistoSiFermaQuandoDovrebbeEssereArrivato() {
        val m = fermo(); val x = asse(0.28 * hf); val y = asse(0.0)
        fun oltre(pan: Double) = m.passed(x, y, CamPose.Pose(0, pan, 0.0, zoom), hf, vf)
        assertFalse("fermo non ha niente da fermare", oltre(20.0))
        m.passo(5000, x, y)
        assertFalse(oltre(x.pos - 2)); assertTrue(oltre(x.pos + 0.1))
    }

    @Test fun alBordoMaRaggiungibileNonInterrompeIlRel() {
        val m = fermo(); val x = asse(0.43 * hf)
        for (i in 0..5) assertEquals("passo $i", 1.0, versoX(m.passo(5000L + i * 33, x, pan = i * 0.4)), 0.0)
    }

    @Test fun seScappaDuranteIlRelPassaAlBalzo() {
        val m = fermo(); m.passo(5000, asse(0.28 * hf))
        assertTrue(m.passo(5500, asse(0.4 * hf, 15.0), pan = 6.0) is Recenter.Abs)
    }
}
