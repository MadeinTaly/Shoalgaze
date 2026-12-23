package com.h96.hwstream

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject

/** Codec VIDEO del sistema, distinguendo quelli hardware (su RK3566: c2.rk.* / OMX.rk.*). */
object HwCodecs {

    private fun all() = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos

    /** Nome del primo encoder HW per [mime], null se assente. */
    fun hwEncoder(mime: String): String? = try {
        all().firstOrNull { info ->
            info.isEncoder && info.supportedTypes.any { it.equals(mime, true) } && isHardware(info)
        }?.name
    } catch (e: Exception) { null }

    /** Da API 29 c'e' isHardwareAccelerated; sotto, euristica sul nome. */
    private fun isHardware(info: MediaCodecInfo): Boolean =
        if (Build.VERSION.SDK_INT >= 29) info.isHardwareAccelerated else nameLooksHw(info.name.lowercase())

    private fun nameLooksHw(n: String): Boolean {
        if ("c2.android" in n || "omx.google" in n || ".sw." in n) return false
        return "rk" in n || "rockchip" in n || "hardware" in n || ("android" !in n && "google" !in n)
    }

    fun toJson(): JSONObject {
        val arr = JSONArray()
        var hwDec = 0
        var hwEnc = 0
        for (info in all()) {
            val mimes = info.supportedTypes.filter { it.startsWith("video/") }
            if (mimes.isEmpty()) continue
            val hw = isHardware(info)
            if (hw) { if (info.isEncoder) hwEnc++ else hwDec++ }
            arr.put(JSONObject().apply {
                put("name", info.name)
                put("type", if (info.isEncoder) "encoder" else "decoder")
                put("hardware", hw)
                put("mimes", JSONArray(mimes))
            })
        }
        return JSONObject().apply {
            put("hw_decoders", hwDec)
            put("hw_encoders", hwEnc)
            put("codecs", arr)
        }
    }
}
