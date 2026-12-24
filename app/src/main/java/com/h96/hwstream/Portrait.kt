package com.h96.hwstream

import java.io.File

/** Quanto e' bella la foto di un pesce, e da che parte lo mostra. Solo calcolo: si prova in PortraitTest. */
internal object Portrait {
    const val COVER = "c"                                          // la foto dell'elenco
    const val SIDE = "a"; const val OTHER = "b"; const val FRONT = "f"   // un fianco, l'altro, di fronte
    const val PROFILE = "p"                                        // di fianco, ma non si capisce quale
    val POSES = listOf(SIDE, OTHER, FRONT)

    /** Da copertina si vuole un profilo; null = non si sa ancora com'e' fatto. */
    fun weight(pose: String?) = when (pose) { SIDE, OTHER -> 1f; PROFILE -> 0.9f; else -> 0.5f }

    /**
     * Quanti dettagli si distinguono lungo il pesce [f] nel fotogramma YUY2 [w] x [h]: lunghezza per nitidezza dei contorni.
     * Vale meno se e' spento o bruciato, tagliato dal bordo o con addosso un altro di [others].
     */
    fun score(yuv: ByteArray, w: Int, h: Int, f: Seen, others: List<Seen> = emptyList()): Float {
        if (yuv.size != w * h * 2) return 0f
        val x0 = (f.x - f.w / 2).toInt().coerceIn(1, w - 2); val x1 = (f.x + f.w / 2).toInt().coerceIn(x0, w - 2)
        val y0 = (f.y - f.h / 2).toInt().coerceIn(1, h - 2); val y1 = (f.y + f.h / 2).toInt().coerceIn(y0, h - 2)
        val luma = IntArray(256); val edge = IntArray(512); var n = 0
        fun at(x: Int, y: Int) = yuv[(y * w + x) * 2].toInt() and 255
        for (y in y0..y1) for (x in x0..x1) {
            val dx = (x - f.x) / f.w; val dy = (y - f.y) / f.h
            if (dx * dx + dy * dy > 0.25f) continue   // l'ovale nel riquadro: gli angoli sono sfondo
            luma[at(x, y)]++; edge[maxOf(Math.abs(at(x + 1, y) - at(x - 1, y)), Math.abs(at(x, y + 1) - at(x, y - 1)))]++; n++
        }
        if (n < 50) return 0f
        fun top(a: IntArray, q: Double): Int { var s = 0; return a.indices.first { s += a[it]; s >= q * n } }
        val range = top(luma, 0.95) - top(luma, 0.05)
        val sharp = top(edge, 0.95) / maxOf(24f, range.toFloat())
        val burnt = (250..255).sumOf { luma[it] } / n.toFloat()
        val half = maxOf(f.w, f.h) * 0.6f
        val cut = f.x - half < 0 || f.x + half > w || f.y - half < 0 || f.y + half > h
        val crowd = others.any { it !== f && Math.abs(it.x - f.x) < half + it.w / 2 && Math.abs(it.y - f.y) < half + it.h / 2 }
        return maxOf(f.w, f.h) * sharp * Math.sqrt(minOf(1.0, range / 100.0)).toFloat() * (1 - burnt) * (if (cut) 0.5f else 1f) * (if (crowd) 0.4f else 1f)
    }

    /** Dove sta ogni colore nel riquadro di [f]: [COLS] x [ROWS] caselle di Y, U e V, senza la media. */
    fun layout(yuv: ByteArray, w: Int, h: Int, f: Seen): FloatArray? {
        if (yuv.size != w * h * 2) return null
        val o = FloatArray(COLS * ROWS * 3); val step = 6
        for (r in 0 until ROWS) for (c in 0 until COLS) for (d in 0 until step) for (e in 0 until step) {
            val x = (f.x + ((c + (e + 0.5f) / step) / COLS - 0.5f) * f.w).toInt().coerceIn(0, w - 1); val y = (f.y + ((r + (d + 0.5f) / step) / ROWS - 0.5f) * f.h).toInt().coerceIn(0, h - 1)
            val i = (y * w + x) * 2; val k = (y * w + (x and 1.inv())) * 2; val at = (r * COLS + c) * 3
            o[at] += (yuv[i].toInt() and 255).toFloat(); o[at + 1] += (yuv[k + 1].toInt() and 255).toFloat(); o[at + 2] += (yuv[k + 3].toInt() and 255).toFloat()
        }
        for (k in 0..2) { val m = (k until o.size step 3).map { o[it] }.average().toFloat(); for (i in k until o.size step 3) o[i] = (o[i] - m) / (step * step) }
        return o
    }

    private fun like(a: FloatArray, b: FloatArray, mirror: Boolean): Double { var ab = 0.0; var aa = 1e-6; var bb = 1e-6
        for (i in a.indices) { val c = i / 3 % COLS; val v = b[if (mirror) i + (COLS - 1 - 2 * c) * 3 else i]; ab += a[i] * v; aa += a[i] * a[i]; bb += v * v }
        return ab / Math.sqrt(aa * bb) }
    /** Quanto il pesce [b] sta girato come [a] piu' che dalla parte opposta: da 2 a -2. */
    fun turned(a: FloatArray, b: FloatArray): Double = like(a, b, false) - like(a, b, true)

    /** Cio' che si riconosce in una foto: colori e dove stanno. */
    class Sketch(val look: DoubleArray, val layout: FloatArray?)

    /**
     * Lo stesso pesce in due foto con la stessa luce, sulla scala di [Look.match]: sopra [Look.KIN] e' lui. I soli colori non bastano, la
     * foschia li avvicina tutti. Misurato su marina e discus: lui 0,76-1,08, un altro fino a 0,72.
     */
    fun kin(a: Sketch, b: Sketch): Double { val c = Look.match(a.look, b.look)
        return 0.2 + (c + if (a.layout == null || b.layout == null) c else maxOf(like(a.layout, b.layout, false), like(a.layout, b.layout, true))) / 2 }

    /** Il pesce in una foto ritagliata da [FishEyes.photo], larga [w] e alta [h]: sta al centro. */
    fun inside(w: Int, h: Int) = (maxOf(w, h) / 1.3f).let { Seen(0, 1f, w / 2f, h / 2f, it, it * 0.6f) }

    /** Le pose di un pesce seguito nel tempo. I due fianchi sono l'uno lo specchio dell'altro: il primo visto e' [SIDE]. */
    class Poses {
        private val long = mutableListOf<Double>(); private val ratio = mutableListOf<Double>()
        /** Com'e' fatto il fianco [SIDE]. */
        var side: FloatArray? = null; private set
        /** Il pesce e' largo [w] e alto [h], coi colori disposti come [layout]; null = e' presto, o non e' lui. */
        fun add(w: Double, h: Double, layout: FloatArray?): String? {
            long.add(maxOf(w, h)); ratio.add(w / h); if (long.size > KEEP) { long.removeAt(0); ratio.removeAt(0) }
            if (long.size < SEEN) return null
            val l = long.sorted()[long.size / 2]; val r = ratio.sorted()[ratio.size * 9 / 10]   // di profilo e' il piu' lungo che si vede
            if (w < 0.55 * l && h > 0.6 * l / r && h < 1.2 * l / r) return FRONT
            if (w !in 0.8 * l..1.6 * l || layout == null) return null
            val s = side ?: layout.also { side = it }; val t = turned(s, layout)
            return if (t > CLEAR) SIDE else if (t < -CLEAR) OTHER else PROFILE
        }
        private companion object { const val SEEN = 5; const val KEEP = 40; const val CLEAR = 0.15 }
    }

    const val COLS = 8; const val ROWS = 4
}

/** Le foto candidate dei pesci che si stanno guardando: per ogni posa resta la piu' bella. */
internal class Portraits(private val eyes: FishEyes) {
    private val poses = HashMap<Int, Portrait.Poses>()
    private val best = HashMap<Int, HashMap<String, Float>>()   // percorso -> posa -> foto

    /** Il pesce [f] del percorso [track], che di solito ha l'aspetto [usual], nel quadro [w] x [h]; [zoom]: gradi del quadro, se cambiano. */
    fun offer(track: Int, f: Seen, w: Int, h: Int, others: List<Seen> = emptyList(), usual: DoubleArray? = null, zoom: Double = 1.0) {
        val look = eyes.look(f, w, h)
        if (look != null && usual != null && Look.match(look, usual) < Look.KIN) return   // il percorso e' saltato su un altro
        val pose = poses.getOrPut(track) { Portrait.Poses() }.add(f.w * zoom / w, f.h * zoom / w, eyes.layout(f, w, h))
        val s = maxOf(0.01f, eyes.beauty(f, w, h, others)); val mine = best.getOrPut(track) { HashMap() }
        fun take(name: String, v: Float) { if (v > (mine[name] ?: 0f) * BETTER) { mine[name] = v; FishStore.shootTrack(track, name) { eyes.photo(it, f, w, h) } } }
        take(Portrait.COVER, s * Portrait.weight(pose)); if (pose in Portrait.POSES) take(pose!!, s)
    }

    /** Le foto del percorso [track] vanno alla voce [id], dove sono piu' belle di quelle che ha e mostrano lui: con [faces] si guarda, senza si sa gia'. Vero se ne e' cambiata una. */
    fun keep(pid: Int, id: Int, track: Int, faces: Faces? = null): Boolean {
        val got = best[track].orEmpty().filter { faces == null || faces.isHim(id, FishStore.trackPhoto(track, it.key)) }
        FishStore.rate(pid, id) { eyes.beauty(it) }
        var new = got[Portrait.COVER]?.let { FishStore.keepPhoto(pid, id, track, Portrait.COVER, it) } == true
        if (id == FishStore.SMALL || got.none { it.key != Portrait.COVER }) return new
        val swap = poses[track]?.side?.let { FishStore.side(pid, id, it) } == true
        for ((name, p) in got) if (name != Portrait.COVER)
            new = FishStore.keepPhoto(pid, id, track, name, p, if (!swap || name == Portrait.FRONT) name else if (name == Portrait.SIDE) Portrait.OTHER else Portrait.SIDE) || new
        return new
    }

    companion object { const val BETTER = 1.1f }   // per poco non vale la pena cambiarla
}

/** I pesci di una vasca riconosciuti dalle foto in elenco: gli aspetti imparati col tempo si mescolano, le foto no. */
internal class Faces(private val eyes: FishEyes, pid: Int) {
    private val known = FishStore.fish(pid).filter { it.id != FishStore.SMALL }.associate { e -> e.id to FishStore.photos(pid, e.id).mapNotNull(eyes::sketch) }
    /** Voci che anche in foto si somigliano (i discus): a guardarle ci si sbaglia, e una foto messa al pesce sbagliato poi li confonde di piu'. */
    private val twins = known.keys.filter { a -> known.any { (b, l) -> b != a && l.any { x -> known[a]!!.any { Portrait.kin(it, x) >= Look.KIN } } } }.toSet()
    private val seen = HashMap<Pair<File, Long>, Portrait.Sketch?>()   // inseguendo, la foto di prova cambia sotto lo stesso nome

    /** Quanto la foto [f] somiglia alla voce [id]; null se manca una delle due. */
    fun like(id: Int, f: File?): Double? = f?.let { seen.getOrPut(it to it.lastModified()) { eyes.sketch(it) } }?.let { s -> known[id]?.maxOfOrNull { Portrait.kin(it, s) } }
    /** Nel dubbio no: meglio nessuna foto nuova che quella di un altro. */
    fun isHim(id: Int, f: File?): Boolean {
        val mine = like(id, f) ?: return known[id].isNullOrEmpty()
        return id !in twins && mine >= Look.KIN && known.keys.all { it == id || (like(it, f) ?: 0.0) < mine - CLEAR }
    }
    private companion object { const val CLEAR = 0.1 }   // misurato su foto etichettate a mano: tra discus, sotto, ci si scambia
}
