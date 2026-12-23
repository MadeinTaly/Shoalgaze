package com.h96.hwstream

/**
 * Tutti i pesci di un fotogramma, a tre ingrandimenti: la rete vede 320 px, e un pesciolino a quadro intero sparisce. Guardare
 * ogni volta ogni riquadro costa 2 s; dove l'immagine non e' cambiata pero' la rete ridarebbe la stessa risposta, e vale quella
 * di prima. In una vasca marina pero' coralli e corrente muovono tutto: i riquadri piu' piccoli rimasti vuoti si riguardano a
 * turno, quelli coi pesci e i loro vicini sempre, cosi' un pesciolino che si sposta non esce mai di vista. Solo calcolo: la rete e' [run], che per ogni riquadro ritorna i suoi pesci (null = errore). Si prova in TilesTest.
 */
internal class Tiles(private val run: (List<Tile>) -> List<List<Seen>>?) {
    class Tile(val cx: Float, val cy: Float, val side: Float) {
        internal var fish: List<Seen> = emptyList()
        internal var was: FloatArray? = null   // l'immagine su cui sono stati cercati
        internal var age = 0
        internal var empty = 0                 // volte di fila che la rete non ci ha visto niente
        internal val now get() = if (age == 0) fish else fish.map { Seen(it.cls, it.s, it.x, it.y, it.w, it.h, false) }
    }

    private var w = 0; private var h = 0
    private var large = emptyList<Tile>(); private var mid = emptyList<Tile>(); private var small = emptyList<Tile>()
    /** Riquadri passati alla rete nell'ultimo fotogramma. */
    var ran = 0; private set

    fun clear() { w = 0 }

    /** I pesci nel fotogramma [w] x [h] di luminanza [luma] ([Motion.luma]); senza, si guarda tutto. null = errore della rete. */
    fun scan(w: Int, h: Int, luma: FloatArray?): List<Seen>? {
        if (w != this.w || h != this.h) {
            this.w = w; this.h = h; val s = minOf(w, h).toFloat()
            large = grid(3, 1, s); mid = grid(5, 3, s / 2); small = grid(10, 5, s * 2 / 9)
        }
        ran = 0
        if (!look(large + mid, luma)) { clear(); return null }
        val seen = Roster.dedupe((large + mid).flatMap { it.now })
        // dentro un pesce grande i riquadri piccoli ne vedrebbero solo pezzi
        val big = seen.filter { maxOf(it.w, it.h) > small[0].side }
        val (hidden, free) = small.partition { t -> big.any { Math.abs(t.cx - it.x) < 0.4f * it.w && Math.abs(t.cy - it.y) < 0.4f * it.h } }
        hidden.forEach { it.was = null; it.fish = emptyList() }
        val step = small[1].cx - small[0].cx
        val busy = small.filter { it.fish.isNotEmpty() }
        val (idle, live) = free.partition { t -> t.empty >= EMPTY && busy.none { Math.abs(it.cx - t.cx) < 1.5f * step && Math.abs(it.cy - t.cy) < 1.5f * step } }
        val turn = idle.sortedByDescending { it.age }.take(small.size / TURN + 1)
        (idle - turn.toSet()).forEach { it.age++ }
        if (!look(live + turn, luma)) { clear(); return null }
        return Roster.dedupe(seen + free.flatMap { t -> t.now.filter { it.s >= SURE } })
    }

    /** Righe e colonne sovrapposte, da bordo a bordo. */
    private fun grid(nx: Int, ny: Int, side: Float) = (0 until ny).flatMap { r -> (0 until nx).map { c ->
        Tile(side / 2 + c * (w - side) / (nx - 1), if (ny == 1) h / 2f else side / 2 + r * (h - side) / (ny - 1), side) } }

    private fun look(all: List<Tile>, luma: FloatArray?): Boolean {
        all.forEach { it.age++ }
        val changed = all.filter { luma == null || it.was == null || differs(it, it.was!!, luma) }
        // un movimento sotto soglia non deve restare invisibile: i piu' vecchi si riguardano a turno
        val todo = changed + (all - changed.toSet()).filter { it.age >= OLD }.sortedByDescending { it.age }.take(all.size / OLD + 1)
        if (todo.isEmpty()) return true
        val got = run(todo) ?: return false
        todo.forEachIndexed { i, t -> t.fish = got[i]; t.was = luma; t.age = 0; t.empty = if (got[i].isEmpty()) t.empty + 1 else 0 }
        ran += todo.size
        return true
    }

    private fun differs(t: Tile, a: FloatArray, b: FloatArray): Boolean {
        val kx = Motion.W.toFloat() / w; val ky = Motion.H.toFloat() / h; var n = 0
        for (y in maxOf(0, ((t.cy - t.side / 2) * ky).toInt()) until minOf(Motion.H, ((t.cy + t.side / 2) * ky).toInt()))
            for (x in maxOf(0, ((t.cx - t.side / 2) * kx).toInt()) until minOf(Motion.W, ((t.cx + t.side / 2) * kx).toInt()))
                if (Math.abs(a[y * Motion.W + x] - b[y * Motion.W + x]) > STEP && ++n >= 2) return true
        return false
    }

    private companion object {
        const val SURE = 0.5f   // da vicino la rete prende per pesci anche ghiaia e foglie
        const val STEP = 6f     // livelli di luminanza su blocchi di 4 x 4 px: sopra il rumore della camera
        const val OLD = 8       // fotogrammi
        const val EMPTY = 2
        const val TURN = 6      // fotogrammi in cui si ripassano tutti i vuoti
    }
}
