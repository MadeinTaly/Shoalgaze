package com.h96.hwstream

import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class FramingTest {
    private var t = 10_000_000_000L
    @Before fun setUp() { CamPose.clock = { t }; CamPose.reset(0.0, 0.0, 0.0) }
    @After fun tearDown() { CamPose.clock = System::nanoTime }

    private fun Framing.passo(hfov: Double = 31.0, deg: Double = 5.0, score: Float = 0.8f, err: Double = 0.0, mira: Boolean = false,
                              zoom: Double = 8192.0, side: Float = 100f, goal: Int = -1) =
        step(mira, score, err, hfov, zoom, deg, side, goal)

    private fun stringendo() = Framing(1).apply { assertEquals(1, passo()) }
    /** Primo piano raggiunto: soggetto di 10 gradi in un campo di 20. */
    private fun inquadrato() = Framing(1).apply { passo(hfov = 20.0, deg = 10.0) }

    @Test fun liberoNonToccaLoZoom() { assertNull(Framing(0).passo()) }

    @Test fun ilPizzicoVaVersoLObiettivo() {
        assertEquals(1, Framing(0).passo(zoom = 4000.0, goal = 9000))
        assertEquals(-1, Framing(0).passo(zoom = 9000.0, goal = 4000))
    }

    @Test fun obiettivoDelPizzicoRaggiuntoSiFermaELoSegnala() {
        val f = Framing(0); f.passo(zoom = 4000.0, goal = 9000)
        assertFalse(f.goalReached)
        assertEquals(0, f.passo(zoom = 8950.0, goal = 9000))
        assertTrue(f.goalReached); assertTrue(f.stopped)
        assertNull("poi torna all'utente", f.passo(zoom = 8950.0))
    }

    @Test fun primoPianoChiedeDiCentrareUnaVoltaSola() {
        val f = Framing(0)
        assertTrue(f.mode(1)); assertFalse(f.mode(1)); assertFalse(f.mode(2))
    }

    @Test fun nonStringeSeNonECentrato() {
        val f = Framing(1)
        assertEquals(0, f.passo(mira = true)); assertEquals(1, f.passo())
    }

    @Test fun stringeFinoAMetaLarghezza() {
        val f = Framing(1)
        assertEquals(1, f.passo(hfov = 24.0, deg = 10.0)); assertEquals(0, f.passo(hfov = 20.5, deg = 10.0))
        assertTrue(f.stopped)
    }

    @Test fun maiSottoDieciGradi() {
        val f = Framing(1)
        assertEquals(1, f.passo(hfov = 12.0, deg = 1.0)); assertEquals(0, f.passo(hfov = 10.4, deg = 1.0))
    }

    @Test fun lasciaCampoAChiCorre() {
        val f = Framing(1); f.motion(6.0, 0.03f)
        assertEquals(1, f.passo(hfov = 35.0, deg = 2.0)); assertEquals(0, f.passo(hfov = 30.0, deg = 2.0))
    }

    @Test fun ilCampoPerChiCorreHaUnTetto() {
        val f = Framing(1); f.motion(30.0, 0.03f)
        assertEquals(1, f.passo(hfov = 45.0, deg = 2.0)); assertEquals(0, f.passo(hfov = 40.5, deg = 2.0))
    }

    @Test fun laPuntaDiVelocitaSiDimenticaConCalma() {
        val f = Framing(1); f.motion(10.0, 0.03f); f.passo(hfov = 40.0, deg = 2.0)
        repeat(30) { f.motion(0.0, 1 / 30f) }
        assertEquals("dopo 1 s", 0, f.passo(hfov = 40.0, deg = 2.0))
        repeat(150) { f.motion(0.0, 1 / 30f) }
        assertEquals("dopo 6 s", 1, f.passo(hfov = 40.0, deg = 2.0))
    }

    @Test fun nonParteSenzaAggancioSicuro() {
        val f = Framing(1)
        assertEquals(0, f.passo(score = 0.45f)); assertEquals(1, f.passo(score = 0.55f))
    }

    @Test fun unCaloDiScoreNonFermaLoZoom() {
        val f = stringendo()
        assertEquals(1, f.passo(score = 0.42f)); assertEquals(0, f.passo(score = 0.38f))
    }

    @Test fun inquadratoNonRitoccaPerPoco() {
        val f = inquadrato()
        assertEquals(0, f.passo(hfov = 27.0, deg = 10.0)); assertEquals(0, f.passo(hfov = 16.5, deg = 10.0))
    }

    @Test fun inquadratoRitoccaSeSbagliaDiMolto() {
        assertEquals(1, inquadrato().passo(hfov = 29.0, deg = 10.0))
        assertEquals(-1, inquadrato().passo(hfov = 15.5, deg = 10.0))
    }

    @Test fun fuoriCentroSiSospendeERiprende() {
        val f = stringendo()
        assertEquals(0, f.passo(err = 0.35)); assertEquals(1, f.passo(err = 0.02))
    }

    @Test fun persoMentreStringeRiallargaFinoAlLimite() {
        val f = stringendo()
        assertEquals(-1, f.searching(1, 20.0)); assertEquals(-1, f.searching(1, 35.0))
        assertEquals(0, f.searching(1, 41.0)); assertNull(f.searching(1, 41.0))
    }

    @Test fun ritrovatoSmetteDiRiallargare() {
        val f = stringendo(); f.searching(1, 20.0)
        assertEquals(0, f.passo())
    }

    @Test fun persoDaFermoNonToccaLoZoom() { assertNull(inquadrato().searching(1, 20.0)) }

    @Test fun sfondoAllargaFinoAlLimite() {
        assertEquals(-1, Framing(2).passo(side = 40f))
        assertEquals("soggetto troppo piccolo", 0, Framing(2).passo(side = 27f))
        assertEquals("tutto largo", 0, Framing(2).passo(zoom = 0.0))
    }

    @Test fun tornandoLiberoNonFermaLaLeva() {
        val f = stringendo(); f.mode(0)
        assertNull(f.passo())
    }

    @Test fun laLevaDuranteIlPizzicoNonVieneFermata() {
        val f = Framing(0); f.passo(zoom = 4000.0, goal = 9000)
        assertNull(f.passo(zoom = 5000.0, goal = -1))
    }

    @Test fun laLevaDuranteLaRicercaNonVieneFermata() {
        val f = stringendo(); f.searching(1, 20.0)
        assertNull(f.searching(0, 25.0))
    }

    // --- anello chiuso: zoom simulato, immagine in ritardo, larghezza filtrata come in Tracker ---

    private inner class Anello(val f: Framing) {
        var secs = 0.0; var inversioni = 0; var ultimo = 0.0; var verso = 0; var goal = -1
        private var ultimoMoto = 0; private var media = Double.NaN
        val hfov get() = CamPose.now().hfov
        fun gira(s: Double, v: (Double) -> Double = { 0.0 }, deg: (Double) -> Double) = apply {
            val dt = 1 / 30.0; val fine = secs + s
            while (secs < fine) {
                secs += dt; t += (dt * 1e9).toLong()
                val visto = deg(secs - Recenter.DELAY); val campo = CamPose.ago(Recenter.DELAY).hfov
                media = if (media.isNaN()) visto else media + dt / Framing.DEG_TAU * (visto - media)
                f.motion(v(secs), dt.toFloat())
                val p = CamPose.now()
                val z = f.step(false, 0.8f, 0.0, p.hfov, p.zoom, media, (visto / p.hfov * 1280).toFloat(), goal)
                if (f.goalReached) goal = -1
                if (z == null || z == verso) continue
                CamPose.onZoomRel(z); verso = z; ultimo = secs
                if (z != 0) { if (z == -ultimoMoto) inversioni++; ultimoMoto = z }
            }
        }
    }

    private fun primoPiano() = Anello(Framing(0).apply { passo(); mode(1) })

    @Test fun daLiberoAPrimoPianoConvergeESiFerma() {
        for (deg in listOf(6.0, 10.0, 18.0)) {
            CamPose.reset(0.0, 0.0, 0.0)
            val a = primoPiano().gira(15.0) { deg }
            assertEquals("soggetto $deg", 0.5, deg / a.hfov, 0.05)
            assertEquals(0, a.inversioni); assertEquals(0, a.verso); assertTrue("fermo a ${a.ultimo}", a.ultimo < 7)
        }
    }

    @Test fun partendoTroppoStrettoAllargaESiFerma() {
        CamPose.reset(0.0, 0.0, 14000.0)
        val a = primoPiano().gira(15.0) { 12.0 }
        assertEquals(0.5, 12.0 / a.hfov, 0.05); assertEquals(0, a.inversioni); assertEquals(0, a.verso)
    }

    private fun giraSuSeStesso(periodo: Double) {
        for (fase in 0 until 8) {
            CamPose.reset(0.0, 0.0, 0.0)
            val a = primoPiano().gira(60.0) { 10 * (0.7 + 0.3 * Math.cos(2 * Math.PI * (it / periodo + fase / 8.0))) }
            assertTrue("periodo $periodo fase $fase: ${a.inversioni} inversioni, ultima a ${a.ultimo}", a.inversioni <= 1 && a.ultimo < 15)
        }
    }

    @Test fun seGiraInFrettaSuSeStessoNonPompa() = giraSuSeStesso(2.0)
    @Test fun seGiraPianoSuSeStessoNonPompa() = giraSuSeStesso(4.0)

    @Test fun seAcceleraAllargaUnaVoltaSola() {
        val a = primoPiano().gira(25.0, v = { if (it < 10) 1.0 else 8.0 }) { 4.0 }
        assertEquals(40.0, a.hfov, 2.5); assertEquals(1, a.inversioni); assertEquals(0, a.verso)
        assertTrue("fermo a ${a.ultimo}", a.ultimo < 14)
    }

    @Test fun dopoUnoScattoTornaStretto() {
        val a = primoPiano().gira(40.0, v = { if (it in 10.0..11.0) 8.0 else 0.0 }) { 4.0 }
        assertTrue("campo ${a.hfov}", a.hfov in 9.5..10.0 * Framing.ZOOM_IN_AT); assertEquals(2, a.inversioni); assertEquals(0, a.verso)
    }

    @Test fun persoALungoInPrimoPianoAllargaAncheDaFermo() {
        val f = inquadrato()
        assertNull(f.searching(1, 20.0, 0.3)); assertEquals(-1, f.searching(1, 20.0, 2.5))
        assertEquals(0, f.searching(1, 41.0, 4.0))
        assertNull("in libero lo zoom e' dell'utente", Framing(0).searching(0, 20.0, 5.0))
    }

    @Test fun sfondoArrivaATuttoLargo() {
        CamPose.reset(0.0, 0.0, 12000.0)
        val a = Anello(Framing(2)).gira(8.0) { 5.0 }
        assertEquals(0.0, CamPose.now().zoom, 0.0); assertEquals(0, a.verso)
    }

    @Test fun sfondoNonRendeIlSoggettoTroppoPiccolo() {
        for (deg in listOf(0.4, 0.7, 1.0)) {
            CamPose.reset(0.0, 0.0, 14000.0)
            val a = Anello(Framing(2)).gira(8.0) { deg }
            assertTrue("soggetto $deg: ${deg / a.hfov * 1280} px", deg / a.hfov * 1280 >= 27.5)
        }
    }

    @Test fun ilPizzicoSiFermaSullObiettivo() {
        val a = Anello(Framing(0)); a.goal = 9000
        a.gira(8.0) { 5.0 }
        assertEquals(9000.0, CamPose.now().zoom, 300.0); assertEquals(0, a.inversioni); assertEquals(0, a.verso)
    }
}
