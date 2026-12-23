package com.h96.hwstream

import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class AccessControlTest {
    private val email = "ospite@example.com"
    init { AccessControl.emailHeader = "x-email" }
    private val remoto = AccessControl.identify(mapOf("x-email" to email), "127.0.0.1")

    @After fun tearDown() { AccessControl.emailHeader = "x-email"; AccessControl.setPolicy(email, null, null, null, true) }

    /** Gli stream aperti tengono l'Ident della connessione: il blocco deve valere anche per quello. */
    @Test fun bloccoValePerChiEGiaCollegato() {
        assertFalse(AccessControl.isBlocked(remoto))
        AccessControl.setPolicy(email, true, null, null, false)
        assertTrue(AccessControl.isBlocked(remoto)); assertFalse(AccessControl.can(remoto, "ptz"))
        AccessControl.setPolicy(email, false, null, null, false)
        assertFalse(AccessControl.isBlocked(remoto))
    }

    @Test fun laLanNonSiBlocca() {
        val lan = AccessControl.identify(emptyMap(), "192.168.1.2")
        assertFalse(AccessControl.setPolicy(lan.key, true, null, null, false)); assertFalse(AccessControl.isBlocked(lan))
    }

    @Test fun daUnProxySconosciutoNonSiEntraComeDallaLan() {
        AccessControl.emailHeader = ""
        for (x in listOf(AccessControl.identify(mapOf("x-forwarded-for" to "8.8.8.8"), "192.168.1.9"), AccessControl.identify(mapOf("x-email" to email, "x-real-ip" to "8.8.8.8"), "127.0.0.1"),
            AccessControl.identify(emptyMap(), "8.8.8.8"))) { assertFalse(AccessControl.isAdmin(x)); assertTrue(AccessControl.isBlocked(x)); assertFalse(AccessControl.can(x, "ptz")) }
        for (ip in listOf("192.168.1.9", "10.0.0.3", "127.0.0.1", "fd00::1")) assertTrue(ip, AccessControl.isAdmin(AccessControl.identify(emptyMap(), ip)))
    }
}
