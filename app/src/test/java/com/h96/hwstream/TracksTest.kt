package com.h96.hwstream

import org.junit.Assert.*
import org.junit.Test

class TracksTest {
    private fun p(x: Float, y: Float = 100f, w: Float = 80f, cls: Int = 5) = Seen(cls, 0.6f, x, y, w, w / 2)
    private fun prova(n: Int = 20, look: (Seen) -> DoubleArray? = { null }, f: (Int) -> List<Seen>) = Tracks().apply { for (i in 0 until n) add(f(i), look = look) }

    @Test fun unOggettoFermoNonEUnPesceAncheSeIlRiquadroBalla() {
        val t = prova { listOf(p(500f + it % 3 * 6, 200f - it % 2 * 8)) }; assertTrue(t.together().isEmpty()); assertEquals(1, t.still().size)
    }

    @Test fun unPesceCheRiposaResta() {
        // sta quasi fermo, ma piano piano si sposta
        assertEquals(1, prova(30) { listOf(p(500f + it * 3, 200f + it % 4)) }.together().size)
    }

    @Test fun unOggettoVistoOgniTantoSiRiconosce() {
        val t = prova(30) { i -> if (i % 9 == 0) listOf(p(700f + i % 2, 50f)) else emptyList() }; assertEquals(1, t.still().size)
    }

    @Test fun unPesceCheNuotaSiConta() { val t = prova { listOf(p(100f + it * 20)) }; assertEquals(1, t.together().size); assertTrue(t.still().isEmpty()) }

    @Test fun lEtichettaDellaReteNonConta() { assertEquals(1, prova { listOf(p(100f + it * 20, cls = it % 3)) }.together().size) }

    @Test fun siContanoQuelliVistiInsieme() {
        // cinque in vasca, ma uno alla volta si nasconde: insieme se ne vedono al massimo quattro... tranne in due fotogrammi
        val t = prova { i -> (0..4).filter { it != i % 5 || i in 8..9 }.map { p(100f + it * 200 + i * 6, 100f + it * 60) } }
        assertEquals(5, t.together().size)
    }

    @Test fun iPiccoliNonFannoVoce() { assertEquals(1, prova { listOf(p(100f + it * 20, w = 200f), p(900f - it * 20, 400f, 60f)) }.together().size) }

    @Test fun unaFogliaGiganteNonNascondeIPesci() {
        assertEquals(2, prova { i -> listOf(p(100f + i * 20), p(900f - i * 20, 400f)) + if (i < 8) listOf(p(300f + i % 2 * 260, 600f, 400f)) else emptyList() }.together().size)
    }

    @Test fun iPiccoliSiContanoInsieme() {
        val t = prova { i -> listOf(p(100f + i * 20, w = 200f)) + (0..5).map { p(200f + it * 120 + i * 6, 500f, 50f) } }
        assertEquals(6, t.school().first); assertEquals(1, t.together().size)
    }

    @Test fun chiSiVedeSoloQuandoGliAltriSonoNascostiContaSeEDiverso() {
        val look = { f: Seen -> DoubleArray(4) { if (it == f.cls) 1.0 else 0.0 } }
        fun conta(c: Int) = prova(30, look) { i -> if (i < 18) listOf(p(100f + i * 20, cls = 1), p(100f + i * 20, 300f, cls = 2)) else listOf(p(900f - i * 20, 500f, cls = c)) }.together().size
        assertEquals(3, conta(3)); assertEquals("uno uguale puo' essere lo stesso", 2, conta(2))
    }

    @Test fun guardandoPiuSpessoUnPesceFermoUnAttimoNonEUnOggetto() {
        val t = Tracks(); for (i in 0 until 60) t.add(listOf(p(if (i < 40) 500f else 500f + (i - 40) * 20)), i * 3L); assertEquals(1, t.together().size)
    }

    @Test fun dueCheSiIncrocianoNonSiScambiano() {
        val rosso = doubleArrayOf(1.0, 0.0); val blu = doubleArrayOf(0.0, 1.0)
        val t = prova(20, { if (it.cls == 1) rosso else blu }) { listOf(p(100f + it * 20, cls = 1), p(480f - it * 20, 110f, cls = 2)) }
        val l = t.together().map { it.look!!.toList() }; assertEquals(setOf(rosso.toList(), blu.toList()), l.toSet())
    }

    @Test fun unaRispostaRipetutaNonEUnaConferma() {   // la ghiaia presa per pesce una volta sola
        val g = p(500f); assertTrue(prova(5) { if (it == 0) listOf(g) else listOf(Seen(5, 0.6f, 500f, 100f, 80f, 40f, false)) }.together().isEmpty())
    }

    @Test fun iPiccoliVelociSiSeguonoAncheConPochiFotogrammi() {   // un fotogramma al secondo, due lunghezze e mezza ogni volta
        val t = Tracks(); for (i in 0 until 30) t.add((0..2).map { p(150f + (i % 10) * 100, 100f + it * 200, 40f) }.let { l -> if (i / 10 % 2 == 0) l else l.map { p(1200f - it.x, it.y, 40f) } }, i * 28L)
        assertEquals(3, t.together().size)
    }

    @Test fun chiSfuggeOgniTantoAllaReteCeLoStesso() {   // ognuno manca una volta su tre, mai tutti insieme
        assertEquals(6, prova(30) { i -> (0..5).filter { (it + i) % 3 != 0 }.map { p(100f + it * 180 + i * 5, 100f + it * 90) } }.together().size)
    }

    @Test fun ilConfineDelBrancoRestaQuelloDellaVasca() {   // il pesce grande oggi non si vede: i sei piccoli sono sempre il branco
        val t = Tracks(80f); for (i in 0 until 20) t.add((0..5).map { p(200f + it * 120 + i * 6, 500f, 50f) }, i * 28L); assertEquals(6, t.school().first); assertEquals(0, t.together().size)
        assertEquals(6, prova { i -> (0..5).map { p(200f + it * 120 + i * 6, 500f, 50f) } }.together().size)
    }

    @Test fun ilVideoCheRiparteDaZeroNonFaDiUnSassoUnPesce() {   // la camera si pianta a meta' appello
        val t = Tracks(); for (i in 0 until 8) t.add(listOf(p(300f + i % 2, 300f, 100f), p(100f + i * 60, 600f, 100f)), if (i < 4) 600 + i * 28L else (i - 4) * 28L)
        assertEquals(1, t.together().size); assertEquals(1, t.still().size)
    }

    @Test fun unPercorsoFinitoSuUnRiflessoNonEUnPesceInPiu() {   // il primo sparisce dietro un sasso e il suo percorso resta su un riflesso; poi il pesce ricompare altrove
        val t = prova(30) { i -> listOf(p(900f, 100f + i * 15, 180f), if (i < 15) p(100f + i * 20, w = 180f) else p(400f, 100f, 50f)) + if (i >= 15) listOf(p(100f + i * 5, 600f, 180f)) else emptyList() }
        assertEquals(2, t.together().size)
    }

    @Test fun vistoPocoNonConta() { assertTrue(prova { if (it < 3) listOf(p(100f + it * 60)) else emptyList() }.together().isEmpty()) }
}
