package com.h96.hwstream

import org.junit.Assert.*
import org.junit.Test

class StreamingServiceTest {
    private fun hung(stopDa: Long?, battitoDa: Long, now: Long = 1_000_000) = StreamingService.hung(now, stopDa?.let { now - it } ?: 0L, now - battitoDa)

    @Test fun unoStopNormaleOLentoNonRiavvia() { for (ms in listOf(0L, 500L, 2_000L, 6_000L)) assertNull("$ms", hung(ms, ms)) }

    @Test fun loStopAppesoRiavviaMoltoPrimaDellaCameraBloccata() = assertEquals("stop del video appeso", hung(8_001, 8_001))

    /** Un reset USB dura circa 20 s: non deve sembrare un blocco. */
    @Test fun ilResetUsbNonRiavvia() = assertNull(hung(null, 25_000))

    @Test fun senzaStopSiRiavviaSoloACameraBloccata() = assertEquals("camera bloccata", hung(null, 45_001))
}
