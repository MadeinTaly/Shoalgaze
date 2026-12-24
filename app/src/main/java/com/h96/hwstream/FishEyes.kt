package com.h96.hwstream

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

/** I pesci di un fotogramma: numero del fotogramma, misure, pesci gia' senza doppioni. */
internal class Shot(val seq: Long, val w: Int, val h: Int, val fish: List<Seen>)

/** Cio' che l'appello chiede all'hardware; nei test una vasca finta. */
internal interface FishEyes {
    /** Camera aperta e immagini in arrivo (riaccende lo stream se il risparmio energetico l'ha spento). */
    fun ready(): Boolean
    /** I pesci nell'ultimo fotogramma. Si chiama con Tracker.npu preso. [fine]: tutti, anche i piccoli; senza, solo i grandi ma subito. [check] puo' interrompere. */
    fun shot(fine: Boolean = true, check: () -> Unit = {}): Shot?
    /** Un fotogramma nuovo, solo attorno a [f]: costa un terzo di uno sguardo rapido. */
    fun near(f: Seen): Shot?
    /** Cio' che si muove nell'ultima immagine a camera ferma ([Movers]), o in quella piu' vicina al fotogramma [seq], anche se la rete non sa che e' un pesce. */
    fun movers(seq: Long? = null): Shot? = Shot(-1, 0, 0, emptyList())
    /** Le immagini da passare a [movers]: quelle dopo il fotogramma [after], mentre la rete ha guardato solo [now]. */
    fun pictures(after: Long, now: Long): List<Long> = listOf(now)
    /** Luminanza per [Motion], null se manca. */
    fun luma(): FloatArray?
    /** La stessa di una miniatura salvata da [view]. */
    fun luma(file: File): FloatArray? = null
    /** Salva in [file] la foto del pesce [f] dal fotogramma attuale. */
    fun photo(file: File, f: Seen, w: Int, h: Int)
    /** Quanto verrebbe bella ([Portrait.score]). */
    fun beauty(f: Seen, w: Int, h: Int, others: List<Seen> = emptyList()): Float = f.s
    /** La stessa di una foto salvata. */
    fun beauty(file: File): Float = 0f
    /** Cio' che si riconosce in una foto salvata, null se non si legge. */
    fun sketch(file: File): Portrait.Sketch? = look(file)?.let { Portrait.Sketch(it, null) }
    /** Dove ha i colori ([Portrait.layout]): dice da che parte e' girato. */
    fun layout(f: Seen, w: Int, h: Int): FloatArray? = null
    /** L'aspetto ([Look]) in una foto salvata, null se non si legge. */
    fun look(file: File): DoubleArray?
    /** L'aspetto del pesce [f] nell'ultimo [shot], largo [w] e alto [h]; null se l'immagine manca. */
    fun look(f: Seen, w: Int, h: Int): DoubleArray?
    /** Come [look], ma nell'immagine di adesso. */
    fun live(f: Seen, w: Int, h: Int): DoubleArray? = look(f, w, h)
    /** Come [live], misurando di nuovo la luce: il pesce l'ha scelto l'utente, senza uno [shot] prima. */
    fun picked(f: Seen, w: Int, h: Int): DoubleArray? = live(f, w, h)
    /** Salva in [file] la miniatura di tutta l'inquadratura. */
    fun view(file: File)
}

/** Rilevatore di pesci sulla NPU e fotogrammi della camera vera. */
internal object NpuEyes : FishEyes {
    private const val MIN = 0.30f         // piu' severo che nell'inseguimento: qui un falso pesce sbaglia il conto
    private const val BLOCK = 8           // riquadri tra un controllo e l'altro: chi tocca un pesce non aspetta la scansione intera
    private val out = FloatArray(6 * 24)
    private val tiles = Tiles { all -> val out = mutableListOf<List<Seen>>()
        for (c in all.chunked(BLOCK)) { stop(); out += look(c) ?: return@Tiles null }; out }
    private var stop: () -> Unit = {}
    private var scanned = 0L; private var spent = 0L; private var scans = 0; private var runs = 0
    private var light: DoubleArray? = null   // della vasca intera: in primo piano la falserebbe il pesce stesso
    private var frame: ByteArray? = null  // quello analizzato: a fine analisi il pesce si e' gia' spostato

    override fun ready(): Boolean {
        if (!UvcNative.opened) return false
        if (UvcNative.streaming) return true
        if (!UvcNative.restart()) return false
        val end = System.currentTimeMillis() + 3000   // prima, l'immagine e' quella di quando si e' spento
        while (UvcNative.seq() == 0L && System.currentTimeMillis() < end) Thread.sleep(10)
        return UvcNative.seq() > 0
    }

    override fun shot(fine: Boolean, check: () -> Unit): Shot? {
        stop = check
        val g = UvcNative.nativeTrackGrab(-1)
        if (g < 0) return null
        frame = UvcNative.latestFrame()
        val w = g.toInt() ushr 16; val h = g.toInt() and 0xFFFF
        light = lightOf(frame, w, h)
        val side = minOf(w, h).toFloat()
        val fish = if (fine) scan(w, h) else look(listOf(side / 2, w / 2f, w - side / 2).map { Tiles.Tile(it, h / 2f, side) })?.let { Roster.dedupe(it.flatten()) }
        return Shot(g ushr 32, w, h, fish ?: return null)
    }

    private fun scan(w: Int, h: Int): List<Seen>? {
        val t = System.nanoTime()
        if (t - scanned > 3_000_000_000L) { tiles.clear(); spent = 0; scans = 0; runs = 0 }   // un altro lavoro, forse un'altra vasca
        return tiles.scan(w, h, frame?.let { Motion.luma(it, w, h) }).also {
            scanned = System.nanoTime(); spent += scanned - t; runs += tiles.ran
            if (++scans % 20 == 0) { Log.i("FishEyes", "20 fotogrammi interi: ${spent / 20_000_000} ms l'uno, ${runs / 20} riquadri l'uno, ${runs * 1_000_000_000L / maxOf(1, spent)} riquadri/s"); spent = 0; runs = 0 }
        }
    }

    private fun look(all: List<Tiles.Tile>): List<List<Seen>>? {
        val o = UvcNative.nativeFishScan(FloatArray(all.size * 3) { i -> all[i / 3].let { if (i % 3 == 0) it.cx else if (i % 3 == 1) it.cy else it.side } }, MIN) ?: return null
        val fish = List(all.size) { mutableListOf<Seen>() }
        for (i in o.indices step 7) fish[o[i].toInt()].add(Seen(o[i + 6].toInt(), o[i + 1], o[i + 2], o[i + 3], o[i + 4], o[i + 5]))
        return fish
    }

    private fun lightOf(yuv: ByteArray?, w: Int, h: Int) = yuv?.takeIf { it.size == w * h * 2 }?.let { f ->
        Look.light(IntArray(80 * 45) { rgb(f, w, (it % 80) * w / 80, (it / 80) * h / 45) }) }

    override fun movers(seq: Long?): Shot? {
        if (!UvcNative.streaming) return null
        val (s, yuv) = Movers.live.last(UvcNative.width(), UvcNative.height(), seq) ?: return super.movers(seq)
        frame = yuv; light = lightOf(yuv, s.w, s.h)
        return s
    }

    override fun pictures(after: Long, now: Long) = Movers.live.since(after)

    override fun near(f: Seen): Shot? {
        val g = UvcNative.nativeTrackGrab(-1); if (g < 0) return null
        frame = UvcNative.latestFrame()
        val w = g.toInt() ushr 16; val h = g.toInt() and 0xFFFF
        return Shot(g ushr 32, w, h, run(f.x, f.y, (maxOf(f.w, f.h) * 4).coerceIn(h / 2f, h.toFloat())))
    }

    private fun run(cx: Float, cy: Float, side: Float) = UvcNative.nativeFishRun(cx, cy, side, MIN, out).let { n ->
        List(maxOf(0, n)) { val i = it * 6; Seen(out[i + 5].toInt(), out[i], out[i + 1], out[i + 2], out[i + 3], out[i + 4]) } }

    override fun luma(): FloatArray? = UvcNative.latestFrame()?.let { f ->
        val w = Math.round(Math.sqrt(f.size / 2 * 16 / 9.0)).toInt(); Motion.luma(f, w, w * 9 / 16) }

    override fun luma(file: File): FloatArray? = BitmapFactory.decodeFile(file.path)?.let { b ->
        val px = IntArray(Motion.W * Motion.H); Bitmap.createScaledBitmap(b, Motion.W, Motion.H, true).getPixels(px, 0, Motion.W, 0, 0, Motion.W, Motion.H)
        FloatArray(px.size) { val p = px[it]; 0.3f * (p shr 16 and 255) + 0.59f * (p shr 8 and 255) + 0.11f * (p and 255) } }

    override fun beauty(f: Seen, w: Int, h: Int, others: List<Seen>) = frame?.let { Portrait.score(it, w, h, f, others) } ?: 0f

    override fun beauty(file: File) = pixels(file) { yuv, w, h -> Portrait.score(yuv, w, h, Portrait.inside(w, h)) } ?: 0f
    override fun sketch(file: File) = look(file)?.let { l -> Portrait.Sketch(l, pixels(file) { yuv, w, h -> Portrait.layout(yuv, w, h, Portrait.inside(w, h)) }) }

    /** Una foto salvata, di nuovo in YUY2 come i fotogrammi. */
    private fun <T> pixels(file: File, use: (ByteArray, Int, Int) -> T): T? = BitmapFactory.decodeFile(file.path)?.let { b ->
        val w = b.width and 1.inv(); val h = b.height; val px = IntArray(w * h); b.getPixels(px, 0, w, 0, 0, w, h); val o = ByteArray(w * h * 2)
        for (i in px.indices) { val r = px[i] shr 16 and 255; val g = px[i] shr 8 and 255; val u = px[i] and 255
            o[i * 2] = (0.299 * r + 0.587 * g + 0.114 * u).toInt().toByte()
            o[i * 2 + 1] = (if (i % 2 == 0) 128 - 0.169 * r - 0.331 * g + 0.5 * u else 128 + 0.5 * r - 0.419 * g - 0.081 * u).toInt().coerceIn(0, 255).toByte() }
        use(o, w, h) }

    override fun layout(f: Seen, w: Int, h: Int) = frame?.let { Portrait.layout(it, w, h, f) }

    override fun photo(file: File, f: Seen, w: Int, h: Int) {
        val yuv = frame ?: return
        if (yuv.size != w * h * 2) return
        val half = maxOf(f.w, f.h) * 0.65f
        val l = (f.x - half).toInt().coerceIn(0, w - 2) and 1.inv()   // YUY2: due pixel per gruppo
        val t = (f.y - half).toInt().coerceIn(0, h - 2)
        val r = (f.x + half).toInt().coerceIn(l + 2, w); val b = (f.y + half).toInt().coerceIn(t + 2, h)
        FileOutputStream(file).use { YuvImage(yuv, ImageFormat.YUY2, w, h, null).compressToJpeg(Rect(l, t, r, b), 92, it) }
    }

    override fun look(file: File): DoubleArray? = BitmapFactory.decodeFile(file.path)?.let { b ->
        val m = Bitmap.createScaledBitmap(b, Look.SIZE, Look.SIZE, true); val px = IntArray(Look.SIZE * Look.SIZE)
        m.getPixels(px, 0, Look.SIZE, 0, 0, Look.SIZE, Look.SIZE); Look.of(px)
    }

    /** Stesso riquadro di [photo], letto dall'immagine in memoria a passi: deve costare poco, si fa per ogni pesce visto. */
    override fun look(f: Seen, w: Int, h: Int): DoubleArray? {
        val yuv = frame ?: return null; if (yuv.size != w * h * 2) return null
        val n = Look.SIZE; val side = maxOf(f.w, f.h) * 1.3f
        return Look.of(IntArray(n * n) {
            val x = (f.x + (it % n + 0.5f - n / 2) / n * side).toInt().coerceIn(0, w - 1); val y = (f.y + (it / n + 0.5f - n / 2) / n * side).toInt().coerceIn(0, h - 1)
            rgb(yuv, w, x, y)
        }, light)
    }
    private fun rgb(yuv: ByteArray, w: Int, x: Int, y: Int): Int {
        val i = (y * w + x) * 2; val c = (y * w + (x and 1.inv())) * 2   // YUY2: U e V ogni due pixel
        return Look.rgb(yuv[i].toInt() and 255, yuv[c + 1].toInt() and 255, yuv[c + 3].toInt() and 255)
    }

    override fun live(f: Seen, w: Int, h: Int): DoubleArray? { frame = UvcNative.latestFrame(); return look(f, w, h) }

    override fun picked(f: Seen, w: Int, h: Int): DoubleArray? { frame = UvcNative.latestFrame(); light = lightOf(frame, w, h); return look(f, w, h) }

    override fun view(file: File) {
        val yuv = UvcNative.latestFrame() ?: return
        val w = Math.round(Math.sqrt(yuv.size / 2 * 16 / 9.0)).toInt(); val h = w * 9 / 16
        if (yuv.size != w * h * 2) return
        val full = ByteArrayOutputStream().also { YuvImage(yuv, ImageFormat.YUY2, w, h, null).compressToJpeg(Rect(0, 0, w, h), 90, it) }.toByteArray()
        val small = BitmapFactory.decodeByteArray(full, 0, full.size, BitmapFactory.Options().apply { inSampleSize = maxOf(1, w / 320) }) ?: return
        FileOutputStream(file).use { small.compress(Bitmap.CompressFormat.JPEG, 85, it) }
    }
}
