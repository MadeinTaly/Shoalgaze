package com.h96.hwstream

/**
 * L'aspetto di un pesce: quali colori ha e quanto sono chiari, nell'ovale al centro del riquadro. Misurato su 70
 * foto di 5 discus: visti piu' volte e assegnati insieme ([assign]) si riconoscono 9 volte su 10; un arancione e uno
 * a righe non si confondono quasi mai ([KIN]), due a righe tra loro si'.
 *
 * Tutto questo a parita' di luce: dal bianco del giorno al viola della sera si indovina a caso (5 su 19). Percio' un
 * aspetto porta con se' la luce della vasca, e i colori anche ripuliti da quella: con la stessa luce si confrontano
 * i veri, altrimenti i ripuliti (14 su 19).
 */
internal object Look {
    const val KIN = 0.75     // sotto, e' di sicuro un altro pesce (altri: mediana 0,58; lo stesso: 0,97)
    const val SIZE = 40      // lato del campione, px
    private const val N = 5
    private const val BINS = N * N * N            // i colori veri, poi altrettanti ripuliti, poi R/G e B/G della luce
    private const val SAME_LIGHT = 0.12

    /** Media di R, G e B in tutta l'inquadratura, senza gli estremi. */
    fun light(px: IntArray): DoubleArray = DoubleArray(3) { k ->
        val v = IntArray(px.size) { px[it] shr (16 - 8 * k) and 255 }.sorted(); v.subList(v.size / 10, v.size * 9 / 10).average().coerceAtLeast(8.0) }

    fun sameLight(a: DoubleArray, b: DoubleArray) = a.size <= 2 * BINS || b.size <= 2 * BINS || gap(a, b) < SAME_LIGHT
    private fun gap(a: DoubleArray, b: DoubleArray) = (0..1).sumOf { Math.abs(Math.log(a[2 * BINS + it] / b[2 * BINS + it])) }

    /** Tra gli aspetti dello stesso pesce [all], quello con la luce piu' vicina a [now]. */
    fun nearest(all: List<DoubleArray>, now: DoubleArray?): DoubleArray? =
        if (now == null || now.size <= 2 * BINS) all.lastOrNull() else all.minByOrNull { if (it.size <= 2 * BINS) 9.0 else gap(it, now) }

    /** Aggiunge [now] agli aspetti [all] dello stesso pesce: si fonde con quello della stessa luce, se c'e'. */
    fun learn(all: List<DoubleArray>, now: DoubleArray?): List<DoubleArray> {
        if (now == null) return all
        val same = nearest(all, now)?.takeIf { it.size == now.size && sameLight(it, now) } ?: return (all + now).takeLast(6)
        return all.map { if (it === same) mean(listOf(it, it, now)) else it }
    }

    /** Dal riquadro [px] (ARGB, [SIZE] x [SIZE]), con la luce [light] della vasca se si sa. */
    fun of(px: IntArray, light: DoubleArray? = null): DoubleArray = bins(px, doubleArrayOf(1.0, 1.0, 1.0), 1.0).let {
        if (light == null) it else it + bins(px, DoubleArray(3) { k -> 90 / light[k] }, 0.25) + doubleArrayOf(light[0] / light[1], light[2] / light[1]) }

    /** [gain] per canale, [lum] quanto pesa la luminosita'. */
    private fun bins(px: IntArray, gain: DoubleArray, lum: Double): DoubleArray {
        val o = DoubleArray(BINS); var tot = 0.0
        for (y in 0 until SIZE) for (x in 0 until SIZE) {
            val dx = (x + 0.5) / SIZE - 0.5; val dy = (y + 0.5) / SIZE - 0.5
            if (dx * dx + dy * dy > 0.045) continue
            val p = px[y * SIZE + x]; val r = (p shr 16 and 255) / 255.0 * gain[0]; val g = (p shr 8 and 255) / 255.0 * gain[1]; val b = (p and 255) / 255.0 * gain[2]
            val l = 0.3 * r + 0.59 * g + 0.11 * b
            val v = doubleArrayOf(0.5 + (l - 0.5) * lum, 0.5 + (r - l) * 1.2, 0.5 + (b - l) * 1.2)
            // ogni pixel si divide tra le caselle vicine: un filo di luce in piu' non cambia casella di colpo
            val lo = IntArray(3); val fr = DoubleArray(3)
            for (k in 0..2) { val z = v[k].coerceIn(0.0, 1.0) * (N - 1); lo[k] = z.toInt().coerceAtMost(N - 2); fr[k] = z - lo[k] }
            for (c in 0..7) {
                var w = 1.0; var i = 0
                for (k in 0..2) { val up = c shr k and 1; w *= if (up == 1) fr[k] else 1 - fr[k]; i = i * N + lo[k] + up }
                o[i] += w; tot += w
            }
        }
        return DoubleArray(o.size) { o[it] / tot }
    }

    /** 1 = identici, 0 = nessun colore in comune. */
    fun match(a: DoubleArray, b: DoubleArray): Double {
        val from = if (sameLight(a, b)) 0 else BINS
        return (from until from + minOf(a.size, b.size, BINS)).sumOf { Math.sqrt(a[it] * b[it]) }
    }

    fun mean(all: List<DoubleArray>) = DoubleArray(all[0].size) { i -> all.sumOf { it[i] } / all.size }

    /** Si segue ancora lui? [mine] e [others] sono gli aspetti visti all'aggancio; solo confronti relativi, luce e zoom cambiano i punteggi. */
    class Guard(private val mine: DoubleArray, private val others: List<DoubleArray>) {
        private var sure = false; private var odd = 0
        /** Vero se un altro pesce somiglia nettamente di piu' per 3 sguardi di fila. */
        fun other(a: DoubleArray?): Boolean {
            val o = others.maxOfOrNull { match(a ?: return false, it) } ?: return false; val m = match(a!!, mine)
            if (m >= o) sure = true
            odd = if (sure && o > m + 0.15) odd + 1 else 0
            return odd >= 3
        }
    }

    /** Un pixel YUV della camera come lo mostrerebbe la foto JPEG (gamma piena). */
    fun rgb(y: Int, u: Int, v: Int): Int {
        fun c(x: Double) = x.toInt().coerceIn(0, 255)
        return (255 shl 24) or (c(y + 1.402 * (v - 128)) shl 16) or (c(y - 0.344 * (u - 128) - 0.714 * (v - 128)) shl 8) or c(y + 1.772 * (u - 128))
    }

    /**
     * Chi e' chi: per ogni pesce [seen] l'indice in [known], -1 se nessuno gli somiglia almeno [floor]. Tutti insieme: un
     * pesce noto va a uno solo, e vince la combinazione migliore. Aspetto null = sconosciuto, puo' essere chiunque.
     */
    fun assign(seen: List<DoubleArray?>, known: List<DoubleArray?>, floor: Double = KIN): IntArray = assign(seen.size, known.size, floor) { i, j ->
        val a = seen[i]; val b = known[j]; if (a == null || b == null) maxOf(KIN, floor) else match(a, b) }

    /** Lo stesso con una somiglianza qualsiasi [like] tra [n] pesci visti e [m] noti. */
    fun assign(n: Int, m: Int, floor: Double, like: (Int, Int) -> Double): IntArray {
        val gain = Array(n) { i -> DoubleArray(m) { j -> like(i, j).let { if (it >= floor) it else 0.0 } } }
        // metodo ungherese; le colonne oltre [m] sono "nessuno", a guadagno zero
        val u = DoubleArray(n + 1); val v = DoubleArray(m + n + 1); val row = IntArray(m + n + 1)
        for (i in 1..n) {
            row[0] = i; var j0 = 0
            val low = DoubleArray(m + n + 1) { Double.MAX_VALUE }; val from = IntArray(m + n + 1); val done = BooleanArray(m + n + 1)
            do {
                done[j0] = true; val r = row[j0]; var step = Double.MAX_VALUE; var j1 = 0
                for (j in 1..m + n) if (!done[j]) {
                    val c = -(if (j <= m) gain[r - 1][j - 1] else 0.0) - u[r] - v[j]
                    if (c < low[j]) { low[j] = c; from[j] = j0 }
                    if (low[j] < step) { step = low[j]; j1 = j }
                }
                for (j in 0..m + n) if (done[j]) { u[row[j]] += step; v[j] -= step } else low[j] -= step
                j0 = j1
            } while (row[j0] != 0)
            while (j0 != 0) { val p = from[j0]; row[j0] = row[p]; j0 = p }
        }
        return IntArray(n) { -1 }.also { who -> for (j in 1..m) if (row[j] > 0 && gain[row[j] - 1][j - 1] > 0) who[row[j] - 1] = j - 1 }
    }
}
