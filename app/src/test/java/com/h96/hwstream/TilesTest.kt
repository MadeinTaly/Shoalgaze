package com.h96.hwstream

import org.junit.Assert.*
import org.junit.Test

class TilesTest {
    private class Pesce(var x: Float, var y: Float, val w: Float, val h: Float)
    private val pesci = mutableListOf<Pesce>(); private val giri = mutableListOf<List<Tiles.Tile>>(); private var guasto = false

    /** Come la rete vera: solo pesci interi nel riquadro, e abbastanza grandi una volta ridotto a 320 px. */
    private val tiles = Tiles { all -> giri.add(all); if (guasto) null else all.map { t -> pesci.filter {
        Math.abs(it.x - t.cx) + it.w / 2 <= t.side / 2 && Math.abs(it.y - t.cy) + it.h / 2 <= t.side / 2 && it.w * 320 / t.side >= 30 }.map { Seen(1, 0.8f, it.x, it.y, it.w, it.h) } } }
    private fun luma() = FloatArray(Motion.W * Motion.H) { 80f }.also { f -> for (p in pesci) for (y in ((p.y - p.h / 2) / 4).toInt()..((p.y + p.h / 2) / 4).toInt()) for (x in ((p.x - p.w / 2) / 4).toInt()..((p.x + p.w / 2) / 4).toInt())
        if (x in 0 until Motion.W && y in 0 until Motion.H) f[y * Motion.W + x] = 200f }
    private fun scan() = tiles.scan(1280, 720, luma())
    private fun giusti() = scan()!!.let { v -> assertEquals(pesci.size, v.size); for (p in pesci) assertEquals("${p.x}/${p.y}", 1, v.count { Math.abs(it.x - p.x) <= 4 && Math.abs(it.y - p.y) <= 4 }) }

    @Test fun ogniFotogrammaDaTuttiIPesciGrandiEPiccoli() {
        val r = java.util.Random(3)
        repeat(6) { pesci.add(Pesce(150f + it * 190, 120f + it % 2 * 380, 220f, 110f)) }; repeat(12) { pesci.add(Pesce(60f + it * 100, 320f + it % 3 * 30, 20f, 10f)) }
        repeat(40) { giusti(); pesci.forEach { it.x = (it.x + r.nextInt(17) - 8).coerceIn(115f, 1165f); if (it.w < 50) it.y = (it.y + r.nextInt(9) - 4).coerceIn(300f, 400f) else Unit }
            if (pesci.indices.any { i -> pesci.indices.any { j -> i < j && Roster.dedupe(listOf(pesci[i], pesci[j]).map { Seen(1, 0.8f, it.x, it.y, it.w, it.h) }).size < 2 } }) return }
    }

    @Test fun ovunqueStiaUnPesciolinoSiVede() {
        pesci.add(Pesce(0f, 0f, 24f, 12f))
        for (y in 6..714 step 59) { tiles.clear(); for (x in 12..1268 step 37) { pesci[0].x = x.toFloat(); pesci[0].y = y.toFloat(); giusti() } }
    }

    @Test fun doveNonCambiaNienteLaReteNonLavora() {
        pesci.add(Pesce(300f, 300f, 24f, 12f)); giusti(); assertEquals(68, tiles.ran)
        repeat(20) { giusti(); assertTrue("fermo: ${tiles.ran}", tiles.ran <= 16) }
        repeat(20) { pesci[0].x += 12; giusti(); assertTrue("uno solo si muove: ${tiles.ran}", tiles.ran <= 30) }
    }

    /** Misurato sulla marina vera: tra due immagini cambiano 62-66 riquadri su 68. */
    @Test fun seTuttoSiMuoveSiGuardaDoveSonoIPesci() {
        val r = java.util.Random(5); fun mosso() = tiles.scan(1280, 720, FloatArray(Motion.W * Motion.H) { r.nextInt(200).toFloat() })!!
        pesci.add(Pesce(300f, 300f, 20f, 10f)); repeat(2) { assertEquals(1, mosso().size); assertEquals(68, tiles.ran) }
        var tot = 0; repeat(60) { pesci[0].x += if (it % 40 < 20) 25 else -25; assertEquals("fotogramma $it", 1, mosso().size); tot += tiles.ran }
        assertTrue("in media ${tot / 60}", tot / 60 <= 38)
        pesci.add(Pesce(1000f, 600f, 20f, 10f)); val n = (1..12).first { mosso().size == 2 }; assertTrue("comparso altrove: dopo $n", n <= 7)
    }

    @Test fun unRiquadroVecchioSiRiguardaAncheSeNonSembraCambiato() {
        giusti(); val f = luma(); pesci.add(Pesce(640f, 360f, 24f, 12f))
        val visto = (1..12).firstOrNull { tiles.scan(1280, 720, f)!!.isNotEmpty() }; assertNotNull(visto)
    }

    @Test fun siSaQualiRisposteSonoVecchie() {
        pesci.add(Pesce(100f, 100f, 24f, 12f)); pesci.add(Pesce(1100f, 600f, 24f, 12f)); assertTrue(scan()!!.all { it.fresh })
        pesci[1].x -= 12; assertEquals(mapOf(true to 1, false to 1), scan()!!.groupingBy { it.fresh }.eachCount())
    }

    @Test fun seInterrottaLaScansioneDopoEGiusta() {
        var ferma = true; val t = Tiles { all -> if (ferma) throw IllegalStateException("altro comando") else all.map { t -> pesci.filter { Math.abs(it.x - t.cx) + 12 < t.side / 2 && Math.abs(it.y - t.cy) + 6 < t.side / 2 }.map { Seen(1, 0.8f, it.x, it.y, it.w, it.h) } } }
        pesci.add(Pesce(300f, 300f, 24f, 12f)); try { t.scan(1280, 720, luma()); fail() } catch (_: IllegalStateException) { }
        ferma = false; assertEquals(1, t.scan(1280, 720, luma())!!.size)
    }

    @Test fun dopoUnErroreDellaReteSiRicominciaDaCapo() {
        giusti(); pesci.add(Pesce(300f, 300f, 24f, 12f)); guasto = true; assertNull(scan()); guasto = false; giusti(); assertEquals(68, tiles.ran)
    }

    @Test fun senzaLuminanzaSiGuardaTutto() { repeat(2) { tiles.scan(1000, 700, null); assertEquals(68, tiles.ran) } }
}
