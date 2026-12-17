package fr.cabinet.porte

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Le rapport de plantage ne doit jamais contenir de donnée (nom de visiteur…) venue d'un message d'erreur. */
class GardePlantageTest {
    @Test fun messageDeNotreCodeRetire() {
        val e = IllegalStateException("JSON illisible : {\"nom\":\"Marie Dupont\"}", RuntimeException("tel 0612345678"))
        val r = GardePlantage.traceSansDonnees(e)
        assertTrue(r.startsWith("java.lang.IllegalStateException\n"))
        assertTrue(r.contains("Caused by: java.lang.RuntimeException"))
        assertTrue(r.contains("\tat fr.cabinet.porte.GardePlantageTest"))
        assertFalse(r.contains("Marie"))
        assertFalse(r.contains("0612345678"))
    }

    @Test fun messageAndroidGarde() {
        val r = GardePlantage.traceSansDonnees(NullPointerException("Attempt to invoke virtual method getInsetsController on a null object"))
        assertTrue(r.contains("getInsetsController"))
    }
}
