package com.h96.hwstream

import org.junit.Assert.*
import org.junit.Test

class MotionTest {
    private val fondo = FloatArray(Motion.W * Motion.H) { 80f + (it % Motion.W / 20 % 2) * 60 }   // righe verticali contrastate
    private fun con(x: Int, y: Int) = fondo.clone().also { f -> for (d in 0..5) for (e in 0..8) f[(y + d) * Motion.W + x + e] = 230f }
    private fun prova(n: Int = 24, f: (Int) -> FloatArray) = Motion().apply { for (i in 0 until n) add(f(i)) }

    @Test fun unPesceCheNuotaSiVedeDoveSta() {
        val s = prova { con(200 + it % 6 * 8, 40) }.spots(10.0)
        assertEquals(1, s.size); assertEquals(0.7, s[0].x, 0.06); assertEquals(0.24, s[0].y, 0.06)
    }

    @Test fun immagineFermaNiente() { assertTrue(prova { con(100, 60) }.spots(0.1).isEmpty()) }

    @Test fun ilTremolioDiUnPixelNonConta() {
        assertTrue(prova { i -> FloatArray(fondo.size) { fondo[maxOf(0, it - i / 2 % 2)] } }.spots(3.0).isEmpty())
    }

    @Test fun lEsposizioneCheCambiaNonConta() { assertTrue(prova { i -> FloatArray(fondo.size) { fondo[it] * (1 + i * 0.01f) } }.spots(3.0).isEmpty()) }

    @Test fun laLuceCheSiAccendeSiScarta() {
        assertTrue(prova { i -> FloatArray(fondo.size) { if (i >= 12 && it % Motion.W < 160) 255f else fondo[it] } }.spots(3.0).isEmpty())
    }

    @Test fun ilCentroEDiTuttoIlMovimentoNonDelPuntoPiuMosso() {
        val m = prova { i -> con(20 + i % 6 * 8, 40).also { f -> for (d in 0..5) for (e in 0..8) f[(120 + d) * Motion.W + 260 + i % 3 * 10 + e] = 230f } }
        val c = m.center(10.0) { _, _ -> true }!!
        assertEquals(0.5, c.x, 0.1); assertEquals(0.45, c.y, 0.1); assertNull(m.center(1e6) { _, _ -> true })
    }

    @Test fun sipuoEscludereUnaZona() { assertTrue(prova { con(200 + it % 6 * 8, 40) }.spots(0.1) { x, _ -> x < 0.5 }.isEmpty()) }

    @Test fun lumaRiduceESiRifiutaSeLeMisureNonTornano() {
        val yuv = ByteArray(1280 * 720 * 2) { if (it % 2 == 0) 200.toByte() else 0 }
        val f = Motion.luma(yuv, 1280, 720)!!
        assertEquals(Motion.W * Motion.H, f.size); assertEquals(200f, f[1234], 0.01f)
        assertNull(Motion.luma(yuv, 1000, 720)); assertNull(Motion.luma(yuv, 640, 360))
    }

    /** Vasca scura tra due vetri, con una pianta (bordo spezzato) e un muro chiaro fuori. */
    private fun vasca(l: Int, r: Int) = FloatArray(Motion.W * Motion.H) { i -> val x = i % Motion.W; val y = i / Motion.W
        if (x < l || x > r) 150f else if (x in 120..124 && y / 6 % 2 == 0) 90f else 30f }

    @Test fun iVetriSiTrovanoOltreIPesciELePianteNo() {
        val (l, r) = Motion.sides(vasca(60, 250), 0.42, 0.6, 0.3, 0.7)
        assertEquals(60.0 / Motion.W, l!!, 0.01); assertEquals(250.0 / Motion.W, r!!, 0.01)
    }

    @Test fun senzaVetriNonSiInventa() {
        val (l, r) = Motion.sides(vasca(-1, Motion.W), 0.42, 0.6, 0.3, 0.7); assertNull(l); assertNull(r)
    }

    @Test fun loSpostamentoSiMisuraAncheConUnAltraLuce() {
        val r = java.util.Random(5); val muro = Array(60) { FloatArray(120) { r.nextInt(200).toFloat() } }
        fun vista(dx: Int, dy: Int, luce: Float = 1f) = FloatArray(Motion.W * Motion.H) { muro[(it / Motion.W + 80 - dy) / 8][(it % Motion.W + 200 - dx) / 8] * luce }
        val (x, y, like) = Motion.shift(vista(0, 0), vista(34, -10, 0.7f))
        assertEquals(34.0 / Motion.W, x, 0.01); assertEquals(-10.0 / Motion.H, y, 0.02); assertTrue("$like", like > 0.8)
        val altro = FloatArray(Motion.W * Motion.H) { r.nextInt(200).toFloat() }
        assertTrue("scena diversa", Motion.shift(vista(0, 0), altro).third < 0.3)
    }
}
