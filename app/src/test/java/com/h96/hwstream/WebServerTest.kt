package com.h96.hwstream

import android.content.ContextWrapper
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.DataInputStream
import java.net.HttpURLConnection
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL

/** Server vero su una porta locale: chi arriva senza header e' la LAN, con l'header e' un ospite remoto. */
class WebServerTest {
    private val ospite = "ospite@example.com"
    private lateinit var srv: WebServer
    private var prima = ""

    @Before fun su() { prima = AccessControl.emailHeader; AccessControl.emailHeader = "x-email"; srv = WebServer(ContextWrapper(null), 0); srv.start(10_000, true) }
    @After fun giu() { srv.stop(); AccessControl.setPolicy(ospite, null, null, null, true); AccessControl.emailHeader = prima }

    private class Risposta(private val c: Int, private val b: String) { fun statusCode() = c; fun body() = b }
    private fun get(path: String, vararg h: String): Risposta {
        val c = URL("http://127.0.0.1:${srv.listeningPort}$path").openConnection() as HttpURLConnection
        c.connectTimeout = 5000; c.readTimeout = 10_000; for (k in h.indices step 2) c.setRequestProperty(h[k], h[k + 1])
        return try { Risposta(c.responseCode, (if (c.responseCode < 400) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: "") } finally { c.disconnect() }
    }
    private fun daOspite(path: String) = get(path, "x-email", ospite)
    private fun permessi(vararg caps: String) = AccessControl.setPolicy(ospite, false, false, caps.toSet(), false)

    // il riavvio del box non si chiama mai con il permesso: in caso di errore partirebbe davvero
    private val diSistema = listOf("/api/app/restart", "/api/system/reboot", "/api/rawset?hex=00", "/api/rawget", "/api/probe", "/api/vfd", "/api/debug")

    @Test fun lOspiteNonToccaIlSistemaNeGliAccessi() {
        for (p in diSistema + "/api/access/set?email=$ospite&admin=1") assertEquals(p, 403, daOspite(p).statusCode())
        assertFalse(AccessControl.isAdmin(AccessControl.identify(mapOf("x-email" to ospite), "127.0.0.1")))
    }

    @Test fun ogniComandoVuoleIlSuoPermesso() {
        val rotte = mapOf("/ptz?op=stop" to "ptz", "/stream/stop" to "stream", "/stream/start" to "stream", "/api/control/set?id=1&value=1" to "image", "/api/luma?gain=5&gamma=5" to "image",
            "/api/snapshot/hires" to "snapshot", "/api/fish/thumb?p=1" to "presets", "/api/rawget" to "system")
        for ((p, cap) in rotte) {
            permessi(*(listOf("ptz", "stream", "image", "snapshot", "presets", "system") - cap).toTypedArray()); assertEquals("$p senza $cap", 403, daOspite(p).statusCode())
            permessi(cap); assertNotEquals("$p con $cap", 403, daOspite(p).statusCode())
        }
        permessi(); assertEquals("leggere la luminosita' e' libero", 200, daOspite("/api/luma").statusCode())
    }

    @Test fun chiEBloccatoVedeSoloLAvviso() {
        assertEquals(200, get("/api/access/set?email=$ospite&blocked=1").statusCode())
        for (p in listOf("/ptz?op=stop", "/stream/mjpeg", "/stream/snapshot.jpg", "/api/status", "/api/access/list", "/api/ptz/pos")) assertEquals(p, 403, daOspite(p).statusCode())
        assertTrue(JSONObject(daOspite("/api/access/whoami").body()).getBoolean("blocked"))
    }

    @Test fun daUnProxySenzaEmailNonSiEAmministratori() {
        for (p in diSistema + "/api/access/set?email=$ospite&admin=1") assertEquals(p, 403, get(p, "X-Forwarded-For", "8.8.8.8").statusCode())
    }

    /** Un SET sul fuoco spegne l'autofocus di fabbrica: vietato anche all'amministratore. */
    @Test fun ilFuocoNonSiToccaMai() {
        for (sel in listOf(6, 7, 8, 19)) assertTrue("$sel", get("/api/rawset?unit=1&sel=$sel&hex=00").body().contains("fuoco vietato"))
        assertFalse(get("/api/rawset?unit=1&sel=14&hex=00000000").body().contains("vietato"))
    }

    @Test fun iComandiRawMalformatiSiRifiutano() { for (h in listOf("", "0", "zz", "0x10")) assertTrue(h, get("/api/rawset?unit=3&sel=1&hex=$h").body().contains("hex non valido")) }

    @Test fun laLuminositaFuoriScalaNonCambiaNulla() {
        val g = LumaControl.gain
        for (q in listOf("gain=9&gamma=100", "gain=301&gamma=100", "gain=100&gamma=29", "gain=100&gamma=301")) assertFalse(q, JSONObject(get("/api/luma?$q").body()).getBoolean("ok"))
        assertEquals(g, LumaControl.gain)
    }

    /** Client WebSocket ridotto all'osso: testi corti in uscita, testi e chiusura in arrivo. */
    private inner class Canale(path: String) {
        private val so = Socket("127.0.0.1", srv.listeningPort); private val inp = DataInputStream(so.getInputStream().buffered())
        init {
            so.getOutputStream().write("GET $path HTTP/1.1\r\nHost: x\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nx-email: $ospite\r\n\r\n".toByteArray())
            so.soTimeout = 5000; var fine = 0
            while (fine < 4) fine = when (inp.read()) { -1 -> error("chiuso"); 13 -> if (fine % 2 == 0) fine + 1 else 1; 10 -> fine + 1; else -> 0 }
        }
        fun manda(t: String) { val b = "{\"t\":\"$t\"}".toByteArray(); so.getOutputStream().write(byteArrayOf(0x81.toByte(), (0x80 or b.size).toByte(), 0, 0, 0, 0) + b) }
        /** Legge finche' arriva un messaggio che contiene [che]; la chiusura vale "chiuso <codice>", o "chiuso" se la connessione cade e basta. */
        fun aspetta(che: String, s: Int = 5): Boolean {
            val fine = System.nanoTime() + s * 1_000_000_000L
            try {
                while (true) {
                    so.soTimeout = ((fine - System.nanoTime()) / 1_000_000).toInt().also { if (it <= 0) return false }
                    val op = inp.read(); if (op < 0) { visti += "chiuso"; return che == "chiuso" }
                    val n = inp.read().let { if (it == 126) inp.readUnsignedShort() else if (it == 127) inp.readLong().toInt() else it }
                    val b = ByteArray(n).also { inp.readFully(it) }
                    val x = if (op and 15 == 8) "chiuso ${(b[0].toInt() and 255 shl 8) or (b[1].toInt() and 255)}" else String(b)
                    visti += "$op:${x.take(40)}"; if (x.contains(che)) return true
                }
            } catch (_: SocketTimeoutException) { return false }
        }
        val visti = mutableListOf<String>()
        fun via() = so.close()
    }

    @Test fun ancheDalCanaleDeiComandiServeIlPermesso() {
        permessi(); val c = Canale("/ws"); assertTrue(c.aspetta("perms"))
        val comandi = mapOf("ptz" to listOf("abs", "nudge", "zoomBy", "move", "home", "track", "trackStop", "trackMode", "rollCall", "fishFind", "findTanks"), "image" to listOf("ctrl"), "stream" to listOf("afReset"),
            "presets" to listOf("presetSave", "presetDel", "presetRename", "presetGo", "presetHere", "fishName", "fishDel", "fishOther"))
        for ((cap, l) in comandi) for (t in l) { c.manda(t); assertTrue("$t senza $cap", c.aspetta("{\"denied\":\"$cap\"}")) }
        c.manda("ping"); assertTrue(c.aspetta("pong")); c.via()
    }

    @Test fun chiVieneBloccatoPerdeIlCanaleAperto() {
        val c = Canale("/ws"); assertTrue(c.aspetta("perms"))
        AccessControl.setPolicy(ospite, true, null, null, false)
        c.manda("move"); assertTrue("comando rifiutato subito ${c.visti}", c.aspetta("denied"))
        assertTrue("canale chiuso ${c.visti}", c.visti.any { "chiuso" in it } || c.aspetta("chiuso", 8))   // i due arrivano in qualsiasi ordine, e la connessione puo' cadere prima del codice
    }

    @Test fun chiEGiaBloccatoNonApreIlVideo() {
        AccessControl.setPolicy(ospite, true, null, null, false); val n = VideoHub.clientCount()
        assertTrue(Canale("/video").aspetta("chiuso 1008")); assertEquals(n, VideoHub.clientCount())
    }
}
