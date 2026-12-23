package com.h96.hwstream

/** Un pesce visto: tipo del rilevatore, score, centro e misure in px. [fresh] falso: e' la risposta di prima, l'immagine li' non e' cambiata. */
internal class Seen(val cls: Int, val s: Float, val x: Float, val y: Float, val w: Float, val h: Float, val fresh: Boolean = true)

/** L'appello di un acquario: quali pesci ci sono ([Tracks] li segue). Solo calcolo: si prova in RosterTest. */
internal object Roster {
    const val AGREE = 2   // fotogrammi che devono essere d'accordo: un falso pesce in uno solo non conta

    /**
     * Due ritagli sovrapposti vedono due volte lo stesso pesce: si tiene il piu' sicuro. Un riquadro quasi tutto dentro un altro
     * ne e' un pezzo: resta l'intero. Due pesci vicini, anche di taglia diversa, restano due.
     */
    fun dedupe(all: List<Seen>): List<Seen> {
        val keep = mutableListOf<Seen>()
        for (a in all.sortedByDescending { it.s }) {
            val same = keep.filter { b -> common(a, b).let { it > 0.4f * (a.w * a.h + b.w * b.h - it) || it > 0.75f * minOf(a.w * a.h, b.w * b.h) } }
            if (same.isEmpty()) keep.add(a)
            else same.singleOrNull()?.let { b -> if (a.w * a.h > 2 * b.w * b.h && a.s > 0.6f * b.s) { keep.remove(b); keep.add(a) } }
        }
        return keep
    }
    private fun common(a: Seen, b: Seen) = maxOf(0f, minOf(a.x + a.w / 2, b.x + b.w / 2) - maxOf(a.x - a.w / 2, b.x - b.w / 2)) *
        maxOf(0f, minOf(a.y + a.h / 2, b.y + b.h / 2) - maxOf(a.y - a.h / 2, b.y - b.h / 2))

    /** Via i riflessi sotto il pelo dell'acqua: un pesce uguale appena sopra un altro. */
    fun noMirror(all: List<Seen>, look: (Seen) -> DoubleArray?): List<Seen> = all.filter { a -> all.none { b ->
        b.y > a.y && Math.abs(a.x - b.x) < 0.35f * maxOf(a.w, b.w) && b.y - a.y < 1.2f * maxOf(a.h, b.h) && a.w in b.w * 0.6f..b.w * 1.6f &&
            look(a).let { x -> val y = look(b); x != null && y != null && Look.match(x, y) > 0.9 } } }

    const val SMALL_MAX = 100f    // px: i pesci del branco nella vasca a pieno schermo
}
