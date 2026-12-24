package com.h96.hwstream

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File

/**
 * Acquari e pesci: i lavori che muovono la camera. Ogni posizione salvata puo' essere un acquario, con i suoi
 * pesci in [FishStore]. [findTanks] (a richiesta) cerca le vasche nella stanza; [rollCall] le ripassa e conta i
 * pesci; [find] va alla vasca di un pesce e lo segue in primo piano.
 *
 * Un solo lavoro alla volta ([busy]). Ogni comando dell'utente incrementa [gen]: il lavoro partito con una
 * generazione vecchia si ferma al primo passo, cosi' l'ultimo comando vince sempre.
 */
object FishBook {
    private const val TAG = "FishBook"
    private const val SHOT_MS = 330L
    private const val SETTLE_MAX = 12_000L
    private const val WAIT_MS = 5000L     // quanto una richiesta dell'utente aspetta che il lavoro interrotto si chiuda
    private const val CONFIRM = 2         // fotogrammi in cui va visto il pesce cercato: uno solo puo' essere un falso
    private const val DOUBT = 4           // se un altro gli somiglia: con 4 sguardi si indovina 9 volte su 10, con uno 6
    private const val CLEAR = 0.05        // vantaggio sugli altri che toglie il dubbio
    // chi tocca un pesce vuole vederlo subito: si sceglie il piu' probabile, senza aspettare la certezza
    private const val KIN_MS = 400L       // poi, tolti i pesci riconosciuti, lui puo' essere uno dei rimasti anche se poco somigliante
    private const val TWIN_MS = 1500L     // infine va bene un suo gemello
    private const val STILL_DEG = 0.8     // quanto attorno a un oggetto fermo non si guarda
    private const val POINTED = 9998      // nome della foto provvisoria del pesce indicato col dito
    private const val CLOSE = 9997        // e di quelle fatte in primo piano
    private const val STRANGER = 5000     // da qui, quelle dei pesci che la rete non vede
    private const val FRAME_W = 1280.0; private const val FRAME_H = 720.0
    private const val FINE_EVERY = 5      // cercandone uno: sguardi rapidi per i grandi, ogni tanto uno a tutti
    private const val LOOK_PAUSE = 10L    // tra due fotogrammi dell'appello: appena il tempo di lasciare la NPU a chi la chiede
    private const val FIND_PAUSE = 10L    // cercando un pesce si guarda quasi di continuo: appena passa va preso
    private const val SLIP = 1.0          // gradi fuori posto oltre i quali si riporta la camera sulla vasca: sotto e' il gioco dei motori
    private const val LATE = 3000L        // appena accesa la camera si assesta da sola dopo la correzione: si riguarda
    private const val ALIKE = 0.3         // quanto l'immagine deve somigliare alla miniatura per fidarsi dello spostamento misurato
    private const val MISSED_MAX = 5      // immagini perse prima di rinunciare a una vasca
    private const val IDLE = -1; private const val CENSUS = -3

    internal var findMs = 30_000L         // quanto aspettare che il pesce scelto si faccia vedere
    internal var stayMs = 50_000L         // sosta su ogni vasca durante l'appello
    internal var eyes: FishEyes = NpuEyes
    internal var nap: (Long) -> Unit = { Thread.sleep(it) }        // accelerato nei test
    @Volatile internal var finished = 0; private set                // lavori conclusi, per i test

    /** Acquario in lavoro, [IDLE] niente, [CENSUS] cerca le vasche. */
    @Volatile var busy = IDLE; private set
    private var progress = JSONObject()   // a che punto e' il lavoro, per la pagina
    @Volatile private var gen = 0
    @Volatile private var owner = -1      // generazione del lavoro che ha la camera: solo lui la libera

    /** Stato da mandare alla pagina (impostato da WebServer). */
    @Volatile var onChange: ((JSONObject) -> Unit)? = null

    fun attach(ctx: Context) = FishStore.attach(ctx)

    /** Solo per i test: archivio vuoto, foto in [folder]. */
    @Synchronized
    internal fun reset(folder: File?) { FishStore.reset(folder); busy = IDLE; owner = -1; gen++ }

    @Synchronized
    fun json(): JSONObject = JSONObject(progress.toString()).put("tanks", FishStore.json()).put("busy", busy).put("track", Tracker.active)

    private fun changed(vararg extra: Pair<String, Any>) { onChange?.invoke(json().apply { extra.forEach { (k, v) -> put(k, v) } }) }

    // --- archivio ---

    fun thumb(pid: Int, cls: Int, pose: String = Portrait.COVER): File? = FishStore.thumb(pid, cls, pose)
    fun view(pid: Int): File? = FishStore.view(pid)
    fun rename(pid: Int, cls: Int, name: String?) { FishStore.rename(pid, cls, name); changed() }
    fun drop(pid: Int, cls: Int) { FishStore.drop(pid, cls); changed() }

    /** La posizione e' stata cancellata: via i suoi pesci, e si ferma chi ci stava lavorando. */
    fun forget(pid: Int) {
        if (busy == pid || busy == CENSUS) stop()
        FishStore.clear(pid); changed()
    }

    // --- posizioni ---

    private fun presets(): List<JSONObject> = PtzController.presetsJson().let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
    internal fun exists(pid: Int) = presets().any { it.optInt("id") == pid }
    private fun spots() = presets().map { Census.Spot(it.optInt("id"), it.optInt("pan") / 3600.0, it.optInt("tilt") / 3600.0, CamPose.hfov(it.optDouble("zoom"))) }
    /** Le posizioni che sono acquari; le altre dell'utente (un preset qualsiasi) non c'entrano. */
    internal fun tanks() = spots().filter { FishStore.isTank(it.id) }

    private fun units(deg: Double) = Math.round(deg * 3600).toInt()

    /** L'utente aggiunge la vasca che ha inquadrato. */
    fun addTank(name: String?) {
        val id = PtzController.presetAdd(name?.trim()?.ifEmpty { null } ?: Census.nextName(presets().map { it.optString("name") })).let { it.getJSONObject(it.length() - 1).optInt("id") }
        FishStore.setTank(id); FishStore.shootTank(id, eyes::view); changed("moved" to true)
    }

    internal fun addTank(at: Census.Pt): Int =
        PtzController.presetAdd(Census.nextName(presets().map { it.optString("name") }), units(at.pan), units(at.tilt), 0).let { it.getJSONObject(it.length() - 1).optInt("id") }.also { FishStore.setTank(it) }

    /** La vasca [pid] sta in [at]: aggiorna posizione e miniatura. */
    internal fun place(pid: Int, at: Census.Pt, hfov: Double, shoot: Boolean = true) = place(pid, at, CamPose.zoomFor(hfov), shoot)
    /** [shoot] falso: la camera non e' ancora li', e la miniatura deve mostrare proprio quella inquadratura ([Job.align]). */
    private fun place(pid: Int, at: Census.Pt, zoom: Int, shoot: Boolean = true) {
        PtzController.presetMove(pid, units(at.pan), units(at.tilt), zoom)
        if (FishStore.cut(pid) != 0f) FishStore.cut(pid, null)   // cambiano le taglie in px
        if (shoot) FishStore.shootTank(pid, eyes::view)
        changed("moved" to true)
    }

    /**
     * L'utente ha toccato il pesce [f] in un quadro [w] x [h]: entra nell'elenco della vasca in cui sta, o se c'e' gia' se
     * ne aggiorna l'aspetto. Chiamata dall'inseguimento appena l'aggancio e' sicuro. [blind]: la rete non lo conosce.
     */
    internal fun pointed(f: Seen, w: Int, h: Int, blind: Boolean) {
        try {
            val at = CamPose.ago(Recenter.DELAY).at(f.x / w.toDouble(), f.y / h.toDouble())
            val here = spots().filter { Census.holds(it, at) }
            val pid = (Census.nearest(here.filter { FishStore.isTank(it.id) }, at) ?: Census.nearest(here, at))?.id
            if (pid == null) { changed("picked" to JSONObject()); return }
            val look = eyes.picked(f, w, h) ?: return
            val (id, was) = FishStore.point(pid, look, blind) { eyes.look(it) }; val new = was == null
            hand = Hand(pid, id, look, blind, was)
            Portraits(eyes).run { offer(POINTED, f, w, h); if (new || thumb(pid, id) == null) keep(pid, id, POINTED) }   // l'utente puo' ancora dire che e' un altro
            Log.i(TAG, "indicato col dito: vasca $pid, voce $id${if (new) " nuova" else ""}${if (blind) ", ignoto alla rete" else ""}")
            changed("picked" to JSONObject().put("tank", pid).put("id", id).put("new", new))
        } catch (e: Exception) { Log.e(TAG, "pesce indicato", e) }   // l'inseguimento prosegue comunque
    }

    /** L'ultimo pesce indicato; [was]: com'era la voce a cui e' stato attribuito, null se era nuova. */
    private class Hand(val pid: Int, val id: Int, val look: DoubleArray, val blind: Boolean, val was: String?)
    @Volatile private var hand: Hand? = null

    /** L'utente dice che il pesce appena indicato non e' la voce [id]: ne prende una sua. */
    fun another(pid: Int, id: Int) {
        val h = hand?.takeIf { it.pid == pid && it.id == id } ?: return
        val now = FishStore.split(pid, id, h.was ?: return, h.look, h.blind) ?: return
        hand = null
        FishStore.keepPhoto(pid, now, POINTED, Portrait.COVER, 0f)
        changed("picked" to JSONObject().put("tank", pid).put("id", now).put("new", true))
    }

    /** Tra le sagome in movimento [s], quella che somiglia alla voce [me] piu' che alle altre di [known]. */
    private fun moving(s: Shot, known: List<FishStore.Entry>, me: Int): Seen? = s.fish.mapNotNull { f -> eyes.look(f, s.w, s.h)?.let { l ->
        val like = known.associate { e -> e.id to (Look.nearest(e.looks, l)?.let { Look.match(it, l) } ?: 0.0) }; val mine = like[me] ?: 0.0
        if (mine >= Look.KIN && like.values.all { it <= mine }) f to mine else null } }.maxByOrNull { it.second }?.first

    // --- lavori ---

    /** Un altro comando ha preso la camera, o la camera non risponde. */
    private class Stopped(why: String) : Exception(why)

    /** Il lavoro in corso: ogni suo passo lancia [Stopped] appena arriva un altro comando dell'utente. */
    internal class Job(val g: Int) {
        val live get() = gen == g
        fun check() { if (!live) throw Stopped("altro comando") }
        fun progress(k: String, v: Any) { synchronized(FishBook) { progress.put(k, v) }; changed() }
        fun pause(ms: Long = SHOT_MS) { StreamGate.keep(10_000); nap(ms) }   // altrimenti il risparmio energetico spegne lo stream a meta'

        fun luma(): FloatArray {
            for (i in 0..MISSED_MAX) { check(); eyes.luma()?.let { pause(); return it }; eyes.ready(); pause(1000) }   // un vuoto del video non butta via la ricerca
            throw Stopped("nessuna immagine")
        }

        /** I pesci della vasca [pid] nell'ultima immagine: puo' entrarci un pezzo di quella accanto. null = immagine persa. */
        fun shot(pid: Int, fine: Boolean = true) = own(pid) { eyes.shot(fine) { check() } }
        /** Un altro fotogramma, solo attorno a [f]. */
        fun near(pid: Int, f: Seen) = own(pid) { eyes.near(f) }
        /** Cio' che si muove nella vasca, anche se la rete non sa che e' un pesce. */
        fun movers(pid: Int, seq: Long? = null) = own(pid) { eyes.movers(seq) }

        private fun own(pid: Int, take: () -> Shot?): Shot? {
            val s = synchronized(Tracker.npu) { check(); take() }
            check(); if (s == null) return null
            val c = seat ?: CamPose.now(); val all = spots().filter { it.id == pid || FishStore.isTank(it.id) }
            val own = s.fish.filter { f -> Census.nearest(all, c.at(f.x / s.w.toDouble(), f.y / s.h.toDouble()))?.id == pid }
            return Shot(s.seq, s.w, s.h, Roster.noMirror(own) { eyes.look(it, s.w, s.h) })
        }

        /** Dove guarda davvero dopo una correzione di [align]: quello che dichiara la camera non vale. */
        private var seat: CamPose.Pose? = null

        /** Va alla vasca [pid]; false se la camera non ci arriva. [quick]: si guarda appena arrivata, senza aspettare che si assesti. */
        fun go(pid: Int, quick: Boolean = false): Boolean {
            check()                        // il tocco che ci ha fermati puo' aver gia' avviato un inseguimento
            Tracker.stop(); seat = null
            if (!eyes.ready()) return false
            StreamGate.keep(30_000); check()
            if (isAt(pid, quick)) return true
            fun move() = synchronized(FishBook) { check(); PtzController.presetGo(pid) }
            if (quick) return move() && arrive()
            // la camera a volte perde il comando ma dichiara lo stesso il bersaglio: lo dice l'immagine, a parita' di zoom
            val t = spots().firstOrNull { it.id == pid } ?: return false; val c = CamPose.now(); val was = eyes.luma()
            if (was == null || Census.dist(Census.Pt(c.pan, c.tilt), t.at) < c.hfov / 2) return move() && settle()
            for (i in 0..2) {   // un bersaglio appena diverso: quello di prima lo crede gia' raggiunto
                if (!synchronized(FishBook) { check(); PtzController.setAbsolute(units(t.at.pan + if (i == 1) -1.0 else 1.0), units(t.at.tilt), c.zoom.toInt()) } || !settle()) return false
                if (eyes.luma()?.let { alike(was, it) } != true) return move() && settle()
                Log.w(TAG, "la camera non si e' mossa: riprovo")
            }
            throw Stopped("la camera non si muove")
        }

        /**
         * A volte, soprattutto dopo un'accensione, la camera dichiara il bersaglio ma guarda qualche grado piu' in la' e i pesci di
         * un lato restano fuori: si confronta con la miniatura della vasca [pid] e si corregge.
         */
        fun align(pid: Int) {
            val want = FishStore.view(pid)?.let { eyes.luma(it) } ?: return; val t = spots().firstOrNull { it.id == pid } ?: return
            fun slip(): Census.Pt? { val (dx, dy, like) = Motion.shift(want, eyes.luma() ?: return null); val f = CamPose.now().hfov
                return if (like < ALIKE) null else Census.Pt(dx * f, -dy * f * 9 / 16) }
            for (i in 0..2) {
                if (i > 0) pause(LATE)
                var off = slip() ?: return
                for (k in 0..4) {   // a volte si dice ferma e sta ancora girando: vale quando due misure concordano
                    if (Math.hypot(off.pan, off.tilt) < SLIP) return
                    pause(500); check(); val now = slip() ?: return; val still = Census.dist(now, off) < SLIP / 2
                    off = now; if (still) break else if (k == 4) return
                }
                if (Math.hypot(off.pan, off.tilt) < SLIP) return
                val c = CamPose.now(); val right = off.pan; val up = off.tilt
                Log.w(TAG, "vasca $pid: inquadratura fuori di %.1f e %.1f gradi, correggo".format(java.util.Locale.US, right, up))
                val at = Census.Pt(c.pan + right, c.tilt + up)
                if (!synchronized(FishBook) { check(); PtzController.setAbsolute(units(at.pan), units(at.tilt), Math.round(c.zoom).toInt()) } || !settle()) return
                seat = CamPose.Pose(0, t.pan, t.tilt, c.zoom)
            }
        }

        /** La stessa scena: misurato, vasche diverse arrivano a 0,62. */
        private fun alike(a: FloatArray, b: FloatArray): Boolean {
            if (a.size != b.size) return false
            val ma = a.average(); val mb = b.average(); var ab = 0.0; var aa = 0.0; var bb = 0.0
            for (i in a.indices) { val x = a[i] - ma; val y = b[i] - mb; ab += x * y; aa += x * x; bb += y * y }
            return ab > 0.8 * Math.sqrt(aa * bb)
        }

        /** La camera e' gia' ferma su quella inquadratura. */
        private fun isAt(pid: Int, quick: Boolean): Boolean {
            val t = spots().firstOrNull { it.id == pid } ?: return false
            fun there(c: CamPose.Pose) = Census.dist(Census.Pt(c.pan, c.tilt), t.at) < 0.5 && Math.abs(c.hfov / t.hfov - 1) < 0.03
            return if (!quick) CamPose.settled() && there(CamPose.now())
                else CamPose.arrived() && there(CamPose.now()) && there(CamPose.ago(Recenter.DELAY))   // anche l'immagine e' gia' li'
        }

        fun point(at: Census.Pt, hfov: Double) {
            StreamGate.keep(30_000); check(); seat = null
            repeat(3) { if (PtzController.setAbsolute(units(at.pan), units(at.tilt), CamPose.zoomFor(hfov)) && settle()) return }
            throw Stopped("la camera non si ferma")
        }

        private fun arrive(): Boolean {
            val end = System.currentTimeMillis() + SETTLE_MAX
            while (!CamPose.arrived() && System.currentTimeMillis() < end) { check(); nap(30) }
            nap((Recenter.DELAY * 1000).toLong()); check()   // l'immagine arriva dopo la camera
            return CamPose.arrived()
        }

        /** Aspetta che camera e immagine siano ferme dopo un comando. */
        private fun settle(): Boolean {
            nap(800)
            val end = System.currentTimeMillis() + SETTLE_MAX
            while (!CamPose.settled() && System.currentTimeMillis() < end) { check(); nap(100) }
            nap((Recenter.DELAY * 1000).toLong() + 300)   // l'immagine arriva dopo la camera
            check(); return CamPose.settled()
        }
    }

    /** Un comando dell'utente: si ferma qualunque lavoro in corso. */
    @Synchronized fun stop() { gen++ }

    /** Nessuno guarda: basta cercare o riprendere un pesce. Appello e censimento proseguono. */
    @Synchronized fun leave() { if (busy == IDLE || progress.has("finding")) gen++ }

    /**
     * Prende la camera per [pid]; null se non si puo'. Ferma quel che c'e' in corso e aspetta che si chiuda; se
     * intanto arriva un altro comando, vince quello e la richiesta cade. [since]: solo se dopo quella generazione nessuno ha comandato altro.
     */
    private fun claim(pid: Int, since: Int?): Int? {
        val g = synchronized(this) { if (since != null && gen != since) return null; ++gen }
        val end = System.currentTimeMillis() + WAIT_MS
        while (busy != IDLE && gen == g && System.currentTimeMillis() < end) Thread.sleep(10)
        synchronized(this) { if (busy != IDLE || gen != g) return null; busy = pid; owner = g; progress = JSONObject(); return g }
    }

    /** Libera la camera se ce l'ha ancora il lavoro [g]: durante un appello [busy] passa di vasca in vasca. */
    @Synchronized
    private fun release(g: Int) { if (owner == g) { busy = IDLE; owner = -1; progress = JSONObject() } }

    /** Lavoro dell'utente in un thread: prende la camera e la lascia sempre libera, anche se qualcosa va storto. */
    private fun work(name: String, pid: Int, since: Int? = null, body: (Job) -> Unit): Boolean {
        Thread {
            val g = claim(pid, since)
            if (g == null) { if (since == null) changed("refused" to true) else changed(); finished++; return@Thread }
            try { changed(); body(Job(g)) }
            catch (e: Stopped) { Log.i(TAG, "$name interrotto: ${e.message}") }
            catch (e: Exception) { Log.e(TAG, name, e) }
            finally { release(g); finished++; changed() }
        }.apply { this.name = name; isDaemon = true; start() }
        return true
    }

    /** L'utente ha inquadrato meglio la vasca [pid]: la posizione diventa quella attuale della camera, i pesci restano. */
    fun reframe(pid: Int): Boolean {
        if (!exists(pid)) return false
        if (busy != IDLE || Tracker.active) { changed("refused" to true); return false }   // la camera non e' dove l'ha messa l'utente
        return work("inquadratura", pid) { job ->
            val end = System.currentTimeMillis() + 3000
            while (!CamPose.settled() && System.currentTimeMillis() < end) { job.check(); nap(100) }
            job.check()
            if (CamPose.settled()) { eyes.ready(); CamPose.now().let { place(pid, Census.Pt(it.pan, it.tilt), Math.round(it.zoom).toInt()) } }
        }
    }

    /** Cerca nella stanza le vasche che mancano, fa l'appello di quelle mai contate e torna dov'era. */
    fun findTanks(): Boolean = work("censimento", CENSUS) { job ->
        Tracker.stop()
        if (!eyes.ready()) { changed("noCamera" to true); return@work }
        val back = CamPose.now()
        try {
            val fresh = TankFinder(job).find()
            val todo = tanks().filter { FishStore.counted(it.id) == 0L }
            todo.forEachIndexed { i, t -> call(job, t.id, "${i + 1}/${todo.size}") }
            changed("found" to tanks().size, "fresh" to fresh.size, "done" to true)
        } finally { if (job.live) PtzController.setAbsolute(units(back.pan), units(back.tilt), Math.round(back.zoom).toInt()) }
    }

    /** Appello di un acquario, o di tutti con [pid] null. */
    fun rollCall(pid: Int?): Boolean {
        val ids = presets().map { it.optInt("id") }.filter { pid == null || it == pid }
        if (ids.isEmpty()) return false
        return work("appello", ids[0]) { job -> ids.forEachIndexed { i, id -> job.check(); busy = id; call(job, id, "${i + 1}/${ids.size}") } }
    }

    /**
     * Resta fisso sulla vasca [pid] e segue tutti i pesci di ogni fotogramma. Dura al massimo [stayMs]; finisce prima se i
     * pesci in elenco ci sono tutti e da un po' non ne spuntano altri.
     */
    private fun call(job: Job, pid: Int, label: String) {
        job.progress("fishing", label)
        if (!job.go(pid)) return
        job.align(pid)
        val tracks = Tracks(FishStore.cut(pid)); var missed = 0; var count = 0; var seq = -1L; var frames = 0; var moved = -1L; var looks = 0
        val start = System.currentTimeMillis(); var grown = start; var told = 0L
        val known = FishStore.fish(pid); val all = known.sumOf { it.n }
        val blind = known.filter { it.blind }.map { it.id }; val met = mutableSetOf<Int>(); val strangers = Movers.Strangers(); val photos = Portraits(eyes)
        FishStore.clearTracks()
        try {
            if (view(pid) == null) FishStore.shootTank(pid, eyes::view)
            while (System.currentTimeMillis() < start + stayMs) {
                val s = job.shot(pid)
                if (s == null) { if (++missed > MISSED_MAX) return; job.pause(); continue }
                if (s.seq == seq) { job.pause(LOOK_PAUSE); continue }   // il video e' fermo: la stessa immagine non dice niente di nuovo
                seq = s.seq; missed = 0; frames++
                val here = tracks.add(s.fish, s.seq) { eyes.look(it, s.w, s.h) }
                for ((t, f) in here) { t.best = maxOf(t.best, f.s); photos.offer(t.id, f, s.w, s.h, s.fish, t.look) }
                // tutte le immagini arrivate mentre la rete lavorava: con una sola a sguardo un pesce veloce non si riesce a seguire
                if (s.seq < moved) moved = -1   // la camera e' ripartita da zero
                val pics = eyes.pictures(moved, s.seq); val same = pics.minByOrNull { Math.abs(it - s.seq) }
                for (q in pics) job.movers(pid, q)?.let { m ->
                    moved = q; looks++
                    // la rete ha guardato solo quell'istante: altrove un pesce che nuota sembrerebbe due
                    strangers.add(m, if (q == same) here else emptyList(), { eyes.look(it, m.w, m.h) }) { t, f -> if (t.roams) photos.offer(STRANGER + t.id, f, m.w, m.h, m.fish, t.look) }
                    if (q == same && met.size < blind.size) met += blind.filter { moving(Shot(m.seq, m.w, m.h, m.fish.filter { f -> s.fish.none { Movers.same(it, f) } }), known.filter { it.id != FishStore.SMALL }, it) != null }
                }
                val now = System.currentTimeMillis()
                if (now - told > stayMs / 50) {
                    told = now; val (net, moving, school) = seen(tracks, strangers); val c = net.size + moving.size + school.first
                    if (c > count) { count = c; grown = now; job.progress("count", c) }
                    if (all > 0 && count + maxOf(0, met.size - moving.size) >= all && now - grown > stayMs * 3 / 10) break
                }
                job.pause(LOOK_PAUSE)
            }
        } finally {   // anche se interrotto: quel che si e' visto vale
            Log.i(TAG, "vasca $pid: $frames fotogrammi e $looks sguardi al movimento in ${(System.currentTimeMillis() - start) / 1000} s")
            if (exists(pid)) {
                record(pid, tracks, strangers, photos, job.live)
                FishStore.saw(pid, met)
            } else FishStore.clear(pid)   // cancellata mentre si guardava
            FishStore.clearTracks()
        }
    }

    /** I pesci dell'appello: visti dalla rete, solo dal movimento, e quanti piccoli in branco (con la foto di uno). */
    private fun seen(tracks: Tracks, strangers: Movers.Strangers): Triple<List<Tracks.Track>, List<Tracks.Track>, Pair<Int, Int?>> {
        val (n, best) = tracks.school(); val net = tracks.fish().map { it.first }
        val (one, more) = strangers.fish(net).partition { it.size >= tracks.edge }
        val shoal = strangers.shoal(tracks.edge, net)   // senza un branco, cio' che si muove di piccolo sono bolle e pezzi di pesce
        return Triple(tracks.together(), one, (if (shoal == 0) n else maxOf(n + more.size, shoal)) to (best?.id ?: more.firstOrNull()?.let { STRANGER + it.id }))
    }

    private fun record(pid: Int, tracks: Tracks, strangers: Movers.Strangers, photos: Portraits, whole: Boolean) {
        val (seen, moving, school) = seen(tracks, strangers); val (small, photo) = school
        val faces = Faces(eyes, pid); val who = seen.map { it.id } + moving.map { STRANGER + it.id }
        fun kin(i: Int, id: Int) = (listOf(Portrait.COVER) + Portrait.POSES).mapNotNull { faces.like(id, FishStore.trackPhoto(who[i], it)) }.maxOrNull()
        val ids = FishStore.record(pid, seen.map { it.look }, small, tracks.resting(), moving.map { it.look }, tracks.apart, ::kin) { eyes.look(it) }
        if (whole && tracks.edge > 0) FishStore.cut(pid, tracks.edge)
        ids.forEachIndexed { i, id -> if (id >= 0) photos.keep(pid, id, who[i], faces) }
        if (small > 0 && photo != null) photos.keep(pid, FishStore.SMALL, photo)
        spots().firstOrNull { it.id == pid }?.let { t -> FishStore.still(pid, tracks.still().map { CamPose.Pose(0, t.pan, t.tilt, CamPose.zoomFor(t.hfov).toDouble()).at(it.x / FRAME_W, it.y / FRAME_H) }) }
        if (!exists(pid)) FishStore.clear(pid)   // cancellata proprio adesso
        Log.i(TAG, "vasca $pid: ${seen.size} pesci dalla rete e ${moving.size} dal movimento (voci $ids), $small piccoli")
    }

    /** In primo piano vengono le foto migliori: mentre si segue il pesce [id] si tengono, se e' di sicuro lui. */
    private fun portray(photos: Portraits, faces: Faces, pid: Int, id: Int, b: Seen, w: Int, h: Int) {
        photos.offer(CLOSE, b, w, h, zoom = CamPose.ago(Recenter.DELAY).hfov); if (photos.keep(pid, id, CLOSE, faces)) changed()
    }

    /** Va all'acquario [pid], aspetta il pesce alla voce [id] e lo segue in primo piano. Se lo perde ricomincia, finche' l'utente non ferma. */
    fun find(pid: Int, id: Int): Boolean = find(pid, id, null)
    private fun find(pid: Int, id: Int, since: Int?): Boolean {
        val all = FishStore.fish(pid); if (!exists(pid) || all.none { it.id == id }) return false
        return work("ricerca-pesce", pid, since) { job ->
            job.progress("finding", id)
            val asked = System.currentTimeMillis(); val ok = job.go(pid, quick = true); val start = System.currentTimeMillis()
            val big = all.filter { it.id != FishStore.SMALL }; val looks = big.map { e -> e.looks.ifEmpty { listOfNotNull(thumb(pid, e.id)?.let { eyes.look(it) }) } }; val me = big.indexOfFirst { it.id == id }
            val blind = me >= 0 && big[me].blind; var met = 0
            val still = FishStore.still(pid); val tracks = Tracks(); var n = 0; var seq = -1L; var moved = -1L; var dark = false; var maybe: Seen? = null
            while (ok && System.currentTimeMillis() - start < findMs) {
                val near = maybe; if (near == null) n++
                dark = !dark && me >= 0 && !blind && System.currentTimeMillis() - start > findMs / 15 && tracks.recent().isEmpty()   // la rete non vede nessuno (luce viola): uno sguardo si' e uno no
                val shapes = blind || dark
                val s = (if (me < 0) job.shot(pid) else if (shapes) job.movers(pid) else if (near != null) job.near(pid, near) else job.shot(pid, fine = n % FINE_EVERY == 0)) ?: break
                if (s.seq == (if (shapes) moved else seq)) { job.pause(FIND_PAUSE); continue }
                if (shapes) moved = s.seq else seq = s.seq
                val spent = System.currentTimeMillis() - start
                var hit: Seen? = null; var guard: Look.Guard? = null
                if (me < 0) hit = s.fish.filter { maxOf(it.w, it.h) <= Roster.SMALL_MAX }.maxByOrNull { it.s }
                else if (shapes) { val f = moving(s, big, id); met = if (f == null) 0 else met + 1; if (met >= CONFIRM) hit = f }
                else {
                    val c = CamPose.now(); val fish = s.fish.filter { f -> still.none { Census.dist(it, c.at(f.x / s.w.toDouble(), f.y / s.h.toDouble())) < STILL_DEG } }
                    val here = tracks.add(fish, s.seq) { eyes.look(it, s.w, s.h) }; val all = tracks.recent(); val seen = all.map { it.look }; val now = seen.firstOrNull { it != null }
                    val p = pick(seen, looks.map { Look.nearest(it, now) }, me, spent); val f = p?.let { (i, _) -> here.firstOrNull { it.first === all[i] }?.second }
                    maybe = f   // da qui basta guardare lui
                    if (f != null && all[p.first].seen.size >= (if (p.second) CONFIRM else DOUBT)) {
                        hit = f; seen[p.first]?.let { mine -> guard = Look.Guard(mine, seen.filterIndexed { i, _ -> i != p.first }.filterNotNull()) }
                    }
                }
                if (hit != null) {
                    Log.i(TAG, "pesce $id trovato: ${start - asked} ms per arrivare, ${System.currentTimeMillis() - start} ms e $n sguardi")
                    val gd = guard; val f = hit; val photos = Portraits(eyes); val faces = Faces(eyes, pid)
                    synchronized(FishBook) {
                        job.check()
                        Tracker.start(f.x.toDouble() / s.w, f.y.toDouble() / s.h, s.seq, close = since == null || Tracker.mode == 1,
                            other = gd?.let { { b, w, h -> val l = eyes.live(b, w, h); it.other(l).also { no -> if (!no) portray(photos, faces, pid, id, b, w, h) } } }) { gen == job.g && find(pid, id, job.g) }
                    }
                    return@work
                }
                job.pause(FIND_PAUSE)
            }
            changed("notFound" to id)
        }
    }

    /**
     * Quale dei pesci [seen] e' la voce [me], e se e' chiaro. Si assegnano tutti insieme; se nessuno le somiglia
     * abbastanza (la luce cambia) si va per esclusione tra i pesci e le voci rimasti; infine va bene un gemello.
     */
    private fun pick(seen: List<DoubleArray?>, known: List<DoubleArray?>, me: Int, spent: Long): Pair<Int, Boolean>? {
        val mine = known[me]; val who = Look.assign(seen, known); var i = who.indexOf(me)
        fun like(k: Int, j: Int): Double { val a = seen[k]; val b = known[j]; return if (a == null || b == null) Look.KIN else Look.match(a, b) }
        if (i < 0 && spent >= KIN_MS) {
            val fish = seen.indices.filter { who[it] < 0 }; val left = known.indices.filter { it !in who }
            i = Look.assign(fish.map { seen[it] }, left.map { known[it] }, 0.5).indexOf(left.indexOf(me)).let { if (it < 0) -1 else fish[it] }
        }
        if (i < 0 && spent >= TWIN_MS && mine != null) i = seen.indices.filter { k -> like(k, me) >= Look.KIN && known.indices.all { like(k, it) <= like(k, me) + 0.02 } }.maxByOrNull { like(it, me) } ?: -1
        if (i < 0) return null
        val rival = maxOf(known.indices.filter { it != me }.maxOfOrNull { like(i, it) } ?: 0.0, seen.indices.filter { it != i }.maxOfOrNull { like(it, me) } ?: 0.0)
        return i to (like(i, me) - rival > CLEAR)
    }
}
