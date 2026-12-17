package fr.cabinet.porte

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertesTest {
    private val t0 = 1_000_000_000L
    // (« Faire entrer » et la liste d'attente : ListeAttenteTest)
    private fun a(id: String, minutesAvant: Int, ouverte: Boolean = false) =
        Alerte(id, "rdv", "X", "", "fr", t0 - minutesAvant * 60_000L, ouverte)

    // Accueil, widget et panneau rapide : une alerte d'essai n'est jamais « quelqu'un attend ».
    @Test fun quiAttendALaPorte() {
        assertTrue(a("A", 1).attendALaPorte)
        assertFalse(a("A", 1).copy(essai = true).attendALaPorte)
        assertFalse(a("A", 1, ouverte = true).attendALaPorte)
    }

    // Même règle que le serveur : séparateurs retirés, « + » facultatif, 8 à 15 chiffres.
    @Test fun numerosDeTelephone() {
        assertEquals("0601020304", Alerte.telValide(" 06 01 02 03 04 "))
        assertEquals("0601020304", Alerte.telValide("06.01.02.03.04"))
        assertEquals("+33601020304", Alerte.telValide("+33 (0)6-01-02-03-04".replace("(0)", "")))
        assertEquals("+33601020304", Alerte.telValide("+33601020304"))
        assertEquals("", Alerte.telValide("06;x=1"))
        assertEquals("", Alerte.telValide("tel:0601020304"))
        assertEquals("", Alerte.telValide("12"))
        assertEquals("", Alerte.telValide("0601020"))           // 7 chiffres : refusé, comme le serveur
        assertEquals("", Alerte.telValide("1234567890123456"))  // 16 chiffres
        assertEquals("", Alerte.telValide("0601020304#*31#"))
        assertEquals("", Alerte.telValide("06+01020304"))
    }
}
