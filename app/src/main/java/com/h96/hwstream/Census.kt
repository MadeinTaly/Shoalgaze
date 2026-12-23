package com.h96.hwstream

/** Dove punta la camera rispetto agli acquari salvati. Gradi; solo calcolo: si prova in RosterTest. */
internal object Census {
    class Pt(val pan: Double, val tilt: Double)
    class Spot(val id: Int, val pan: Double, val tilt: Double, val hfov: Double) { val at get() = Pt(pan, tilt) }

    const val NEAR = 45.0    // campo con cui si guarda da vicino una vasca possibile
    const val FRAME = 50.0   // campo della posizione salvata: la vasca intera con margine

    /** Campo che riempie lo schermo con la vasca, dal movimento visto col campo [seen]: i pesci non arrivano ai vetri. */
    fun fill(w: Double, h: Double, seen: Double) = (maxOf(w, h) * seen * 1.1).coerceIn(40.0, FRAME)   // w e h in quote di quadro, stesso 16:9

    /**
     * Pan e campo che fanno arrivare i vetri [left] e [right] (gradi, null = non visto) ai lati dello schermo. Dal lato
     * non visto resta il bordo di [at] e [fov], dedotto dai pesci; [tall]: campo minimo per tenerli dentro in altezza.
     */
    fun glass(left: Double?, right: Double?, at: Pt, fov: Double, tall: Double): Pair<Pt, Double> {
        if (left == null && right == null) return at to fov
        val lo = left ?: (at.pan - fov / 2); val hi = right ?: (at.pan + fov / 2)
        return Pt((lo + hi) / 2, at.tilt) to maxOf((hi - lo) * 1.06, tall).coerceIn(TIGHT, FRAME)
    }
    private const val TIGHT = 22.0   // le vasche inquadrate a mano stanno tra 25 e 44 gradi

    /** Centro piu' vicino a [from] che tiene nel quadro largo [frame] una fascia larga [span] attorno a [to]. */
    fun reach(from: Double, to: Double, span: Double, frame: Double) = maxOf(0.0, (frame - span) / 2).let { from.coerceIn(to - it, to + it) }

    /** Inquadrature del censimento a tutto largo (campo 80 x 45 gradi): pan intero, tilt attorno all'orizzonte. */
    val SWEEP = listOf(-10.0, 30.0).flatMap { t -> listOf(-150.0, -90.0, -30.0, 30.0, 90.0, 150.0).map { Pt(it, t) }.let { if (t > 0) it.reversed() else it } }

    fun dist(a: Pt, b: Pt) = Math.hypot(a.pan - b.pan, a.tilt - b.tilt)

    /** [p] cade nell'inquadratura salvata di [s]. */
    fun holds(s: Spot, p: Pt) = Math.abs(p.pan - s.pan) <= s.hfov / 2 && Math.abs(p.tilt - s.tilt) <= s.hfov * 9 / 32

    /** L'acquario a cui appartiene un punto della stanza: tra due vasche il confine e' piu' lontano dalla piu' larga. */
    fun nearest(spots: List<Spot>, p: Pt): Spot? = spots.minByOrNull { dist(p, it.at) / it.hfov }

    /** Il movimento in [p] e' di quel che si guarda in [here], non di una vasca vicina gia' nota. */
    fun mine(p: Pt, here: Pt, others: List<Spot>) = !inside(others, p) && others.none { dist(p, it.at) < dist(p, here) }

    /** Dentro una vasca trovata, o a meno di [edge] gradi dai suoi lati: in stanza sono larghe fino a 42 gradi e alte 20. */
    fun inside(tanks: List<Spot>, p: Pt, edge: Double = 0.0) = tanks.any { Math.abs(p.pan - it.pan) < minOf(21.0, it.hfov / 2) + edge && Math.abs(p.tilt - it.tilt) < 10 }

    /** Punto gia' coperto da una vasca trovata o gia' guardato da vicino. */
    fun known(tanks: List<Spot>, seen: List<Pt>, p: Pt) =
        inside(tanks, p) || seen.any { Math.abs(p.pan - it.pan) < 10 && Math.abs(p.tilt - it.tilt) < 6 }

    /** Dove guardare attorno a una vasca trovata: ai lati, sopra e sotto. */
    fun around(c: Pt) = listOf(Pt(c.pan - 36, c.tilt), Pt(c.pan + 36, c.tilt), Pt(c.pan, c.tilt + 20), Pt(c.pan, c.tilt - 20))
        .filter { it.pan in -170.0..170.0 && it.tilt in -30.0..60.0 }

    /** Nome del prossimo acquario: il primo numero libero. */
    fun nextName(names: List<String>) = generateSequence(1) { it + 1 }.map { "Acquario $it" }.first { it !in names }
}
