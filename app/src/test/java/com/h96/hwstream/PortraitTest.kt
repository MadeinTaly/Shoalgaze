package com.h96.hwstream

import org.junit.Assert.*
import org.junit.Test

class PortraitTest {
    private val w = 640; private val h = 360
    /** Pesce a righe largo [l], coi bordi sfumati su [blur] px, al centro di un fondo grigio. */
    private fun quadro(l: Int, blur: Int, chiaro: Int = 200) = ByteArray(w * h * 2) { i -> if (i % 2 == 1) 128.toByte() else {
        val x = i / 2 % w - w / 2; val y = i / 2 / w - h / 2
        if (Math.abs(x) > l / 2 || Math.abs(y) > l / 4) 90 else { val p = Math.floorMod(x, 40); val k = minOf(1f, minOf(p, 40 - p, Math.abs(p - 20)) / blur.toFloat()); (if (p < 20) 125 + (chiaro - 125) * k else 125 - 75 * k).toInt().toByte() } } }
    private fun pesce(l: Int, x: Float = w / 2f) = Seen(0, 0.8f, x, h / 2f, l.toFloat(), l / 2f)
    private fun voto(l: Int, blur: Int, chiaro: Int = 200, altri: List<Seen> = emptyList()) = Portrait.score(quadro(l, blur, chiaro), w, h, pesce(l), altri)

    @Test fun meglioNitidaGrandeEDaSolo() {
        assertTrue("nitida", voto(160, 1) > 1.3 * voto(160, 8)); assertTrue("grande", voto(240, 1) > 1.3 * voto(120, 1))
        assertTrue("bruciata", voto(160, 1) > 1.2 * voto(160, 1, 255)); assertTrue("con un altro davanti", voto(160, 1) > 1.3 * voto(160, 1, altri = listOf(pesce(100, 380f))))
    }

    @Test fun tagliataDalBordo() {
        val q = ByteArray(w * h * 2) { i -> if (i % 2 == 1) 128.toByte() else (if (i / 2 % w / 10 % 2 == 0) 60 else 180).toByte() }
        assertTrue(Portrait.score(q, w, h, pesce(160)) > 1.5 * Portrait.score(q, w, h, pesce(160, 60f)))
        assertEquals("immagine persa", 0f, Portrait.score(ByteArray(4), w, h, pesce(160)), 0f)
    }

    /** Testa chiara a destra o a sinistra. */
    private fun girato(destra: Boolean) = Portrait.layout(ByteArray(w * h * 2) { i -> if (i % 2 == 1) 128.toByte() else (if ((i / 2 % w > w / 2 + 40) == destra && Math.abs(i / 2 % w - w / 2) > 40) 220 else 80).toByte() }, w, h, pesce(160))!!

    @Test fun iDueFianchiEIlMuso() {
        val p = Portrait.Poses(); repeat(4) { assertNull("troppo presto", p.add(100.0, 50.0, girato(true))) }
        assertEquals("a", p.add(100.0, 50.0, girato(true))); assertEquals("b", p.add(100.0, 50.0, girato(false))); assertEquals("p", p.add(100.0, 50.0, FloatArray(96)))
        assertEquals("di fronte", "f", p.add(40.0, 50.0, girato(true))); assertNull("in verticale", p.add(50.0, 100.0, girato(true))); assertNull("un altro pesce", p.add(30.0, 15.0, girato(true)))
    }

    @Test fun loStessoPesceAncheGirato() {
        fun sk(l: FloatArray, r: Double) = Portrait.Sketch(DoubleArray(125) { if (it == 3) r else if (it == 4) 1 - r else 0.0 }, l)
        val a = sk(girato(true), 0.9); assertTrue(Portrait.kin(a, sk(girato(false), 0.85)) > Look.KIN)
        val altro = FloatArray(96) { if (it / 24 % 2 == 0) 40f else -40f }   // stessi colori, messi altrove
        assertTrue(Portrait.kin(a, sk(altro, 0.9)) < Look.KIN)
    }
}
