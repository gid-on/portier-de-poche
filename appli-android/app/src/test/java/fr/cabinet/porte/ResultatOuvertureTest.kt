package fr.cabinet.porte

import fr.cabinet.porte.Porte.Etat
import fr.cabinet.porte.Porte.Issue
import fr.cabinet.porte.Porte.Operation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** La même règle d'affichage du résultat sur l'accueil, l'écran « Quelqu'un attend » et le panneau rapide. */
class ResultatOuvertureTest {

    private fun a(issue: Issue, message: String = "porte ouverte", conseil: String? = null) = Affichage.de(issue, message, conseil)

    @Test fun porteOuverteVerteEtSeFermeSeule() {
        val r = a(Issue.REUSSIE)
        assertEquals(Teinte.VERT, r.teinte); assertEquals(2_000L, r.fermerApresMs); assertFalse(r.reessayer)
        assertEquals("✓ Porte ouverte", r.ligne)
    }

    @Test fun essaiOrangeSeFermeSeuleEtLeDit() {
        val r = a(Issue.ESSAI, "porte ouverte (essai)")
        assertEquals(Teinte.ORANGE, r.teinte); assertEquals(2_500L, r.fermerApresMs)
        assertEquals("Version de test : la vraie porte est restée fermée.", r.conseil)
    }

    @Test fun incertainOrangeResteAffiche() {
        val r = a(Issue.INCERTAIN, "Commande envoyée, mais pas de confirmation", "Vérifie si la porte s'est ouverte AVANT de réessayer.")
        assertEquals(Teinte.ORANGE, r.teinte); assertNull("il faut le voir", r.fermerApresMs)
        assertFalse("jamais « Réessayer » si l'ordre est peut-être parti", r.reessayer)
        assertEquals("⚠ Commande envoyée, mais pas de confirmation\nVérifie si la porte s'est ouverte AVANT de réessayer.", r.ligne)
    }

    @Test fun echecRougeResteAvecConseilEtReessayer() {
        val r = a(Issue.ECHEC, "pas de réponse", "Rapproche-toi de la porte et réessaie.")
        assertEquals(Teinte.ROUGE, r.teinte); assertNull(r.fermerApresMs); assertTrue(r.reessayer); assertTrue(r.grandEcran)
        assertEquals("✕ Échec : pas de réponse\nRapproche-toi de la porte et réessaie.", r.ligne)
    }

    @Test fun annuleeGriseJamaisEnRouge() {
        val r = a(Issue.ANNULEE, "Annulé")
        assertEquals(Teinte.GRIS, r.teinte); assertFalse(r.grandEcran); assertFalse(r.reessayer)
        assertEquals("⏹ Annulé\nLa porte n'a pas bougé.", r.ligne)
    }

    @Test fun seulLEchecFaitReessayerEtSeulsVertEtEssaiSeFerment() {
        for (i in Issue.entries) {
            val r = a(i)
            assertEquals(i.name, i == Issue.ECHEC, r.reessayer)
            assertEquals(i.name, i == Issue.REUSSIE || i == Issue.ESSAI, r.fermerApresMs != null)
            assertEquals(i.name, i != Issue.ANNULEE, r.grandEcran)
        }
    }

    // ---------------------------------------------------------------- résultats nouveaux ou périmés

    private fun fini(quand: Long, issue: Issue = Issue.REUSSIE) = Etat.Fini(Operation.OUVERTURE, issue, "porte ouverte", quand = quand)

    @Test fun unResultatNEstMontreQuUneFois() {
        val s = SuiviResultats()
        val f = fini(1_000)
        assertNotNull(s.nouveau(f, 1_500)); assertNull(s.nouveau(f, 1_600))
    }

    @Test fun ceQuiEtaitAfficheAvantNeComptePas() {
        val s = SuiviResultats()
        val ancien = fini(1_000)
        s.dejaVu(ancien)
        assertNull(s.nouveau(ancien, 1_200))
        assertNotNull(s.nouveau(fini(2_000), 2_100))
        s.dejaVu(Etat.Libre)                                  // sans effet
        assertEquals(2_000L, s.dernierVu)
    }

    @Test fun unResultatDePlusDe2MinutesNEstPlusMontre() {
        assertNotNull(SuiviResultats().nouveau(fini(1_000), 121_000))
        val s = SuiviResultats()
        assertNull(s.nouveau(fini(1_000), 121_001))
        assertNull("et il ne revient pas plus tard", s.nouveau(fini(1_000), 121_002))
    }

    @Test fun reprisApresRotation() {
        assertNull(SuiviResultats(dernierVu = 5_000).nouveau(fini(5_000), 5_100))
    }
}
