package com.h96.hwstream

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Collections

/** Acquari e pesci con una vasca finta: la camera e' FakeCam, i pesci visti dipendono da dove guarda. */
class FishBookTest {
    /** Un pesce: tipo e direzione nello spazio, gradi. */
    private class Pesce(val cls: Int, val pan: Double, val tilt: Double = 0.0)

    private inner class Stanza : FishEyes {
        val pesci = java.util.concurrent.CopyOnWriteArrayList<Pesce>()
        val fermi = Collections.synchronizedList(mutableListOf<Pesce>())   // soprammobili che la rete scambia per pesci
        @Volatile var buio = false
        @Volatile var guasto = false
        @Volatile var persi = 0                                            // immagini mancate prima di riprendersi
        @Volatile var spenta = false
        @Volatile var fermo = false                                        // video bloccato: sempre lo stesso fotogramma
        @Volatile var vuoti = 0                                            // immagini mancate mentre si cercano le vasche
        @Volatile var rapidi = 0
        val piccoli = mutableSetOf<Int>()   // tipi che si vedono solo guardando minuziosamente
        @Volatile var lento = 0L
        val fantasmi = Collections.synchronizedMap(HashMap<Int, Pesce>())   // fotogramma -> pesce che compare solo li'
        @Volatile var scatti = 0

        override fun ready() = !spenta
        override fun shot(fine: Boolean, check: () -> Unit): Shot? {
            if (!fine) rapidi++
            if (fermo) return Shot(1000L, 1280, 720, listOf(Seen(1, 0.8f, 600f, 300f, 40f, 20f)))
            if (persi > 0) { persi--; return null }
            if (guasto) throw IllegalStateException("NPU giu'")
            if (lento > 0) Thread.sleep(lento)
            val n = scatti++
            val c = CamPose.now(); val hf = c.hfov; val vf = hf * 9 / 16
            val dx = Math.sin(n * 0.37) * 1.4   // nuotano piano, avanti e indietro
            val tutti = if (buio) emptyList() else pesci.toList().map { Pesce(it.cls, it.pan + dx, it.tilt) } + fermi.toList() + listOfNotNull(fantasmi[n])
            val visti = tutti.filter { Math.abs(it.pan - c.pan) < hf / 2 && Math.abs(it.tilt - c.tilt) < vf / 2 }.map {
                Seen(it.cls, 0.8f, ((0.5 + (it.pan - c.pan) / hf) * 1280).toFloat(), ((0.5 - (it.tilt - c.tilt) / vf) * 720).toFloat(), 40f, 20f)
            }
            return Shot(1000L + n * 28, 1280, 720, Roster.dedupe(visti.filter { fine || it.cls !in piccoli } + if (fine) branco(passate++) else emptyList()))
        }
        override fun near(f: Seen) = shot(true) {}
        val ignoti = java.util.concurrent.CopyOnWriteArrayList<Pesce>()     // pesci che la rete non vede: solo il movimento
        @Volatile var giro = 0.0                                            // quanto vanno in giro, gradi
        override fun movers(seq: Long?): Shot? {
            val n = scatti++; val c = CamPose.now(); val hf = c.hfov; val vf = hf * 9 / 16
            return Shot(1000L + n * 28, 1280, 720, (ignoti.map { Pesce(it.cls, it.pan + giro * Math.sin(n * 0.1), it.tilt) } + pesci).filter { Math.abs(it.pan - c.pan) < hf / 2 && Math.abs(it.tilt - c.tilt) < vf / 2 }.map {
                Seen(it.cls, 0.5f, ((0.5 + (it.pan - c.pan) / hf) * 1280).toFloat(), ((0.5 - (it.tilt - c.tilt) / vf) * 720).toFloat(), 60f, 50f) })
        }
        /** Di quanti gradi la camera guarda piu' in la' di quanto dichiara; null = non conta. */
        @Volatile var storta: Double? = null
        private fun trama(pan: Double) = FloatArray(Motion.W * Motion.H) { val x = Math.floorDiv(it % Motion.W + Math.round(pan * Motion.W / CamPose.now().hfov).toInt(), 8); (x * 7919 + it / Motion.W / 8 * 104729 ushr 3) % 5 * 40f }
        override fun luma(file: File) = storta?.let { trama(0.0) }

        /** Fondo fermo con trama, pesci che nuotano avanti e indietro; i soprammobili stanno fermi. */
        override fun luma(): FloatArray? {
            if (guasto || vuoti > 0) { vuoti--; return null }
            if (lento > 0) Thread.sleep(lento)
            storta?.let { return trama(cam.pos()[0] + it) }
            val n = scatti++; val c = CamPose.now(); val k = Motion.W / c.hfov
            val dove = (cam.pos()[0] * 2).toInt() * 7919   // ogni direzione ha il suo fondo
            val f = FloatArray(Motion.W * Motion.H) { 90f + ((it + dove) * 2654435 ushr 16) % 7 * 3 }
            fun disegna(p: Pesce, dx: Double) {
                val x = Motion.W / 2 + (p.pan + dx - c.pan) * k; val y = Motion.H / 2 - (p.tilt - c.tilt) * k
                for (yy in (y - k).toInt()..(y + k).toInt()) for (xx in (x - k).toInt()..(x + k).toInt())
                    if (xx in 0 until Motion.W && yy in 0 until Motion.H) f[yy * Motion.W + xx] = 220f
            }
            if (!buio) { pesci.toList().forEach { disegna(it, listOf(0.0, 2.5, 5.0, 2.5, 0.0, -2.5)[n % 6]) }; fermi.toList().forEach { disegna(it, 0.0) } }
            return f
        }
        override fun photo(file: File, f: Seen, w: Int, h: Int) { file.writeText("foto ${f.cls} scatto $scatti") }
        /** Aspetto finto: ogni tipo ha il suo. */
        override fun look(file: File) = uno(file.readText().split(" ")[1].toInt())
        @Volatile var luce = 0.0   // quota di aspetto cambiata dalla luce
        override fun look(f: Seen, w: Int, h: Int) = uno(f.cls).also { it[f.cls] = 1 - luce; it[19] = luce }
        @Volatile var branco: (Int) -> List<Seen> = { emptyList() }; @Volatile var passate = 0
        override fun view(file: File) { file.writeText("vasca a ${CamPose.now().pan.toInt()}") }
    }

    // la camera finta gira a tempo accelerato: contano le distanze, non i secondi
    init { CamPose.clock = { System.nanoTime() * 8 } }
    private val cam = FakeCam()
    private val stanza = Stanza()
    private val dir = Files.createTempDirectory("pesci").toFile()
    private val msg = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()   // si legge mentre i lavori scrivono
    private val inseguiti = Collections.synchronizedList(mutableListOf<DoubleArray>())

    @Before fun setUp() {
        CamPose.reset(0.0, 0.0, 0.0)
        PtzController.cam = cam; PtzController.setAbsolute(0, 0, 0); cam.place(0.0, 0.0, 0.0)
        svuota()
        FishBook.reset(dir); FishBook.eyes = stanza; FishBook.findMs = 1500; FishBook.stayMs = 1500; FishBook.nap = { Thread.sleep(maxOf(1L, it / 20)) }
        FishBook.onChange = { msg.add(it) }
        Tracker.ready = true
        Tracker.body = { my, x, y, f -> inseguiti.add(doubleArrayOf(x, y, f.toDouble())); while (Tracker.current(my)) Thread.sleep(2); true }
    }

    @After fun tearDown() {
        FishBook.stop(); finche("camera libera") { FishBook.busy == -1 }; Tracker.stop()
        FishBook.eyes = NpuEyes; FishBook.findMs = 30_000; FishBook.stayMs = 50_000; FishBook.nap = { Thread.sleep(it) }
        FishBook.onChange = null; FishBook.reset(null)
        Tracker.ready = false; Tracker.onUpdate = null; Tracker.body = Tracker.realBody
        Tracker.choose(0); svuota(); PtzController.cam = UvcNative; CamPose.clock = System::nanoTime; CamPose.reset(0.0, 0.0, 0.0); dir.deleteRecursively()
    }

    // --- attrezzi ---

    private fun svuota() { val a = PtzController.presetsJson(); for (i in 0 until a.length()) PtzController.presetDel(a.getJSONObject(i).getInt("id")) }
    private fun finche(cosa: String, ms: Long = 20000, ok: () -> Boolean) {
        val fine = System.currentTimeMillis() + ms
        while (!ok()) { assertTrue("attesa scaduta: $cosa", System.currentTimeMillis() < fine); Thread.sleep(5) }
    }
    /** Esegue una richiesta e aspetta che il lavoro che ha avviato sia concluso. */
    private fun fatto(ms: Long = 60000, cosa: () -> Boolean) {
        val n = FishBook.finished
        assertTrue("richiesta rifiutata", cosa())
        finche("lavoro concluso", ms) { FishBook.finished > n }
    }
    private fun vasca(pid: Int) = FishBook.json().getJSONObject("tanks").optJSONObject("$pid")
    private fun uno(cls: Int) = DoubleArray(20) { if (it == cls) 1.0 else 0.0 }
    private fun voci(pid: Int): Map<Int, JSONObject> = vasca(pid)?.optJSONObject("fish")?.let { o -> o.keys().asSequence().associate { it.toInt() to o.getJSONObject(it) } } ?: emptyMap()
    private fun tipo(pid: Int, id: Int) = FishBook.thumb(pid, id)?.readText()?.split(" ")?.get(1)?.toInt()
    /** Le voci dei pesci di tipo [cls]: si riconoscono dalla foto. */
    private fun di(pid: Int, cls: Int) = voci(pid).filterKeys { tipo(pid, it) == cls }
    private fun quanti(pid: Int, cls: Int) = di(pid, cls).size
    private fun visti(pid: Int, cls: Int) = di(pid, cls).values.sumOf { it.getInt("seen") }
    /** Mette in elenco questi pesci senza fare l'appello; ritorna le voci. */
    private fun note(pid: Int, vararg cls: Int) = FishStore.record(pid, cls.map { uno(it) }, 0) { null }
    private fun cerca(pid: Int, cls: Int): Boolean = FishBook.find(pid, FishStore.fish(pid).firstOrNull { it.looks.firstOrNull()?.get(cls) == 1.0 }?.id ?: note(pid, cls)[0])
    private fun preferiti() = PtzController.presetsJson().let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
    private fun preferito(nome: String, pan: Double, zoom: Int = 0) = PtzController.presetAdd(nome, (pan * 3600).toInt(), 0, zoom).let { it.getJSONObject(it.length() - 1).getInt("id") }
    /** Vasca davanti alla camera, gia' salvata e contata. */
    private fun contata(): Int { val id = preferito("A", 0.0); fatto { FishBook.rollCall(id) }; return id }
    private fun treAcquario1() { stanza.pesci.addAll(listOf(Pesce(1, -10.0), Pesce(1, 8.0), Pesce(4, 2.0, 5.0))) }

    @Test fun seLaCameraGuardaStortoSiCorregge() {
        treAcquario1(); val id = contata()
        for (s in listOf(5.0, -4.0)) {
            stanza.storta = s; fatto { FishBook.rollCall(id) }
            assertEquals("riportata sulla vasca", -s, cam.pos()[0], 1.0)
        }
        stanza.storta = 0.0; fatto { FishBook.rollCall(id) }; assertEquals(0.0, cam.pos()[0], 0.1)
    }

    // --- foto ---

    private fun foto(track: Int, pose: String, testo: String) = FishStore.shootTrack(track, pose) { it.writeText(testo) }

    @Test fun siTieneLaFotoPiuBellaDiOgniPosa() {
        val pid = preferito("A", 0.0); val id = note(pid, 1)[0]
        fun tieni(posa: String, testo: String, voto: Float) { foto(7, posa, testo); FishStore.keepPhoto(pid, id, 7, posa, voto) }
        tieni("c", "prima", 10f); tieni("c", "brutta", 5f); tieni("c", "quasi uguale", 10.5f); assertEquals("prima", FishBook.thumb(pid, id)!!.readText())
        tieni("c", "bella", 20f); tieni("a", "fianco", 3f); assertEquals("bella", FishBook.thumb(pid, id)!!.readText())
        assertEquals("fianco", FishBook.thumb(pid, id, "a")!!.readText()); assertNull(FishBook.thumb(pid, id, "b"))
        assertEquals(20.0, vasca(pid).getJSONObject("pics").getJSONObject("$id").getDouble("c"), 0.01)
        FishBook.drop(pid, id); assertTrue(dir.listFiles()!!.none { it.name.startsWith("${pid}_$id") }); assertFalse(vasca(pid).getJSONObject("pics").has("$id"))
    }

    @Test fun unFiancoSiRiconosceAncheUnAltroGiorno() {
        val pid = preferito("A", 0.0); val id = note(pid, 1)[0]; val a = FloatArray(96) { (it / 3 % 8 - 3.5f) * 20 }; val b = FloatArray(96) { -a[it] }
        assertFalse(FishStore.side(pid, id, a)); assertFalse(FishStore.side(pid, id, a)); assertTrue("girato dall'altra parte", FishStore.side(pid, id, b))
        assertFalse("alla pagina non serve", vasca(pid).getJSONObject("pics").getJSONObject("$id").has("side"))
    }

    @Test fun laFotoVecchiaHaUnVotoComeLeAltre() {
        val pid = preferito("A", 0.0); val id = note(pid, 1)[0]; File(dir, "${pid}_$id.jpg").writeText("vecchia")
        FishStore.rate(pid, id) { 38f }; FishStore.rate(pid, id) { 5f }; foto(7, "c", "nuova")
        assertFalse(FishStore.keepPhoto(pid, id, 7, "c", 40f)); assertTrue(FishStore.keepPhoto(pid, id, 7, "c", 45f))
    }

    /** Aspetti mescolati nel tempo: il pesce 2 in elenco somiglia anche all'1. Le foto dicono chi e'. */
    @Test fun leFotoValgonoPiuDegliAspettiImparati() {
        val pid = preferito("A", 0.0); val misto = DoubleArray(20) { if (it == 1 || it == 2) 0.5 else 0.0 }
        val (a, b) = FishStore.record(pid, listOf(misto, misto), 0) { null }
        val kin = { i: Int, id: Int -> if ((i == 0) == (id == b)) 1.0 else 0.4 }   // il primo visto e' b, il secondo a
        assertEquals(listOf(b, a), FishStore.record(pid, listOf(uno(1), uno(2)), 0, kin = kin) { null })
        assertEquals(listOf(b), FishStore.record(pid, listOf(uno(1)), 0, kin = kin) { null }); assertEquals(0, voci(pid)[a]!!.getInt("seen"))
    }

    @Test fun nelDubbioNonSiCambiaLaFoto() {
        val pid = preferito("A", 0.0); val (a, b) = note(pid, 1, 2); File(dir, "${pid}_$a.jpg").writeText("foto 1 scatto 0"); File(dir, "${pid}_$b.jpg").writeText("foto 2 scatto 0")
        foto(7, "c", "foto 1 scatto 9"); val chi = Faces(stanza, pid); val f = FishStore.trackPhoto(7, "c")
        assertTrue(chi.isHim(a, f)); assertFalse(chi.isHim(b, f))
        File(dir, "${pid}_$b.jpg").writeText("foto 1 scatto 1"); assertFalse("due uguali", Faces(stanza, pid).isHim(a, f)); assertFalse("nemmeno all'altro", Faces(stanza, pid).isHim(b, f))
    }

    @Test fun toltiIPiccoliOgnunoHaLaSuaVoce() {
        val pid = preferito("A", 0.0); FishStore.record(pid, listOf(uno(1)), 3) { null }; assertTrue(voci(pid).containsKey(99))
        FishBook.drop(pid, 99); assertEquals(0f, FishStore.cut(pid)!!, 0f)
        FishBook.place(pid, Census.Pt(0.0, 0.0), 50.0); assertEquals("resta anche cambiando inquadratura", 0f, FishStore.cut(pid)!!, 0f)
        val t = Tracks(FishStore.cut(pid)); for (i in 0 until 12) t.add(listOf(Seen(0, 0.8f, 200f + i * 25, 200f, 200f, 100f), Seen(0, 0.8f, 200f + i * 25, 500f, 40f, 20f)), i * 28L)
        assertEquals(0, t.school().first); assertEquals(2, t.together().size)
    }

    @Test fun chiEToltoMentreLoSiGuardaNonTorna() {
        val pid = preferito("A", 0.0); val id = note(pid, 1)[0]; FishBook.drop(pid, id)
        foto(7, "c", "di un altro"); assertFalse(FishStore.keepPhoto(pid, id, 7, "c", 40f)); assertFalse(FishStore.side(pid, id, FloatArray(96)))
        assertNull(FishBook.thumb(pid, id)); FishBook.forget(pid); FishStore.keepPhoto(pid, id, 7, "c", 40f); assertNull("la vasca non rinasce", vasca(pid))
    }

    // --- pesce indicato col dito ---

    /** Tocca il pesce di tipo [cls] nel punto (x, y) del quadro. */
    private fun tocca(cls: Int, x: Float = 640f, y: Float = 360f, ignoto: Boolean = false): JSONObject {
        FishBook.pointed(Seen(cls, 0.8f, x, y, 60f, 50f), 1280, 720, ignoto); return msg.last { it.has("picked") }.getJSONObject("picked")
    }

    @Test fun ilPesceToccatoEntraNellElencoDellaVasca() {
        treAcquario1(); val pid = contata()
        val r = tocca(7)
        assertEquals(pid, r.getInt("tank")); assertTrue(r.getBoolean("new"))
        assertEquals(4, voci(pid).size); assertEquals(7, tipo(pid, r.getInt("id"))); assertEquals(1, visti(pid, 7))
    }

    @Test fun ritoccatoNonSiRaddoppiaETieneIlNome() {
        treAcquario1(); val pid = contata()
        val id = tocca(7).getInt("id"); FishBook.rename(pid, id, "Palla")
        val r = tocca(7)
        assertEquals(id, r.getInt("id")); assertFalse(r.getBoolean("new")); assertEquals(4, voci(pid).size)
        assertFalse("gia' visto dall'appello", tocca(4).getBoolean("new"))
        assertEquals("Palla", vasca(pid).getJSONObject("names").getString("$id"))
    }

    @Test fun seEUnAltroPrendeUnaVoceSuaEQuellaDiPrimaTornaComEra() {
        treAcquario1(); val pid = contata(); val id = tocca(7).getInt("id"); val prima = FishStore.fish(pid).first { it.id == id }.looks[0].toList()
        stanza.luce = 0.1; assertEquals(id, tocca(7).getInt("id"))
        FishBook.another(pid, id)
        val nuova = msg.last { it.has("picked") }.getJSONObject("picked").getInt("id")
        assertNotEquals(id, nuova); assertEquals(5, voci(pid).size); assertNotNull(FishBook.thumb(pid, nuova))
        assertEquals(prima, FishStore.fish(pid).first { it.id == id }.looks[0].toList())
        FishBook.another(pid, id); assertEquals("vale una volta sola", 5, voci(pid).size)
    }

    @Test fun siCensisceNellaVascaDoveStaIlPesceNonDoveGuardaLaCamera() {
        val a = preferito("A", 0.0, CamPose.zoomFor(30.0)); val b = preferito("B", 30.0, CamPose.zoomFor(30.0))
        note(a, 1); note(b, 1)
        assertEquals(b, tocca(7, x = 1100f).getInt("tank")); assertEquals(a, tocca(7).getInt("tank"))   // campo 80: 1100 px = 28,8 gradi
    }

    @Test fun fuoriDaOgniVascaLoDiceENonScrive() {
        val a = preferito("A", 60.0, CamPose.zoomFor(30.0)); note(a, 1)
        assertFalse(tocca(7).has("tank")); assertEquals(1, voci(a).size)
    }

    @Test fun ilPesceCheLaReteNonVedeSiRitrovaDalMovimento() {
        treAcquario1(); val pid = contata(); stanza.ignoti.add(Pesce(7, 5.0, -5.0))
        val id = tocca(7, ignoto = true).getInt("id")
        fatto { FishBook.find(pid, id) }
        finche("inseguimento") { inseguiti.isNotEmpty() }
        assertEquals(0.5 + 5.0 / 80, inseguiti.last()[0], 0.01); assertEquals(0.5 + 5.0 / 45, inseguiti.last()[1], 0.01)
    }

    @Test fun seLaCameraPerdeIlComandoNonSiContaUnAltraVasca() {
        val pid = preferito("B", 40.0); cam.sordi = 1
        fatto { FishBook.rollCall(pid) }
        assertEquals(40.0, cam.pos()[0], 0.5)
    }

    @Test fun conLaLuceViolaSiCercaDalMovimentoAncheUnPesceDellaRete() {
        treAcquario1(); val pid = contata(); val id = voci(pid).keys.first { it != FishStore.SMALL }
        val tutti = stanza.pesci.toList(); stanza.pesci.clear(); stanza.ignoti.addAll(tutti)
        fatto { FishBook.find(pid, id) }
        finche("inseguimento") { inseguiti.isNotEmpty() }
    }

    @Test fun lAppelloCensisceDaSoloChiLaReteNonVede() {
        treAcquario1(); stanza.ignoti.add(Pesce(7, 0.0, -12.0)); stanza.giro = 8.0
        val pid = contata()
        assertEquals(1, quanti(pid, 7)); assertEquals("gli altri non si raddoppiano", 4, voci(pid).size)
        fatto { FishBook.rollCall(pid) }
        assertEquals(1, visti(pid, 7)); assertEquals(4, voci(pid).size)
    }

    @Test fun laPiantaCheOndeggiaNonSiCensisce() {
        treAcquario1(); stanza.ignoti.add(Pesce(7, 0.0, -12.0)); stanza.giro = 1.0
        assertEquals(3, voci(contata()).size)
    }

    @Test fun seLaReteNonVedeNessunoLAppelloValeLoStesso() {   // luce viola
        stanza.ignoti.addAll(listOf(Pesce(7, 0.0, -12.0), Pesce(8, 0.0, 10.0))); stanza.giro = 8.0
        val pid = contata()
        assertEquals(setOf(7, 8), voci(pid).keys.map { tipo(pid, it) }.toSet()); assertTrue(vasca(pid).has("at"))
    }

    @Test fun dueUgualiConLaLuceViolaRestanoDue() {
        stanza.ignoti.addAll(listOf(Pesce(7, 0.0, -12.0), Pesce(7, 0.0, 10.0))); stanza.giro = 8.0
        val pid = contata(); assertEquals(2, voci(pid).size)
        fatto { FishBook.rollCall(pid) }; assertEquals(2, voci(pid).size); assertEquals(2, voci(pid).values.count { it.optInt("seen") == 1 })
    }

    @Test fun lAppelloSegnaPresenteIlPesceCheLaReteNonVede() {
        treAcquario1(); val pid = contata(); stanza.ignoti.add(Pesce(7, 5.0, -5.0))
        tocca(7, ignoto = true)
        fatto { FishBook.rollCall(pid) }
        assertEquals(1, visti(pid, 7)); assertEquals(4, voci(pid).size)
        stanza.ignoti.clear(); fatto { FishBook.rollCall(pid) }
        assertEquals("sparito", 0, visti(pid, 7)); assertEquals(4, voci(pid).size)
    }

    // --- appello di una vasca ---

    @Test fun lAppelloContaIPesciEFaLeFoto() {
        treAcquario1(); val pid = contata()
        assertEquals(2, quanti(pid, 1)); assertEquals(1, quanti(pid, 4))
        assertTrue("niente foto provvisorie", dir.listFiles()!!.none { it.name.startsWith("new_") })
    }

    @Test fun unOggettoFermoNonEntraNellElenco() {
        treAcquario1(); stanza.fermi.add(Pesce(9, -3.0, -6.0)); val pid = contata()
        assertEquals(0, quanti(pid, 9))
    }

    @Test fun unaVoceSbagliataSiToglie() {
        treAcquario1(); val pid = contata(); val id = di(pid, 4).keys.single(); FishBook.drop(pid, id)
        assertEquals(0, quanti(pid, 4)); assertNull(FishBook.thumb(pid, id)); assertEquals(2, quanti(pid, 1))
    }

    @Test fun iPesciDellaVascaAccantoNonSiContano() {
        stanza.pesci.addAll(listOf(Pesce(1, 0.0), Pesce(3, 30.0)))
        val a = preferito("A", 0.0); FishStore.setTank(preferito("B", 37.0)); fatto { FishBook.rollCall(a) }
        assertEquals(1, quanti(a, 1)); assertEquals(0, quanti(a, 3))
    }

    @Test fun taglieDiverseTutteInElenco() {
        treAcquario1(); stanza.branco = { n -> listOf(Seen(8, 0.8f, 200f + n % 60 * 12, 600f, 260f, 120f), Seen(9, 0.8f, 1000f - n % 60 * 8, 80f, 115f, 50f)) }
        val pid = contata()
        assertEquals("il grande", 1, quanti(pid, 8)); assertEquals("il medio", 1, quanti(pid, 9)); assertEquals("gli altri sono piccoli, in confronto", 3, voci(pid)[FishStore.SMALL]!!.getInt("n"))
    }

    @Test fun colVideoFermoNonSiInventaNiente() {
        stanza.fermo = true; val pid = contata(); assertTrue(voci(pid).isEmpty()); assertTrue(FishStore.still(pid).isEmpty())
    }

    @Test fun conTuttiPresentiLAppelloFinisceprima() {
        treAcquario1(); val pid = contata(); FishBook.stayMs = 8000
        val t = System.currentTimeMillis(); fatto { FishBook.rollCall(pid) }
        assertTrue("${System.currentTimeMillis() - t} ms", System.currentTimeMillis() - t < 6000); assertEquals(3, voci(pid).values.sumOf { it.getInt("seen") })
        stanza.pesci.removeAt(0); val u = System.currentTimeMillis(); fatto { FishBook.rollCall(pid) }
        assertTrue("se ne manca uno lo aspetta", System.currentTimeMillis() - u >= 8000)
    }

    @Test fun chiDormeEPresente() {
        treAcquario1(); val pid = contata(); stanza.pesci.removeAt(2); stanza.fermi.add(Pesce(4, 2.0, 5.0)); stanza.fermi.add(Pesce(9, -20.0, 5.0))
        fatto { FishBook.rollCall(pid) }
        assertEquals("il pesce noto che dorme", 1, visti(pid, 4)); assertEquals("un sasso non entra", 3, voci(pid).size)
    }

    @Test fun ilContoSbagliatoDelBrancoNonRestaPerSempre() {
        val pid = preferito("A", 0.0); val n = listOf(20, 6, 7, 6).map { FishStore.record(pid, listOf(uno(1)), it) { null }; voci(pid)[FishStore.SMALL]!!.getInt("n") }
        assertEquals(listOf(20, 20, 20, 7), n)
        repeat(3) { FishStore.record(pid, listOf(uno(1)), 0) { null } }; assertEquals("non visti, ma ci sono", 7, voci(pid)[FishStore.SMALL]!!.getInt("n"))
    }

    @Test fun conUnaLuceNuovaNonNasconoDoppioni() {
        val giorno = doubleArrayOf(88.0, 74.0, 86.0); val sera = doubleArrayOf(70.0, 50.0, 140.0); val pid = preferito("A", 0.0)
        fun l(r: Double, g: Double, b: Double, luce: DoubleArray) = listOf(r, g, b).foldIndexed(255 shl 24) { k, p, c -> p or ((c * luce[k] / giorno[k]).toInt().coerceIn(0, 255) shl (16 - 8 * k)) }.let { c -> Look.of(IntArray(Look.SIZE * Look.SIZE) { c }, luce) }
        val prima = listOf(l(150.0, 80.0, 50.0, giorno), l(60.0, 90.0, 120.0, giorno)); val dopo = listOf(l(120.0, 95.0, 60.0, sera), l(60.0, 90.0, 120.0, sera))
        assertTrue("da solo non lo si riconoscerebbe", Look.match(prima[0], dopo[0]) in 0.5..Look.KIN)
        FishStore.record(pid, prima, 0) { null }; FishStore.record(pid, dopo, 0) { null }
        assertEquals(2, voci(pid).size); assertEquals(2, voci(pid).values.sumOf { it.getInt("seen") })
    }

    /** Aspetto a meta' tra due: con [q] del primo gli somiglia radice di [q]. */
    private fun misto(a: Int, b: Int, q: Double) = DoubleArray(20) { if (it == a) q else if (it == b) 1 - q else 0.0 }

    @Test fun chiAvanzaPrendeLaVoceDiChiManca() {   // cinque discus, due oggi di taglio: 0,45 con la loro voce
        val pid = preferito("A", 0.0); note(pid, 0, 1, 2, 3, 4); FishStore.rename(pid, 2, "Blu"); val prima = FishStore.fish(pid)[2].looks[0].toList()
        val ids = FishStore.record(pid, listOf(uno(4), misto(2, 0, 0.2), uno(0), misto(3, 1, 0.2), uno(1)), 0) { null }
        assertEquals(listOf(4, 2, 0, 3, 1), ids); assertEquals(5, voci(pid).size); assertEquals("un'ipotesi non cambia l'aspetto", prima, FishStore.fish(pid)[2].looks[0].toList())
        assertEquals("tornati di lato", listOf(0, 1, 2, 3, 4), FishStore.record(pid, List(5) { uno(it) }, 0) { null })
    }

    @Test fun unPesceNuovoEntra() {
        val pid = preferito("A", 0.0); note(pid, 0, 1)
        assertEquals("sono in tre", listOf(0, 1, 2), FishStore.record(pid, listOf(uno(0), uno(1), misto(1, 12, 0.5)), 0) { null })
        assertEquals("del tutto diverso da chi manca", listOf(0, 1, 3), note(pid, 0, 1, 9))
    }

    @Test fun chiNonSiEMaiVistoInsiemeAgliAltriNonFaVoceNuova() {
        val pid = preferito("A", 0.0); note(pid, 0, 1)
        assertEquals(listOf(0, 1, -1), FishStore.record(pid, listOf(uno(0), uno(1), misto(1, 9, 0.5)), 0, apart = 1) { null }); assertEquals(2, voci(pid).size)
        assertEquals("ma se e' uno noto c'e'", listOf(0, 1), FishStore.record(pid, listOf(uno(0), uno(1)), 0, apart = 1) { null })
        assertEquals("ne ha gia' preso il posto", listOf(-1, 0, 1), FishStore.record(pid, listOf(misto(1, 9, 0.5), uno(0), uno(1)), 0, apart = 1) { null })
        assertEquals("diverso da tutti: nuovo anche da solo", listOf(0, 2), FishStore.record(pid, listOf(uno(0), uno(9)), 0, apart = 1) { null })
        assertEquals("chi e' dietro le rocce resta", setOf(0, 1, 2), voci(pid).keys)
    }

    @Test fun leVascheDellaVersioneVecchiaRestanoVasche() {
        val a = preferito("Al buio", 0.0); FishStore.record(a, emptyList(), 0) { null }; val b = preferito("Solo foto", 60.0); File(dir, "${b}_vasca.jpg").writeText("x"); preferito("Televisione", 120.0)
        assertTrue(FishBook.tanks().isEmpty()); FishStore.adopt(); assertEquals(listOf(a, b), FishBook.tanks().map { it.id })
    }

    @Test fun oltreDodiciPesciNonSiRaddoppiano() {
        val pid = preferito("A", 0.0); val tanti = List(18) { uno(it) }
        repeat(3) { FishStore.record(pid, tanti.shuffled(java.util.Random(it.toLong())), 0) { null } }; assertEquals(18, voci(pid).size)
    }

    @Test fun unFalsoPesceNonLasciaFoto() {
        treAcquario1(); stanza.fantasmi[1] = Pesce(9, 0.0)
        val pid = contata()
        assertEquals(0, quanti(pid, 9))
    }

    // --- appello ---

    @Test fun lAppelloVedeChiManca() {
        treAcquario1(); val pid = contata()
        stanza.pesci.removeAt(0)
        fatto { FishBook.rollCall(pid) }
        assertEquals(2, quanti(pid, 1)); assertEquals(1, visti(pid, 1))
    }

    @Test fun laFotoDelPesceRestaLaPrima() {
        treAcquario1(); val pid = contata(); val f = FishBook.thumb(pid, di(pid, 4).keys.single())!!; val prima = f.readText()
        fatto { FishBook.rollCall(pid) }
        assertEquals(prima, f.readText()); assertTrue(FishBook.view(pid)!!.isFile)
        assertTrue(dir.listFiles()!!.none { it.name.startsWith("new_") })
    }

    @Test fun alBuioLAppelloNonCambiaLElenco() {
        treAcquario1(); val pid = contata()
        val prima = vasca(pid)!!.getLong("at")
        Thread.sleep(5); stanza.buio = true
        fatto { FishBook.rollCall(pid) }
        assertEquals(prima, vasca(pid)!!.getLong("at")); assertTrue(vasca(pid)!!.getLong("tried") > prima)
        assertEquals(2, visti(pid, 1))
    }

    @Test fun lAppelloDiTuttiPassaDaOgniVasca() {
        stanza.pesci.addAll(listOf(Pesce(1, 0.0), Pesce(3, 40.0)))
        val a = preferito("A", 0.0, 8192); val b = preferito("B", 40.0, 8192)
        fatto { FishBook.rollCall(null) }
        assertEquals(1, quanti(a, 1)); assertEquals(1, quanti(b, 3))
        assertEquals("dopo piu' vasche la camera resta libera", -1, FishBook.busy)
        assertEquals("la vasca A non vede il pesce di B", 0, quanti(a, 3))
    }

    @Test fun unComandoManualeInterrompeLAppello() {
        stanza.pesci.addAll(listOf(Pesce(1, 0.0), Pesce(3, 40.0)))
        preferito("A", 0.0); val b = preferito("B", 40.0)
        stanza.lento = 30
        fatto { FishBook.rollCall(null).also { Thread.sleep(150); FishBook.stop() } }
        assertNull(vasca(b))
    }

    @Test fun qualcheImmaginePersaNonFermaLAppello() {
        treAcquario1(); val pid = preferito("A", 0.0); stanza.persi = 4
        fatto { FishBook.rollCall(pid) }
        assertEquals(2, quanti(pid, 1))
    }

    @Test fun seUnaVascaNonSiVedeLAppelloPassaAllaSuccessiva() {
        stanza.pesci.addAll(listOf(Pesce(1, 0.0), Pesce(3, 60.0)))
        val a = preferito("A", 0.0); val b = preferito("B", 60.0); stanza.persi = 6
        fatto { FishBook.rollCall(null) }
        assertTrue(voci(a).isEmpty()); assertEquals(1, quanti(b, 3))
    }

    @Test fun conUnLavoroInCorsoLInquadraturaNonSiSalva() {
        treAcquario1(); val pid = preferito("A", 0.0); stanza.lento = 40; FishBook.rollCall(pid); finche("appello") { FishBook.busy == pid }
        assertFalse(FishBook.reframe(pid)); assertTrue(msg.any { it.optBoolean("refused") }); assertEquals(0, preferiti()[0].getInt("pan"))
    }

    @Test fun unGuastoNonLasciaLaCameraBloccata() {
        treAcquario1(); val pid = preferito("A", 0.0)
        stanza.guasto = true
        fatto { FishBook.rollCall(pid) }
        stanza.guasto = false
        fatto { FishBook.rollCall(pid) }
        assertEquals(2, quanti(pid, 1))
    }

    @Test fun cancellarlaDuranteLAppelloNonLasciaFantasmi() {
        treAcquario1(); val pid = preferito("A", 0.0); stanza.lento = 40
        fatto {
            FishBook.rollCall(pid).also {
                finche("appello in corso") { FishBook.busy == pid }
                PtzController.presetDel(pid); FishBook.forget(pid)
            }
        }
        assertNull(vasca(pid)); assertTrue(dir.listFiles()!!.none { it.name.startsWith("${pid}_") })
    }

    // --- tocco su un pesce della lista ---

    @Test fun toccandoUnPesceVaAllaVascaELoInsegue() {
        stanza.pesci.add(Pesce(7, 45.0)); val b = preferito("B", 40.0)
        fatto { cerca(b, 7) }
        finche("inseguimento") { inseguiti.isNotEmpty() }
        val t = inseguiti[0]
        assertEquals("dove l'avrebbe toccato l'utente", 0.5 + 5.0 / 80, t[0], 0.02); assertEquals(0.5, t[1], 0.01)
        assertTrue("il fotogramma analizzato", t[2] >= 1000)
        assertEquals(40.0, cam.pos()[0], 0.5); assertTrue(Tracker.active)
        assertEquals("la camera e' libera per l'utente", -1, FishBook.busy)
    }

    @Test fun ilPesceSceltoSiVedeInPrimoPianoPoiTornaLaModalitaDellUtente() {
        stanza.pesci.add(Pesce(7, 40.0)); val b = preferito("B", 40.0); Tracker.choose(2)
        fatto { cerca(b, 7) }; finche("inseguimento") { inseguiti.isNotEmpty() }
        assertEquals("primo piano", 1, Tracker.mode)
        Tracker.start(0.5, 0.5, -1); assertEquals("il tap usa la modalita' dell'utente", 2, Tracker.mode)
        fatto { cerca(b, 7) }; Tracker.choose(0); Tracker.start(0.5, 0.5, -1)
        assertEquals("se intanto l'ha cambiata vale quella", 0, Tracker.mode)
    }

    @Test fun iPesciPiccoliSiTrovanoConLoSguardoMinuzioso() {
        stanza.pesci.add(Pesce(7, 40.0)); stanza.piccoli.add(7); val b = preferito("B", 40.0)
        fatto { cerca(b, 7) }; finche("inseguimento") { inseguiti.isNotEmpty() }; assertTrue(stanza.rapidi > 0)
    }

    @Test fun lAppelloGuardaSempreMinuziosamente() { treAcquario1(); contata(); assertEquals(0, stanza.rapidi) }

    @Test fun seLaCameraEGiaSullaVascaNonLaRipunta() {
        stanza.pesci.add(Pesce(7, 40.0)); val b = preferito("B", 40.0); cam.place(40.0, 0.0, 0.0)
        fatto { cerca(b, 7) }; finche("inseguimento") { inseguiti.isNotEmpty() }
        assertTrue(cam.cmds("abs", "zabs").isEmpty())
    }

    @Test fun traDuePesciSegueQuelloScelto() {
        stanza.pesci.addAll(listOf(Pesce(7, 30.0), Pesce(8, 50.0))); val b = preferito("B", 40.0); note(b, 7, 8)
        fatto { cerca(b, 8) }; finche("inseguimento") { inseguiti.isNotEmpty() }
        assertTrue("quello a destra: ${inseguiti[0][0]}", inseguiti[0][0] > 0.5)
    }

    @Test fun conUnAltraLuceLoTrovaLoStesso() {
        FishBook.findMs = 6000; stanza.pesci.addAll(listOf(Pesce(7, 34.0), Pesce(3, 46.0))); val b = preferito("B", 40.0); note(b, 7, 3); stanza.luce = 0.6
        val t = System.currentTimeMillis(); fatto { cerca(b, 7) }; finche("inseguimento") { inseguiti.isNotEmpty() }
        assertTrue("quello a sinistra", inseguiti[0][0] < 0.5); assertTrue(System.currentTimeMillis() - t < 2500)
    }

    @Test fun seScappaLoRiprendeFinchelUtenteNonFerma() {
        stanza.pesci.add(Pesce(7, 40.0)); val b = preferito("B", 40.0); var fughe = 2
        Tracker.body = { my, x, y, f -> inseguiti.add(doubleArrayOf(x, y, f.toDouble())); if (fughe-- <= 0) while (Tracker.current(my)) Thread.sleep(2); true }
        cerca(b, 7); finche("ripreso due volte") { inseguiti.size == 3 && Tracker.active }
        Thread.sleep(300); assertEquals(3, inseguiti.size); Tracker.stop(); FishBook.stop(); Thread.sleep(300); assertEquals("fermato", 3, inseguiti.size)
    }

    private fun segna(x: Double, y: Double, f: Long) { inseguiti.add(doubleArrayOf(x, y, f.toDouble())) }

    @Test fun chiFermaMentreSiPerdeVince() {
        stanza.pesci.add(Pesce(7, 40.0)); val b = preferito("B", 40.0)
        Tracker.body = { _, x, y, f -> segna(x, y, f); FishBook.stop(); true }
        cerca(b, 7); finche("primo") { inseguiti.size == 1 }; Thread.sleep(800); assertEquals(1, inseguiti.size)
    }

    @Test fun laRipresaTieneLaModalitaScelta() {
        stanza.pesci.add(Pesce(7, 40.0)); val b = preferito("B", 40.0)
        Tracker.body = { my, x, y, f -> segna(x, y, f); if (inseguiti.size == 1) Tracker.choose(2) else while (Tracker.current(my)) Thread.sleep(2); true }
        cerca(b, 7); finche("ripreso") { inseguiti.size == 2 }; assertEquals(2, Tracker.mode)
    }

    @Test fun senzaSpettatoriLaRicercaSmetteELAppelloNo() {
        FishBook.findMs = 20_000; val b = preferito("B", 40.0); cerca(b, 9)
        finche("cerca") { FishBook.json().has("finding") }; FishBook.leave(); finche("libera", 3000) { FishBook.busy == -1 }
        FishBook.rollCall(b); finche("appello") { FishBook.json().has("fishing") }; FishBook.leave(); Thread.sleep(200); assertEquals(b, FishBook.busy)
    }

    @Test fun laPaginaSaSeSiStaSeguendo() {
        stanza.pesci.add(Pesce(7, 40.0)); val b = preferito("B", 40.0)
        fatto { cerca(b, 7) }; assertTrue(FishBook.json().getBoolean("track")); assertFalse(FishBook.reframe(b))
        Tracker.stop(); assertFalse(FishBook.json().getBoolean("track"))
    }

    /** Con la luce cambiata nessuno e' riconosciuto con certezza: chi e' gia' di un altro non si prende. */
    @Test fun perEsclusioneNonPrendeQuelloDiUnAltro() {
        FishBook.findMs = 3000; stanza.pesci.add(Pesce(3, 46.0)); val b = preferito("B", 40.0); note(b, 7, 3)
        fatto { cerca(b, 7) }; assertTrue(inseguiti.isEmpty())
    }

    @Test fun ilPiccoloSiTrovaAlPrimoSguardoFino() {
        stanza.pesci.add(Pesce(7, 40.0)); stanza.piccoli.add(7); val b = preferito("B", 40.0); note(b, 7)
        fatto { cerca(b, 7) }; finche("inseguimento") { inseguiti.isNotEmpty() }; assertTrue("${stanza.scatti}", stanza.scatti <= 7)
    }

    @Test fun unAltroPesceNonSiSegue() {
        stanza.pesci.add(Pesce(3, 40.0)); val b = preferito("B", 40.0); note(b, 7, 3)
        fatto { cerca(b, 7) }; assertTrue(inseguiti.isEmpty()); assertTrue(msg.any { it.has("notFound") })
    }

    @Test fun seLuiNonSiVedePrendeUnoUguale() {
        FishBook.findMs = 6000; stanza.pesci.add(Pesce(7, 40.0)); val b = preferito("B", 40.0); val v = note(b, 7, 7)
        fatto { FishBook.find(b, v[1]) }; finche("inseguimento") { inseguiti.isNotEmpty() }
    }

    @Test fun unaFogliaGiaNotaNonSiSegue() {
        stanza.fermi.add(Pesce(7, 45.0)); val b = preferito("B", 40.0); note(b, 7); FishStore.still(b, listOf(Census.Pt(45.0, 0.0)))
        fatto { cerca(b, 7) }; assertTrue(inseguiti.isEmpty())
    }

    @Test fun ilBrancoSiContaESiSegue() {
        treAcquario1(); stanza.branco = { n -> List(6) { Seen(12, 0.8f, 200f + it * 100 + n % 7 * 10, 500f, 18f, 8f) } }; val pid = contata()
        val g = voci(pid)[FishStore.SMALL]!!; assertEquals(6, g.getInt("n")); assertEquals(6, g.getInt("seen")); assertNotNull(FishBook.thumb(pid, FishStore.SMALL))
        assertEquals(2, quanti(pid, 1)); stanza.branco = { listOf(Seen(12, 0.9f, 320f, 360f, 18f, 8f)) }
        fatto { FishBook.find(pid, FishStore.SMALL) }; finche("inseguimento") { inseguiti.isNotEmpty() }; assertEquals(0.25, inseguiti[0][0], 0.01)
    }

    @Test fun cinquePesciCinqueVociAncheDopoUnAltroAppello() {
        for (i in 0..4) stanza.pesci.add(Pesce(i, -16.0 + i * 8)); val pid = contata(); assertEquals(5, voci(pid).size)
        val prima = (0..4).map { di(pid, it).keys.single() }; fatto { FishBook.rollCall(pid) }
        assertEquals("stesse voci, stessi pesci", prima, (0..4).map { di(pid, it).keys.single() }); assertEquals(5, voci(pid).size)
    }

    @Test fun ancheSovrappostoSiPuntaSubito() {
        stanza.pesci.addAll(listOf(Pesce(7, 40.0), Pesce(3, 42.0, 0.4))); val b = preferito("B", 40.0); note(b, 7, 3); cam.place(40.0, 0.0, 0.0)
        val t = System.currentTimeMillis(); fatto { cerca(b, 7) }; finche("inseguimento") { inseguiti.isNotEmpty() }; assertTrue(System.currentTimeMillis() - t < 1000)
    }

    @Test fun aspettaIlPesceFincheEsce() {
        stanza.pesci.add(Pesce(7, 40.0)); val b = preferito("B", 40.0); FishBook.findMs = 20_000
        fatto { cerca(b, 9).also { finche("ricerca avviata") { stanza.scatti > 25 }; assertTrue(inseguiti.isEmpty()); stanza.pesci.add(Pesce(9, 42.0)) } }
        finche("inseguimento") { inseguiti.isNotEmpty() }
    }

    @Test fun seIlPesceNonCeLoDice() {
        stanza.pesci.add(Pesce(7, 40.0)); val b = preferito("B", 40.0)
        fatto { cerca(b, 9) }
        assertTrue(msg.any { it.has("notFound") }); assertTrue(inseguiti.isEmpty())
    }

    @Test fun unFalsoPesceVistoUnaVoltaNonParte() {
        val b = preferito("B", 40.0); stanza.fantasmi[0] = Pesce(9, 40.0)
        fatto { cerca(b, 9) }
        assertTrue(inseguiti.isEmpty())
    }

    @Test fun laRichiestaDellUtenteVinceSulCensimento() {
        treAcquario1(); preferito("A", 0.0); stanza.pesci.add(Pesce(7, 45.0)); val b = preferito("B", 40.0)
        stanza.lento = 200
        FishBook.findTanks(); finche("censimento in corso") { FishBook.busy == -3 }
        stanza.lento = 0
        fatto { cerca(b, 7) }
        finche("inseguimento") { inseguiti.isNotEmpty() }
    }

    @Test fun laRichiestaDellUtenteVinceSullAppello() {
        stanza.pesci.addAll(listOf(Pesce(1, 0.0), Pesce(7, 45.0)))
        preferito("A", 0.0); val b = preferito("B", 40.0); stanza.lento = 40
        FishBook.rollCall(null)
        finche("appello in corso") { FishBook.busy >= 0 }
        stanza.lento = 0
        fatto { cerca(b, 7) }
        finche("inseguimento") { inseguiti.isNotEmpty() }
    }

    @Test fun unComandoDuranteLAttesaAnnullaLaRichiesta() {
        treAcquario1(); preferito("A", 0.0); stanza.pesci.add(Pesce(7, 45.0)); val b = preferito("B", 40.0)
        stanza.lento = 300
        FishBook.findTanks(); finche("censimento in corso") { FishBook.busy == -3 }
        fatto { cerca(b, 7).also { Thread.sleep(30); FishBook.stop() } }   // lo stick dopo il tocco vince
        assertTrue(inseguiti.isEmpty())
    }

    @Test fun unToccoSulVideoFermaLaRicerca() {
        stanza.pesci.add(Pesce(7, 40.0)); val b = preferito("B", 40.0); stanza.lento = 50
        fatto { cerca(b, 7).also { Thread.sleep(80); FishBook.stop() } }
        assertTrue(inseguiti.isEmpty())
    }

    // --- censimento delle vasche ---

    @Test fun ilCensimentoTrovaLeVascheEIgnoraISoprammobili() {
        stanza.pesci.addAll(listOf(Pesce(1, -6.0), Pesce(1, 6.0, 3.0), Pesce(5, 92.0, 2.0), Pesce(6, 104.0, -2.0)))
        stanza.fermi.addAll(listOf(Pesce(3, -100.0, 5.0), Pesce(3, -96.0, 5.0)))
        cam.place(-60.0, 0.0, 0.0)
        val vecchia = preferito("Salotto", 12.0)   // vasca nota inquadrata male: resta com'e', non si duplica
        FishStore.setTank(vecchia); preferito("Televisione", 104.0)
        fatto(120000) { FishBook.findTanks() }
        assertEquals(listOf("Salotto", "Televisione", "Acquario 1"), preferiti().map { it.getString("name") })
        val a = preferiti().first { it.getInt("id") == vecchia }; val b = preferiti().first { it.getString("name") == "Acquario 1" }
        assertEquals(12.0, a.getInt("pan") / 3600.0, 0.1); assertEquals(98.0, b.getInt("pan") / 3600.0, 5.0)
        assertTrue("vasca piccola a pieno schermo", CamPose.hfov(b.getDouble("zoom")) in 39.0..41.0)
        assertTrue(msg.any { it.optBoolean("done") && it.optInt("found") == 2 })
        assertEquals("miniatura presa davanti alla vasca", 98.0, FishBook.view(b.getInt("id"))!!.readText().removePrefix("vasca a ").toDouble(), 6.0)
        assertEquals("poi raccoglie i pesci di ogni vasca", 2, quanti(a.getInt("id"), 1))
        assertEquals(1, quanti(b.getInt("id"), 5)); assertEquals(1, quanti(b.getInt("id"), 6))
        finche("camera ferma") { cam.still() }
        assertEquals("torna dov'era", -60.0, cam.pos()[0], 1.0); assertEquals(-1, FishBook.busy)
    }

    @Test fun unPesceNascostoCheEscePiuTardiSiCensisce() {
        stanza.pesci.addAll(listOf(Pesce(1, -6.0), Pesce(1, 6.0)))
        fatto(120000) {
            FishBook.findTanks().also {
                finche("raccolta dei pesci", 90000) { msg.any { it.has("fishing") } }
                Thread.sleep(300); stanza.pesci.add(Pesce(8, 2.0, 3.0))
            }
        }
        assertEquals(1, quanti(preferiti()[0].getInt("id"), 8))
    }

    @Test fun unaVascaGiaSalvataERitrovataTieneLaSuaInquadratura() {
        for (d in -9..9 step 3) stanza.pesci.add(Pesce(1, 3.0 + d, d % 2 * 2.0))
        val pid = PtzController.presetAdd("Mia", 0, 3600, 9000).let { it.getJSONObject(0).getInt("id") }; FishStore.setTank(pid); File(dir, "${pid}_vasca.jpg").writeText("mia")
        fatto(120000) { FishBook.findTanks() }
        val p = preferiti().single(); assertEquals(0, p.getInt("pan")); assertEquals(3600, p.getInt("tilt")); assertEquals(9000, p.getInt("zoom"))
        assertEquals("mia", FishBook.view(pid)!!.readText())
    }

    /** La disposizione vera: marina a 43 gradi, due vasche una sopra l'altra a 8, bordi quasi a contatto. */
    @Test fun treVascheViciniRestanoTre() {
        for (d in -18..18 step 4) stanza.pesci.add(Pesce(1, 43.0 + d, d % 3 * 3.0))
        for (d in listOf(-9.0, 0.0, 9.0)) { stanza.pesci.add(Pesce(2, 8.0 + d, d / 4)); stanza.pesci.add(Pesce(4, 8.0 + d, 20 + d / 4)) }
        fatto(120000) { FishBook.findTanks() }
        val v = preferiti().map { it.getInt("pan") / 3600.0 to it.getInt("tilt") / 3600.0 }
        assertEquals("$v", 3, v.size)
        for ((p, t) in listOf(43.0 to 0.0, 8.0 to 0.0, 8.0 to 20.0)) assertEquals("$p/$t in $v", 1, v.count { Math.abs(it.first - p) < 7 && Math.abs(it.second - t) < 5 })
    }

    /** Il difetto di prima: con le vasche gia' salvate "Trova acquari" non cercava affatto. */
    @Test fun cercaSempreAncheSeCiSonoGiaDelleVasche() {
        for (d in -9..9 step 3) { stanza.pesci.add(Pesce(1, 0.0 + d, d % 2 * 2.0)); stanza.pesci.add(Pesce(2, 100.0 + d, d % 2 * 2.0)) }
        val mia = preferito("Mia", 0.0, 5000); note(mia, 1); val prima = vasca(mia)!!.getLong("at")
        fatto(60000) { FishBook.findTanks() }
        assertTrue(msg.any { it.has("step") }); assertEquals(listOf("Mia", "Acquario 1"), preferiti().map { it.getString("name") })
        assertTrue(msg.any { it.optBoolean("done") && it.optInt("found") == 2 && it.optInt("fresh") == 1 })
        assertEquals("quella gia' contata non si riconta", prima, vasca(mia)!!.getLong("at")); assertTrue(vasca(preferiti()[1].getInt("id"))!!.getLong("at") > 0)
    }

    @Test fun dueVascheStretteUnaAccantoAllAltraRestanoDue() {
        for (d in listOf(-6.0, 0.0, 6.0)) { stanza.pesci.add(Pesce(1, 0.0 + d, d / 3)); stanza.pesci.add(Pesce(2, 24.0 + d, d / 3)) }
        FishStore.setTank(preferito("Prima", 0.0, CamPose.zoomFor(24.0)))
        fatto(60000) { FishBook.findTanks() }
        assertEquals(2, preferiti().size); assertEquals(24.0, preferiti()[1].getInt("pan") / 3600.0, 7.0)
    }

    @Test fun unVuotoDelVideoNonButtaViaLaRicerca() {
        for (d in -9..9 step 3) stanza.pesci.add(Pesce(1, 0.0 + d, d % 2 * 2.0)); stanza.vuoti = 3
        fatto(60000) { FishBook.findTanks() }
        assertEquals(1, preferiti().size)
    }

    @Test fun lUtenteAggiungeLaVascaInquadrata() {
        PtzController.setAbsolute(72000, 18000, 6000); finche("ferma") { cam.still() }; FishBook.addTank(" "); FishBook.addTank("Reef")
        assertEquals(listOf("Acquario 1", "Reef"), preferiti().map { it.getString("name") }); assertEquals(2, FishBook.tanks().size)
        assertNotNull(FishBook.view(preferiti()[0].getInt("id"))); assertEquals(20.0, preferiti()[0].getInt("pan") / 3600.0, 0.1)
    }

    @Test fun lAppelloDiTuttiNonFaDiventareAcquarioUnaPosizioneQualsiasi() {
        stanza.pesci.add(Pesce(1, 0.0)); val a = preferito("A", 0.0, 8192); preferito("Televisione", 90.0, 8192)
        fatto { FishBook.rollCall(null) }
        assertEquals(listOf(a), FishBook.tanks().map { it.id })
    }

    @Test fun lInquadraturaSceltaDallUtenteDiventaLaPosizione() {
        treAcquario1(); val pid = contata(); cam.place(9.0, 2.0, 5000.0)
        fatto { FishBook.reframe(pid) }; assertFalse(FishBook.reframe(9999))
        val p = preferiti().single(); assertEquals(9.0, p.getInt("pan") / 3600.0, 0.1); assertEquals(5000, p.getInt("zoom"))
        assertEquals("i pesci restano", 2, quanti(pid, 1)); assertEquals("vasca a 9", FishBook.view(pid)!!.readText())
    }

    /** Successo davvero la sera: vasca bassa al buio, marina presa per un'altra e svuotata. */
    @Test fun cercareNonSpostaNeSvuotaLeVascheSalvateAncheAlBuio() {
        for (d in -9..9 step 3) { stanza.pesci.add(Pesce(1, 42.0 + d, d % 2 * 2.0)); stanza.pesci.add(Pesce(2, 24.0 + d / 3.0, 12.0)) }
        val v = listOf("Bassa" to 11.0, "Marina" to 42.0).map { (n, p) -> preferito(n, p, 5000).also { note(it, 7); FishStore.rename(it, 0, "Nome") } }
        val prima = preferiti().take(2).map { it.toString() }
        fatto(120000) { FishBook.findTanks() }
        assertEquals(prima, preferiti().take(2).map { it.toString() }); for (id in v) assertEquals("Nome", vasca(id)!!.getJSONObject("names").getString("0"))
    }

    @Test fun fermatoAMetaTieneLeVascheTrovateELasciaLaCameraDovEra() {
        for (d in -9..9 step 3) { stanza.pesci.add(Pesce(1, 0.0 + d, d % 2 * 2.0)); stanza.pesci.add(Pesce(2, 100.0 + d, d % 2 * 2.0)) }
        fatto(60000) { FishBook.findTanks().also { finche("prima vasca", 40000) { preferiti().isNotEmpty() }; FishBook.stop() } }
        assertEquals(1, preferiti().size); assertEquals(-1, FishBook.busy)
        val fermo = cam.cmds("abs").size; Thread.sleep(200); assertEquals("nessun ritorno dopo un comando dell'utente", fermo, cam.cmds("abs").size)
    }

    @Test fun senzaCameraLoDiceENonSiMuove() {
        stanza.spenta = true; fatto { FishBook.findTanks() }
        assertTrue(msg.any { it.optBoolean("noCamera") }); assertTrue(cam.cmds("abs").isEmpty()); assertEquals(-1, FishBook.busy)
    }

    @Test fun unComandoFermaIlCensimento() {
        stanza.pesci.addAll(listOf(Pesce(1, 97.0), Pesce(1, 103.0)))
        fatto { FishBook.findTanks().also { finche("partito") { FishBook.busy == -3 }; FishBook.stop() } }
        assertTrue(preferiti().isEmpty()); assertTrue(msg.none { it.optBoolean("done") })
    }

    // --- dati ---

    @Test fun richiesteNonValideIgnorate() {
        val b = preferito("B", 0.0)
        assertFalse(FishBook.find(b, -1)); assertFalse(FishBook.find(b, 5)); assertFalse(FishBook.find(9999, 1)); assertFalse(FishBook.rollCall(9999))
        FishBook.rename(b, 500, "x"); FishBook.rename(9999, 1, "x"); assertNull(vasca(b)); assertNull(FishBook.thumb(b, 99))
    }

    @Test fun loStessoNomeUnisceLeVoci() {
        stanza.pesci.addAll(listOf(Pesce(2, -8.0), Pesce(6, 8.0))); val pid = contata(); val (a, b) = voci(pid).keys.sorted()
        FishBook.rename(pid, a, "Volpe"); assertEquals(2, voci(pid).size); FishBook.rename(pid, b, " volpe ")
        assertEquals(setOf(a), voci(pid).keys); assertNull(FishBook.thumb(pid, b)); assertNotNull(FishBook.thumb(pid, a))
    }

    @Test fun ilNomeDatoDuranteLAppelloResta() {
        treAcquario1(); val pid = contata(); val id = di(pid, 4).keys.single(); stanza.lento = 20
        fatto { FishBook.rollCall(pid).also { finche("appello") { FishBook.busy == pid }; Thread.sleep(200); FishBook.rename(pid, id, "Nemo") } }
        assertEquals("Nemo", vasca(pid)!!.getJSONObject("names").getString("$id")); assertEquals(3, voci(pid).size)
    }

    @Test fun leVociVecchieSenzaAspettoSiRiconosconoDallaFoto() {
        treAcquario1(); val pid = preferito("A", 0.0); File(dir, "${pid}_33.jpg").writeText("foto 4 scatto 0")
        FishStore.record(pid, listOf(null), 0) { null }; FishStore.rename(pid, 0, "vecchio"); File(dir, "${pid}_33.jpg").renameTo(File(dir, "${pid}_0.jpg"))
        fatto { FishBook.rollCall(pid) }
        assertEquals(3, voci(pid).size); assertEquals("e' lui, col suo nome", 4, tipo(pid, 0)); assertEquals(1, voci(pid)[0]!!.getInt("seen"))
    }

    @Test fun iNomiSonoPerVascaEVuotoLiToglie() {
        stanza.pesci.addAll(listOf(Pesce(1, 0.0), Pesce(1, 100.0)))
        val a = contata(); val b = preferito("B", 100.0); fatto { FishBook.rollCall(b) }
        val id = voci(a).keys.single(); FishBook.rename(a, id, "  Pagliaccio  ")
        assertEquals("Pagliaccio", vasca(a)!!.getJSONObject("names").getString("$id")); assertNull(vasca(b)!!.optJSONObject("names"))
        fatto { FishBook.rollCall(a) }; assertEquals("resta dopo l'appello", "Pagliaccio", vasca(a)!!.getJSONObject("names").getString("$id"))
        FishBook.rename(a, id, " "); assertFalse(vasca(a)!!.getJSONObject("names").has("$id"))
    }

    @Test fun cancellandoIlPreferitoSparisconoPesciEFoto() {
        treAcquario1(); val pid = contata()
        FishBook.forget(pid)
        assertNull(vasca(pid)); assertTrue(dir.listFiles()!!.none { it.name.startsWith("${pid}_") })
    }
}
