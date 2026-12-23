package com.h96.hwstream

import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class CamPoseTest {
    private var t = 10_000_000_000L
    private fun wait(s: Double) { t += (s * 1e9).toLong() }
    private fun abs(pan: Double, tilt: Double) = CamPose.onAbs((pan * 3600).toInt(), (tilt * 3600).toInt())
    private fun read(pan: Double, tilt: Double, zoom: Int) = CamPose.onRead((pan * 3600).toInt(), (tilt * 3600).toInt(), zoom)

    @Before fun setUp() { CamPose.clock = { t }; CamPose.reset(0.0, 0.0, 8192.0) }
    @After fun tearDown() { CamPose.clock = System::nanoTime }

    // --- REL ---

    @Test fun relRallentaConLoZoomComeMisurato() {
        val misure = listOf(0.0 to 24.7, 2048.0 to 22.5, 4096.0 to 20.3, 8192.0 to 13.2, 10240.0 to 10.0,
            12288.0 to 6.5, 13312.0 to 4.85, 14336.0 to 3.2, 15360.0 to 2.1, 16384.0 to 1.0)
        for ((z, v) in misure) {
            CamPose.reset(0.0, 0.0, z); CamPose.onRel(-1, 0); wait(1.0)
            assertEquals("zoom $z", -v, CamPose.now().pan, 0.01)
        }
    }

    /** Misure sul box: da dove, verso, secondi, dove e' arrivato davvero. */
    @Test fun loZoomRelArrivaDoveArrivaDavvero() {
        for (m in listOf(listOf(3.0, 1.0, 0.70, 2179.0), listOf(3.0, 1.0, 1.40, 4931.0), listOf(5891.0, 1.0, 0.70, 7683.0), listOf(5891.0, 1.0, 1.40, 10627.0),
            listOf(10883.0, 1.0, 0.70, 13827.0), listOf(15555.0, -1.0, 0.70, 12483.0), listOf(15555.0, -1.0, 1.40, 9059.0), listOf(9091.0, -1.0, 1.40, 3907.0))) {
            CamPose.reset(0.0, 0.0, m[0]); CamPose.onZoomRel(m[1].toInt()); wait(m[2]); CamPose.onZoomRel(0)
            assertEquals("da ${m[0]} per ${m[2]} s", m[3], CamPose.now().zoom, 550.0)
        }
    }

    @Test fun relInversoRiparteDallaPosizioneRaggiunta() {
        CamPose.onRel(1, 0); wait(1.0); CamPose.onRel(-1, 0); wait(0.5)
        assertEquals(6.6, CamPose.now().pan, 0.01)
    }

    @Test fun relSuUnAssoSostituisceQuelloSullAltro() {
        CamPose.onRel(1, 0); wait(0.5); CamPose.onRel(0, 1); wait(0.5)
        assertEquals(6.6, CamPose.now().pan, 0.01); assertEquals(6.6, CamPose.now().tilt, 0.01)
    }

    @Test fun relDiagonaleFermaAncheUnMotoInCorso() {
        CamPose.onRel(1, 0); wait(0.5); CamPose.onRel(1, 1); wait(1.0)
        assertEquals(6.6, CamPose.now().pan, 0.01); assertEquals(0.0, CamPose.now().tilt, 1e-6)
    }

    @Test fun comandiRavvicinatiNonPerdonoTempo() {
        repeat(100) { CamPose.onRel(1, 0); wait(0.003) }
        assertEquals(13.2 * 0.3, CamPose.now().pan, 0.01)
    }

    @Test fun laFrequenzaDelleLettureNonCambiaIlMoto() {
        CamPose.onRel(1, 0); CamPose.onZoomRel(1)
        for (i in 0 until 200) { wait(if (i % 3 == 0) 0.0007 else 0.0113); CamPose.now() }
        val fitte = CamPose.now().pan; val durata = (t - 10_000_000_000L) / 1e9
        CamPose.reset(0.0, 0.0, 8192.0); CamPose.onRel(1, 0); CamPose.onZoomRel(1); wait(durata)
        assertEquals(fitte, CamPose.now().pan, 0.05)
    }

    @Test fun unaLungaPausaDaFermiNonDiventaMoto() {
        CamPose.now(); wait(600.0); CamPose.onRel(1, 0); wait(0.1)
        assertEquals(1.32, CamPose.now().pan, 0.01)
    }

    // --- finecorsa ---

    @Test fun relSiFermaAiFinecorsa() {
        CamPose.reset(165.0, 85.0, 0.0)
        CamPose.onRel(1, 0); wait(3.0); assertEquals(170.0, CamPose.now().pan, 1e-6)
        CamPose.onRel(0, 1); wait(3.0); assertEquals(90.0, CamPose.now().tilt, 1e-6)
        CamPose.reset(-165.0, -25.0, 0.0)
        CamPose.onRel(-1, 0); wait(3.0); assertEquals(-170.0, CamPose.now().pan, 1e-6)
        CamPose.onRel(0, -1); wait(3.0); assertEquals(-30.0, CamPose.now().tilt, 1e-6)
    }

    @Test fun dalFinecorsaSiRiparteSubito() {
        CamPose.reset(169.0, 0.0, 8192.0)
        CamPose.onRel(1, 0); wait(10.0); CamPose.onRel(-1, 0); wait(0.5)
        assertEquals(163.4, CamPose.now().pan, 0.01)
    }

    @Test fun zoomRelRestaNeiLimiti() {
        CamPose.onZoomRel(1); wait(20.0); assertEquals(16384.0, CamPose.now().zoom, 1e-6)
        CamPose.onZoomRel(-1); wait(20.0); assertEquals(0.0, CamPose.now().zoom, 1e-6)
    }

    @Test fun absOltreIlLimiteSiFermaAlFinecorsa() {
        CamPose.reset(160.0, 80.0, 8192.0); abs(200.0, 120.0); wait(5.0)
        assertEquals(170.0, CamPose.now().pan, 1e-6); assertEquals(90.0, CamPose.now().tilt, 1e-6)
    }

    @Test fun zoomAbsOltreIlLimiteSiFermaAlMassimo() {
        CamPose.onZoomAbs(20000); wait(10.0)
        assertEquals(16384.0, CamPose.now().zoom, 1e-6)
    }

    // --- ABS ---

    @Test fun absHaLaStessaVelocitaAOgniZoomSuiDueAssi() {
        for (z in listOf(0.0, 8192.0, 16384.0)) {
            CamPose.reset(0.0, 0.0, z); abs(-100.0, 80.0); wait(1.0)
            assertEquals("zoom $z", -37.0, CamPose.now().pan, 0.5); assertEquals("zoom $z", 37.0, CamPose.now().tilt, 0.5)
        }
    }

    @Test fun absInterrottoAMetaRestaDovEArrivato() {
        abs(100.0, 0.0); wait(1.0); CamPose.onRel(0, 0); wait(5.0)
        assertEquals(37.0, CamPose.now().pan, 0.5)
    }

    @Test fun nuovoAbsParteDallaPosizioneRaggiunta() {
        abs(100.0, 0.0); wait(1.0); abs(0.0, 0.0); wait(0.5)
        assertEquals(18.5, CamPose.now().pan, 0.5)
        wait(1.0); assertEquals(0.0, CamPose.now().pan, 1e-6)
    }

    @Test fun absSostituisceIlRelERestaSulTarget() {
        CamPose.onRel(1, 0); wait(0.5); abs(-5.0, 0.0); wait(5.0)
        assertEquals(-5.0, CamPose.now().pan, 1e-6)
    }

    // --- zoom e pan/tilt insieme ---

    @Test fun laVelocitaDelRelSegueLoZoom() {
        CamPose.reset(0.0, 0.0, 0.0); CamPose.onRel(1, 0); CamPose.onZoomAbs(16384); wait(10.0)
        val p = CamPose.now().pan; wait(1.0)
        assertEquals(1.0, CamPose.now().pan - p, 0.01)
        assertTrue("media tra le velocita' estreme: $p", p > 20.0 && p < 100.0)
    }

    @Test fun fermareIlPanNonFermaLoZoom() {
        CamPose.onZoomRel(1); CamPose.onRel(1, 0); wait(0.5); CamPose.onRel(0, 0)
        val prima = CamPose.now(); val z = prima.zoom; val p = prima.pan; wait(0.5)
        assertTrue(CamPose.now().zoom > z + 500); assertEquals(p, CamPose.now().pan, 1e-6)
    }

    @Test fun fermareLoZoomNonFermaLAbs() {
        CamPose.onZoomAbs(0); abs(30.0, 10.0); wait(0.2); CamPose.onZoomRel(0)
        val z = CamPose.now().zoom; wait(2.0)
        assertEquals(30.0, CamPose.now().pan, 1e-6); assertEquals(z, CamPose.now().zoom, 1e-6)
    }

    // --- storia ---

    @Test fun laStoriaSiRicostruisceDopoUnaPausaSenzaChiamate() {
        CamPose.onRel(1, 0); wait(5.0)
        assertEquals(13.2 * 4, CamPose.ago(1.0).pan, 0.2); assertEquals(13.2 * 5, CamPose.ago(0.0).pan, 0.01)
    }

    @Test fun laStoriaPrimaDelComandoRestaFerma() {
        CamPose.now(); wait(60.0); abs(37.0, 0.0); wait(0.5)
        assertEquals(0.0, CamPose.ago(0.6).pan, 1e-6); assertEquals(11.1, CamPose.ago(0.2).pan, 0.5)
    }

    @Test fun laStoriaRicordaAncheLoZoom() {
        CamPose.now(); wait(1.0); CamPose.onZoomAbs(0); wait(0.5)
        assertEquals(8192.0, CamPose.ago(0.7).zoom, 1e-6)
    }

    // --- letture del firmware ---

    @Test fun letturaAccettataSoloDopoTreDecimiDaFermi() {
        CamPose.onRel(1, 0); wait(0.5); CamPose.onRel(0, 0)
        wait(0.25); read(20.0, 3.0, 8192); assertEquals(6.6, CamPose.now().pan, 0.01)
        wait(0.1); read(20.0, 3.0, 8192)
        assertEquals(20.0, CamPose.now().pan, 1e-6); assertEquals(3.0, CamPose.now().tilt, 1e-6)
    }

    @Test fun laQuieteDopoUnAbsSiContaDallArrivo() {
        abs(37.0, 0.0); wait(1.2); read(50.0, 0.0, 8192)
        assertEquals(37.0, CamPose.now().pan, 1e-6)
        wait(0.2); read(50.0, 0.0, 8192)
        assertEquals(50.0, CamPose.now().pan, 1e-6)
    }

    @Test fun loZoomLettoValeSoloDopoUnSecondo() {
        CamPose.onZoomRel(1); wait(0.5); CamPose.onZoomRel(0); val z = CamPose.now().zoom
        wait(0.5); read(2.0, 0.0, 9000)
        assertEquals(2.0, CamPose.now().pan, 1e-6); assertEquals(z, CamPose.now().zoom, 1e-6)
        wait(0.6); read(2.0, 0.0, 9000)
        assertEquals(9000.0, CamPose.now().zoom, 1e-6)
    }

    @Test fun laQuieteDelloZoomAbsSiContaDallArrivo() {
        CamPose.onZoomAbs(0); wait(2.5); read(0.0, 0.0, 700)
        assertEquals(0.0, CamPose.now().zoom, 1e-6)
        wait(1.0); read(0.0, 0.0, 700)
        assertEquals(700.0, CamPose.now().zoom, 1e-6)
    }

    @Test fun leCorrezioniSiSommanoELaStoriaNonSalta() {
        CamPose.onRel(1, 0); wait(0.5); CamPose.onRel(0, 0); wait(0.5)
        val moto = CamPose.now().pan - CamPose.ago(0.8).pan
        read(10.0, 1.0, 8192); wait(0.1); read(8.0, -1.0, 8192)
        assertEquals(8.0 - 6.6, CamPose.fixPan, 0.01); assertEquals(-1.0, CamPose.fixTilt, 1e-6)
        assertEquals(moto, CamPose.now().pan - CamPose.ago(0.9).pan, 1e-6)
    }

    @Test fun unoStopRipetutoDaFermiNonRitardaLaLettura() {
        CamPose.onRel(1, 0); wait(0.5); CamPose.onRel(0, 0)
        wait(0.2); CamPose.onRel(0, 0); wait(0.2); read(20.0, 0.0, 8192)
        assertEquals(20.0, CamPose.now().pan, 1e-6)
    }
}
