package fr.cabinet.porte.sonnette

import org.junit.Assert.*
import org.junit.Test

class SanteSonnetteTest {
    /** Les codes envoyés par cloudflare-worker.js (surveillerSonnette) sont tous compris par l'appli. */
    @Test fun tousLesCodesDuServeurSontConnus() {
        val serveur = generateSequence(java.io.File("").absoluteFile) { it.parentFile }
            .map { java.io.File(it, "serveur/cloudflare-worker.js") }.first { it.exists() }.readText()
        val bloc = serveur.substringAfter("  s.code = ").substringBefore(";")
        val codes = Regex("\"([a-z-]+)\"").findAll(bloc).map { it.groupValues[1] }.toSet()
        assertEquals(SanteSonnette.Souci.entries.map { it.code }.toSet(), codes)
    }

    @Test fun codeVideOuInconnuNAfficheRien() {
        assertNull(SanteSonnette.Souci.de("")); assertNull(SanteSonnette.Souci.de(null)); assertNull(SanteSonnette.Souci.de("futur"))
    }
}
