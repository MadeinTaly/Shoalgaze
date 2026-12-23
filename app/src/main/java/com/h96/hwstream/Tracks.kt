package com.h96.hwstream

/**
 * Pesci seguiti da un fotogramma all'altro durante l'appello. Una sagoma che torna nello stesso identico
 * punto a distanza di secondi e' un oggetto (calamita, foglia): un pesce, anche quando riposa, non lo fa. Quanti pesci ci sono lo dicono quelli visti insieme: il tipo della rete non basta,
 * cambia idea sullo stesso pesce e chiama uguali pesci diversi.
 */
/** [cut]: sotto quanti px in questa vasca un pesce e' uno del branco, null = si decide dalle taglie che si vedono. */
internal class Tracks(private val cut: Float? = null) {
    class Track(val id: Int) {
        val seen = LinkedHashMap<Int, Seen>()   // fotogramma -> dov'era
        private val looks = mutableListOf<DoubleArray>()
        /** Va in giro: una foglia, anche se ondeggia, no. */
        val roams get() = seen.values.let { a -> Math.hypot((a.maxOf { it.x } - a.minOf { it.x }).toDouble(), (a.maxOf { it.y } - a.minOf { it.y }).toDouble()) > size }
        var best = 0f                           // score della foto gia' fatta
        lateinit var last: Seen; private set
        var lastAt = 0; private set
        var firstAt = 0; private set
        /** C'era: visto, o sfuggito alla rete tra due avvistamenti vicini. */
        fun around(i: Int) = i in firstAt..lastAt
        var sure = 0; private set               // avvistamenti veri, senza le risposte ripetute
        val look get() = if (looks.isEmpty()) null else Look.mean(looks)
        val size get() = seen.values.map { maxOf(it.w, it.h) }.sorted()[seen.size / 2]
        fun add(n: Int, f: Seen, l: DoubleArray?) { if (seen.isEmpty()) firstAt = n; seen[n] = f; last = f; lastAt = n; if (f.fresh) sure++; if (l != null && looks.size < 40) looks.add(l) }

        /** Dove sta di solito, e quanta parte del tempo ci sta. */
        val home: Seen get() { val x = seen.values.map { it.x }.sorted()[seen.size / 2]; val y = seen.values.map { it.y }.sorted()[seen.size / 2]
            return Seen(last.cls, last.s, x, y, size, size) }
        val fixed get() = seen.values.count { near(it, home) } >= 0.7 * seen.size
    }

    private val all = mutableListOf<Track>()
    private var n = 0
    /** Fotogrammi che devono essere d'accordo: in un appello lungo due soli capitano anche per sbaglio. */
    private val agree get() = maxOf(Roster.AGREE, n / 10)
    private val time = mutableListOf<Long>()   // numero del fotogramma della camera, 28 al secondo
    private var skip = 0L                      // la camera a volte si pianta e il numero riparte da zero: qui continua

    /** Aggiunge il fotogramma [frame] della camera; ritorna i percorsi visti qui, col loro pesce. */
    fun add(fish: List<Seen>, frame: Long = n * 28L, look: (Seen) -> DoubleArray? = { null }): List<Pair<Track, Seen>> {
        time.lastOrNull()?.let { if (frame + skip < it) skip = it + RESTART - frame }
        val seq = frame + skip
        val looks = fish.associateWith(look)
        val free = all.filter { n - it.lastAt <= GAP }.toMutableSet(); val was = free.associateWith { it.look }
        val reach = free.associateWith { REACH * ((seq - time[it.lastAt]) / PACE).coerceIn(1f, 3f) }
        val pairs = fish.flatMap { f -> free.map { t ->
            val far = Math.hypot((f.x - t.last.x).toDouble(), (f.y - t.last.y).toDouble()) / maxOf(f.w, f.h, t.last.w, t.last.h)
            val a = looks[f]; val b = was[t]; val odd = if (a == null || b == null) 0.0 else 1 - Look.match(a, b)
            // lontano da dov'era puo' essere lui solo se gli somiglia
            Triple(t, f, if (far < reach[t]!! && (far < REACH || odd < 1 - Look.KIN)) far / reach[t]!! * REACH + 3 * odd else 9.0) } }.filter { it.third < REACH + 0.5 }.sortedBy { it.third }
        val got = HashMap<Seen, Track>()
        for ((t, f, _) in pairs) if (t in free && f !in got) { free.remove(t); got[f] = t }
        val out = fish.map { f -> (got[f] ?: Track(all.size).also { all.add(it) }) to f }
        out.forEach { (t, f) -> t.add(n, f, looks[f]) }
        n++; time.add(seq)
        return out
    }

    /** I percorsi visti da poco: chi in un fotogramma manca puo' essere solo coperto. */
    fun recent(): List<Track> = all.filter { n - it.lastAt <= GAP }

    /**
     * I pesci da riconoscere uno per uno: quelli visti insieme nel fotogramma migliore, tanti quanti se ne sono visti in almeno
     * [agree] fotogrammi, piu' chi in quel fotogramma mancava ma ha un aspetto che nessuno di loro ha.
     */
    fun together(): List<Track> {
        return best(fish().filter { !it.second }.map { it.first })
    }

    /** Dei percorsi [big], quanti e quali sono pesci diversi. */
    fun best(big: List<Track>): List<Track> {
        // un percorso ogni tanto salta su un riflesso o su un sasso di tutt'altra taglia: li' il pesce non c'e'
        val there = big.associateWith { t -> val px = t.size; val at = t.seen.filterValues { maxOf(it.w, it.h) in px * 0.5f..px * 1.7f }.keys.toList()
            if (at.size < MIN) emptySet() else at.toSet() + at.zipWithNext().filter { (a, b) -> b - a <= GAP }.flatMap { (a, b) -> a..b } }
        val frames = (0 until n).map { i -> big.filter { i in there[it]!! } }
        val count = frames.map { it.size }.sortedDescending().getOrNull(agree - 1) ?: 0
        val best = frames.filter { it.size >= count }.maxByOrNull { f -> f.sumOf { it.seen.size } }?.sortedByDescending { it.seen.size }?.take(count).orEmpty().toMutableList()
        for (t in big.sortedByDescending { it.seen.size }) if (t !in best && t.roams && t.sure >= 2 * MIN) t.look?.let { l ->
            if (best.all { b -> b.look?.let { Look.match(it, l) < Look.KIN } == true }) best.add(t) }
        apart = best.size - count
        return best
    }

    /** Quanti, in fondo all'ultimo [best], ci sono solo per l'aspetto: mai visti insieme agli altri. */
    var apart = 0; private set

    /** I piccoli tra pesci ben piu' grandi, che si contano soltanto: quanti insieme, e quello visto meglio. */
    fun school(): Pair<Int, Track?> {
        val small = fish().filter { it.second }.map { it.first }
        return ((0 until n).map { i -> small.count { it.around(i) } }.sortedDescending().getOrNull(agree - 1) ?: 0) to small.maxByOrNull { it.best }
    }

    /** Il confine usato. */
    var edge = cut ?: 0f; private set

    /** Ogni pesce, e se e' del branco dei piccoli. */
    fun fish(): List<Pair<Track, Boolean>> {
        val all = all.filter { it.sure >= MIN && !isStill(it) }.ifEmpty { return emptyList() }
        // la taglia tipica e' dei grandi, anche se i piccoli sono di piu'; una foglia gigante non conta
        val by = all.filter { it.roams }.ifEmpty { all }.sortedBy { it.size }; val half = by.sumOf { it.size.toDouble() * it.size * it.seen.size } / 2; var s = 0.0
        val usual = by.first { s += it.size.toDouble() * it.size * it.seen.size; s >= half }.size
        edge = cut ?: minOf(Roster.SMALL_MAX, usual * 0.5f)
        return all.filter { it.roams || it.size in usual * 0.5f..usual * 1.7f }.map { it to (it.size < edge) }
    }

    /** Gli aspetti di chi e' rimasto sempre fermo: oggetti, o pesci che dormono. */
    fun resting(): List<DoubleArray> = all.filter { it.sure >= MIN && isStill(it) }.mapNotNull { it.look }

    /** Gli oggetti fermi scambiati per pesci. */
    fun still(): List<Seen> = all.filter { isStill(it) }.map { it.home }.fold(emptyList()) { l, f -> if (l.any { near(it, f) }) l else l + f }

    private fun isStill(t: Track): Boolean {
        if (!t.fixed) return false
        val h = t.home; val here = all.flatMap { o -> o.seen.filter { (_, f) -> near(f, h) && maxOf(f.w, f.h) in h.w * 0.8f..h.w * 1.25f }.keys }
        return here.toSet().size >= 3 && time[here.max()] - time[here.min()] >= STILL_SPAN
    }

    private companion object {
        const val MIN = 4        // fotogrammi in cui va visto
        const val STILL_SPAN = 6 * 28L // fotogrammi della camera (6 s) tra la prima e l'ultima volta nello stesso punto
        fun near(a: Seen, b: Seen) = Math.hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble()) <= 12
        const val RESTART = 3 * 28L // quanto dura fermo il video prima di ripartire
        const val GAP = 4        // fotogrammi in cui puo' sparire dietro qualcosa
        const val REACH = 1.5    // spostamento massimo in [PACE], in lunghezze di pesce
        const val PACE = 14f     // fotogrammi della camera, mezzo secondo: con la scansione intera ne passano 20-40
    }
}
