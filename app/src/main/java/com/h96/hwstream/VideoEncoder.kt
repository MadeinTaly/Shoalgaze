package com.h96.hwstream

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import android.util.Log

/**
 * Comprime i frame della camera (NV12) con l'encoder HW ed emette NAL Annex-B.
 * Ogni keyframe ha VPS/SPS/PPS in testa: un client puo' agganciarsi a stream in corso.
 */
class VideoEncoder(
    val mime: String,                  // "video/hevc" o "video/avc"
    private val width: Int,
    private val height: Int,
    private val fps: Int,
    private val bitrate: Int,
    private val onUnit: (ByteArray, Boolean, Long) -> Unit   // (annexB, keyframe, numero del frame camera)
) {
    private var codec: MediaCodec? = null
    @Volatile private var running = false
    private var thread: Thread? = null
    private var config: ByteArray? = null     // VPS/SPS/PPS Annex-B
    private val tag = "HwEnc"


    fun start(): Boolean {
        try {
            val fmt = MediaFormat.createVideoFormat(mime, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)   // keyframe ogni 1s
                setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
            }
            val name = HwCodecs.hwEncoder(mime)
            // HEVC software e' troppo lento per il live: senza encoder HW si ripiega su H264
            if (name == null && mime == "video/hevc") { Log.i(tag, "nessun encoder HEVC HW"); return false }
            val c = if (name != null) MediaCodec.createByCodecName(name) else MediaCodec.createEncoderByType(mime)
            codec = c
            c.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            c.start()
            running = true
            thread = Thread({ loop(c) }, "hw-enc").also { it.start() }
            Log.i(tag, "encoder avviato: ${c.name} mime=$mime ${width}x$height@$fps ${bitrate/1000}kbps")
            return true
        } catch (e: Exception) {
            Log.e(tag, "start fallito: ${e.message}", e)
            stop(); return false
        }
    }

    private fun loop(c: MediaCodec) {
        val nv12 = ByteArray(width * height * 3 / 2)
        val info = MediaCodec.BufferInfo()
        var lastSeq = -1L
        val frameIntervalUs = 1_000_000L / fps
        var ptsUs = 0L
        val seqOf = HashMap<Long, Long>()   // pts -> frame camera
        while (running) {
            // INPUT: prendi un frame NUOVO (poll su seq) e mandalo all'encoder
            val seq = UvcNative.seq()
            if (seq != lastSeq) {
                val n = UvcNative.frameNV12(nv12)
                if (n > 0) {
                    val ii = c.dequeueInputBuffer(5000)
                    if (ii >= 0) {
                        val ib = c.getInputBuffer(ii)!!
                        ib.clear(); ib.put(nv12, 0, n)
                        c.queueInputBuffer(ii, 0, n, ptsUs, 0)
                        seqOf[ptsUs] = seq
                        ptsUs += frameIntervalUs
                        lastSeq = seq
                    }
                }
            }
            // OUTPUT: drena i NAL pronti
            var oi = c.dequeueOutputBuffer(info, 5000)
            while (oi >= 0) {
                val ob = c.getOutputBuffer(oi)!!
                ob.position(info.offset); ob.limit(info.offset + info.size)
                val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                val isKey = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                val bytes = ByteArray(info.size); ob.get(bytes)
                if (isConfig) {
                    config = bytes                       // VPS/SPS/PPS: tienili da parte
                } else {
                    val cfg = config
                    onUnit(if (isKey && cfg != null) cfg + bytes else bytes, isKey, seqOf.remove(info.presentationTimeUs) ?: 0L)
                    if (seqOf.size > 60) seqOf.clear()   // frame scartati dall'encoder
                }
                c.releaseOutputBuffer(oi, false)
                oi = c.dequeueOutputBuffer(info, 0)
            }
            if (seq == lastSeq && oi == MediaCodec.INFO_TRY_AGAIN_LATER) {
                try { Thread.sleep(5) } catch (_: InterruptedException) {}
            }
        }
    }

    /** Bitrate al volo (ABR): nessun riavvio dell'encoder. */
    fun setBitrate(bps: Int) {
        setParam(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bps)
    }

    /** Forza un keyframe immediato (client appena connesso non aspetta fino a 1s). */
    fun requestKeyframe() {
        setParam(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
    }

    private fun setParam(key: String, value: Int) {
        try { codec?.setParameters(Bundle().apply { putInt(key, value) }) } catch (_: Exception) {}
    }

    fun stop() {
        running = false
        try { thread?.join(500) } catch (_: InterruptedException) {}
        thread = null
        try { codec?.stop() } catch (_: Exception) {}
        try { codec?.release() } catch (_: Exception) {}
        codec = null
    }
}
