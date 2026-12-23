package com.h96.hwstream

import org.junit.Assert.*
import org.junit.Test

class ReacquireTest {
    @Test fun aPariSomiglianzaVinceIlPiuVicino() {
        assertTrue(Reacquire.rank(0.6f, 0.05, 1.0)!! > Reacquire.rank(0.6f, 0.2, 1.0)!!)
    }

    @Test fun unSosiaLontanoNonBatteQuelloVicino() {
        assertTrue(Reacquire.rank(0.60f, 0.02, 0.5)!! > Reacquire.rank(0.65f, 0.17, 0.5)!!)
    }

    @Test fun subitoNonPuoEssereLontanoDopoSi() {
        assertNull(Reacquire.rank(0.9f, 0.4, 0.2)); assertNotNull(Reacquire.rank(0.9f, 0.4, 4.0))
    }

    @Test fun conIlTempoServePiuSomiglianza() {
        assertNotNull(Reacquire.rank(0.45f, 0.02, 0.3)); assertNull(Reacquire.rank(0.45f, 0.02, 3.0))
    }

    @Test fun inAttesaValeSoloChiTornaDaDovEUscito() {
        assertTrue(Reacquire.cameBack(0.3)); assertFalse(Reacquire.cameBack(0.7))
    }

    @Test fun laPortataHaUnTetto() { assertEquals(Reacquire.reach(10.0), Reacquire.reach(60.0), 0.0) }
}
