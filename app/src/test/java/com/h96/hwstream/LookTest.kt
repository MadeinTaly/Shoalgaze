package com.h96.hwstream

import org.junit.Assert.*
import org.junit.Test

class LookTest {
    private fun foto(centro: Int, bordo: Int = 0xFF202020.toInt()) = IntArray(Look.SIZE * Look.SIZE) {
        val x = (it % Look.SIZE + 0.5) / Look.SIZE - 0.5; val y = (it / Look.SIZE + 0.5) / Look.SIZE - 0.5; if (x * x + y * y < 0.05) centro else bordo }
    private fun l(centro: Int, bordo: Int = 0xFF202020.toInt()) = Look.of(foto(centro, bordo))
    private val arancio = 0xFFF07020.toInt(); private val azzurro = 0xFF6080C0.toInt()

    @Test fun ugualeASeStesso() { assertEquals(1.0, Look.match(l(arancio), l(arancio)), 1e-9) }
    @Test fun arancioneEAzzurroSonoAltriPesci() { assertTrue(Look.match(l(arancio), l(azzurro)) < Look.KIN) }
    @Test fun loSfondoAttornoNonConta() { assertEquals(1.0, Look.match(l(arancio), l(arancio, azzurro)), 1e-9) }
    @Test fun unPoMenoLuceEAncoraLui() { assertTrue(Look.match(l(arancio), l(0xFFD8651D.toInt())) > Look.KIN) }

    @Test fun ognunoAlSuoPostoTuttiInsieme() {
        val a = doubleArrayOf(0.6, 0.4); val b = doubleArrayOf(0.4, 0.6)
        assertArrayEquals(intArrayOf(1, 0), Look.assign(listOf(b, a), listOf(a, b)))
        // da solo il secondo somiglierebbe di piu' ad a, ma a e' gia' il primo
        assertArrayEquals(intArrayOf(0, 1), Look.assign(listOf(doubleArrayOf(0.7, 0.3), doubleArrayOf(0.52, 0.48)), listOf(a, b)))
    }
    @Test fun chiNonSomigliaANessunoENuovo() { assertArrayEquals(intArrayOf(-1, 0), Look.assign(listOf(doubleArrayOf(1.0, 0.0), doubleArrayOf(0.0, 1.0)), listOf(doubleArrayOf(0.0, 1.0)))) }
    @Test fun piuVistiCheNoti() { assertEquals(1, Look.assign(listOf(doubleArrayOf(1.0), doubleArrayOf(1.0)), listOf(doubleArrayOf(1.0))).count { it < 0 }) }

    @Test fun trentaPesciRitrovanoTuttiLaLoroVoce() {
        fun l(i: Int) = DoubleArray(30) { if (it == i) 0.9 else 0.1 / 29 }
        assertArrayEquals(IntArray(30) { 29 - it }, Look.assign(List(30) { l(it) }, List(30) { l(29 - it) }))
    }
    @Test fun laCombinazioneEQuellaMiglioreInAssoluto() {
        val r = java.util.Random(7)
        repeat(300) {
            val n = r.nextInt(5); val m = r.nextInt(5); fun l() = DoubleArray(4) { r.nextDouble() + 0.01 }.let { a -> val t = a.sum(); DoubleArray(4) { a[it] / t } }
            val a = List(n) { l() }; val b = List(m) { l() }; val f = 0.85 + r.nextDouble() / 10
            fun best(i: Int, used: Set<Int>): Double = if (i == n) 0.0 else maxOf(best(i + 1, used), (0 until m).filter { it !in used && Look.match(a[i], b[it]) >= f }.maxOfOrNull { Look.match(a[i], b[it]) + best(i + 1, used + it) } ?: 0.0)
            val who = Look.assign(a, b, f); val ok = who.withIndex().filter { it.value >= 0 }
            assertEquals(ok.size, ok.map { it.value }.toSet().size); assertTrue(ok.all { Look.match(a[it.index], b[it.value]) >= f })
            assertEquals(best(0, emptySet()), ok.sumOf { Look.match(a[it.index], b[it.value]) }, 1e-9)
        }
    }

    private val giorno = doubleArrayOf(88.0, 74.0, 86.0); private val sera = doubleArrayOf(70.0, 63.0, 126.0)
    /** Lo stesso colore sotto un'altra luce. */
    private fun sotto(c: Int, l: DoubleArray) = (0..2).fold(255 shl 24) { p, k -> p or (((c shr (16 - 8 * k) and 255) * l[k] / giorno[k]).toInt().coerceAtMost(255) shl (16 - 8 * k)) }
    private fun l(c: Int, luce: DoubleArray) = Look.of(foto(sotto(c, luce)), luce)
    private val grigio = 0xFF807880.toInt()

    @Test fun conUnAltraLuceEAncoraLui() {
        assertTrue("senza la luce non si riconosce", Look.match(l(sotto(grigio, sera)), l(grigio)) < Look.match(l(grigio, sera), l(grigio, giorno)))
        assertTrue(Look.match(l(grigio, sera), l(grigio, giorno)) > 0.9); assertTrue(Look.match(l(grigio, sera), l(arancio, giorno)) < Look.KIN)
    }
    @Test fun unAspettoPerOgniLuce() {
        val a = Look.learn(listOf(l(grigio, giorno)), l(grigio, sera)); assertEquals(2, a.size); assertEquals(2, Look.learn(a, l(grigio, sera)).size)
        assertSame(a[1], Look.nearest(a, l(arancio, sera))); assertSame(a[0], Look.nearest(a, l(arancio, giorno)))
    }
    @Test fun laLuceNonSiFaIngannareDaUnFaro() {
        val px = IntArray(1000) { if (it < 90) 0xFFFFFFFF.toInt() else 0xFF403020.toInt() }; assertEquals(64.0, Look.light(px)[0], 1.0)
    }

    private val io = doubleArrayOf(0.9, 0.1); private val lui = doubleArrayOf(0.1, 0.9)
    private fun g() = Look.Guard(doubleArrayOf(1.0, 0.0), listOf(doubleArrayOf(0.0, 1.0)))
    @Test fun scambioDopoTreSguardiDiFila() {
        val g = g(); assertFalse(g.other(io)); assertFalse(g.other(lui)); assertFalse(g.other(lui))
        assertFalse(g.other(doubleArrayOf(0.5, 0.5))); assertFalse(g.other(lui)); assertFalse(g.other(null)); assertFalse(g.other(lui)); assertTrue(g.other(lui))
    }
    @Test fun seNonEMaiStatoLuiNonInterrompe() { val g = g(); repeat(10) { assertFalse(g.other(lui)) } }
    @Test fun traSimiliNonInterrompe() {
        val a = doubleArrayOf(0.6, 0.4); val b = doubleArrayOf(0.4, 0.6); val g = Look.Guard(a, listOf(b))
        g.other(a); repeat(10) { assertFalse(g.other(b)) }
    }

    @Test fun iColoriDellaCameraDiventanoQuelliDellaFoto() {
        assertEquals(0xFF808080.toInt(), Look.rgb(128, 128, 128))
        val p = Look.rgb(145, 58, 196); assertTrue("arancione", (p shr 16 and 255) > 220 && (p shr 8 and 255) in 100..140 && (p and 255) < 60)
    }
}
