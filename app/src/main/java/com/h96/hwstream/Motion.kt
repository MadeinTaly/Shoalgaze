package com.h96.hwstream

/**
 * Dove qualcosa si muove davanti a una camera ferma: in una stanza vuota sono i pesci. Un pixel conta solo se
 * esce dai valori che aveva attorno 2 fotogrammi prima, con margine legato al contrasto: cosi' tremolii e
 * messa a fuoco sui bordi non contano. Taratura misurata in stanza: vasche 11-103, mobili 0-7.
 */
internal class Motion {
    class Found(val score: Double, val x: Double, val y: Double, val w: Double = 0.0, val h: Double = 0.0)   // centro e misure in quote di quadro, 0..1

    private val old = ArrayDeque<FloatArray>()
    private val hit = IntArray(CW * CH)
    private var used = 0

    /** Fotogramma di luminanza [W] x [H]. */
    fun add(f: FloatArray) {
        old.addLast(f)
        if (old.size <= BACK) return
        val p = old.removeFirst()
        val gain = p.sum() / maxOf(1f, f.sum())        // esposizione automatica
        val c = IntArray(CW * CH)
        for (y in 1 until H - 1) for (x in 1 until W - 1) {
            var lo = Float.MAX_VALUE; var hi = -1f
            for (d in -1..1) for (e in -1..1) { val v = p[(y + d) * W + x + e]; if (v < lo) lo = v; if (v > hi) hi = v }
            val v = f[y * W + x] * gain
            if (maxOf(lo - v, v - hi) > 3 + 0.5f * (hi - lo)) c[y / 10 * CW + x / 10]++
        }
        if (c.count { it >= 2 } > c.size / 5) return   // cambia tutto insieme: luce o camera, non pesci
        used++
        for (k in c.indices) if (c[k] >= 2) hit[k]++
    }

    /** Movimento per cella oltre il rumore, su 20 confronti; [mine] esclude le celle che non interessano. */
    private fun heat(mine: (Double, Double) -> Boolean) = DoubleArray(CW * CH) { k ->
        if (used < 5 || !mine((k % CW + 0.5) / CW, (k / CW + 0.5) / CH)) 0.0 else maxOf(0.0, hit[k] * 20.0 / used - 3)
    }

    /** Zone con movimento, dalla piu' forte; ognuna grande al piu' mezzo quadro. */
    fun spots(min: Double, mine: (Double, Double) -> Boolean = { _, _ -> true }): List<Found> {
        val h = heat(mine); val out = mutableListOf<Found>()
        while (out.size < 4) {
            var best = 0.0; var bx = 0; var by = 0
            for (y in 0..CH - WH) for (x in 0..CW - WW) {
                var s = 0.0; for (d in 0 until WH) for (e in 0 until WW) s += h[(y + d) * CW + x + e]
                if (s > best) { best = s; bx = x; by = y }
            }
            if (best < min) break
            // centro dell'estensione, non del punto piu' mosso: i pesci stanno spesso tutti da un lato
            val on = (0 until WH * WW).map { it % WW + bx to it / WW + by }.filter { (x, y) -> h[y * CW + x] > 0 }
            out.add(Found(best, (on.minOf { it.first } + on.maxOf { it.first } + 1) / 2.0 / CW, (on.minOf { it.second } + on.maxOf { it.second } + 1) / 2.0 / CH))
            for (d in 0 until WH) for (e in 0 until WW) h[(by + d) * CW + bx + e] = 0.0
        }
        return out
    }

    /** Centro di tutto il movimento del quadro, tra il 5% e il 95% per non seguire celle isolate; null se quasi fermo. */
    fun center(min: Double, mine: (Double, Double) -> Boolean): Found? {
        val h = heat(mine); val tot = h.sum()
        if (tot < min) return null
        fun span(n: Int, w: (Int) -> Double): Pair<Double, Double> {
            var s = 0.0; var lo = -1; var hi = 0
            for (i in 0 until n) { s += w(i); if (lo < 0 && s >= 0.05 * tot) lo = i; if (s < 0.95 * tot) hi = i + 1 }
            val end = minOf(hi, n - 1) + 1
            return (lo + end) / 2.0 / n to (end - lo).toDouble() / n
        }
        val x = span(CW) { x -> (0 until CH).sumOf { h[it * CW + x] } }; val y = span(CH) { y -> (0 until CW).sumOf { h[y * CW + it] } }
        return Found(tot, x.first, y.first, x.second, y.second)
    }

    companion object {
        private const val LINE = 0.55   // quota del bordo che deve cambiare nello stesso verso: vetri 0,6-0,95, rocce e piante sotto

        /** I vetri ai lati dei pesci, che stanno tra [x0] e [x1] e tra [y0] e [y1] (quote di quadro): la prima linea dritta quasi verticale verso l'esterno, null se non si vede. */
        fun sides(f: FloatArray, x0: Double, x1: Double, y0: Double, y1: Double): Pair<Double?, Double?> {
            val mid = (y0 + y1) / 2; val tall = maxOf(0.3, y1 - y0) / 2
            val top = ((mid - tall) * H).toInt().coerceIn(0, H - 1); val end = ((mid + tall) * H).toInt().coerceIn(top + 1, H)
            val line = DoubleArray(W)
            for (tilt in -8..8) for (x in 3 until W - 3) {
                var s = 0.0; var n = 0
                for (y in top until end) {
                    val p = x + Math.round(tilt * 0.015 * (y - (top + end) / 2)).toInt(); if (p < 2 || p >= W - 2) continue
                    val i = y * W + p; val step = (f[i + 1] + f[i + 2] - f[i - 1] - f[i - 2]) / 2
                    s += (step / (10 + (f[i + 1] + f[i - 1]) / 8)).coerceIn(-1f, 1f); n++
                }
                if (n > (end - top) * 0.8) line[x] = maxOf(line[x], Math.abs(s / n))
            }
            fun at(xs: IntProgression) = xs.firstOrNull { it in 3 until W - 3 && line[it] > LINE && line[it] >= line[it - 1] && line[it] >= line[it + 1] }?.let { (it + 0.5) / W }
            return at((x0 * W).toInt() downTo 3) to at((x1 * W).toInt() until W - 3)
        }

        /**
         * Di quanto [b] e' spostata rispetto ad [a], in quote di quadro, e quanto si somigliano (fino a 1). Dai contorni: la luce puo'
         * essere cambiata. Misurato su tre vasche: la stessa 0,39-0,67 anche a giorni di distanza, un'altra al massimo 0,18.
         */
        fun shift(a: FloatArray, b: FloatArray): Triple<Double, Double, Double> {
            val w = W / 2; val h = H / 2
            fun edges(f: FloatArray): FloatArray {
                val s = FloatArray(w * h) { val i = it / w * 2 * W + it % w * 2; (f[i] + f[i + 1] + f[i + W] + f[i + W + 1]) / 4 }
                val e = FloatArray(w * h) { val x = it % w; val y = it / w
                    if (x == 0 || y == 0 || x == w - 1 || y == h - 1) 0f else minOf(40f, Math.abs(s[it + 1] - s[it - 1]) + Math.abs(s[it + w] - s[it - w])) }
                val m = e.average().toFloat(); return FloatArray(e.size) { e[it] - m }
            }
            val p = edges(a); val q = edges(b); var best = Triple(0.0, 0.0, 0.0)
            for (dy in -h / 6..h / 6) for (dx in -w / 4..w / 4) {
                var ab = 0f; var aa = 1f; var bb = 1f
                for (y in maxOf(0, -dy) until minOf(h, h - dy)) for (x in maxOf(0, -dx) until minOf(w, w - dx)) {
                    val u = p[y * w + x]; val v = q[(y + dy) * w + x + dx]; ab += u * v; aa += u * u; bb += v * v }
                val like = ab / Math.sqrt(aa.toDouble() * bb)
                if (like > best.third) best = Triple(dx.toDouble() / w, dy.toDouble() / h, like)
            }
            return best
        }

        const val W = 320; const val H = 180
        private const val BACK = 2
        private const val CW = 32; private const val CH = 18
        private const val WW = 24; private const val WH = 12

        /** Luminanza ridotta a [W] x [H] da un fotogramma YUY2 16:9; null se le misure non tornano. */
        fun luma(yuv: ByteArray, w: Int, h: Int): FloatArray? {
            val k = w / W
            if (k < 1 || w % W != 0 || h != k * H || yuv.size != w * h * 2) return null
            return FloatArray(W * H) { i ->
                var s = 0; val x0 = i % W * k; val y0 = i / W * k
                for (y in y0 until y0 + k) for (x in x0 until x0 + k) s += yuv[(y * w + x) * 2].toInt() and 0xFF
                s.toFloat() / (k * k)
            }
        }
    }
}
