package com.h96.hwstream

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.util.Locale

/**
 * Inseguimento di un soggetto scelto col tap, con due reti sulla NPU del box. Il rilevatore di pesci
 * da' la sagoma intera al tap (anche toccando coda o occhio), la ricontrolla ogni secondo e aiuta a
 * ritrovare il soggetto; VitTrack lo segue a ogni frame, e va da solo su cio' che il rilevatore non
 * conosce. L'errore dal centro pilota lo stick di [PtzController].
 */
object Tracker {
    private const val TAG = "Tracker"
    private const val INIT = 0; private const val RECENT = 1   // i due template
    private const val MIN_BOX = 12f       // px video: sotto, il soggetto e' un puntino
    private const val MIN_START = 0.35f   // score minimo per agganciare al tap
    private const val SIZE_COST = 0.10    // penalita' per ogni raddoppio del riquadro iniziale
    private const val OK = 0.40f          // sopra: e' lui (misurato: sotto 0,4 e' giusto 1 volta su 5)
    private const val SURE = 0.50f        // sopra: si puo' aggiornare il template recente e zoomare
    private const val FISH_MIN = 0.18f    // score minimo del rilevatore di pesci
    private const val CHECK_MS = 500L     // ogni quanto il rilevatore ricontrolla la sagoma
    private const val REFRESH_MS = 1500L
    private const val LOST_MS = 10_000L   // un pesce dietro una pianta ci resta per secondi
    private const val AWAY_MS = 2000L
    private const val JUDGE_MS = 700L     // ogni quanto si controlla che sia ancora il pesce scelto
    private const val CROWD_MS = 1000L    // dopo un incrocio non si impara l'aspetto: potrebbe essere dell'altro
    private const val WATCH_MS = 60_000L  // poi, a camera ferma, si aspetta che torni nel quadro
    private const val WATCH_EVERY = 700L  // ogni quanto guarda tutto il quadro mentre aspetta
    private const val TELL_MS = 300L      // stato della ricerca alla pagina
    private const val LOST_FOCUS = 0.2f   // perso: la posizione prevista conta poco, decide Reacquire
    private const val DOUBT_S = 4.0       // s di assenza oltre cui una somiglianza sola non basta
    private const val COAST = 6           // frame senza soggetto prima di fermare la camera
    private const val DOUBLE_MS = 280L    // il tocco puo' essere il primo di un doppio: si aggancia subito, ma la camera aspetta
    private const val NOTE = 8            // fotogrammi buoni di fila prima di dire quale pesce e'
    private val LAND_MS = (Recenter.LAND * 1000).toLong()
    @Volatile var mode = 0; private set
    private var usual = -1                // modalita' dell'utente mentre un pesce scelto dalla lista e' in primo piano

    /** L'utente sceglie la modalita': 0 libero, 1 primo piano, 2 sfondo. */
    @Synchronized fun choose(m: Int) { usual = -1; mode = m }
    @Volatile private var zoomGoal = -1   // pizzico durante l'inseguimento: zoom da raggiungere

    /** Ingrandisce di [r] volte continuando a inseguire; lo zoom torna all'utente (modalita' libera). */
    fun zoomBy(r: Double) {
        if (!active || !(r > 0.0)) return
        choose(0); zoomGoal = CamPose.zoomFor(CamPose.now().hfov / r)
    }
    fun cancelZoom() { zoomGoal = -1 }

    @Volatile private var run = 0
    @Volatile private var hold = 0L       // fino a quando la camera sta ferma
    @Volatile private var eager = false   // perso il pesce, qualcuno sa ritrovarlo subito
    @Volatile private var picked: ((Seen, Int, Int, Boolean) -> Unit)? = null   // chi vuole sapere quale pesce ha toccato l'utente
    @Volatile private var other: ((Seen, Int, Int) -> Boolean)? = null   // dice se il riquadro e' finito su un altro pesce
    @Volatile var active = false; private set
    internal val npu = Any()              // un solo utente alla volta di rete, template e frame congelato (anche l'appello)
    /** Il ciclo di un inseguimento; sostituito nei test, dove la NPU non c'e'. */
    internal val realBody: (Int, Double, Double, Long) -> Boolean = { my, x, y, f -> follow(my, x, y, f) }
    internal var body = realBody
    /** Vero finche' [my] e' l'inseguimento in corso: un tap nuovo o uno stop lo chiudono. */
    internal fun current(my: Int) = run == my

    /** Posizione {x,y,w,h,s} normalizzata, oppure {lost} / {stopped}. Impostato da WebServer. */
    @Volatile var onUpdate: ((JSONObject) -> Unit)? = null

    @Volatile internal var ready = false

    /** Carica la rete sulla NPU (librknnrt + assets/vit.rknn). Senza NPU l'inseguimento resta spento. */
    fun attach(ctx: Context) {
        if (ready) return
        fun load(f: String, fish: Boolean) =
            try { UvcNative.nativeTrackLoad(ctx.assets.open(f).use { it.readBytes() }, fish) == 0 }
            catch (e: Throwable) { Log.e(TAG, "$f non caricata", e); false }
        ready = load("vit.rknn", false)
        load("fish.rknn", true)   // facoltativa: senza, resta la sola VitTrack
        Movers.watch()
    }

    private class Box(val s: Float, val x: Float, val y: Float, val w: Float, val h: Float) {
        val side get() = Math.sqrt((w * h).toDouble()).toFloat()
        fun has(px: Float, py: Float) = Math.abs(px - x) < w / 2 + 6 && Math.abs(py - y) < h / 2 + 6
    }

    private val out = FloatArray(5)
    /** [focus] 1 = favorisce il centro del ritaglio, 0 = ovunque uguale. */
    private fun look(slot: Int, x: Float, y: Float, side: Float, focus: Float = 1f): Box? =
        if (UvcNative.nativeTrackRun(slot, x, y, side, focus, out) != 0) null
        else Box(out[0], out[1], out[2], maxOf(8f, out[3]), maxOf(8f, out[4]))

    private val found = FloatArray(6 * 12)
    /** Pesci interi nel quadrato dato, dal piu' sicuro. */
    private fun fish(x: Float, y: Float, side: Float): List<Box> =
        List(maxOf(0, UvcNative.nativeFishRun(x, y, side, FISH_MIN, found))) {
            val i = it * 6; Box(found[i], found[i + 1], found[i + 2], found[i + 3], found[i + 4])
        }

    private fun learn(slot: Int, b: Box) = UvcNative.nativeTrackTemplate(slot, b.x, b.y, 2 * b.side)

    /** Il pesce sotto il dito. Tre ingrandimenti: da vicino si vedono i piccoli, da lontano i grandi interi. */
    private fun fishAt(px: Float, py: Float, w: Int): Box? =
        (if (eager) listOf(0.62f, 0.375f, 0.22f).firstNotNullOfOrNull { k -> fish(px, py, k * w).filter { it.has(px, py) }.minByOrNull { Math.hypot((it.x - px).toDouble(), (it.y - py).toDouble()) } }   // il punto e' gia' il suo centro
         else floatArrayOf(0.22f, 0.375f, 0.62f).flatMap { fish(px, py, it * w) }.filter { it.has(px, py) }.maxByOrNull { it.s })?.also { learn(INIT, it); learn(RECENT, it) }

    /** Cio' che si muove nel fotogramma [seq], anche se la rete non sa che e' un pesce. */
    private fun movers(seq: Long, w: Int, h: Int) = Movers.live.at(seq, w, h).map { Box(it.s, it.x, it.y, maxOf(8f, it.w), maxOf(8f, it.h)) }

    /** Il rilevatore non vede niente sotto il dito: la sagoma di cio' che li' si muove. */
    private fun moverAt(px: Float, py: Float, seq: Long, w: Int, h: Int): Box? =
        movers(seq, w, h).filter { it.has(px, py) && it.side in MIN_BOX..0.5f * h }.minByOrNull { it.side }?.takeIf { m ->
            learn(INIT, m); learn(RECENT, m)
            look(INIT, m.x, m.y, 4 * m.side)?.let { it.s > MIN_START && m.has(it.x, it.y) } == true
        }

    /**
     * Ripiego per cio' che il rilevatore non conosce e sta fermo. Dal punto toccato alla sagoma: si parte da riquadri di varie misure e si fa
     * ripassare la rete su se stessa. Lo score cresce con la taglia (un riquadro grande e' piu' facile
     * da ritrovare): senza penalita' un pesce piccolo si aggancia insieme a mezzo sfondo.
     */
    private fun acquire(px: Float, py: Float, w: Int, h: Int): Box? {
        var best: Box? = null; var top = 0.0
        for (g in floatArrayOf(0.025f, 0.044f, 0.075f, 0.133f)) {
            var b = Box(0f, px, py, g * w, g * w)
            for (i in 0 until 2) { learn(INIT, b); b = look(INIT, b.x, b.y, 4 * b.side) ?: return null }
            val rank = b.s - SIZE_COST * Math.log(g.toDouble()) / Math.log(2.0)
            if (b.has(px, py) && b.side < 0.7f * h && b.s > MIN_START && (best == null || rank > top)) { best = b; top = rank }
        }
        best?.let { learn(INIT, it); learn(RECENT, it) }
        return best
    }

    /**
     * Avvia l'inseguimento dal punto (nx, ny) normalizzato 0..1 del frame camera [seq], quello che
     * l'utente aveva davanti (-1 = sconosciuto). L'esito arriva su [onUpdate]. [close]: in primo piano solo per
     * questa volta, dal prossimo tap torna la modalita' dell'utente. [again]: chi sa ritrovarlo da lontano; con lui non
     * si aspetta che torni nel quadro, si chiama dopo [AWAY_MS] (falso = non riparte). [picked]: riceve una volta il pesce
     * agganciato, le misure del quadro e se la rete non lo conosce.
     */
    @Synchronized
    internal fun start(nx: Double, ny: Double, seq: Long, close: Boolean = false, other: ((Seen, Int, Int) -> Boolean)? = null,
                       picked: ((Seen, Int, Int, Boolean) -> Unit)? = null, again: (() -> Boolean)? = null) {
        if (!ready) { onUpdate?.invoke(JSONObject().put("lost", true).put("empty", true)); return }
        val my = ++run
        active = true; eager = again != null; hold = if (eager) 0 else System.currentTimeMillis() + DOUBLE_MS; this.other = other; this.picked = picked
        halt(); zoomGoal = -1
        if (close && mode != 1) { usual = mode; mode = 1 }
        else if (!close && usual >= 0) { mode = usual; usual = -1 }
        Thread {
            synchronized(npu) {
                val found = try { run == my && body(my, nx, ny, seq) }
                            catch (e: Exception) { Log.e(TAG, "inseguimento", e); true }
                if (synchronized(Tracker) { (run == my).also { if (it) active = false } }) {   // fine per perdita/errore, non per stop esplicito
                    halt()
                    if (again?.invoke() != true && run == my) onUpdate?.invoke(JSONObject().put("lost", true).put("empty", !found))
                }
            }
        }.apply { name = "tracker"; isDaemon = true; start() }
    }

    private fun halt() {
        PtzController.move(0.0, 0.0, null)
        if (mode != 0 || zoomGoal >= 0) PtzController.zoom(0.0)
    }

    /** Gira finche' non perde il soggetto o arriva uno stop. false = niente da seguire nel punto toccato. */
    private fun follow(my: Int, nx: Double, ny: Double, tapSeq: Long): Boolean {
        // senza numero di frame (video MJPEG) si assume un ritardo tipico: immagine + rete
        val want = if (tapSeq >= 0) tapSeq else maxOf(0L, UvcNative.seq() - 7)
        var g = UvcNative.nativeTrackGrab(want)
        if (g < 0) return false
        val size = g.toInt()
        val w = size ushr 16; val h = size and 0xFFFF
        var cur = g ushr 32
        val f0 = fishAt(nx.toFloat() * w, ny.toFloat() * h, w)
        val m0 = if (f0 == null) moverAt(nx.toFloat() * w, ny.toFloat() * h, cur, w, h) else null
        val b0 = f0 ?: m0 ?: acquire(nx.toFloat() * w, ny.toFloat() * h, w, h)
        val blind = f0 == null                           // la rete non lo conosce: per ritrovarlo serve il movimento
        Log.i(TAG, "aggancio${if (f0 != null) " pesce" else if (m0 != null) " dal movimento" else ""}: frame $cur, ora ${UvcNative.seq()}, " + (b0?.let { "score=${fmt(it.s)} ${it.w.toInt()}x${it.h.toInt()}" } ?: "niente"))
        var b = b0 ?: return false
        var wall = System.nanoTime()
        var seen = System.currentTimeMillis(); var learned = seen
        var misses = 0; var checked = seen; var crowded = 0L; var watched = 0L; var told = 0L
        val ax = Axis(); val ay = Axis()
        val move = Recenter(); var fixP = CamPose.fixPan; var fixT = CamPose.fixTilt
        // la posizione della camera e' stata riletta: le direzioni del soggetto si spostano con lei
        fun refix() { CamPose.fixPan.let { ax.shift(it - fixP); fixP = it }; CamPose.fixTilt.let { ay.shift(it - fixT); fixT = it } }
        var searched = false                             // gia' andati a cercarlo nella sua direzione
        val strange = other; var judged = seen
        var tell = picked; var good = 0; var from: Census.Pt? = null
        val zoom = Framing(mode); var zoomRead = false
        var fov = CamPose.ago(Recenter.DELAY).hfov
        var deg = extent(b, w, h) * fov   // grandezza vera del soggetto, in gradi
        onUpdate?.invoke(where(b, w, h, cur).put("mode", mode).put("s", Math.round(b.s * 100) / 100.0))   // il primo balzo dura quasi un secondo
        while (run == my) {
            val last = UvcNative.seq()
            if (last == cur) { Thread.sleep(5); continue }
            if (last < cur) return true                  // stream riavviato
            // dal frame toccato si recupera fino al presente saltando avanti, poi solo l'ultimo
            val behind = last - cur > 6
            g = UvcNative.nativeTrackGrab(if (behind) cur + 4 else -1)
            if (g < 0 || g.toInt() != size) return true  // stream fermo o risoluzione cambiata
            val s = g ushr 32
            // la camera fa al massimo 30 fps, spesso meno: in diretta vale il tempo vero
            val t = System.nanoTime()
            val dt = (if (behind) (s - cur) / 28f else ((t - wall) / 1e9).toFloat()).coerceIn(0.01f, 0.5f)
            if (t - wall > 500_000_000L) seen += (t - wall) / 1_000_000   // senza immagini non e' perso
            cur = s; wall = t
            val now = System.currentTimeMillis()

            // La camera com'era quando ha preso questo frame: con quella si passa da pixel a direzioni vere
            // nello spazio e viceversa. Il soggetto si cerca dove deve essere e grande quanto deve essere,
            // chiunque abbia mosso o zoomato la camera nel frattempo.
            val cam = CamPose.ago(Recenter.DELAY + maxOf(0L, last - s) / 28.0)
            val hfov = cam.hfov; val vfov = hfov * h / w
            val grow = (fov / hfov).toFloat(); fov = hfov
            refix()
            ax.coast(dt); ay.coast(dt)
            fun overrun() { if (move.passed(ax, ay, CamPose.now(), hfov, vfov)) PtzController.move(0.0, 0.0, null) }
            b = Box(b.s,
                if (ax.known) ((0.5 + (ax.pos - cam.pan) / hfov) * w).toFloat().coerceIn(0f, w.toFloat()) else b.x,
                if (ay.known) ((0.5 - (ay.pos - cam.tilt) / vfov) * h).toFloat().coerceIn(0f, h.toFloat()) else b.y,
                (b.w * grow).coerceIn(8f, w.toFloat()), (b.h * grow).coerceIn(8f, h.toFloat()))
            // perso di vista: si allarga la ricerca e si alternano aspetto iniziale e recente
            val side = (4 * maxOf(MIN_BOX, b.side) * (1 + 0.04f * minOf(misses, 25))).coerceAtMost(w * 1.2f)
            if (eager && now - seen > AWAY_MS) { Log.i(TAG, "perso: si ricomincia dalla vasca"); return true }
            val watch = now - seen > LOST_MS
            if (watch) {
                if (now - seen > LOST_MS + WATCH_MS) { Log.i(TAG, "soggetto non tornato"); return true }
                if (now - watched < WATCH_EVERY) continue
                watched = now
            }
            var r = (if (watch) wake(b, w, h, if (blind) movers(cur, w, h) else emptyList())?.takeIf { Reacquire.cameBack(dist(it, b) / w) } ?: Box(0f, b.x, b.y, b.w, b.h)
                     else look(if (misses % 2 == 1) RECENT else INIT, b.x, b.y, side, if (misses > COAST) LOST_FOCUS else 1f)) ?: return true
            if (misses == 0 && r.s < OK) look(RECENT, b.x, b.y, side)?.let { if (it.s > r.s) r = it }
            val need = if (misses > 5) SURE else OK
            val gone = (now - seen) / 1000.0
            if (need > r.s && misses in 1..COAST) overrun()
            if (!watch && need > r.s && misses % 8 == 3) {   // dove sono i pesci qui attorno? quello giusto deve assomigliargli
                val all = gone > 2 && misses % 16 == 11      // dopo un po' si guarda anche tutto il quadro
                val near = if (all) fish(w / 2f, h / 2f, w.toFloat())
                           else fish(b.x, b.y, (b.side * 5 * (1 + gone.toFloat() / 2)).coerceIn(0.2f * w, 0.62f * w))
                pick(if (blind) near + movers(cur, w, h) else near, b, gone, w, if (misses <= COAST) 2 else 5)?.let { if (it.s > r.s) r = it }
            }
            // dopo un'assenza deve stare dove puo' essere arrivato; se lunga, somigliare anche all'aspetto iniziale
            val ok = r.s >= need && (misses <= COAST || watch || Reacquire.rank(r.s, dist(r, b) / w, gone) != null &&
                (gone < DOUBT_S || look(INIT, r.x, r.y, 4 * r.side)?.let { it.s > OK && r.has(it.x, it.y) } == true))
            if (!ok) {
                misses++; good = 0
                if (misses <= COAST) {          // un'incertezza breve: si prosegue col moto in corso, senza superarlo
                    overrun()
                    continue
                }
                if (misses > COAST && !searched && now >= hold) {  // uscito dal quadro? si va dove stava andando
                    searched = true
                    val t = Recenter.DELAY + LAND_MS / 1000.0 + 0.2; val c = CamPose.now()
                    val dx = (ax.pos - c.pan + ax.speed * t).coerceIn(-0.8 * hfov, 0.8 * hfov)
                    val dy = (ay.pos - c.tilt + ay.speed * t).coerceIn(-0.8 * vfov, 0.8 * vfov)
                    if (Math.abs(dx) > 0.25 * hfov || Math.abs(dy) > 0.25 * vfov) {
                        val ms = leap(my, dx, dy)
                        if (ms >= 0) {
                            refix(); b = land(my, ms + LAND_MS, b, w, h, ax, ay) ?: return true
                            misses = if (b.s > 0f) 0 else COAST + 1
                            cur = UvcNative.seq(); wall = System.nanoTime()
                            if (b.s > 0f) fov = CamPose.ago(Recenter.DELAY).hfov
                            move.arrived(false)
                            continue
                        }
                    }
                }
                move.lost()
                PtzController.move(0.0, 0.0, null)       // fermo mentre lo cerco: niente inseguimenti a caso
                val z = zoom.searching(mode, hfov, gone)
                if (z != null) PtzController.zoom(z.toDouble())
                if (now - told > TELL_MS) { told = now; onUpdate?.invoke(where(b, w, h, cur).put("search", if (watch) 2 else 1)) }
                continue
            }
            ax.see(cam.pan + (r.x / w - 0.5) * hfov, dt, hfov); ay.see(cam.tilt + (0.5 - r.y / h) * vfov, dt, vfov)
            if (misses > COAST) crowded = now            // appena ritrovato: prima di impararne l'aspetto, conferme
            misses = 0; searched = false; seen = now; b = r
            if (b.s > SURE && now - crowded > CROWD_MS && now - learned > (if (CamPose.zooming() != 0) REFRESH_MS / 4 else REFRESH_MS)) { learn(RECENT, b); learned = now }

            if (!behind && now - checked > CHECK_MS) {   // il riquadro scivola: lo rimette sul pesce intero
                checked = now
                val near = fish(b.x, b.y, (maxOf(b.w, b.h) * 2.5f).coerceIn(0.2f * w, 0.62f * w))
                val mixed = near.count { it.side > b.side * 0.5f && dist(it, b) < 1.2f * b.side } > 1
                if (mixed) crowded = now
                near.filter { it.has(b.x, b.y) && it.side < b.side * 3 && b.side < it.side * 2 }
                    .minByOrNull { dist(it, b) }?.takeIf { !mixed || dist(it, b) < 0.35f * b.side }?.let {
                        if (now - crowded > CROWD_MS) {
                            if (it.side > 1.5f * b.side) learn(INIT, it)   // si seguiva solo un pezzo
                            learn(RECENT, it); learned = now
                        }
                        b = it
                        if (strange != null && now - crowded > CROWD_MS && now - judged > JUDGE_MS) {
                            judged = now
                            if (strange(Seen(0, it.s, it.x, it.y, it.w, it.h), w, h)) { Log.i(TAG, "e' un altro pesce: si ricomincia dalla vasca"); return true }
                        }
                    }
            }

            deg += minOf(1f, dt / Framing.DEG_TAU) * (extent(b, w, h) * hfov - deg)
            val here = Census.Pt(ax.pos - fixP, ay.pos - fixT)   // senza le correzioni della camera, che non sono moto suo
            if (from == null) from = here
            // cio' che la rete non conosce e non si e' mai mosso puo' essere un sasso
            if (tell != null && !behind && ++good >= NOTE && (!blind || m0 != null || Census.dist(from, here) > deg / 2)) {
                tell(Seen(-1, b.s, b.x, b.y, b.w, b.h), w, h, blind); tell = null
            }
            if (behind || now < hold) continue           // posizione ancora vecchia, o forse un doppio tocco: motori fermi

            val pose = CamPose.now()
            val a = move.step(now, ax, ay, pose, hfov, vfov, b.w / w, b.h / h, CamPose.zooming() > 0)
            if (a is Recenter.Abs) {
                val ms = PtzController.aim(a.pan, a.tilt) { run == my }
                if (ms >= 0) {
                    refix(); b = land(my, ms + LAND_MS, b, w, h, ax, ay) ?: return true
                    cur = UvcNative.seq(); wall = System.nanoTime()
                    if (b.s > 0f) { misses = 0; seen = System.currentTimeMillis(); fov = CamPose.ago(Recenter.DELAY).hfov }
                    else { misses = COAST + 1; searched = true }   // si continua a cercarlo da qui, senza altri balzi alla cieca
                    move.arrived()
                    continue
                }
                move.refused()                               // motore appena fermato: si riprova tra poco
            }
            if (run != my) break
            PtzController.move((a as? Recenter.Rel)?.x ?: 0.0, (a as? Recenter.Rel)?.y ?: 0.0, null)
            val err = Math.hypot((ax.pos - cam.pan) / hfov, (ay.pos - cam.tilt) / vfov)

            zoom.motion(Math.hypot(ax.speed, ay.speed), dt)

            val m = mode
            if (zoom.mode(m)) move.center()              // primo piano: prima si centra, poi si stringe
            val zd = zoom.step(move.aiming, b.s, err, pose.hfov, pose.zoom, deg,
                (b.side * hfov / pose.hfov).toFloat(), zoomGoal)   // grande quanto e' adesso, non nell'immagine in ritardo
            if (zoom.goalReached) zoomGoal = -1
            if (zd != null) PtzController.zoom(zd.toDouble())
            if (zoom.stopped) zoomRead = true
            if (zoomRead && CamPose.settled()) { zoomRead = false; UvcNative.readPtz() }
            onUpdate?.invoke(where(b, w, h, cur).put("mode", m).put("s", Math.round(b.s * 100) / 100.0))
        }
        return true
    }

    /** Quanto quadro occupa, in larghezze; l'altezza pesa in modo da non superare CLOSE_H in primo piano. */
    private fun extent(b: Box, w: Int, h: Int) = maxOf(b.w / w, b.h / h * (Framing.CLOSE_F / Framing.CLOSE_H).toFloat())

    /** Un ABS anche se il REL sta girando: prima lo ferma. ms stimati, -1 se non parte. */
    private fun leap(my: Int, dx: Double, dy: Double): Long {
        val ms = PtzController.aim(dx, dy) { run == my }
        if (ms >= 0 || run != my) return ms
        PtzController.move(0.0, 0.0, null); Thread.sleep(400)
        return PtzController.aim(dx, dy) { run == my }
    }

    private fun where(b: Box, w: Int, h: Int, f: Long) = JSONObject().put("f", f)
        .put("x", b.x.toDouble() / w).put("y", b.y.toDouble() / h).put("w", b.w.toDouble() / w).put("h", b.h.toDouble() / h)

    /** Tornato nel quadro? Due meta' sovrapposte, per vedere anche i piccoli; deve somigliare all'aspetto recente e a quello iniziale. */
    private fun wake(was: Box, w: Int, h: Int, more: List<Box>): Box? {
        val half = minOf(w, h).toFloat()
        return (fish(half / 2, h / 2f, half) + fish(w - half / 2, h / 2f, half) + more)
            .filter { it.side > was.side * 0.5f && it.side < was.side * 2f }.sortedByDescending { it.s }.take(4)
            .mapNotNull { f -> look(RECENT, f.x, f.y, 4 * f.side)?.takeIf { it.s > SURE && f.has(it.x, it.y) } }
            .filter { r -> look(INIT, r.x, r.y, 4 * r.side)?.let { it.s > OK && r.has(it.x, it.y) } == true }
            .maxByOrNull { it.s }
    }

    private fun dist(a: Box, b: Box) = Math.hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble())

    /** Quale di questi pesci e' il soggetto, che [gone] s fa doveva essere in [was]. */
    private fun pick(all: List<Box>, was: Box, gone: Double, w: Int, tries: Int = 5): Box? =
        all.filter { it.side > was.side * 0.5f && it.side < was.side * 2f }.sortedBy { dist(it, was) }.take(tries)
            .mapNotNull { f -> look(RECENT, f.x, f.y, 4 * f.side)?.takeIf { f.has(it.x, it.y) } }
            .mapNotNull { f -> Reacquire.rank(f.s, dist(f, was) / w, gone)?.let { it to f } }
            .maxByOrNull { it.first }?.second

    /** Dopo un ABS l'immagine corre: si aspetta l'arrivo e si riprende il soggetto dove dovrebbe essere (s = 0: non visto). null = fine. */
    private fun land(my: Int, ms: Long, was: Box, w: Int, h: Int, ax: Axis, ay: Axis): Box? {
        val end = System.currentTimeMillis() + ms
        while (run == my && System.currentTimeMillis() < end) Thread.sleep(10)
        if (run != my || UvcNative.nativeTrackGrab(-1) < 0) return null
        val cam = CamPose.ago(Recenter.DELAY); val vfov = cam.hfov * h / w
        val s = ms / 1000f; ax.coast(s); ay.coast(s)
        val due = Box(0f, ((0.5 + (ax.pos - cam.pan) / cam.hfov) * w).toFloat().coerceIn(0f, w.toFloat()),
            ((0.5 - (ay.pos - cam.tilt) / vfov) * h).toFloat().coerceIn(0f, h.toFloat()), was.w, was.h)
        val b = pick(fish(w / 2f, h / 2f, 0.62f * w), due, s.toDouble(), w)
            ?: look(RECENT, due.x, due.y, 4 * maxOf(MIN_BOX, due.side))?.takeIf { it.s > SURE }   // cio' che il rilevatore non conosce
        if (b != null) {
            ax.see(cam.pan + (b.x / w - 0.5) * cam.hfov, s, cam.hfov); ay.see(cam.tilt + (0.5 - b.y / h) * vfov, s, vfov)
        }
        return b ?: due
    }

    private fun fmt(v: Float) = "%.2f".format(Locale.US, v)

    fun stop() {
        synchronized(this) { if (!active) return; run++; active = false; halt(); zoomGoal = -1 }
        onUpdate?.invoke(JSONObject().put("stopped", true))
    }
}
