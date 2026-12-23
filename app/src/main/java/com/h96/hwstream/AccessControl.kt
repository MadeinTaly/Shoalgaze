package com.h96.hwstream

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Permessi e presenza degli utenti remoti, che arrivano da un proxy con login (Cloudflare Access, Authelia...).
 *
 * IDENTITA': l'header con l'email scritto dal proxy (local.properties, access.email.header). Il proxy deve
 * riscriverlo sempre, altrimenti un client remoto lo falsifica. Senza un header configurato si entra solo dalla LAN.
 * Nessun header di inoltro e indirizzo privato = accesso diretto dalla LAN = admin implicito.
 *
 * PRESENZA: WebSocket aperti (/video, /ws), oppure ultima richiesta HTTP entro PRESENCE_MS
 * (viewer MJPEG, che non tengono un WS).
 */
object AccessControl {

    /** Da local.properties (admin.email): sempre admin, non bloccabile. Vuoto = sentinella mai uguale a un'email. */
    private val BOOTSTRAP_ADMIN: String = BuildConfig.ADMIN_EMAIL.trim().lowercase().ifEmpty { "\u0000none" }

    /** Capacita' granulari attivabili/disattivabili per singola email. */
    private val CAPS = listOf("ptz", "stream", "image", "snapshot", "presets", "lights", "system")

    /** Default per un'email vista per la prima volta: permissiva tranne "system". */
    private val DEFAULT_CAPS = CAPS.toSet() - "system"

    /** Senza WS attivi, un'email risulta "collegata" per questo intervallo dall'ultima richiesta. */
    private const val PRESENCE_MS = 60_000L
    /** Presenze stantie (nessun WS + oltre questo tempo) rimosse dalla mappa. */
    private const val PRESENCE_PRUNE_MS = 15 * 60_000L

    /** Vuoto = nessun proxy con login. */
    internal var emailHeader = BuildConfig.ACCESS_EMAIL_HEADER.trim().lowercase()
    /** Presenti = la richiesta e' passata da un proxy, anche se non e' quello configurato. */
    private val FORWARDED = listOf(BuildConfig.ACCESS_IP_HEADER.trim().lowercase(), "cf-connecting-ip", "x-forwarded-for", "x-real-ip", "forwarded")

    @Volatile private var prefs: SharedPreferences? = null

    private data class Policy(@Volatile var blocked: Boolean, var admin: Boolean, val caps: MutableSet<String>)
    private val policies = ConcurrentHashMap<String, Policy>()

    private class Pres(
        @Volatile var lastSeen: Long,
        val conns: AtomicInteger,
        @Volatile var email: String?,
        @Volatile var ip: String,
        @Volatile var lan: Boolean
    )
    private val presence = ConcurrentHashMap<String, Pres>()

    /** Identita' derivata da una richiesta HTTP/WS. */
    data class Ident(val key: String, val email: String?, val ip: String, val lan: Boolean) {
        val display: String get() = email ?: if (lan) "LAN ($ip)" else "Remoto ($ip)"
    }

    fun attach(ctx: Context) {
        prefs = ctx.getSharedPreferences("access", Context.MODE_PRIVATE)
        load()
    }

    private fun load() {
        policies.clear()
        val s = prefs?.getString("policies", null) ?: return
        try {
            val o = JSONObject(s)
            for (email in o.keys()) {
                val p = o.getJSONObject(email)
                val caps = mutableSetOf<String>()
                p.optJSONArray("caps")?.let { a -> for (i in 0 until a.length()) caps.add(a.getString(i)) }
                policies[email] = Policy(p.optBoolean("blocked", false), p.optBoolean("admin", false), caps)
            }
        } catch (_: Exception) {}
    }

    private fun persist() {
        val o = JSONObject()
        for ((email, p) in policies) {
            o.put(email, JSONObject().apply {
                put("blocked", p.blocked); put("admin", p.admin)
                put("caps", JSONArray(p.caps))
            })
        }
        prefs?.edit()?.putString("policies", o.toString())?.apply()
    }

    // ---- Identita' -------------------------------------------------------------------
    // email presente -> utente autenticato dal proxy.
    // nessuna email MA passata da un proxy, o da un indirizzo pubblico -> REMOTO ANONIMO, NON admin.
    // altrimenti -> vera LAN (accesso diretto al box) -> admin implicito.
    fun identify(headers: Map<String, String>, remoteIp: String?): Ident {
        val email = (if (emailHeader.isEmpty()) null else headers[emailHeader])?.trim()?.lowercase()
            ?.takeIf { it.isNotEmpty() && it != "unknown" }
        val via = FORWARDED.firstNotNullOfOrNull { h -> headers[h]?.trim()?.takeIf { it.isNotEmpty() } } ?: remoteIp?.takeUnless { isPrivate(it) }
        return when {
            email != null -> Ident(email, email, via ?: remoteIp ?: "?", false)
            via != null   -> Ident("remoto:$via", null, via, false)        // remoto anonimo (non admin)
            else          -> Ident("lan:${remoteIp ?: "?"}", null, remoteIp ?: "?", true)  // LAN
        }
    }

    private fun isPrivate(ip: String) = try {
        java.net.InetAddress.getByName(ip).let { it.isSiteLocalAddress || it.isLoopbackAddress || it.isLinkLocalAddress || (it.address.size == 16 && it.address[0].toInt() and 0xFE == 0xFC) }
    } catch (_: Exception) { false }

    private fun policyOf(email: String): Policy =
        policies[email] ?: Policy(false, false, DEFAULT_CAPS.toMutableSet())

    fun isAdmin(ident: Ident): Boolean {
        if (ident.lan) return true                       // LAN = admin implicito
        val e = ident.email ?: return false              // remoto anonimo -> non admin
        if (e == BOOTSTRAP_ADMIN) return true
        return policies[e]?.admin == true
    }

    fun isBlocked(ident: Ident): Boolean {
        if (ident.lan) return false
        val e = ident.email ?: return emailHeader.isEmpty()   // anonimo: senza un proxy con login non si sa chi e'
        if (e == BOOTSTRAP_ADMIN) return false
        return policies[e]?.blocked == true
    }

    fun can(ident: Ident, cap: String): Boolean {
        if (isBlocked(ident)) return false
        if (isAdmin(ident)) return true
        val e = ident.email ?: return DEFAULT_CAPS.contains(cap)   // anonimo: capacita' di default
        return policyOf(e).caps.contains(cap)
    }

    // ---- Presenza --------------------------------------------------------------------
    private fun presenceOf(ident: Ident) =
        presence.getOrPut(ident.key) { Pres(0, AtomicInteger(0), ident.email, ident.ip, ident.lan) }

    fun touch(ident: Ident) {
        val p = presenceOf(ident)
        p.lastSeen = System.currentTimeMillis(); p.email = ident.email; p.ip = ident.ip; p.lan = ident.lan
    }

    fun wsOpen(ident: Ident) {
        val p = presenceOf(ident)
        p.conns.incrementAndGet(); p.lastSeen = System.currentTimeMillis()
    }

    fun wsClose(ident: Ident) {
        presence[ident.key]?.let {
            it.conns.updateAndGet { v -> if (v > 0) v - 1 else 0 }
            it.lastSeen = System.currentTimeMillis()
        }
    }

    private fun connected(p: Pres, now: Long) = p.conns.get() > 0 || (now - p.lastSeen) < PRESENCE_MS

    // ---- JSON per la UI --------------------------------------------------------------
    /** Permessi dell'identita' corrente (usato dal FE per riflettere i controlli). */
    fun whoamiJson(ident: Ident): JSONObject = JSONObject().apply {
        put("email", ident.email ?: JSONObject.NULL)
        put("display", ident.display)
        put("lan", ident.lan)
        put("admin", isAdmin(ident))
        put("blocked", isBlocked(ident))
        put("caps", JSONObject().apply { for (c in CAPS) put(c, can(ident, c)) })
        put("capList", JSONArray(CAPS))
    }

    /**
     * Lista utenti per la sezione impostazioni. Tutti vedono chi e' collegato ORA (display +
     * stato); solo l'admin riceve i campi di gestione (ip, caps, blocked) e anche le email con
     * policy salvata ma non collegate (per poterle gestire in anticipo).
     */
    fun listJson(requester: Ident): JSONObject {
        val now = System.currentTimeMillis()
        val admin = isAdmin(requester)
        presence.entries.removeIf { (_, p) -> p.conns.get() <= 0 && (now - p.lastSeen) > PRESENCE_PRUNE_MS }

        val users = JSONArray()
        val added = HashSet<String>()
        for ((key, p) in presence) {
            if (!connected(p, now)) continue
            added.add(key)
            users.put(userJson(key, p.email, p.ip, p.lan, true, admin, requester))
        }
        if (admin) {
            for (email in policies.keys) {
                if (added.contains(email)) continue
                users.put(userJson(email, email, null, false, false, admin, requester))
            }
        }
        return JSONObject().apply {
            put("users", users)
            put("admin", admin)
            put("capList", JSONArray(CAPS))
            put("me", requester.key)
        }
    }

    private fun userJson(
        key: String, email: String?, ip: String?, lan: Boolean,
        connected: Boolean, admin: Boolean, requester: Ident
    ): JSONObject = JSONObject().apply {
        val isBoot = email == BOOTSTRAP_ADMIN
        put("key", key)
        put("display", email ?: if (lan) "LAN (${ip ?: "?"})" else "Remoto (${ip ?: "?"})")
        put("email", email ?: JSONObject.NULL)
        put("lan", lan)
        put("connected", connected)
        put("you", key == requester.key)
        if (admin) {
            put("ip", ip ?: JSONObject.NULL)
            put("isAdmin", lan || isBoot || (email != null && policies[email]?.admin == true))
            put("blocked", email != null && !isBoot && policies[email]?.blocked == true)
            put("locked", lan || isBoot)   // non modificabile dall'admin
            val caps = JSONObject()
            for (c in CAPS) caps.put(c, if (lan || isBoot) true else policyOf(email ?: "").caps.contains(c))
            put("caps", caps)
        }
    }

    /**
     * Solo admin. Aggiorna la policy di un'email. Ritorna false se il target e' protetto
     * (admin di bootstrap / LAN) o l'email non e' valida.
     */
    @Synchronized
    fun setPolicy(email: String, blocked: Boolean?, admin: Boolean?, caps: Set<String>?, remove: Boolean): Boolean {
        val e = email.trim().lowercase()
        if (e.isEmpty() || e == BOOTSTRAP_ADMIN || e.startsWith("lan:")) return false
        if (remove) { policies.remove(e); persist(); return true }
        val p = policies.getOrPut(e) { Policy(false, false, DEFAULT_CAPS.toMutableSet()) }
        if (blocked != null) p.blocked = blocked
        if (admin != null) p.admin = admin
        if (caps != null) { p.caps.clear(); p.caps.addAll(caps.filter { it in CAPS }) }
        persist()
        return true
    }
}
