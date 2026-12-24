package com.h96.hwstream

import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.util.Log
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.Response.Status
import fi.iki.elonen.NanoWSD
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/** Server HTTP + WebSocket (stessa porta): UI web, API REST, `/ws` controllo PTZ, `/video` stream HW. */
class WebServer(
    private val ctx: Context,
    port: Int
) : NanoWSD(port) {

    private val ptzSockets = java.util.concurrent.CopyOnWriteArraySet<WebSocket>()

    init {
        PtzController.onState = { s -> broadcast(s) }
        Tracker.onUpdate = { t -> broadcast(obj("track" to t)) }
        FishBook.onChange = { f ->
            broadcast(obj("fish" to f))
            if (f.optBoolean("moved")) broadcast(obj("presets" to PtzController.presetsJson()))
        }
    }

    private fun broadcast(o: JSONObject) {
        ptzSockets.forEach { ws -> try { ws.sendJson(o) } catch (_: Exception) {} }
    }

    override fun openWebSocket(handshake: IHTTPSession): WebSocket =
        if (handshake.uri == "/video") VideoSocket(handshake) else PtzSocket(handshake)

    // ===== Helper =====

    @Suppress("DEPRECATION")
    private fun IHTTPSession.params(): Map<String, String> = parms

    private fun Map<String, String>.int(key: String): Int? = this[key]?.toIntOrNull()

    /** put(k, null) rimuove la chiave: un valore null omette il campo. */
    private fun obj(vararg kv: Pair<String, Any?>): JSONObject =
        JSONObject().apply { for ((k, v) in kv) put(k, v) }

    private fun json(o: JSONObject): Response =
        newFixedLengthResponse(Status.OK, "application/json", o.toString(2))

    private fun jsonErr(msg: String?): Response = json(obj("error" to msg))

    private fun forbidden(msg: String): Response =
        newFixedLengthResponse(Status.FORBIDDEN, "application/json",
            obj("error" to msg, "forbidden" to true).toString())

    private fun text(status: Status, body: String): Response =
        newFixedLengthResponse(status, "text/plain", body)

    private fun jpeg(jpg: ByteArray): Response =
        newFixedLengthResponse(Status.OK, "image/jpeg", ByteArrayInputStream(jpg), jpg.size.toLong())
            .apply { addHeader("Cache-Control", "no-store") }

    private fun WebSocket.sendJson(o: JSONObject) = send(o.toString())

    private fun WebSocket.closeBlocked() {
        try { close(WebSocketFrame.CloseCode.PolicyViolation, "accesso bloccato", false) } catch (_: Exception) {}
    }

    // NanoHTTPD chiude il WS dopo 10s senza traffico IN INGRESSO (su /video il browser non manda
    // mai nulla). Ping server->client ogni 5s: il pong del browser tiene vivo il canale.
    // Chi viene bloccato a canale aperto: [cut] smette subito di servirlo, la chiusura attende il client.
    private fun startKeepalive(ws: WebSocket, ident: AccessControl.Ident, cut: () -> Unit) = Thread {
        try {
            while (ws.isOpen) {
                if (AccessControl.isBlocked(ident)) { cut(); ws.closeBlocked(); break }
                ws.ping(ByteArray(0)); Thread.sleep(5_000)
            }
        } catch (_: Exception) {}
    }.apply { name = "ws-keepalive"; isDaemon = true; start() }

    // ===== WebSocket video =====

    // Setup testuale {video,mime}, poi frame binari [1 byte flag: 1=keyframe,0=delta] + NAL Annex-B.
    inner class VideoSocket(handshake: IHTTPSession) : WebSocket(handshake) {
        private val ident = AccessControl.identify(handshake.headers, handshake.remoteIpAddress)
        // Invio su thread dedicato: un client lento non blocca encoder e altri viewer.
        // Coda oltre 8 frame -> scarta fino al prossimo keyframe e segnala congestione (ABR).
        private val tx = Executors.newSingleThreadExecutor()
        private val pending = AtomicInteger()
        @Volatile private var needKey = false
        private val sink: Sink = sink@{ data, key, seq ->
            if (pending.get() > 8) { needKey = true; VideoHub.congested(); return@sink }
            if (needKey && !key) return@sink
            needKey = false
            // [keyframe][numero del frame, 4 byte][NAL]
            val m = java.nio.ByteBuffer.allocate(data.size + 5).put(if (key) 1 else 0).putInt(seq.toInt()).put(data).array()
            pending.incrementAndGet()
            try { tx.execute { try { send(m) } catch (_: Exception) {} finally { pending.decrementAndGet() } } }
            catch (_: Exception) { pending.decrementAndGet() }
        }

        private fun release() { AccessControl.wsClose(ident); VideoHub.remove(sink); tx.shutdownNow() }

        override fun onOpen() {
            if (AccessControl.isBlocked(ident)) { closeBlocked(); return }
            AccessControl.wsOpen(ident)
            StreamGate.touch()
            if (UvcNative.opened && !UvcNative.streaming) UvcNative.restart()   // riattivazione da idle
            try { sendJson(obj("video" to true, "mime" to VideoHub.mime())) } catch (_: IOException) {}
            VideoHub.add(sink) { try { close(WebSocketFrame.CloseCode.GoingAway, "risoluzione cambiata", false) } catch (_: Exception) {} }
            startKeepalive(this, ident) { VideoHub.remove(sink) }
        }
        override fun onClose(code: WebSocketFrame.CloseCode?, reason: String?, initiatedByRemote: Boolean) = release()
        override fun onException(exception: IOException?) = release()
        override fun onMessage(message: WebSocketFrame) {}
        override fun onPong(pong: WebSocketFrame?) {}
    }

    // ===== HTTP =====

    override fun serveHttp(session: IHTTPSession): Response {
        val ident = AccessControl.identify(session.headers, session.remoteIpAddress)
        AccessControl.touch(ident)

        // Utente bloccato: solo pagina (mostra l'avviso) e whoami.
        if (AccessControl.isBlocked(ident)) {
            return when (session.uri) {
                "/", "/index.html" -> serveAsset("index.html", "text/html")
                "/api/access/whoami" -> json(AccessControl.whoamiJson(ident))
                else -> forbidden("accesso bloccato dall'amministratore")
            }
        }
        capFor(session)?.let { cap ->
            if (!AccessControl.can(ident, cap)) return forbidden("permesso '$cap' non concesso")
        }
        if (session.uri == "/api/access/set" && !AccessControl.isAdmin(ident))
            return forbidden("solo l'amministratore puo' gestire gli accessi")

        return try {
            when (session.uri) {
                "/", "/index.html" -> serveAsset("index.html", "text/html")
                "/manifest.json" -> serveAsset("manifest.json", "application/manifest+json")
                "/icon-192.png", "/icon-512.png" -> serveAsset(session.uri.substring(1), "image/png")
                "/caprasimo.woff2", "/alegreya-sans.woff2", "/alegreya-sans-bold.woff2" -> serveAsset(session.uri.substring(1), "font/woff2")
                "/api/access/whoami" -> json(AccessControl.whoamiJson(ident))
                "/api/access/list" -> json(AccessControl.listJson(ident))
                "/api/access/set" -> handleAccessSet(session)
                "/api/status" -> json(status())
                "/api/codecs" -> json(HwCodecs.toJson())
                "/ptz" -> handlePtz(session)
                "/api/ptz/limits" -> json(PtzController.limitsJson())
                "/api/rawset" -> handleRawSet(session)
                "/api/rawget" -> {
                    val p = session.params()
                    text(Status.OK, UvcNative.rawGet(p.int("unit") ?: 3, p.int("sel") ?: 1, p.int("len") ?: 8))
                }
                "/api/probe" -> text(Status.OK, UvcNative.probe(session.params().int("unit") ?: 1))
                "/api/stream/formats" -> json(obj("formats" to streamFormats()))
                "/api/stream/stats" -> json(streamStats())
                "/api/debug" -> json(debugProbe())
                "/api/ptz/pos" -> json(obj("model" to CamPose.now().let { obj("pan" to (it.pan * 3600).toInt(), "tilt" to (it.tilt * 3600).toInt(), "zoom" to it.zoom.toInt()) }, "real" to (UvcNative.readPtz() ?: JSONObject.NULL), "app" to PtzController.stateJson()))
                "/stream/start" -> handleStreamStart(session)
                "/stream/stop" -> { UvcNative.stop(); json(obj("stopped" to true)) }
                "/stream/snapshot.jpg" -> serveSnapshot()
                "/api/snapshot/hires" -> handleSnapshotHires()
                "/stream/mjpeg" -> serveMjpeg(ident)
                "/api/controls" -> json(obj("controls" to UvcNative.controlsJson()))
                "/api/control/set" -> handleControlSet(session)
                "/api/luma" -> handleLuma(session)
                "/api/vfd" -> handleVfd(session)
                "/api/fish/thumb" -> serveThumb(session)
                "/api/lights" -> json(obj("lights" to HaLights.all()))
                "/api/lights/toggle" -> handleLightsToggle(session)
                "/api/app/restart" -> handleAppRestart()
                "/api/system/reboot" -> handleSystemReboot()
                else -> text(Status.NOT_FOUND, "404")
            }
        } catch (e: Exception) {
            text(Status.INTERNAL_ERROR, "ERR: ${e.message}")
        }
    }

    /** Foto di un tipo di pesce in un acquario (?p=posizione&c=tipo), o dell'acquario se manca c. */
    private fun serveThumb(session: IHTTPSession): Response {
        val p = session.params()
        val f = (p.int("p") ?: -1).let { id -> p.int("c")?.let { FishBook.thumb(id, it, p["s"]?.takeIf { s -> s in Portrait.POSES } ?: Portrait.COVER) } ?: if (p.containsKey("c")) null else FishBook.view(id) } ?: return text(Status.NOT_FOUND, "404")
        return newFixedLengthResponse(Status.OK, "image/jpeg", f.inputStream(), f.length())
            .apply { addHeader("Cache-Control", "max-age=86400") }   // la pagina cambia URL a ogni appello
    }

    private fun status(): JSONObject = obj(
        "app" to "H96 HW Stream",
        "version" to BuildConfig.VERSION_NAME,
        "device" to "${Build.MANUFACTURER} ${Build.MODEL}",
        "android_sdk" to Build.VERSION.SDK_INT,
        "board" to Build.BOARD,
        "hardware" to Build.HARDWARE,
        "uptime_ms" to SystemClock.elapsedRealtime()
    )

    /** Capacita' richiesta per endpoint (null = libero per chi non e' bloccato). */
    private fun capFor(session: IHTTPSession): String? = when (session.uri) {
        "/ptz" -> "ptz"
        "/stream/start", "/stream/stop" -> "stream"
        "/api/control/set" -> "image"
        "/api/luma" -> if (session.params().containsKey("gain")) "image" else null   // senza, si legge soltanto
        "/api/snapshot/hires" -> "snapshot"
        "/api/fish/thumb" -> "presets"
        "/api/lights/toggle" -> "lights"
        "/api/app/restart", "/api/system/reboot" -> "system"
        // control transfer raw / diagnostica USB: potenzialmente distruttivi
        "/api/rawset", "/api/rawget", "/api/probe", "/api/vfd", "/api/debug" -> "system"
        else -> null
    }

    /** Admin: imposta/azzera la policy di un'email. Parametri: email, blocked, admin, caps(CSV), remove. */
    private fun handleAccessSet(session: IHTTPSession): Response {
        val p = session.params()
        val email = p["email"] ?: return jsonErr("email mancante")
        val remove = p["remove"] == "1"
        val blocked = p["blocked"]?.let { it == "1" }
        val admin = p["admin"]?.let { it == "1" }
        val caps = p["caps"]?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()
        return json(obj("ok" to AccessControl.setPolicy(email, blocked, admin, caps, remove)))
    }

    /** Senza parametri legge; con gain+gamma[+ae=0|1] imposta e persiste la luma SW (ae=1: gain = target AE). */
    private fun handleLuma(session: IHTTPSession): Response {
        val p = session.params()
        val g = p.int("gain")
        val gm = p.int("gamma")
        val ae = p["ae"]?.let { it == "1" || it == "true" }
        var ok = true
        if (g != null && gm != null) ok = LumaControl.set(g, gm, ae ?: LumaControl.ae)
        return json(obj("ok" to ok, "gain" to LumaControl.gain, "gamma" to LumaControl.gamma, "ae" to LumaControl.ae))
    }

    /** SET_CUR raw: /api/rawset?unit=3&sel=1&hex=8101043f025fff (esperimenti OSD/VISCA). */
    private fun handleRawSet(session: IHTTPSession): Response {
        val p = session.params()
        val u = p.int("unit") ?: 3
        val s = p.int("sel") ?: 1
        val hex = (p["hex"] ?: "").replace(" ", "")
        if (hex.isEmpty() || hex.length % 2 != 0 || !hex.matches(Regex("[0-9a-fA-F]+")))
            return json(obj("ok" to false, "err" to "hex non valido"))
        // Un SET su FOCUS_ABS/REL/AUTO/SIMPLE del Camera Terminal disattiva l'autofocus di fabbrica
        if (u == 1 && s in setOf(0x06, 0x07, 0x08, 0x13))
            return json(obj("ok" to false, "err" to "selettore fuoco vietato"))
        val data = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        val rc = UvcNative.rawSet(u, s, data)
        return json(obj("ok" to (rc >= 0), "rc" to rc))
    }

    private fun serveAsset(path: String, mime: String): Response =
        newChunkedResponse(Status.OK, mime, ctx.assets.open(path))
            .apply { addHeader("Cache-Control", "no-store, must-revalidate") }   // niente cache: HTML/JS sempre aggiornato

    private fun handlePtz(session: IHTTPSession): Response {
        if (!UvcNative.opened) return jsonErr("libuvc not opened")
        val op = session.params()["op"] ?: ""
        FishBook.stop(); Tracker.stop()
        // reset fuori dal lock di PtzController: dura ~10s e bloccherebbe il joystick
        val success = if (op == "af_reset") UvcNative.resetCamera() else PtzController.step(op)
        return json(PtzController.stateJson().apply { put("op", op); put("success", success) })
    }

    // ===== WebSocket controllo PTZ =====
    // FE->BE {"t":"abs","pan","tilt","zoom"} | {"t":"home"} | {"t":"afReset"} (re-enum USB) |
    //        {"t":"ctrl","id","value"} | preset{Save,Del,Rename,Go,List} | {"t":"ping"}
    // BE->FE stato {"pan","tilt","zoom"}, {"limits"} all'apertura, {"denied":cap}.
    // NB: nessun comando di FUOCO: un SET UVC sul fuoco disattiva l'autofocus di fabbrica.
    inner class PtzSocket(handshake: IHTTPSession) : WebSocket(handshake) {
        private val ident = AccessControl.identify(handshake.headers, handshake.remoteIpAddress)

        override fun onOpen() {
            if (AccessControl.isBlocked(ident)) { closeBlocked(); return }
            AccessControl.wsOpen(ident)
            ptzSockets.add(this)
            StreamGate.touch()
            try {
                sendJson(obj("limits" to PtzController.limitsJson()))
                sendJson(PtzController.stateJson())
                sendJson(obj("presets" to PtzController.presetsJson()))
                sendJson(obj("fish" to FishBook.json()))
                sendJson(obj("perms" to AccessControl.whoamiJson(ident)))
            } catch (_: IOException) {}
            startKeepalive(this, ident) { ptzSockets.remove(this) }
        }

        override fun onClose(code: WebSocketFrame.CloseCode?, reason: String?, initiatedByRemote: Boolean) { closed() }
        override fun onException(exception: IOException?) { closed(); Log.w("HwStream", "ws ex: ${exception?.message}") }
        override fun onPong(pong: WebSocketFrame?) {}

        // nessun controllo aperto = nessuno guarda: l'inseguimento non deve girare a vuoto
        private fun closed() {
            ptzSockets.remove(this); AccessControl.wsClose(ident)
            // da remoto la connessione puo' cadere un attimo: si aspetta che la pagina si ricolleghi
            if (ptzSockets.isEmpty()) Thread {
                Thread.sleep(15_000); if (ptzSockets.isEmpty()) { FishBook.leave(); Tracker.stop() }
            }.apply { isDaemon = true; start() }
        }

        // null = libero (es. ping/presetList)
        private fun capForMsg(t: String): String? = when (t) {
            "abs", "nudge", "zoomBy", "move", "home", "track", "trackStop", "trackMode", "rollCall", "fishFind", "findTanks" -> "ptz"
            "ctrl" -> "image"
            "presetSave", "presetDel", "presetRename", "presetGo", "presetHere", "fishName", "fishDel", "fishOther" -> "presets"
            "afReset" -> "stream"
            else -> null
        }

        override fun onMessage(message: WebSocketFrame) {
            try {
                val o = JSONObject(message.textPayload)
                val t = o.optString("t")
                // Il ping e' solo keepalive (i proxy chiudono i WS idle): NON conta come viewer,
                // altrimenti un tab in background terrebbe la cam sveglia e il power-save non scatterebbe.
                if (t != "ping") { StreamGate.touch(); AccessControl.touch(ident) }
                capForMsg(t)?.let { cap ->
                    if (!AccessControl.can(ident, cap)) {
                        try { sendJson(obj("denied" to cap)) } catch (_: IOException) {}
                        return
                    }
                }
                // un comando manuale interrompe l'inseguimento
                // (lo zoom no: la leva funziona anche durante l'inseguimento)
                val panTilt = t == "move" && (o.optDouble("x", 0.0) != 0.0 || o.optDouble("y", 0.0) != 0.0)
                if (t == "abs" || t == "nudge" || t == "home" || t == "presetGo" || t == "trackStop" || panTilt) {
                    FishBook.stop(); Tracker.stop()
                }
                if (t == "track") FishBook.stop()   // il pesce scelto col dito vince sulla ricerca
                if (t == "move" && o.optDouble("z", 0.0) != 0.0 && !Tracker.active) FishBook.stop()   // anche la leva dello zoom
                when (t) {
                    "track" -> Tracker.start(o.optDouble("x", 0.5), o.optDouble("y", 0.5), o.optLong("f", -1),
                        picked = if (AccessControl.can(ident, "presets")) FishBook::pointed else null)
                    // solo target: il SET USB e' coalescato in PtzController (~12Hz)
                    "abs" -> PtzController.setTarget(o.optInt("pan"), o.optInt("tilt"), o.optInt("zoom"))
                    "nudge" -> PtzController.nudge(o.optDouble("x"), o.optDouble("y"), o.optDouble("r", 1.0))
                    "zoomBy" -> Tracker.zoomBy(o.optDouble("r"))
                    "trackMode" -> { Tracker.cancelZoom(); if (Tracker.active) PtzController.zoom(0.0); Tracker.choose(o.optInt("mode", 0).coerceIn(0, 2)) }
                    "move" -> if (Tracker.active && !panTilt) {
                                  val z = o.optDouble("z", 0.0)
                                  if (z != 0.0) { Tracker.choose(0); Tracker.cancelZoom() }   // la leva vince sulla modalita'
                                  PtzController.zoom(z)
                              }
                              else PtzController.move(o.optDouble("x", 0.0), o.optDouble("y", 0.0), o.optDouble("z", 0.0), o.optInt("fast", 0) == 1)
                    "home" -> { PtzController.home(); sendJson(PtzController.stateJson()) }
                    "afReset" -> sendJson(obj("afReset" to true, "ok" to UvcNative.resetCamera()))
                    "ctrl" -> UvcNative.setControl(o.optInt("id"), o.optInt("value"))
                    "presetSave" -> { FishBook.addTank(if (o.has("name")) o.optString("name") else null); sendJson(obj("presets" to PtzController.presetsJson())) }
                    "presetDel" -> { sendJson(obj("presets" to PtzController.presetDel(o.optInt("id")))); FishBook.forget(o.optInt("id")) }
                    "presetHere" -> FishBook.reframe(o.optInt("id"))
                    "presetRename" -> sendJson(obj("presets" to PtzController.presetRename(o.optInt("id"), o.optString("name"))))
                    "presetGo" -> { PtzController.presetGo(o.optInt("id")); sendJson(PtzController.stateJson()) }
                    "presetList" -> sendJson(obj("presets" to PtzController.presetsJson()))
                    "rollCall" -> FishBook.rollCall(if (o.has("id")) o.optInt("id") else null)
                    "findTanks" -> FishBook.findTanks()
                    "fishFind" -> FishBook.find(o.optInt("id"), o.optInt("cls"))
                    "fishName" -> FishBook.rename(o.optInt("id"), o.optInt("cls"), o.optString("name"))
                    "fishOther" -> FishBook.another(o.optInt("id"), o.optInt("cls", -1))
                    "fishDel" -> FishBook.drop(o.optInt("id"), o.optInt("cls", -1))
                    "ping" -> send("{\"pong\":1}")
                }
            } catch (e: Exception) {
                Log.w("HwStream", "ws msg err: ${e.message}")
            }
        }
    }

    // ===== STREAM VIDEO CAMERA UVC (libuvc / UvcNative) =====
    // Risoluzioni YUYV dai descrittori SuperSpeed della 045e:8888.
    private val resolutions = listOf(
        1920 to 1080, 1280 to 720, 1024 to 768, 800 to 600, 1024 to 576, 960 to 540,
        704 to 576, 640 to 480, 576 to 448, 768 to 448, 640 to 360, 512 to 288, 352 to 288, 176 to 144
    )
    private val defaultW = 1280
    private val defaultH = 720
    private val defaultFps = 30

    private fun streamFormats(): JSONArray =
        JSONArray().apply { for ((w, h) in resolutions) put(obj("w" to w, "h" to h)) }

    private fun streamStats(): JSONObject = obj(
        "loaded" to UvcNative.loaded,
        "opened" to UvcNative.opened,
        "streaming" to UvcNative.streaming,
        "width" to UvcNative.width(), "height" to UvcNative.height(),
        "frames" to UvcNative.frames(), "seq" to UvcNative.seq(),
        "usbErrors" to UvcNative.usbErrors()
    )

    /** Sonda SOLO LETTURA: non tocca StreamGate, camera o encoder. seq/ts danno gli fps reali tra due letture. */
    private fun debugProbe(): JSONObject = JSONObject().apply {
        val rt = Runtime.getRuntime()
        put("ts", System.currentTimeMillis())
        put("uptime_ms", SystemClock.elapsedRealtime())
        put("stream", streamStats())
        put("idle_ms", StreamGate.idleMs())
        put("video_ws_clients", VideoHub.clientCount())
        put("video_kbps", VideoHub.bitrateKbps())
        put("heap_used_mb", (rt.totalMemory() - rt.freeMemory()) / 1048576)
        put("heap_max_mb", rt.maxMemory() / 1048576)
        put("threads", Thread.activeCount())
        if (UvcNative.opened) {   // solo GET USB
            put("ptz_real", UvcNative.readPtz() ?: JSONObject.NULL)
            put("controls", UvcNative.controlsJson())
        }
        put("ptz_app", PtzController.stateJson())
        put("log", JSONArray(recentWarnings()))
    }

    /** Ultimi W/E del solo processo app (logcat del proprio pid: nessun permesso richiesto). */
    private fun recentWarnings(): List<String> = try {
        val pr = ProcessBuilder("logcat", "-d", "-t", "60", "--pid", Process.myPid().toString(), "*:W")
            .redirectErrorStream(true).start()
        val lines = pr.inputStream.bufferedReader().readLines()
        pr.waitFor(); lines.takeLast(60)
    } catch (e: Exception) { listOf("logcat: ${e.message}") }

    private fun handleStreamStart(session: IHTTPSession): Response {
        if (!UvcNative.opened) return jsonErr("libuvc not opened")
        val p = session.params()
        val w = p.int("w") ?: defaultW
        val h = p.int("h") ?: defaultH
        val fps = p.int("fps") ?: defaultFps
        val ok = UvcNative.start(w, h, fps)
        StreamGate.touch()
        return json(obj("started" to ok, "w" to w, "h" to h, "fps" to fps))
    }

    /** Per snapshot/mjpeg on-demand. */
    private fun ensureStreaming() {
        if (UvcNative.opened && !UvcNative.streaming) {
            UvcNative.start(defaultW, defaultH, defaultFps)
            Thread.sleep(500)
        }
    }

    /** YuvImage non supporta YUY2: converte in NV21 (VU interleaved, sottocampionato 2x2). */
    private fun yuyvToJpeg(yuy2: ByteArray, w: Int, h: Int, quality: Int = 80): ByteArray {
        val nv21 = ByteArray(w * h * 3 / 2)
        var yi = 0
        var p = 0
        for (i in 0 until w * h) { nv21[yi++] = yuy2[p]; p += 2 }
        var uvi = w * h
        for (row in 0 until h step 2) {
            var base = row * w * 2
            for (col in 0 until w step 2) {
                val u = yuy2[base + 1]
                val v = yuy2[base + 3]
                nv21[uvi++] = v
                nv21[uvi++] = u
                base += 4
            }
        }
        val out = ByteArrayOutputStream()
        YuvImage(nv21, ImageFormat.NV21, w, h, null).compressToJpeg(Rect(0, 0, w, h), quality, out)
        return out.toByteArray()
    }

    private fun serveSnapshot(): Response {
        if (!UvcNative.opened) return text(Status.NOT_FOUND, "libuvc not opened")
        StreamGate.touch()
        ensureStreaming()
        val f = UvcNative.latestFrame() ?: return text(Status.NO_CONTENT, "no frame")
        val w = UvcNative.width()
        val h = UvcNative.height()
        if (f.size != w * h * 2) return text(Status.NO_CONTENT, "frame size mismatch")
        return jpeg(yuyvToJpeg(f, w, h))
    }

    private fun serveMjpeg(ident: AccessControl.Ident): Response {
        if (!UvcNative.opened) return text(Status.NOT_FOUND, "libuvc not opened")
        StreamGate.touch()
        ensureStreaming()
        val boundary = "hwstreamframe"
        val ins = object : InputStream() {
            private var buf: ByteArray = ByteArray(0)
            private var off = 0
            private var lastSeq = -1L
            override fun read(): Int {
                val b = ByteArray(1); val n = read(b, 0, 1); return if (n <= 0) -1 else b[0].toInt() and 0xFF
            }
            override fun read(b: ByteArray, o: Int, l: Int): Int {
                while (off >= buf.size) {
                    if (AccessControl.isBlocked(ident)) return -1
                    var seq = UvcNative.seq()
                    var tries = 0
                    while (seq == lastSeq && tries < 200) { Thread.sleep(10); seq = UvcNative.seq(); tries++ }
                    val f = UvcNative.latestFrame() ?: return -1
                    lastSeq = seq
                    StreamGate.touch()   // viewer MJPEG attivo
                    val w = UvcNative.width()
                    val h = UvcNative.height()
                    if (f.size != w * h * 2) return -1
                    val jpg = yuyvToJpeg(f, w, h, 70)
                    val head = "--$boundary\r\nContent-Type: image/jpeg\r\nContent-Length: ${jpg.size}\r\n\r\n"
                    val out = ByteArrayOutputStream()
                    out.write(head.toByteArray()); out.write(jpg); out.write("\r\n".toByteArray())
                    buf = out.toByteArray(); off = 0
                }
                val n = minOf(l, buf.size - off)
                System.arraycopy(buf, off, b, o, n); off += n
                return n
            }
        }
        return newChunkedResponse(Status.OK, "multipart/x-mixed-replace; boundary=$boundary", ins)
            .apply { addHeader("Cache-Control", "no-store") }
    }

    private val hiresLock = Any()

    private fun waitFrame(w: Int, h: Int, attempts: Int): ByteArray? {
        repeat(attempts) {
            UvcNative.latestFrame()?.let { if (it.size == w * h * 2) return it }
            Thread.sleep(100)
        }
        return null
    }

    /**
     * Snapshot a risoluzione massima: 1920x1080 (8s), fallback 1280x720 (5s); poi ripristina la
     * risoluzione precedente (o stop se in idle). Serializzato per non confliggere col watchdog.
     */
    private fun handleSnapshotHires(): Response {
        if (!UvcNative.opened) return jsonErr("libuvc not opened")
        synchronized(hiresLock) {
            StreamGate.touch()
            val wasStreaming = UvcNative.streaming || UvcNative.failed   // lo stop finale cancellerebbe i tentativi del watchdog
            val prevW = UvcNative.width()
            val prevH = UvcNative.height()
            val fps = 25
            try {
                var w = 1920
                var h = 1080
                UvcNative.start(w, h, fps)
                var frame = waitFrame(w, h, 80)
                if (frame == null) {
                    w = 1280; h = 720
                    UvcNative.start(w, h, fps)
                    frame = waitFrame(w, h, 50)
                }
                if (frame == null) return jsonErr("frame timeout")
                val jpg = yuyvToJpeg(frame, w, h, 90)
                StreamGate.touch()
                return jpeg(jpg)
            } catch (e: Exception) {
                return jsonErr(e.message ?: "unknown error")
            } finally {
                try {
                    if (wasStreaming && prevW > 0 && prevH > 0) UvcNative.start(prevW, prevH, fps) else UvcNative.stop()
                } catch (_: Exception) {}
            }
        }
    }

    /** Riavvia l'app chiudendo il processo. */
    private fun handleAppRestart(): Response {
        // niente `am force-stop`: ferma anche il comando che dovrebbe riavviare. Il servizio START_STICKY risorge da solo
        Thread { Thread.sleep(300); Process.killProcess(Process.myPid()) }.start()
        return json(obj("restarting" to true))
    }

    /** Riavvia Android via root (`svc power reboot`, il path pulito su questo box userdebug). */
    private fun handleSystemReboot(): Response {
        Thread {
            try { Thread.sleep(300) } catch (_: InterruptedException) {}
            try {
                su("sh", "-c", "svc power reboot || reboot")
            } catch (e: Exception) {
                Log.w("HwStream", "reboot root failed: ${e.message}")
            }
        }.start()
        return json(obj("rebooting" to true))
    }

    /** Diagnostica VFD: /api/vfd?nr=7,5,9&val=1,0,1 (liste CSV di numeri ioctl e valori). */
    private fun handleVfd(session: IHTTPSession): Response {
        val p = session.params()
        fun list(k: String) = (p[k] ?: "").split(",").mapNotNull { it.trim().toIntOrNull() }
        val nrs = list("nr"); val vals = list("val")
        if (nrs.isEmpty()) return jsonErr("nr mancante, es: /api/vfd?nr=7,5,9&val=1,0,1")
        return json(obj("vfd" to VfdControl.raw(nrs, vals)))
    }

    private fun handleControlSet(session: IHTTPSession): Response {
        val p = session.params()
        val id = p.int("id") ?: return jsonErr("id mancante")
        val value = p.int("value") ?: return jsonErr("value mancante")
        val ok = UvcNative.setControl(id, value)
        return json(obj("id" to id, "value" to value, "success" to ok))
    }

    /** Toggle di una luce Home Assistant (/api/lights/toggle?id=<entityId>) su thread di lavoro, attesa max 6s. */
    private fun handleLightsToggle(session: IHTTPSession): Response {
        val entityId = session.params()["id"] ?: return jsonErr("id mancante")
        if (!HaLights.isKnown(entityId)) return jsonErr("luce non configurata")
        val task = FutureTask(Callable {
            val prevState = HaLights.state(entityId)
            val ok = HaLights.toggle(entityId)
            var newState = "unknown"
            if (ok) {
                for (i in 1..3) {
                    Thread.sleep(400)
                    newState = HaLights.state(entityId)
                    if (newState != prevState && newState != "unknown") break
                }
            }
            obj("ok" to ok, "state" to newState)
        })
        Thread(task).start()
        return try {
            json(task.get(6, TimeUnit.SECONDS))
        } catch (_: TimeoutException) {
            jsonErr("timeout")
        } catch (_: InterruptedException) {
            jsonErr("interrupted")
        } catch (e: ExecutionException) {
            jsonErr(e.cause?.message ?: "unknown error")
        }
    }

}
