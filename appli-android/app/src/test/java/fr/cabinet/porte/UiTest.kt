package fr.cabinet.porte

import org.junit.Assert.assertEquals
import org.junit.Test

class UiTest {
    @Test fun lectureSansEmoji() {
        assertEquals("Régler le son des alertes", Ui.sansEmoji("🔔  Régler le son des alertes"))
        assertEquals("Marie Dupont · Rendez-vous", Ui.sansEmoji("📅  Marie Dupont · Rendez-vous"))
        assertEquals("Demande de RDV", Ui.sansEmoji("☎️ Demande de RDV"))
        assertEquals("Piles faibles (14 %)", Ui.sansEmoji("🔋 Piles faibles (14 %)"))
        assertEquals("Texte normal, accentué : ç é à", Ui.sansEmoji("Texte normal, accentué : ç é à"))
    }
}
