package com.h96.hwstream

import org.junit.Assert.*
import org.junit.Test

class MoversTest {
    private fun sagoma(x: Float, y: Float) = Seen(-1, 0.5f, x, y, 60f, 30f)

    @Test fun iCoralliNellaCorrenteNonSonoPesci() {
        val r = java.util.Random(3); val s = Movers.Strangers()
        for (i in 0 until 40) s.add(Shot(i * 28L, 1280, 720, (0..11).map { sagoma(300f + it * 40 + r.nextInt(90), 560f + r.nextInt(30)) } + sagoma(150f + i * 25, 200f)), emptyList(), { null }) { _, _ -> }
        assertEquals(1, s.fish().size)
    }

    /** La rete vede un discus uno sguardo su tre: la coda che si muove nel frattempo e' sua, chi nuota altrove no. */
    @Test fun ilPezzoDiUnPesceDellaReteNonEUnAltroPesce() {
        val s = Movers.Strangers(); val rete = Tracks()
        for (i in 0 until 24) { val x = 200f + i * 30
            val net = if (i % 3 == 0) rete.add(listOf(Seen(0, 0.8f, x, 300f, 170f, 170f)), i * 28L) else emptyList()
            s.add(Shot(i * 28L, 1280, 720, listOf(sagoma(x - 150, 300f), sagoma(x, 640f))), net, { null }) { _, _ -> } }
        assertEquals(listOf(640f), s.fish(rete.fish().map { it.first }).map { it.last.y })
    }

    /** La rete guarda uno sguardo su tre: chi incrocia un attimo un suo pesce resta un altro pesce. */
    @Test fun chiIncrociaUnPesceDellaReteNonSparisce() {
        val s = Movers.Strangers(); val rete = Tracks()
        for (i in 0 until 60) { val net = if (i % 3 == 0) rete.add(listOf(Seen(0, 0.8f, 640f + i, 300f, 60f, 60f)), i * 11L) else emptyList()
            s.add(Shot(i * 11L, 1280, 720, listOf(sagoma(100f + i * 19, 300f))), net, { null }) { _, _ -> } }
        assertEquals(1, s.fish(rete.fish().map { it.first }).size)
    }

    /** Otto pesciolini che cambiano posto a ogni sguardo: nessuno si segue, ma insieme se ne vedono otto. */
    @Test fun ilBrancoSiContaTuttoInsieme() {
        val r = java.util.Random(7); val s = Movers.Strangers(); val rete = Tracks()
        for (i in 0 until 40) { val grande = Seen(0, 0.8f, 200f + i * 5, 200f, 180f, 180f)
            val net = if (i % 3 == 0) rete.add(listOf(grande), i * 11L) else emptyList()
            val branco = (0..7).map { Seen(-1, 0.5f, 60f + r.nextInt(1160), 340f + it * 45, 48f, 20f) }
            s.add(Shot(i * 11L, 1280, 720, branco + Seen(-1, 0.5f, grande.x + 60, 230f, 40f, 40f) + Seen(-1, 0.5f, 1240f, 60f, 40f, 40f)), net, { null }) { _, _ -> } }
        assertEquals("senza la pinna del grande e senza la pompa", 8, s.shoal(90f, rete.fish().map { it.first }))
    }

    @Test fun ilBrancoSiContaAncheSeIlVideoSiBlocca() {
        val r = java.util.Random(7); val s = Movers.Strangers()
        for (i in 0 until 40) s.add(Shot(i * 11L, 1280, 720, if (i % 10 < 6) emptyList() else (0..6).map { Seen(-1, 0.5f, 60f + r.nextInt(1160), 200f + it * 60, 48f, 20f) }), emptyList(), { null }) { _, _ -> }
        assertEquals(7, s.shoal(90f, emptyList()))
    }

    @Test fun iPezziDiUnPesceScuroNonSonoUnBranco() {
        val s = Movers.Strangers(); for (i in 0 until 40) s.add(Shot(i * 11L, 1280, 720, (0 until if (i % 4 == 0) 5 else 1).map { Seen(-1, 0.5f, 100f + i * 25 + it * 50, 400f + it * 30, 45f, 30f) }), emptyList(), { null }) { _, _ -> }
        assertEquals(0, s.shoal(90f, emptyList())); assertEquals(0, Movers.Strangers().shoal(90f, emptyList()))
    }

    @Test fun chiPassaDavantiAlVetroNonEUnPesce() {
        val s = Movers.Strangers(); for (i in 0 until 12) s.add(Shot(i * 28L, 1280, 720, listOf(Seen(-1, 0.5f, 200f + i * 80, 360f, 220f, 420f))), emptyList(), { null }) { _, _ -> }
        assertTrue(s.fish().isEmpty())
    }

    @Test fun loStessoIstanteDellaRete() {
        val m = Movers(); for (i in 1..20) m.add(i * 11L, FloatArray(Motion.W * Motion.H) { 90f }, ByteArray(1))
        assertEquals(187L, m.last(1280, 720, 190)!!.first.seq); assertEquals(220L, m.last(1280, 720)!!.first.seq)
        assertEquals("gli originali vecchi non ci sono piu'", 154L, m.last(1280, 720, 0)!!.first.seq)
    }

    @Test fun leImmaginiArrivateDopo() {
        val m = Movers(); for (i in 1..20) m.add(i * 11L, FloatArray(Motion.W * Motion.H) { 90f }, ByteArray(1))
        assertEquals(listOf(209L, 220L), m.since(198)); assertEquals("solo quelle intere", 7, m.since(-1).size); assertTrue(m.since(220).isEmpty())
    }

    private val fondo = FloatArray(Motion.W * Motion.H) { 60f + (it % Motion.W / 20 % 2) * 60 }
    private fun FloatArray.pesce(x: Int, y: Int, w: Int = 24, h: Int = 16, v: Float = 200f) = also { for (d in 0 until h) for (e in 0 until w) it[(y + d) * Motion.W + x + e] = v }
    private fun prova(n: Int = 12, f: (Int) -> FloatArray) = Movers().apply { for (i in 0 until n) add(i * 15L, f(i)) }
    private fun Movers.ora(n: Int = 12) = at((n - 1) * 15L, 1280, 720)

    @Test fun laSagomaInteraDiChiSiMuove() {
        val s = prova { fondo.clone().pesce(20 + it * 18, 80) }.ora()
        assertEquals(1, s.size)
        assertEquals((20 + 11 * 18 + 12) * 4f, s[0].x, 8f); assertEquals(88 * 4f, s[0].y, 8f)
        assertEquals(96f, s[0].w, 12f); assertEquals(64f, s[0].h, 12f)
    }

    @Test fun duePesciDueSagome() = assertEquals(2, prova { fondo.clone().pesce(20 + it * 18, 30).pesce(260 - it * 18, 120) }.ora().size)

    @Test fun siGuardaIlFotogrammaToccatoNonLUltimo() {
        val m = prova { fondo.clone().pesce(20 + it * 18, 80) }
        assertEquals((20 + 6 * 18 + 12) * 4f, m.at(6 * 15L + 4, 1280, 720).single().x, 8f)
        assertTrue("troppo lontano nel tempo", m.at(1000, 1280, 720).isEmpty())
    }

    @Test fun immagineFermaOEsposizioneCheCambiaNiente() {
        assertTrue(prova { fondo }.ora().isEmpty())
        assertTrue(prova { i -> FloatArray(fondo.size) { fondo[it] * (1 + i * 0.02f) } }.ora().isEmpty())
    }

    @Test fun ilTremolioDiUnPixelNonConta() = assertTrue(prova { i -> FloatArray(fondo.size) { fondo[maxOf(0, it - i % 2)] } }.ora().isEmpty())

    @Test fun laLuceCheSiAccendeNonEUnPesce() =
        assertTrue(prova { i -> if (i < 11) fondo else FloatArray(fondo.size) { if (it / Motion.W < 100) 250f else fondo[it] } }.ora().isEmpty())

    @Test fun conPocheImmaginiODopoUnMotoNonSiPronuncia() {
        assertTrue(prova(4) { fondo.clone().pesce(20 + it * 18, 80) }.ora(4).isEmpty())
        val m = prova { fondo.clone().pesce(20 + it * 18, 80) }; m.clear()
        assertTrue(m.ora().isEmpty()); assertNull(m.last(1280, 720))
    }
}
