package com.h96.hwstream

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Luci Home Assistant (opzionale): switch.* via REST API, configurate in local.properties (ha.*). */
object HaLights {
    private const val TAG = "HaLights"
    private const val TIMEOUT_MS = 5000
    private val BASE_URL = BuildConfig.HA_URL.trimEnd('/')

    private data class Light(val label: String, val entityId: String)

    // ha.lights = "Etichetta=switch.entity;Altra=switch.altra" (vuoto o ha.url mancante = nessuna luce)
    private val lights = if (BASE_URL.isEmpty()) emptyList() else BuildConfig.HA_LIGHTS.split(';')
        .mapNotNull { p -> p.split('=', limit = 2).takeIf { it.size == 2 }?.let { Light(it[0].trim(), it[1].trim()) } }

    /** Solo le luci configurate sono comandabili (niente entity_id arbitrari dal client). */
    fun isKnown(entityId: String) = lights.any { it.entityId == entityId }

    private fun <T> request(path: String, block: HttpURLConnection.() -> T): T {
        val conn = URL("$BASE_URL/api/$path").openConnection() as HttpURLConnection
        return try {
            conn.connectTimeout = TIMEOUT_MS
            conn.readTimeout = TIMEOUT_MS
            conn.setRequestProperty("Authorization", "Bearer ${BuildConfig.HA_TOKEN}")
            conn.block()
        } finally { conn.disconnect() }
    }

    /** Alterna lo stato di una luce. true se HA ha accettato la richiesta. */
    fun toggle(entityId: String): Boolean = try {
        request("services/switch/toggle") {
            requestMethod = "POST"
            setRequestProperty("Content-Type", "application/json")
            doOutput = true
            outputStream.use { it.write(JSONObject().put("entity_id", entityId).toString().toByteArray()) }
            responseCode == 200 || responseCode == 201
        }
    } catch (e: Exception) {
        Log.w(TAG, "toggle($entityId): ${e.message}")
        false
    }

    /** "on", "off", "unavailable" oppure "unknown" in caso di errore. */
    fun state(entityId: String): String = try {
        request("states/$entityId") {
            if (responseCode != 200) "unknown"
            else JSONObject(inputStream.bufferedReader().use { it.readText() }).optString("state", "unknown")
        }
    } catch (e: Exception) {
        Log.w(TAG, "state($entityId): ${e.message}")
        "unknown"
    }

    /** [{label, entityId, state}] per la UI. */
    fun all() = JSONArray(lights.map {
        JSONObject().put("label", it.label).put("entityId", it.entityId).put("state", state(it.entityId))
    })
}
