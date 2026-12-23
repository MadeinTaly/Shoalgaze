package com.h96.hwstream

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class PtzControllerTest {
    private val ptz = PtzController
    private var cam = FakeCam()

    @Before fun setUp() { CamPose.clock = System::nanoTime; CamPose.reset(0.0, 0.0, 0.0); riposo(); cam = FakeCam(); ptz.cam = cam; parti() }

    @After fun tearDown() {
        cam.opened = true
        ptz.onState = null
        ptz.move(0.0, 0.0, 0.0)
        riposo()
        val a = ptz.presetsJson()
        for (i in 0 until a.length()) ptz.presetDel(a.getJSONObject(i).getInt("id"))
    }

    // --- attrezzi ---

    private fun gradi(g: Double) = Math.round(g * 3600).toInt()
    private fun now() = System.currentTimeMillis()

    private fun entro(ms: Long, cosa: String = "condizione", c: () -> Boolean) {
        val fine = now() + ms
        while (!c()) { if (now() > fine) fail("$cosa non raggiunta: pos=${cam.pos().toList()} cmd=${cam.cmds()}"); Thread.sleep(5) }
    }

    /** Nessun thread del controller al lavoro (il sender in attesa di un target e' a riposo). */
    private fun fermo() = Thread.getAllStackTraces().none { (_, s) ->
        s.any { it.className.startsWith("com.h96.hwstream.PtzController") && !it.className.contains("Test") } &&
            s.none { it.className == "java.lang.Object" && it.methodName.startsWith("wait") }
    }

    private fun riposo() = entro(8000, "riposo") { fermo() && cam.still() }

    private fun parti(p: Double = 0.0, t: Double = 0.0, z: Int = 0) {
        ptz.setAbsolute(gradi(p), gradi(t), z)
        cam.place(p, t, z.toDouble())
    }

    private fun stick(ms: Long, x: Double, y: Double, z: Double? = 0.0, fast: Boolean = false) {
        val fine = now() + ms
        while (now() < fine) { ptz.move(x, y, z, fast); Thread.sleep(50) }
    }

    private fun rilascia() = ptz.move(0.0, 0.0, 0.0)

    private fun arriva(p: Double, t: Double, z: Int) {
        riposo()
        val r = cam.pos()
        assertEquals("pan ${cam.cmds()}", p, r[0], 0.3)
        assertEquals("tilt ${cam.cmds()}", t, r[1], 0.3)
        assertEquals("zoom ${cam.cmds()}", z.toDouble(), r[2], 60.0)
    }

    // --- comandi assoluti ---

    @Test fun setTargetPortaDoveChiesto() {
        ptz.setTarget(gradi(20.0), gradi(-10.0), 2000)
        entro(500, "partenza") { !cam.still() }
        arriva(20.0, -10.0, 2000)
    }

    @Test fun setTargetDuranteLoStickArriva() {
        stick(300, 1.0, 0.0)
        ptz.setTarget(gradi(-10.0), gradi(8.0), 1000)
        arriva(-10.0, 8.0, 1000)
    }

    @Test fun setTargetSubitoDopoIlRilascioArriva() {
        stick(300, 1.0, 0.0); rilascia(); Thread.sleep(60)
        ptz.setTarget(0, 0, 0)
        arriva(0.0, 0.0, 0)
    }

    @Test fun setTargetDuranteLaLevaZoomRiportaLoZoom() {
        stick(400, 0.0, 0.0, 1.0)
        ptz.setTarget(0, 0, 0)
        arriva(0.0, 0.0, 0)
    }

    @Test fun dueSetTargetRavvicinatiVinceLUltimo() {
        stick(300, 1.0, 0.0)
        ptz.setTarget(gradi(-10.0), 0, 0); Thread.sleep(100)
        ptz.setTarget(gradi(15.0), gradi(5.0), 0)
        arriva(15.0, 5.0, 0)
    }

    @Test fun homeDopoUnSetTargetVince() {
        stick(300, 1.0, 0.0); rilascia(); Thread.sleep(60)
        ptz.setTarget(gradi(20.0), 0, 0); Thread.sleep(60)
        ptz.home()
        arriva(0.0, 0.0, 0)
    }

    @Test fun setAbsoluteDuranteLoStickArriva() {
        stick(300, 0.0, 1.0)
        assertTrue(ptz.setAbsolute(gradi(12.0), 0, 1500))
        arriva(12.0, 0.0, 1500)
    }

    @Test fun setAbsoluteSubitoDopoIlRilascioArriva() {
        stick(300, 1.0, 0.0); rilascia(); Thread.sleep(60)
        ptz.setAbsolute(0, 0, 0)
        arriva(0.0, 0.0, 0)
    }

    @Test fun setAbsoluteDopoLaLevaZoomRiportaLoZoom() {
        stick(400, 0.0, 0.0, 1.0); rilascia(); Thread.sleep(500)
        ptz.setAbsolute(0, 0, 0)
        arriva(0.0, 0.0, 0)
    }

    @Test fun statoGiustoDopoSetAbsoluteAppenaRilasciato() {
        stick(300, 1.0, 0.0); rilascia(); Thread.sleep(200)
        ptz.setAbsolute(gradi(-15.0), 0, 0)
        arriva(-15.0, 0.0, 0)
        assertEquals(gradi(-15.0), ptz.stateJson().getInt("pan"))
    }

    @Test fun homeDuranteLaMarciaVeloceArriva() {
        stick(400, 1.0, 0.0, fast = true)
        ptz.home()
        arriva(0.0, 0.0, 0)
    }

    @Test fun stepSpostaDiCinqueGradi() {
        ptz.step("pan_right"); ptz.step("tilt_up")
        arriva(5.0, 5.0, 0)
    }

    @Test fun stepDuranteLoStickParteDallaPosizioneVera() {
        stick(500, 1.0, 0.0)
        val p = cam.pos()[0]
        ptz.step("pan_right")
        riposo()
        assertEquals(p + 5, cam.pos()[0], 1.5)
    }

    @Test fun stepStopFermaLoStick() {
        ptz.move(1.0, 0.0, 0.0); entro(200) { !cam.still() }
        ptz.step("stop")
        entro(200, "stop") { cam.still() }
    }

    // --- stick ---

    @Test fun stickDrittoPienoMandaUnSoloComando() {
        stick(600, 1.0, 0.0)
        assertEquals(cam.cmds().toString(), listOf(1 to 0), cam.cmds().map { it.a to it.b })
        assertTrue(cam.pos()[0] > 10)
    }

    @Test fun rilascioFermaEntroCentoMillisecondi() {
        stick(200, 0.0, -1.0)
        val t = now(); rilascia()
        entro(500, "stop") { cam.still() }
        assertTrue("${cam.cmds().last().t - t} ms", cam.cmds().last().t - t <= 100)
    }

    @Test fun senzaRipetizioniSiFermaInUnSecondo() {
        val t = now(); ptz.move(1.0, 0.0, 0.0)
        entro(2000, "stop") { cam.cmds("rel").any { it.a == 0 } }
        assertEquals(1000.0, (cam.cmds("rel").last().t - t).toDouble(), 150.0)
    }

    @Test fun inMarciaVeloceSenzaRipetizioniSiFermaInMezzoSecondo() {
        val t = now(); ptz.move(1.0, 0.0, 0.0, true)
        entro(300, "partenza") { !cam.still() }
        entro(2000, "stop") { cam.still() }
        assertEquals(500.0, (cam.cmds("rel").last().t - t).toDouble(), 150.0)
    }

    @Test fun loZoomSiFermaDaSoloMentreLoStickContinua() {
        val t = now(); ptz.zoom(1.0)
        stick(1300, 1.0, 0.0, null)
        assertEquals(1000.0, (cam.cmds("zrel").last { it.a == 0 }.t - t).toDouble(), 150.0)
        assertEquals(1, cam.cmds("rel").size)
    }

    @Test fun loStickSiFermaDaSoloMentreLoZoomContinua() {
        val t = now(); ptz.move(1.0, 0.0, null)
        while (now() < t + 1300) { ptz.zoom(0.9999999); Thread.sleep(50) }
        assertEquals(1000.0, (cam.cmds("rel").last().t - t).toDouble(), 150.0)
        assertTrue(cam.pos()[2] > 3500)
    }

    @Test fun diagonaleParzialeMuoveEntrambiGliAssiUnoAllaVolta() {
        stick(1000, 0.4, 0.4)
        assertTrue(cam.cmds("rel").none { it.a != 0 && it.b != 0 })
        val p = cam.pos()
        assertTrue(p.toList().toString(), p[0] > 3 && p[1] > 3)
        assertEquals(p[0], p[1], 2.0)
    }

    @Test fun mezzaDeflessioneVaCircaAMetaVelocita() {
        stick(1000, -0.5, 0.0)
        assertEquals(-12.3, cam.pos()[0], 3.0)
    }

    @Test fun nanNonBloccaLoStick() {
        stick(150, Double.NaN, 0.0)
        assertEquals(0.0, cam.pos()[0], 0.01)
        stick(400, 1.0, 0.0)
        assertTrue(cam.cmds().toString(), cam.pos()[0] > 4)
    }

    // --- marcia veloce ---

    @Test fun marciaVeloceVaVersoIlLimiteESiFermaAlRilascio() {
        stick(500, -1.0, 0.0, fast = true)
        assertEquals(listOf(PtzController.PAN_MIN to 0), cam.cmds("abs").map { it.a to it.b })
        rilascia()
        entro(100, "stop") { cam.still() }
        assertTrue("${cam.pos()[0]}", cam.pos()[0] in -23.0..-14.0)
    }

    @Test fun marciaVeloceDiagonaleMuoveIDueAssi() {
        stick(400, 0.7, 0.7, fast = true)
        assertEquals(listOf(PtzController.PAN_MAX to PtzController.TILT_MAX), cam.cmds("abs").map { it.a to it.b })
    }

    @Test fun marciaVeloceATeleVaAPassiDiUnQuartoDiQuadro() {
        parti(z = 14336)
        stick(1400, 1.0, 0.0, fast = true)
        val c = cam.cmds("abs")
        assertTrue(c.toString(), c.size in 4..5)
        val quarto = CamPose.hfov(14336.0) / 4 * 3600
        for ((a, b) in c.zipWithNext()) {
            assertEquals(quarto, (b.a - a.a).toDouble(), 40.0)
            assertEquals(300.0, (b.t - a.t).toDouble(), 80.0)
        }
    }

    @Test fun daNormaleAVeloceSenzaStaccareMuoveDavvero() {
        stick(300, 1.0, 0.0)
        val p = cam.pos()[0]
        stick(900, 1.0, 0.0, fast = true)
        assertTrue(cam.cmds().toString(), cam.pos()[0] - p > 14)
        assertEquals(0, cam.cmds("ignorato").size)
    }

    @Test fun zoomCheStringeInMarciaVeloceNonLanciaAlFinecorsaNeBlocca() {
        parti(z = 11000)
        stick(1200, 1.0, 0.0, 1.0, true)
        val p = cam.pos()[0]
        stick(1000, 1.0, 0.0, 0.0, true)
        val corsa = cam.pos()[0] - p
        assertTrue("$corsa ${cam.cmds()}", corsa in 2.0..12.0)
    }

    @Test fun zoomCheAllargaInMarciaVeloceNonBlocca() {
        parti(z = 13500)
        stick(1200, 1.0, 0.0, -1.0, true)
        val p = cam.pos()[0]
        stick(500, 1.0, 0.0, 0.0, true)
        assertTrue(cam.cmds().toString(), cam.pos()[0] - p > 14)
        assertEquals(0, cam.cmds("ignorato").size)
    }

    // --- aim e nudge ---

    @Test fun aimSpostaDallaPosizioneVera() {
        parti(10.0, 5.0, 4096)
        val ms = ptz.aim(-7.4, 3.7)
        assertEquals(200.0, ms.toDouble(), 5.0)
        arriva(2.6, 8.7, 4096)
    }

    @Test fun aimRifiutaDuranteLoStick() {
        ptz.move(1.0, 0.0, 0.0); entro(200) { !cam.still() }
        assertEquals(-1L, ptz.aim(5.0, 0.0))
        assertEquals(0, cam.cmds("abs").size)
    }

    @Test fun aimRifiutaSubitoDopoLoStopEPoiAccetta() {
        stick(200, 1.0, 0.0); rilascia()
        entro(200, "stop") { cam.still() }
        assertEquals(-1L, ptz.aim(5.0, 0.0))
        Thread.sleep(400)
        val p = cam.pos()[0]
        assertTrue(ptz.aim(5.0, 0.0) > 0)
        arriva(p + 5, 0.0, 0)
    }

    @Test fun aimNonVolutoNonMuove() {
        assertEquals(-1L, ptz.aim(5.0, 0.0) { false })
        assertEquals(0, cam.cmds().size)
    }

    @Test fun aimLasciaProseguireLoZoom() {
        ptz.zoom(1.0); entro(200) { !cam.still() }
        assertTrue(ptz.aim(5.0, 0.0) > 0)
        val z = cam.pos()[2]
        Thread.sleep(500)   // lo zoom parte in ritardo
        assertTrue(cam.pos()[2] - z > 700)
        assertEquals(1, cam.cmds("zrel").last().a)
    }

    @Test fun nudgeSpostaDiFrazioniDiQuadro() {
        ptz.nudge(0.25, 0.5)
        entro(500, "partenza") { !cam.still() }
        arriva(20.0, 22.5, 0)
    }

    @Test fun nudgeDuranteLoStickSpostaDallaPosizioneRaggiunta() {
        stick(300, 1.0, 0.0)
        ptz.nudge(-0.25, 0.0)
        entro(1000, "ABS") { cam.cmds("abs").isNotEmpty() }
        val p = cam.cmds("abs").first().a / 3600.0
        riposo()
        assertEquals(p, cam.pos()[0], 0.3)
        assertTrue("$p", p in -14.0..-8.0)
    }

    @Test fun ilPizzicoIngrandisceTenendoFermoIlPuntoTraLeDita() {
        parti(10.0, 0.0, 0); val h0 = CamPose.hfov(0.0)
        ptz.nudge(0.25 * (1 - 1 / 2.0), 0.0, 2.0)   // dita a un quarto di quadro dal centro, ingrandimento 2
        entro(500, "partenza") { !cam.still() }; riposo()
        val h1 = CamPose.hfov(cam.pos()[2])
        assertEquals(h0 / 2, h1, 0.5); assertEquals(10 + 0.25 * h0, cam.pos()[0] + 0.25 * h1, 0.3)
    }

    @Test fun ilPizzicoDuranteLaLevaZoomArrivaLoStesso() {
        ptz.zoom(1.0); entro(200) { !cam.still() }
        Thread.sleep(400); ptz.nudge(0.0, 0.0, 0.01); entro(500, "zoom") { cam.cmds("zabs").isNotEmpty() }
        arriva(0.0, 0.0, 0)
    }

    @Test fun conLaTestaInclinataIlPanCompensa() {
        parti(0.0, 60.0, 8192); ptz.nudge(0.25, 0.0)
        entro(500, "partenza") { !cam.still() }
        arriva(0.25 * CamPose.hfov(8192.0) / 0.5, 60.0, 8192)
    }

    @Test fun unoStopPersoSiRipete() {
        for (fast in listOf(false, true)) {
            parti(); stick(300, 1.0, 0.0, 0.0, fast); cam.guasti = 3; rilascia()
            entro(500, "stop, veloce=$fast") { cam.guasti == 0 && cam.still() }; riposo()
        }
        parti(); stick(300, 0.0, 0.0, 1.0); cam.guasti = 3; rilascia()
        entro(500, "stop dello zoom") { cam.still() }
    }

    @Test fun laPosizioneSalvataSubitoDopoLoStickEQuellaVera() {
        stick(500, 1.0, 0.0); rilascia(); entro(300, "stop") { cam.still() }
        val p = ptz.presetAdd("X").getJSONObject(0).getInt("pan") / 3600.0
        assertTrue(cam.pos()[0] > 5); assertEquals(cam.pos()[0], p, 1.0)
    }

    @Test fun nudgeNanNonMuove() {
        ptz.nudge(Double.NaN, 0.1); ptz.nudge(0.1, Double.NaN)
        Thread.sleep(150)
        assertEquals(0, cam.cmds().size)
    }

    // --- limiti, camera chiusa ---

    @Test fun setAbsoluteRispettaILimiti() {
        ptz.setAbsolute(9_000_000, -9_000_000, 99_999)
        assertEquals(listOf(612000 to -108000), cam.cmds("abs").map { it.a to it.b })
        assertEquals(16384, cam.cmds("zabs").single().a)
        cam.place(170.0, -30.0, 16384.0)
    }

    @Test fun setTargetRispettaILimiti() {
        ptz.setTarget(-9_000_000, 9_000_000, -5)
        entro(500, "ABS") { cam.cmds("abs").isNotEmpty() }
        assertEquals(listOf(-612000 to 324000), cam.cmds("abs").map { it.a to it.b })
        assertEquals(0, ptz.zoom)
        cam.place(-170.0, 90.0, 0.0)
    }

    @Test fun aimEPassiVelociRispettanoILimiti() {
        parti(169.0, 89.0, 14336)
        stick(900, 0.7, 0.7, fast = true); rilascia(); Thread.sleep(450)
        ptz.aim(50.0, 50.0)
        val c = cam.cmds("abs")
        assertTrue(c.size >= 3)
        assertTrue(c.toString(), c.all { it.a <= 612000 && it.b <= 324000 })
    }

    @Test fun aCameraChiusaNessunComando() {
        cam.opened = false
        ptz.setTarget(1, 1, 1); ptz.move(1.0, 1.0, 1.0, true); ptz.zoom(1.0)
        assertFalse(ptz.setAbsolute(1, 1, 1)); assertFalse(ptz.home()); assertFalse(ptz.step("pan_left")); assertFalse(ptz.restore())
        assertEquals(-1L, ptz.aim(1.0, 1.0))
        Thread.sleep(150)
        assertEquals(0, cam.cmds().size)
    }

    @Test fun cameraChiusaDuranteIlMotoNonDaEccezioni() {
        val errori = CopyOnWriteArrayList<Throwable>()
        val prima = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> errori.add(e) }
        try {
            ptz.move(1.0, 0.0, 1.0); entro(200) { !cam.still() }
            cam.opened = false
            entro(4000, "fine del driver") { Thread.getAllStackTraces().keys.none { it.name == "ptz-drive" } }
            Thread.sleep(200)
        } finally { Thread.setDefaultUncaughtExceptionHandler(prima) }
        assertEquals(emptyList<Throwable>(), errori.toList())
        cam.place(0.0, 0.0, 0.0)
    }

    // --- stato e preset ---

    private fun statoDopo(fast: Boolean) {
        val visti = CopyOnWriteArrayList<JSONObject>()
        ptz.onState = { visti.add(it) }
        stick(400, 1.0, 0.0, fast = fast); rilascia()
        entro(2500, "onState") { visti.isNotEmpty() }
        val vero = cam.pos()[0]
        assertTrue(vero > 5)
        assertEquals(vero, visti.last().getInt("pan") / 3600.0, 1.0)
        assertEquals(vero, ptz.stateJson().getInt("pan") / 3600.0, 1.0)
    }

    @Test fun dopoLoStopLoStatoSiRiallineaEVieneNotificato() = statoDopo(false)
    @Test fun dopoLaMarciaVeloceLoStatoSiRiallineaEVieneNotificato() = statoDopo(true)

    @Test fun presetAggiungiRinominaElimina() {
        val id = ptz.presetAdd("  Vasca ").getJSONObject(0).getInt("id")
        assertEquals("Vasca", ptz.presetsJson().getJSONObject(0).getString("name"))
        assertEquals("Laghetto", ptz.presetRename(id, "Laghetto").getJSONObject(0).getString("name"))
        assertEquals("Laghetto", ptz.presetRename(id, " ").getJSONObject(0).getString("name"))
        assertEquals(0, ptz.presetDel(id).length())
    }

    @Test fun presetGoDuranteLoStickTornaAllInquadratura() {
        parti(10.0, 5.0, 2000)
        val id = ptz.presetAdd(null).getJSONObject(0).getInt("id")
        stick(300, 1.0, 0.0)
        assertTrue(ptz.presetGo(id))
        arriva(10.0, 5.0, 2000)
        assertFalse(ptz.presetGo(-1))
    }
}
