package com.h96.hwstream

import android.util.Log

/**
 * Cerca le vasche che mancano: a zoom minimo segna dove qualcosa si muove, poi guarda da vicino ogni punto. Le
 * vasche confermate diventano posizioni; accanto a ognuna si cercano le altre. Quelle gia' salvate non si toccano
 * mai: al buio non vi si muove niente, e a cercarle si finiva per spostarle su una vicina perdendone i pesci.
 */
internal class TankFinder(private val job: FishBook.Job) {
    private val tanks = mutableListOf<Census.Spot>()
    private val fresh = mutableListOf<Census.Spot>()   // trovate adesso: da inquadrare

    /** Le vasche nuove, centrate e salvate; restano anche se il lavoro si interrompe. */
    fun find(): List<Census.Spot> {
        tanks.addAll(FishBook.tanks()); job.progress("found", tanks.size)
        search()
        fresh.forEach { frame(it) }
        return fresh
    }

    private fun found(c: Census.Pt) {
        val t = Census.Spot(FishBook.addTank(c), c.pan, c.tilt, Census.FRAME)
        FishBook.place(t.id, c, Census.FRAME, shoot = false); tanks.add(t); fresh.add(t); job.progress("found", tanks.size)
    }

    private fun search() {
        // dalla zona piu' mossa: la vasca grande si centra per prima e delimita quelle accanto
        val todo = Census.SWEEP.flatMapIndexed { i, at -> job.progress("step", "${i + 1}/${Census.SWEEP.size}"); sweep(at) }
            .sortedByDescending { it.first }.map { it.second }.toMutableList()
        val seen = mutableListOf<Census.Pt>()
        while (todo.isNotEmpty()) {
            val at = todo.removeAt(0)
            if (Census.known(tanks, seen, at)) continue
            seen.add(at)
            val c = near(at) ?: continue
            if (Census.inside(tanks, c, 5.0)) continue   // troppo vicina per essere un'altra: e' il bordo della stessa
            found(c); todo.addAll(0, Census.around(c))
        }
    }

    /** Il movimento in [n] immagini a camera ferma; [enough] puo' chiudere prima. */
    private fun watch(n: Int, enough: (Int, Motion) -> Boolean = { _, _ -> false }): Motion {
        val m = Motion()
        for (i in 1..n) { m.add(job.luma()); if (enough(i, m)) break }
        return m
    }

    /** I posti da guardare da vicino in un'inquadratura larga, col movimento visto. */
    private fun sweep(at: Census.Pt): List<Pair<Double, Census.Pt>> {
        job.point(at, 80.0)
        val c = CamPose.now(); val spots = watch(WIDE_SHOTS) { i, m -> i == GLANCE_SHOTS && m.spots(0.1).isEmpty() }.spots(HINT)
        Log.i(TAG, "largo ${at.pan.toInt()}/${at.tilt.toInt()}: movimento ${spots.map { it.score.toInt() }}")
        return spots.map { it.score to c.at(it.x, it.y) }
    }

    /** Guarda da vicino [at]: il centro della vasca se c'e', null se no. Se risulta decentrata la ricentra e riguarda. */
    private fun near(at: Census.Pt): Census.Pt? {
        var p = at
        for (turn in 0..2) {
            job.point(p, Census.NEAR)
            val c = CamPose.now(); val here = Census.Pt(c.pan, c.tilt)
            fun best(m: Motion) = m.spots(0.1) { x, y -> Census.mine(c.at(x, y), here, tanks) }.firstOrNull()
            val f = best(watch(NEAR_SHOTS) { i, m -> i == PEEK_SHOTS && (best(m)?.score ?: 0.0) < 1 })
            Log.i(TAG, "vicino ${c.pan.toInt()}/${c.tilt.toInt()}: movimento ${f?.score?.toInt() ?: 0}")
            if (f == null || f.score < TANK) return null
            p = c.at(f.x, f.y)
            if (Math.abs(p.pan - c.pan) < 5 && Math.abs(p.tilt - c.tilt) < 4) break
        }
        return p
    }

    /**
     * Ora che le vicine sono note, stringe sulla vasca nuova e scatta la miniatura. Ai lati si arriva ai vetri, se si
     * vedono; altrimenti il centro si sposta solo quanto basta a tenere tutti i pesci nel quadro.
     */
    private fun frame(t: Census.Spot) {
        job.point(t.at, Census.FRAME)
        val c = CamPose.now()
        val f = watch(NEAR_SHOTS).center(TANK) { x, y -> Census.mine(c.at(x, y), t.at, tanks.filter { it.id != t.id }) }
        val wide = if (f == null) Census.FRAME else Census.fill(f.w, f.h, c.hfov)
        val near = if (f == null) t.at else c.at(f.x, f.y).let { q -> Census.Pt(Census.reach(t.pan, q.pan, f.w * c.hfov, wide), Census.reach(t.tilt, q.tilt, f.h * c.hfov * 9 / 16, wide * 9 / 16)) }
        val (left, right) = if (f == null) null to null else Motion.sides(job.luma(), f.x - f.w / 2, f.x + f.w / 2, f.y - f.h / 2, f.y + f.h / 2)
        val (at, fov) = Census.glass(left?.let { c.at(it, 0.5).pan }, right?.let { c.at(it, 0.5).pan }, near, wide, (f?.h ?: 0.0) * c.hfov * 1.1)
        job.point(at, fov)
        if (!FishBook.exists(t.id)) return   // cancellata nel frattempo
        FishBook.place(t.id, at, fov)
        Log.i(TAG, "vasca ${t.id}: centro ${at.pan.toInt()}/${at.tilt.toInt()}, campo ${fov.toInt()}, vetri ${left != null}/${right != null}")
    }

    private companion object {
        const val TAG = "TankFinder"
        const val WIDE_SHOTS = 14   // a zoom minimo, ~5 s
        const val GLANCE_SHOTS = 7  // dopo ~2,5 s un'inquadratura larga senza alcun movimento si lascia
        const val NEAR_SHOTS = 20   // conferma a zoom medio, ~7 s
        const val PEEK_SHOTS = 12   // dopo ~4 s un punto fermo si lascia
        const val HINT = 3.0        // movimento che merita uno sguardo da vicino
        const val TANK = 10.0       // movimento che conferma una vasca (misure in [Motion])
    }
}
