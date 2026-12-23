package com.h96.hwstream

import org.junit.Assert.*
import org.junit.Test

class RosterTest {
    private fun p(cls: Int, x: Float, s: Float = 0.6f) = Seen(cls, s, x, 100f, 40f, 20f)

    @Test fun loStessoPesceInDueRitagliContaUnaVolta() {
        val d = Roster.dedupe(listOf(p(0, 600f, 0.5f), p(0, 610f, 0.7f), p(0, 900f)))
        assertEquals(2, d.size); assertEquals(0.7f, d.first { it.x < 700 }.s)
    }

    private fun g(x: Float, y: Float, w: Float = 100f, h: Float = 80f, s: Float = 0.8f) = Seen(5, s, x, y, w, h)

    @Test fun ilRiflessoSottoLAcquaNonConta() {
        val vero = g(600f, 200f); val riflesso = g(605f, 110f); val altro = g(900f, 200f); val uguale = { _: Seen -> doubleArrayOf(1.0) }
        assertEquals(listOf(vero, altro), Roster.noMirror(listOf(vero, riflesso, altro), uguale))
        val diversi = { f: Seen -> if (f === riflesso) doubleArrayOf(1.0, 0.0) else doubleArrayOf(0.0, 1.0) }
        assertEquals("un altro pesce sopra", 3, Roster.noMirror(listOf(vero, riflesso, altro), diversi).size)
    }

    @Test fun unPezzoNonEUnAltroPesceUnVicinoSi() {
        val grande = g(600f, 300f, 200f, 160f); val coda = g(660f, 320f, 60f, 30f, 0.9f); val vicino = g(600f, 400f, 60f, 30f, 0.7f)
        assertEquals(setOf(grande, vicino), Roster.dedupe(listOf(grande, coda, vicino)).toSet())
        val a = g(300f, 300f, 80f, 40f); val b = g(335f, 320f, 80f, 40f, 0.7f); assertEquals("si incrociano", 2, Roster.dedupe(listOf(a, b)).size)
    }

    @Test fun ilConfineTraVascheSegueLaLoroLarghezza() {   // quelle vere: 31 gradi a 11, 44 a 42
        val v = listOf(Census.Spot(6, 11.3, 0.4, 31.0), Census.Spot(8, 41.9, 1.2, 44.0))
        assertEquals(6, Census.nearest(v, pt(22.0))?.id); assertEquals(8, Census.nearest(v, pt(25.0))?.id)
    }

    private val vasche = listOf(Census.Spot(1, 0.0, 0.0, 40.0), Census.Spot(2, 60.0, 0.0, 40.0))

    @Test fun ilNuovoAcquarioPrendeIlPrimoNumeroLibero() {
        assertEquals("Acquario 1", Census.nextName(listOf("Salotto")))
        assertEquals("Acquario 2", Census.nextName(listOf("Acquario 1", "Acquario 3", "P2")))
    }

    private fun pt(p: Double, t: Double = 0.0) = Census.Pt(p, t)

    @Test fun ilGiroCopreTuttaLaStanza() {
        for (p in -170..170 step 5) assertTrue("pan $p", Census.SWEEP.any { Math.abs(it.pan - p) <= 40 })
        for (t in -30..50 step 5) assertTrue("tilt $t", Census.SWEEP.any { Math.abs(it.tilt - t) <= 22.5 })
    }

    @Test fun loZoomRiempieLoSchermoConLaVasca() {
        assertEquals(44.0, Census.fill(0.8, 0.4, 50.0), 1e-9); assertEquals("mai troppo stretto", 40.0, Census.fill(0.2, 0.1, 50.0), 1e-9)
        assertEquals("vasca alta", 44.0, Census.fill(0.5, 0.8, 50.0), 1e-9)
    }

    @Test fun ilCentroSiSpostaSoloPerTenereDentroIPesci() {
        assertEquals("gia' dentro", 43.0, Census.reach(43.0, 50.0, 20.0, 40.0), 1e-9)
        assertEquals("quanto basta", 50.0, Census.reach(43.0, 55.0, 30.0, 40.0), 1e-9)
        assertEquals("troppo larga: al centro", 55.0, Census.reach(43.0, 55.0, 60.0, 40.0), 1e-9)
    }

    @Test fun ogniPesceEDellaVascaPiuVicina() {
        assertEquals(1, Census.nearest(vasche, pt(25.0))?.id); assertEquals(2, Census.nearest(vasche, pt(35.0))?.id); assertNull(Census.nearest(emptyList(), pt(0.0)))
    }

    @Test fun nonSiRiguardaUnPuntoGiaCoperto() {
        assertTrue(Census.known(vasche, emptyList(), pt(15.0))); assertTrue(Census.known(emptyList(), listOf(pt(100.0)), pt(105.0)))
        assertFalse(Census.known(vasche, listOf(pt(100.0)), pt(30.0))); assertFalse("ripiano sopra", Census.known(vasche, emptyList(), pt(0.0, 20.0)))
    }

    @Test fun attornoAUnaVascaRestandoNeiLimiti() {
        assertEquals(4, Census.around(pt(0.0)).size); assertEquals(2, Census.around(pt(160.0, -20.0)).size)
    }

    @Test fun iVetriRiempionoLoSchermoEChiMancaRestaDedotto() {
        val at = Census.Pt(10.0, 2.0)
        Census.glass(-5.0, 20.0, at, 40.0, 0.0).let { (p, f) -> assertEquals(7.5, p.pan, 1e-9); assertEquals(2.0, p.tilt, 1e-9); assertEquals(26.5, f, 1e-9) }
        Census.glass(-5.0, null, at, 40.0, 0.0).let { (p, f) -> assertEquals(12.5, p.pan, 1e-9); assertEquals(37.1, f, 1e-9) }
        assertEquals("i pesci in alto restano dentro", 34.0, Census.glass(-5.0, 20.0, at, 40.0, 34.0).second, 1e-9)
        Census.glass(null, null, at, 40.0, 48.0).let { (p, f) -> assertSame(at, p); assertEquals(40.0, f, 1e-9) }
    }
}
