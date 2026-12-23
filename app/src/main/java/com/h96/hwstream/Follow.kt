package com.h96.hwstream

/** Un asse (pan o tilt): direzione e velocita' del soggetto nello spazio, gradi. Non dipende da come si muove la camera. */
internal class Axis {
    var pos = 0.0; private set
    var speed = 0.0; private set
    var known = false; private set
    private var last = Double.NaN
    private var gap = 0f                  // tempo dall'ultima volta che si e' visto

    /** La posizione della camera e' stata corretta: lo spazio si sposta con lei. */
    fun shift(d: Double) { pos += d; last += d }

    /** Il tempo passa: il soggetto prosegue come andava, sempre meno sicuro se non lo si vede. */
    fun coast(dt: Float) {
        if (!known) return
        var left = dt
        while (left > 0f) {               // a passi: durante un balzo arriva un dt solo, lungo
            val s = minOf(left, 0.033f); left -= s
            if (gap > 0.3f) speed *= Math.exp(-2.0 * s)
            pos += speed * s; gap += s
        }
    }

    fun see(p: Double, dt: Float, fov: Double) {
        // un balzo del riquadro non e' un movimento del pesce
        if (!known || Math.abs(p - pos) > 0.15 * fov) pos = p
        else {
            val d = maxOf(dt, gap)
            // uno scarto piccolo puo' essere il riquadro che si assesta: conta, ma con un tetto
            val off = (p - last) - speed * d; val top = maxOf(0.008 * fov, 0.2) * d / dt
            if (!last.isNaN() && Math.abs(off) < 0.08 * fov + Math.abs(speed) * d)
                speed += minOf(1.0, d / Recenter.SPEED_TAU) * off.coerceIn(-top, top) / d
            pos += minOf(1.0, dt / Recenter.TAU) * (p - pos)
        }
        known = true; last = p; gap = 0f
    }

    /** Distanza dal centro quando un comando dato adesso fara' effetto. */
    fun ahead(cam: Double) = pos + speed * Recenter.DELAY - cam
    fun room(fov: Double) = (speed * Recenter.LEAD).coerceIn(-Recenter.LEAD_MAX * fov, Recenter.LEAD_MAX * fov)
    fun halt() { speed = 0.0 }
}

/**
 * Quando e come muovere la camera per tenere il soggetto. Due fasi: prima lo centra ([aiming]), poi
 * resta ferma finche' lui sta nella zona di comfort e lo ricentra quando ne esce. Solo calcolo, niente
 * Android: si prova in FollowTest.
 */
internal class Recenter {
    sealed class Move
    object Hold : Move()
    /** Moto continuo su un asse, verso -1/1. */
    class Rel(val x: Double, val y: Double) : Move()
    /** Un solo balzo di tanti gradi dalla posizione attuale. */
    class Abs(val pan: Double, val tilt: Double) : Move()

    companion object {
        // Movimento, tutto in GRADI (a tele la stessa spinta attraversa il quadro in un secondo). Il motore
        // ha una sola velocita': modularla vuol dire accenderlo e spegnerlo di continuo, cioe' scatti.
        // Quindi camera ferma finche' il soggetto resta nella zona di comfort; quando ne esce, UN movimento
        // continuo lo ricentra, calcolato su dove sara' per la sua velocita', e ci si ferma di nuovo.
        // Costanti tarate in simulazione con ritardo camera+motore tra 0,2 e 0,5 s.
        // Il REL muove un asse alla volta e rallenta con lo zoom (CamPose.relSpeed); l'ABS fa ~37
        // gradi/s sempre, due assi insieme. A tele un ABS attraversa due o piu' quadri al secondo: e' uno
        // strappo. Al tap centra in fretta; poi si usa solo se il REL non raggiungerebbe il soggetto.
        const val REL_S = 0.8         // s di REL al massimo per centrare al tap
        const val REL_FISH = 0.6      // al tap, frazione della velocita' del REL oltre cui il soggetto e' troppo veloce
        const val CHASE_S = 2.5       // inseguendo: s di REL al massimo per raggiungerlo mentre si sposta
        const val CHASE_MIN = 0.15    // sotto questo vantaggio (frazione del REL) non lo si raggiunge
        const val ESCAPE = 0.40       // durante un REL: sull'altro asse, a questa distanza dal centro sta uscendo dal quadro...
        const val ESCAPE_FAST = 0.36  // ...e su ogni asse da qui, se si allontana veloce quasi quanto il REL
        const val SPEED_TAU = 0.35    // s, filtro sulla velocita' del soggetto
        const val TAU = 0.08          // s, filtro sulla posizione
        const val DELAY = 0.35        // s tra un comando e il suo effetto nell'immagine (misurato 0,3-0,4)
        const val LEAD = 0.1          // s: si lascia poco spazio davanti al soggetto (di piu' = lo si perde se vira)...
        const val LEAD_MAX = 0.12     // ...al massimo questa frazione del quadro
        const val COMFORT = 0.26      // mezza zona di comfort, in frazione del quadro...
        const val COMFORT_MIN = 0.12  // ...che si stringe se il soggetto e' grande, per non tagliarlo
        const val URGENT = 0.10       // oltre la zona di tanto ci si muove anche durante la pausa
        const val CENTERED = 0.05
        const val CENTERED_LOOSE = 0.13   // inseguendo, uno scarto cosi' non vale un altro movimento
        const val REST_MS = 800L      // pausa dopo un movimento: prima, l'immagine non e' ancora attendibile
        const val LAND = 0.4              // s di assestamento dopo un ABS
    }

    var aiming = true; private set
    private var go = true
    private var rest = 0L
    private var tries = 0
    private var axis = -1
    private var sign = 0.0
    private val done = BooleanArray(2)

    private fun restart() { go = true; axis = -1; tries = 0; done.fill(false) }

    /** Centra il soggetto adesso, ovunque sia. */
    fun center() { aiming = true; restart() }

    /** Un balzo e' finito. [all]: era il ricentramento, non la ricerca di un soggetto uscito dal quadro. */
    fun arrived(all: Boolean = true) {
        axis = -1; done.fill(false); go = aiming; rest = 0L; tries = 0
        if (all) aiming = false
    }

    /** Il balzo non e' partito (motore appena fermato): si sta fermi e si riprova. */
    fun refused() { tries++ }
    fun lost() { axis = -1; done.fill(false); go = aiming }

    /** Soggetto non visto per un attimo durante un REL: vero se, stimando, e' gia' stato raggiunto. */
    fun passed(ax: Axis, ay: Axis, cam: CamPose.Pose, hfov: Double, vfov: Double): Boolean {
        val d = when (axis) { 0 -> ax.ahead(cam.pan) + ax.room(hfov); 1 -> ay.ahead(cam.tilt) + ay.room(vfov); else -> return false }
        return d * sign <= 0
    }

    /** [now] in ms; [bw],[bh] quanto quadro occupa il soggetto; [tightening]: lo zoom sta stringendo. */
    fun step(now: Long, ax: Axis, ay: Axis, cam: CamPose.Pose, hfov: Double, vfov: Double,
             bw: Float, bh: Float, tightening: Boolean): Move {
        // mentre si stringe, quello che e' fuori centro scivola via: zona minima
        val zone = if (tightening) COMFORT_MIN else COMFORT
        val rx = ax.ahead(cam.pan); val ry = ay.ahead(cam.tilt)
        val more = if (now >= rest) 0.0 else URGENT
        val zx = (0.46 - bw / 2).coerceIn(COMFORT_MIN, zone); val zy = (0.46 - bh / 2).coerceIn(COMFORT_MIN, zone)
        if (!go && (Math.abs(rx) > (zx + more) * hfov || Math.abs(ry) > (zy + more) * vfov)) restart()
        if (!go) return Hold
        val r = doubleArrayOf(rx / hfov, ry / vfov)
        val d = doubleArrayOf(rx + ax.room(hfov), ry + ay.room(vfov)); val v = doubleArrayOf(ax.speed, ay.speed)
        val tol = if (aiming) doubleArrayOf(CENTERED * hfov, CENTERED * vfov)
                  else doubleArrayOf(minOf(CENTERED_LOOSE, 0.6 * zx) * hfov, minOf(CENTERED_LOOSE, 0.6 * zy) * vfov)
        val todo = (0..1).filter { Math.abs(d[it]) > tol[it] }
        val rel = CamPose.relSpeed(cam.zoom)
        val jump = when {
            aiming -> axis < 0 && todo.sumOf { Math.abs(d[it]) } > REL_S * rel || Math.hypot(v[0], v[1]) > REL_FISH * rel
            axis < 0 -> todo.sumOf {   // il REL fa un asse alla volta, e intanto il soggetto si sposta
                val gain = rel - v[it] * Math.signum(d[it])
                if (gain < CHASE_MIN * rel) Double.MAX_VALUE else Math.abs(d[it]) / gain } > CHASE_S
            else -> (0..1).any { Math.abs(r[it]) > ESCAPE_FAST && r[it] * v[it] > 0 && Math.abs(v[it]) > (1 - CHASE_MIN) * rel || it != axis && Math.abs(r[it]) > ESCAPE }
        }
        if (todo.isNotEmpty() && tries < 20 && jump) {
            val t = maxOf(Math.abs(d[0]), Math.abs(d[1])) / CamPose.ABS_SPEED + LAND / 2
            return Abs(d[0] + v[0] * t, d[1] + v[1] * t)
        }
        if (axis < 0 || d[axis] * sign <= 0) {   // arrivato su questo asse: tocca all'altro o si finisce
            if (axis >= 0) done[axis] = true
            axis = todo.filter { !done[it] }.maxByOrNull { Math.abs(d[it]) / (if (it == 0) hfov else vfov) } ?: -1
            if (axis < 0) { go = false; aiming = false; tries = 0; rest = now + REST_MS; return Hold }
            sign = Math.signum(d[axis])
        }
        return Rel(if (axis == 0) sign else 0.0, if (axis == 1) sign else 0.0)
    }
}

/** Ritrovare il soggetto tra pesci che gli somigliano. Solo calcolo: si prova in ReacquireTest. */
internal object Reacquire {
    private const val FAR_COST = 0.15     // quanto score vale trovarsi al limite di dove puo' essere arrivato

    /** Fin dove puo' essersi spostato in [gone] s dal punto previsto, in larghezze di quadro. */
    fun reach(gone: Double) = minOf(0.6, 0.12 + 0.12 * gone)

    /** Ad attesa lunga (pesci identici): vale solo chi ricompare entro mezzo quadro da dove e' uscito. */
    const val BACK = 0.5
    fun cameBack(dist: Double) = dist < BACK

    /** Quanto e' credibile un pesce con questo [score] a [dist] quadri dal punto previsto; null = non e' lui. */
    fun rank(score: Float, dist: Double, gone: Double): Double? {
        val far = dist / reach(gone)
        val need = if (gone < 1 && far < 0.5) Framing.OK else Framing.SURE
        return if (far > 1 || score < need) null else score - FAR_COST * far
    }
}

/**
 * Lo zoom mentre si insegue. Modalita' 0: decide l'utente (o il pizzico, con un obiettivo); 1: stringe
 * finche' il soggetto e' grande il giusto; 2: allarga tutto. Solo calcolo: si prova in FramingTest.
 */
internal class Framing(private var mode: Int) {
    companion object {
        // Modalita': 0 libero (zoom tuo), 1 primo piano, 2 sfondo (tutto largo).
        const val CLOSE_F = 0.50      // primo piano: lato maggiore del soggetto / larghezza del quadro
        const val CLOSE_H = 0.70      // ...e altezza massima / altezza del quadro
        const val CLOSE_HFOV = 10.0   // ...ma mai piu' stretto di cosi': oltre, il motore e' quasi fermo
        const val WIDE_MIN = 28f      // sfondo: non allargare se il soggetto diventa piu' piccolo (px video)
        const val ROOM_S = 5.0        // ...e tanto largo che il soggetto, alla sua velocita', ci metta 5 s ad attraversarlo
        const val ROOM_MAX = 40.0
        const val PEAK_TAU = 4.0f     // s: dopo uno scatto si resta larghi un po'
        const val WIDEN_S = 0.5       // s senza vederlo: in primo piano si allarga comunque
        const val ZOOM_OUT_AT = 1.25  // inquadrato il soggetto, si ritocca solo se sbaglia di tanto (volte)
        const val ZOOM_IN_AT = 1.4
        const val DEG_TAU = 2.0f      // s: il pesce che si gira non deve far pompare lo zoom
        const val OK = 0.40f              // score: e' lui
        const val SURE = 0.50f            // score: aggancio sicuro
    }

    /** Verso comandato: -1 largo, 0 fermo, 1 stretto. */
    var dir = 0; private set
    /** Lo zoom si e' appena fermato. */
    var stopped = false; private set
    var goalReached = false; private set
    private var framed = false            // grandezza giusta gia' raggiunta
    private var widening = false          // perso mentre stringeva: si riallarga per ritrovarlo
    private var speed = 0.0
    private var peak = 0.0                // velocita' di punta recente, gradi/s

    fun motion(speed: Double, dt: Float) { this.speed = speed; peak = maxOf(speed, peak * (1 - minOf(1f, dt / PEAK_TAU))) }

    /** Cambio di modalita'. true = entrati in primo piano, il soggetto va prima centrato. */
    fun mode(m: Int): Boolean {
        if (m == mode) return false
        mode = m; framed = false
        if (m == 1) peak = speed
        if (m == 0) dir = 0               // da qui lo zoom e' dell'utente: non fermargli la leva
        return m == 1
    }

    /** Soggetto non visto da [gone] s: verso dello zoom mentre lo si cerca, null = non toccarlo. */
    fun searching(m: Int, hfov: Double, gone: Double = 0.0): Int? {
        if (m == 0 && mode != 0) { dir = 0; return null }   // lo zoom se l'e' appena preso l'utente
        // come farebbe un operatore
        if (m == 1 && (dir > 0 || widening || gone > WIDEN_S) && hfov < ROOM_MAX) { widening = true; dir = -1; return -1 }
        if (dir == 0) return null
        dir = 0; return 0
    }

    /**
     * Soggetto visto. [score] della rete, [err] distanza dal centro in quadri, [deg] larghezza vera del
     * soggetto in gradi, [side] lato in px, [goal] zoom chiesto dal pizzico o < 0. null = non toccare lo
     * zoom (lo sta usando l'utente).
     */
    fun step(aiming: Boolean, score: Float, err: Double, hfov: Double, zoom: Double, deg: Double, side: Float, goal: Int): Int? {
        widening = false; stopped = false; goalReached = false
        // per partire serve un aggancio sicuro; poi i frame sfocati dall'AF non fermano lo zoom
        val need = if (dir != 0) OK else SURE
        val z: Int? = if (mode != 0 && (aiming || score < need)) 0 else when (mode) {
            1 -> {
                val want = maxOf(CLOSE_HFOV, deg / CLOSE_F, minOf(ROOM_MAX, peak * ROOM_S))
                val wide = hfov / want    // quante volte e' troppo largo
                val first = dir != 0 || !framed
                val tolIn = if (first) 1.06 else ZOOM_IN_AT
                val tolOut = if (first) 1.06 else ZOOM_OUT_AT
                if (wide > tolIn && dir >= 0) { if ((if (dir > 0) 0.25 else 0.15) > err) 1 else 0 }
                else if (wide < 1 / tolOut && dir <= 0 && zoom > 0) -1
                else { if (wide < tolIn && wide > 1 / tolOut) framed = true; 0 }
            }
            2 -> if (side > WIDE_MIN && zoom > 0) -1 else 0
            else -> if (goal < 0) null else {
                val gap = goal - zoom
                if (Math.abs(gap) < 250) { goalReached = true; 0 } else if (gap > 0) 1 else -1
            }
        }
        stopped = dir != 0 && (z ?: 0) == 0
        dir = z ?: 0
        return z
    }
}
