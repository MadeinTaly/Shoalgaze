package com.h96.hwstream

import java.util.stream.IntStream

/**
 * Sagome di cio' che si muove davanti alla camera ferma: serve per i pesci che la rete non conosce (pesce palla) o non
 * vede (luce viola). Lo sfondo e' la mediana delle ultime immagini, un pesce e' cio' che ne esce. Chi sta fermo per
 * tutto il tempo finisce nello sfondo e non si vede.
 */
internal class Movers {
    private class Pic(val seq: Long, val luma: FloatArray, val yuv: ByteArray?)
    private val all = ArrayDeque<Pic>()

    /** Lo sfondo, a luminosita' media 1: costa piu' di tutto il resto e cambia piano, vale per un secondo di immagini. */
    private class Back(val seq: Long, val of: FloatArray)
    @Volatile private var kept: Back? = null

    @Synchronized fun clear() { all.clear(); kept = null }
    /** Immagine [luma] ([Motion.W] x [Motion.H]) presa a camera ferma; chi muove la camera chiama [clear]. */
    @Synchronized fun add(seq: Long, luma: FloatArray, yuv: ByteArray? = null) {
        all.addLast(Pic(seq, luma, yuv)); if (all.size > KEEP) all.removeFirst()
        (all.size - 1 - WHOLE).let { i -> if (i >= 0) all[i] = Pic(all[i].seq, all[i].luma, null) }   // gli originali pesano: solo gli ultimi
    }

    /** L'ultima immagine intera, o la piu' vicina al fotogramma [seq], e le sagome che contiene, in px di un quadro [w] x [h]. */
    fun last(w: Int, h: Int, seq: Long? = null): Pair<Shot, ByteArray>? {
        val p = synchronized(this) { if (seq == null) all.lastOrNull() else all.filter { it.yuv != null }.minByOrNull { Math.abs(it.seq - seq) } } ?: return null
        return Shot(p.seq, w, h, at(p.seq, w, h)) to (p.yuv ?: return null)
    }

    /** Le immagini intere prese dopo il fotogramma [seq]. */
    @Synchronized fun since(seq: Long) = all.filter { it.yuv != null && it.seq > seq }.map { it.seq }

    /** Le sagome nell'immagine piu' vicina al fotogramma [seq]; nessuna se ce ne sono poche o e' lontana nel tempo. */
    fun at(seq: Long, w: Int, h: Int): List<Seen> {
        val pics = synchronized(this) { all.toList() }
        val now = pics.minByOrNull { Math.abs(it.seq - seq) } ?: return emptyList()
        if (pics.size < MIN || Math.abs(now.seq - seq) > NEAR) return emptyList()
        val last = pics.last().seq
        val back = kept?.takeIf { last - it.seq in 0..28 } ?: Back(last, back(pics.map { it.luma })).also { kept = it }
        return boxes(now.luma, back.of).map { (x0, y0, x1, y1) ->
            val kx = w.toFloat() / Motion.W; val ky = h.toFloat() / Motion.H
            Seen(-1, 0.5f, (x0 + x1 + 1) / 2f * kx, (y0 + y1 + 1) / 2f * ky, (x1 - x0 + 1) * kx, (y1 - y0 + 1) * ky)
        }
    }

    // la NPU aspetta che si finisca qui: righe su tutti i core
    private fun rows(f: (Int) -> Unit) = IntStream.range(0, H).parallel().forEach { f(it) }

    private fun back(all: List<FloatArray>): FloatArray {
        val gain = all.map { W * H / maxOf(1f, it.sum()) }; val o = FloatArray(W * H)   // esposizione automatica
        rows { y -> val v = FloatArray(all.size); for (i in y * W until (y + 1) * W) { for (k in v.indices) v[k] = all[k][i] * gain[k]; v.sort(); o[i] = v[v.size / 2] } }
        return o
    }

    private fun boxes(now: FloatArray, calm: FloatArray): List<IntArray> {
        val mean = now.sum() / (W * H); val back = FloatArray(W * H) { calm[it] * mean }; val on = BooleanArray(W * H)
        rows { y -> if (y in 1 until H - 1) for (x in 1 until W - 1) {
            var lo = Float.MAX_VALUE; var hi = -1f
            for (d in -1..1) for (e in -1..1) { val b = back[(y + d) * W + x + e]; if (b < lo) lo = b; if (b > hi) hi = b }
            val p = now[y * W + x]
            on[y * W + x] = maxOf(lo - p, p - hi) > 5 + 0.5f * (hi - lo)
        } }
        val n = on.count { it }
        if (n > W * H / 4) return emptyList()   // cambia tutto insieme: luce o camera, non pesci
        // gruppi di punti a non piu' di JOIN px: una coda staccata dal corpo e' dello stesso pesce
        val out = mutableListOf<IntArray>(); val todo = IntArray(n)
        for (s in on.indices) if (on[s]) {
            var end = 0; var i = 0; todo[end++] = s; on[s] = false
            val b = intArrayOf(W, H, 0, 0)
            while (i < end) {
                val x = todo[i] % W; val y = todo[i] / W; i++
                b[0] = minOf(b[0], x); b[1] = minOf(b[1], y); b[2] = maxOf(b[2], x); b[3] = maxOf(b[3], y)
                for (yy in maxOf(0, y - JOIN)..minOf(H - 1, y + JOIN)) for (xx in maxOf(0, x - JOIN)..minOf(W - 1, x + JOIN))
                    if (on[yy * W + xx]) { on[yy * W + xx] = false; todo[end++] = yy * W + xx }
            }
            if (end >= AREA && b[2] - b[0] < W * 0.6 && b[3] - b[1] < H * 0.6) out.add(b)
        }
        return out
    }

    /**
     * I pesci che la rete non vede, tra cio' che si muove durante un appello: chi va in giro per la vasca (una pianta
     * ondeggia sul posto) e non coincide con un pesce della rete.
     */
    class Strangers {
        val tracks = Tracks()
        private val known = HashMap<Tracks.Track, HashMap<Int, Seen>>()   // i pesci della rete: sguardo, dov'erano
        private val ours = LinkedHashSet<Tracks.Track>()
        private val shapes = mutableListOf<List<Seen>>()                 // sguardo -> tutte le sagome
        private var seq = -1L
        private val busy = IntArray(COLS * ROWS); private var shots = 0   // in quanti sguardi si muove qualcosa in ogni zona

        private fun zones(f: Seen) = (((f.y - f.h / 2) / ZONE).toInt().coerceIn(0, ROWS - 1)..((f.y + f.h / 2) / ZONE).toInt().coerceIn(0, ROWS - 1)).flatMap { r ->
            (((f.x - f.w / 2) / ZONE).toInt().coerceIn(0, COLS - 1)..((f.x + f.w / 2) / ZONE).toInt().coerceIn(0, COLS - 1)).map { r * COLS + it } }
        /** Sta dove si muove sempre qualcosa: e' un corallo nella corrente. Un pesce che fa un giro lungo [trip] puo' tornare sempre nello stesso angolo, ma da solo. */
        private fun sways(t: Tracks.Track, trip: Double): Boolean {
            val at = t.seen.values.map { zones(it) }; val own = IntArray(busy.size); if (trip > LONG * t.size) at.forEach { z -> z.forEach { own[it]++ } }
            return at.count { z -> z.count { busy[it] - own[it] > SWAY * shots } * 2 >= z.size } * 2 >= at.size
        }

        /** Le sagome di [s], coi pesci [net] che la rete vede nello stesso momento e i loro percorsi; [photo] riceve ogni sagoma. */
        fun add(s: Shot, net: List<Pair<Tracks.Track, Seen>>, look: (Seen) -> DoubleArray?, photo: (Tracks.Track, Seen) -> Unit) {
            if (s.seq == seq) return
            seq = s.seq; shots++; shapes.add(s.fish); s.fish.flatMap { zones(it) }.toSet().forEach { busy[it]++ }
            for ((t, f) in net) known.getOrPut(t) { HashMap() }[shots - 1] = f
            for ((t, f) in tracks.add(s.fish.filter { maxOf(it.w, it.h) in SIZE..BIG }, s.seq, look)) { ours.add(t); photo(t, f) }
        }

        /** Allo sguardo [i] la sagoma [f] e' del pesce visto in [at]? Se la rete l'ha perso un momento, stava a meta' strada tra prima e dopo. */
        private fun covers(at: Map<Int, Seen>, i: Int, f: Seen): Boolean {
            val a = (i downTo i - HOLE).firstOrNull { it in at } ?: return false; val b = (i..a + HOLE).firstOrNull { it in at } ?: return false
            val p = at[a]!!; val q = at[b]!!; val k = if (a == b) 0f else (i - a).toFloat() / (b - a)
            return Math.hypot((p.x + (q.x - p.x) * k - f.x).toDouble(), (p.y + (q.y - p.y) * k - f.y).toDouble()) < PIECE * maxOf(p.w, p.h, f.w, f.h)
        }

        /** Quelli visti insieme, come in [Tracks.together]: con la luce viola si somigliano tutti. [net]: i pesci che ha visto la rete. */
        fun fish(net: List<Tracks.Track> = emptyList()): List<Tracks.Track> = tracks.best(ours.filter { t ->
            fun span(v: (Seen) -> Float) = t.seen.values.let { a -> a.maxOf(v) - a.minOf(v) }.toDouble()
            fun with(at: Map<Int, Seen>) = t.seen.filter { (i, f) -> covers(at, i, f) }.keys
            t.seen.size >= SEEN && known.values.flatMap { with(it) }.toSet().size * 4 < t.seen.size && net.none { n -> known[n]?.let { at -> with(at).count { it in at } * 2 >= at.size } == true } &&
                Math.hypot(span { it.x }, span { it.y }).let { it > TRIP * t.size && !sways(t, it) }
        })

        /** In quanti posti diversi stanno le sagome [all]. */
        private fun apart(all: List<Seen>): Int {
            val todo = all.toMutableList(); var n = 0
            while (todo.isNotEmpty()) { n++; val near = ArrayDeque(listOf(todo.removeAt(0)))
                while (near.isNotEmpty()) { val a = near.removeFirst(); todo.filter { Math.hypot((it.x - a.x).toDouble(), (it.y - a.y).toDouble()) < HEAP }.let { todo.removeAll(it); near.addAll(it) } } }
            return n
        }

        /**
         * Quanti pesci sotto [edge] px si vedono insieme: in un branco si incrociano di continuo e uno per uno non si seguono. Non contano
         * i pezzi dei grandi, visti dalla rete ([net]) o dal movimento, ne' dove si muove sempre qualcosa. Su un branco di 8-10 contato a occhio: 9. Zero se non e' un branco: quello e' sparso
         * (mediana 4-5 posti diversi a sguardo), i pezzi di un pesce scuro stanno ammucchiati (1).
         */
        fun shoal(edge: Float, net: List<Tracks.Track>): Int {
            fun on(s: Seen, b: Seen) = Math.abs(s.x - b.x) < b.w * 0.55f + s.w / 2 && Math.abs(s.y - b.y) < b.h * 0.55f + s.h / 2
            fun zone(s: Seen) = (s.y / ZONE).toInt().coerceIn(0, ROWS - 1) * COLS + (s.x / ZONE).toInt().coerceIn(0, COLS - 1)
            val big = net.filter { it.size >= edge }.mapNotNull { known[it] }
            val small = shapes.map { l -> l.filter { s -> maxOf(s.w, s.h).let { it >= SIZE && it < edge } } }
            val often = IntArray(COLS * ROWS); small.forEach { l -> l.map(::zone).toSet().forEach { often[it]++ } }   // non [busy]: i grandi passano ovunque
            // dopo un blocco del video per 2 s manca lo sfondo e non si vede niente: quegli sguardi non dicono che il branco non c'e'
            val many = shapes.withIndex().filter { it.value.isNotEmpty() }.map { (i, all) ->
                val large = all.filter { maxOf(it.w, it.h) >= edge } + big.flatMap { at -> listOfNotNull((i downTo i - LAG).firstNotNullOfOrNull { at[it] }, (i..i + LAG).firstNotNullOfOrNull { at[it] }) }
                small[i].filter { s -> large.none { on(s, it) } && often[zone(s)] <= SWAY * shots }
            }
            val spots = many.map { apart(it) }.sortedDescending()
            return if (many.size < SEEN || spots[spots.size / 2] < SHOAL) 0 else many.map { it.size }.sortedDescending()[2]   // due sguardi possono sbagliare
        }

        private companion object {
            const val SIZE = 30f      // px su 1280
            const val BIG = 400f      // una persona davanti al vetro
            const val SEEN = 6        // sguardi
            const val SHOAL = 3       // posti diversi
            const val HEAP = 90f      // px entro cui due sagome possono essere dello stesso pesce
            const val LAG = 4         // sguardi tra due della rete: piu' indietro, un grande non sta piu' li'
            const val HOLE = 16       // sguardi in cui la rete puo' perdere un pesce: 6 s, ne fa uno ogni tre
            const val PIECE = 1.2     // lunghezze: di un discus si muovono solo i bordi, lontani dal suo centro; misurato su 8 appelli veri
            const val ZONE = 40f; const val COLS = 32; const val ROWS = 27   // px; fino a un quadro 1280 x 1080
            const val SWAY = 0.25f         // parte degli sguardi: misurato con fondo e pesci delle foto vere, coralli mossi fino a 14 px
            const val TRIP = 1.5      // lunghezze percorse
            const val LONG = 4.0      // lunghezze: un corallo passa da un ramo al vicino, non attraversa la vasca
        }
    }

    companion object {
        const val EVERY_MS = 400L
        /** Un pesce della rete e una sagoma sono lo stesso. */
        fun same(a: Seen, b: Seen) = Math.hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble()) < 0.8 * maxOf(a.w, a.h, b.w, b.h)
        private const val W = Motion.W; private const val H = Motion.H
        private const val WHOLE = 7      // quasi 3 s: la scansione della rete ne dura da uno a due e mezzo
        private const val KEEP = 15; private const val MIN = 5
        private const val NEAR = 15L     // fotogrammi, mezzo secondo
        private const val JOIN = 2
        private const val AREA = 10      // px su 320 di larghezza: un pesciolino

        /** Quello della camera vera, alimentato da [watch]. */
        val live = Movers()

        /** Tiene da parte un'immagine ogni [EVERY_MS] finche' qualcuno guarda e la camera e' ferma. */
        fun watch() = Thread {
            while (true) try {
                Thread.sleep(EVERY_MS)
                val c = CamPose.now(); val was = CamPose.ago(Recenter.DELAY + 0.3)   // anche l'immagine dev'essere ferma
                val still = CamPose.arrived() && Math.abs(c.pan - was.pan) < 0.1 && Math.abs(c.tilt - was.tilt) < 0.1 && Math.abs(c.zoom - was.zoom) < 50
                if (!still || !UvcNative.streaming || (StreamGate.idleMs() > 5000 && !StreamGate.kept())) { live.clear(); continue }
                val seq = UvcNative.seq(); val yuv = UvcNative.latestFrame() ?: continue
                Motion.luma(yuv, UvcNative.width(), UvcNative.height())?.let { live.add(seq, it, yuv) } ?: live.clear()
            } catch (_: InterruptedException) { return@Thread } catch (e: Exception) { live.clear() }
        }.apply { name = "movers"; isDaemon = true; start() }
    }
}
