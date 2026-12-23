package com.h96.hwstream

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.Collections

/** Un tap = un solo inseguimento: quello nuovo chiude il precedente e parte sul punto toccato. */
class TrackerTest {
    private val partiti = Collections.synchronizedList(mutableListOf<Double>())
    private val finiti = Collections.synchronizedList(mutableListOf<Double>())
    private val msg = Collections.synchronizedList(mutableListOf<JSONObject>())
    @Volatile private var insieme = 0
    @Volatile private var picco = 0

    @Before fun setUp() {
        CamPose.clock = System::nanoTime; CamPose.reset(0.0, 0.0, 0.0)
        PtzController.cam = FakeCam()
        Tracker.ready = true
        Tracker.onUpdate = { msg.add(it) }
        // finto ciclo: gira finche' resta l'inseguimento in corso, come follow()
        Tracker.body = { my, x, _, _ ->
            synchronized(this) { insieme++; picco = maxOf(picco, insieme); partiti.add(x) }
            while (Tracker.current(my)) Thread.sleep(2)
            synchronized(this) { insieme--; finiti.add(x) }
            true
        }
    }

    @After fun tearDown() { Tracker.stop(); Tracker.onUpdate = null; Tracker.ready = false; PtzController.cam = UvcNative }

    private fun finche(cosa: String, ok: () -> Boolean) {
        val fine = System.currentTimeMillis() + 2000
        while (!ok()) { assertTrue("attesa scaduta: $cosa", System.currentTimeMillis() < fine); Thread.sleep(2) }
    }

    @Test fun unTapNuovoChiudeIlPrecedenteEParteSulNuovo() {
        Tracker.start(0.1, 0.5, -1); finche("primo avvio") { 0.1 in partiti }
        Tracker.start(0.7, 0.5, -1); finche("secondo avvio") { 0.7 in partiti }
        assertEquals(listOf(0.1), finiti.toList())
        assertEquals(listOf(0.1, 0.7), partiti.toList())
        assertEquals(1, picco); assertTrue(Tracker.active)
        assertTrue("il cambio non e' una perdita", msg.none { it.has("lost") || it.has("stopped") })
    }

    @Test fun tapRafficheVinceLUltimo() {
        Tracker.start(0.1, 0.5, -1); finche("primo avvio") { 0.1 in partiti }
        for (x in listOf(0.2, 0.3, 0.4, 0.5)) Tracker.start(x, 0.5, -1)
        finche("ultimo avvio") { 0.5 in partiti }
        Thread.sleep(50)
        // sotto carico un intermedio puo' fare in tempo a partire: conta che sia gia' chiuso
        assertEquals("vince l'ultimo", 0.5, partiti.last(), 0.0); assertEquals(partiti.dropLast(1), finiti.toList())
        assertEquals(1, picco); assertEquals(1, insieme)
    }

    @Test fun lStopChiudeLUltimoESegnalaFermo() {
        Tracker.start(0.3, 0.5, -1); finche("avvio") { 0.3 in partiti }
        Tracker.stop(); finche("chiusura") { 0.3 in finiti }
        assertFalse(Tracker.active); assertEquals(0, insieme)
        assertTrue(msg.single().optBoolean("stopped"))
    }
}
