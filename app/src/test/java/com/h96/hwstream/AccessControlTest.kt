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

    /** SharedPreferences in memoria: basta quello che usa AccessControl. */
    private class Memoria : android.content.ContextWrapper(null) {
        val dati = HashMap<String, String?>()
        private fun <T> finto(c: Class<T>, f: (String, Array<Any?>) -> Any?): T = c.cast(java.lang.reflect.Proxy.newProxyInstance(c.classLoader, arrayOf(c)) { _, m, a -> f(m.name, a ?: emptyArray()) })
        private val ed: android.content.SharedPreferences.Editor = finto(android.content.SharedPreferences.Editor::class.java) { n, a -> if (n == "putString") { dati[a[0] as String] = a[1] as String?; editor() } else null }
        private fun editor() = ed
        private val sp = finto(android.content.SharedPreferences::class.java) { n, a -> if (n == "edit") ed else if (n == "getString") dati[a[0]] ?: a[1] else null }
        override fun getSharedPreferences(name: String?, mode: Int) = sp
    }

    @Test fun ilBloccoSopravviveAlRiavvio() {
        val m = Memoria(); AccessControl.attach(m)
        AccessControl.setPolicy(email, true, null, setOf("ptz", "inventato"), false)
        AccessControl.attach(Memoria()); assertFalse("memoria vuota", AccessControl.isBlocked(remoto))
        AccessControl.attach(m); assertTrue(AccessControl.isBlocked(remoto))
        AccessControl.setPolicy(email, false, null, null, false); AccessControl.attach(m)
        assertTrue(AccessControl.can(remoto, "ptz")); assertFalse(AccessControl.can(remoto, "lights")); assertFalse(AccessControl.can(remoto, "inventato"))
        AccessControl.attach(Memoria())
    }

    @Test fun ilPromossoGestisceMaIlBloccoVince() {
        AccessControl.setPolicy(" OSPITE@example.com ", null, true, null, false)
        assertTrue(AccessControl.isAdmin(remoto)); assertTrue(AccessControl.can(remoto, "system"))
        AccessControl.setPolicy(email, true, null, null, false); assertFalse(AccessControl.can(remoto, "system"))
    }
}
