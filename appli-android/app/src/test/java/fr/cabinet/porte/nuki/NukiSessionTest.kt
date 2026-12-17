package fr.cabinet.porte.nuki

import fr.cabinet.porte.nuki.NukiProtocole as P
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Conversation complète téléphone ↔ serrure, avec une serrure simulée :
 * couplage, ouverture, et les cas de panne. Seul le Bluetooth lui-même n'est pas testé ici.
 */
class NukiSessionTest {

    private val journal = ArrayList<String>()
    private fun session(s: SerrureSimulee) = NukiSession(s, journal::add)

    private fun echoue(attendu: String, f: () -> Unit): NukiErreur {
        try { f() } catch (e: NukiErreur) {
            assertTrue("message « ${e.message} » devrait contenir « $attendu »", e.message!!.contains(attendu))
            return e
        }
        fail("aurait dû échouer avec « $attendu »"); throw IllegalStateException()
    }

    @Test fun couplagePuisOuverture() {
        val s = SerrureSimulee()
        val c = session(s).coupler("54:D2:72:00:00:01", 123456, "Portier de poche")
        assertEquals(34808, c.authId)
        assertArrayEquals("le téléphone et la serrure ont la même clé secrète", s.autorisations[34808]!!.first, c.cle)
        assertEquals(s.autorisations[34808]!!.second, c.appId)

        val e = session(s).action(c, P.ACTION_OUVRIR)!!
        assertEquals(listOf(P.ACTION_OUVRIR), s.actionsRecues)
        assertTrue("la porte est ouverte", e.estOuverte)
        assertEquals(0, e.resultatDerniereAction)
        assertEquals(50, e.pilesPourcent)
    }

    @Test fun deverrouillerSeulement() {
        val s = SerrureSimulee()
        val c = session(s).coupler("A", 123456, "Portier de poche")
        val e = session(s).action(c, P.ACTION_DEVERROUILLER)!!
        assertEquals(P.VERROU_DEVERROUILLE, e.verrou)
    }

    @Test fun plusieursOuverturesDeSuite() {
        val s = SerrureSimulee()
        val c = session(s).coupler("A", 123456, "Portier de poche")
        repeat(3) { assertTrue(session(s).action(c, P.ACTION_OUVRIR)!!.estOuverte) }
        assertEquals(3, s.actionsRecues.size)
    }

    @Test fun mauvaisCodePin() {
        val s = SerrureSimulee(pin = 111111)
        echoue("code PIN incorrect") { session(s).coupler("A", 123456, "Portier de poche") }
        assertTrue("aucune autorisation créée", s.autorisations.isEmpty())
    }

    @Test fun serrurePasEnModeCouplage() {
        val s = SerrureSimulee(modeCouplage = false)
        echoue("pas en mode couplage") { session(s).coupler("A", 123456, "Portier de poche") }
    }

    @Test fun moteurBloque() {
        val s = SerrureSimulee()
        val c = session(s).coupler("A", 123456, "Portier de poche")
        s.resultatAction = 0x01
        val e = session(s).action(c, P.ACTION_OUVRIR)!!
        assertEquals("moteur bloqué", P.nomResultatAction(e.resultatDerniereAction!!))
        assertFalse(e.estOuverte)
    }

    @Test fun coupureApresLaCommandeNeRelancePas() {
        val s = SerrureSimulee()
        val c = session(s).coupler("A", 123456, "Portier de poche")
        s.coupureApresCommande = true
        val e = echoue("pas de confirmation") { session(s).action(c, P.ACTION_OUVRIR) }
        assertTrue("la commande était partie : pas de 2e envoi automatique", e.apresEnvoi)
        assertFalse(NukiErreur.peutReessayer(e))
        assertEquals(1, s.actionsRecues.size)
    }

    @Test fun reponsesColleesDansLesMemesMorceaux() {
        val s = SerrureSimulee(reponsesCollees = true)
        val c = session(s).coupler("A", 123456, "Portier de poche")
        assertTrue(session(s).action(c, P.ACTION_OUVRIR)!!.estOuverte)
    }

    @Test fun mauvaiseCle() {
        // La serrure ne peut pas déchiffrer : elle répond EN CLAIR « non autorisé ».
        val s = SerrureSimulee()
        val c = session(s).coupler("A", 123456, "Portier de poche")
        val fausse = Couplage(c.adresse, c.authId, c.appId, c.cle.copyOf().also { it[0] = (it[0] + 1).toByte() })
        val e = echoue("couplage à refaire") { session(s).action(fausse, P.ACTION_OUVRIR) }
        assertEquals(NukiErreur.Type.AUTORISATION, e.type)
        assertFalse("pas de nouvel essai pour une clé invalide", NukiErreur.peutReessayer(e))
        assertTrue("rien n'a été ouvert", s.actionsRecues.isEmpty())
    }

    @Test fun autorisationSupprimeeDansLAppliNuki() {
        val s = SerrureSimulee()
        val c = session(s).coupler("A", 123456, "Portier de poche")
        s.autorisations.clear()                          // « Portier de poche » supprimée côté serrure
        val e = echoue("couplage à refaire") { session(s).action(c, P.ACTION_OUVRIR) }
        assertEquals(NukiErreur.Type.AUTORISATION, e.type)
    }

    @Test fun echecDEnvoiDeLaCommande() {
        // L'écriture de la commande échoue : elle est peut-être partie → jamais de 2e envoi automatique.
        val s = SerrureSimulee()
        val c = session(s).coupler("A", 123456, "Portier de poche")
        s.echecEnvoiCommande = true
        val e = echoue("pas de confirmation") { session(s).action(c, P.ACTION_OUVRIR) }
        assertTrue(e.apresEnvoi)
        assertFalse(NukiErreur.peutReessayer(e))
    }

    @Test fun reponseDUneAutreAutorisation() {
        val s = SerrureSimulee()
        val c = session(s).coupler("A", 123456, "Portier de poche")
        s.mauvaisIdentifiant = true
        val e = echoue("autre autorisation") { session(s).action(c, P.ACTION_OUVRIR) }
        assertEquals(NukiErreur.Type.AUTORISATION, e.type)
        assertTrue("rien n'a été ouvert", s.actionsRecues.isEmpty())
    }

    @Test fun annulation() {
        val s = SerrureSimulee()
        val c = session(s).coupler("A", 123456, "Portier de poche")
        val sess = session(s)
        sess.annuler()
        val e = echoue("annulé") { sess.action(c, P.ACTION_OUVRIR) }
        assertEquals(NukiErreur.Type.ANNULE, e.type)
        assertTrue(s.actionsRecues.isEmpty())
    }

    @Test fun supprimerSonAutorisation() {
        val s = SerrureSimulee()
        val c = session(s).coupler("A", 123456, "Portier de poche")
        session(s).supprimerAutorisation(c, 123456)
        assertTrue("l'autorisation n'existe plus dans la serrure", s.autorisations.isEmpty())
        // et la clé abandonnée ne permet plus d'ouvrir
        echoue("couplage à refaire") { session(s).action(c, P.ACTION_OUVRIR) }
    }

    @Test fun supprimerAvecMauvaisPin() {
        val s = SerrureSimulee()
        val c = session(s).coupler("A", 123456, "Portier de poche")
        echoue("code PIN incorrect") { session(s).supprimerAutorisation(c, 111111) }
        assertEquals("rien n'est supprimé", 1, s.autorisations.size)
    }

    @Test fun refaireLeCouplageRemplaceLAncienne() {
        val s = SerrureSimulee()
        val ancien = session(s).coupler("A", 123456, "Portier de poche")
        session(s).supprimerAutorisation(ancien, 123456)
        val nouveau = session(s).coupler("A", 123456, "Portier de poche")
        assertEquals("une seule autorisation dans la serrure", setOf(nouveau.authId), s.autorisations.keys)
    }

    @Test fun ouvertureEnDeuxTemps() {
        // Connexion préparée pendant le maintien, puis ordre envoyé à la fin.
        val s = SerrureSimulee()
        val c = session(s).coupler("A", 123456, "Portier de poche")
        val sess = session(s)
        sess.preparer(c)
        assertTrue("rien n'est commandé pendant la préparation", s.actionsRecues.isEmpty())
        var envoyee = false
        val e = sess.envoyer(c, P.ACTION_OUVRIR, commandeEnvoyee = { envoyee = true })!!
        assertTrue(envoyee); assertTrue(e.estOuverte)
    }

    @Test fun preparationAbandonneeNOuvreRien() {
        val s = SerrureSimulee()
        val c = session(s).coupler("A", 123456, "Portier de poche")
        val sess = session(s)
        sess.preparer(c)
        sess.annuler()                                   // doigt relâché trop tôt
        echoue("annulé") { sess.envoyer(c, P.ACTION_OUVRIR) }
        assertTrue(s.actionsRecues.isEmpty())
    }

    @Test fun annulationJusteAvantLEnvoi() {
        val s = SerrureSimulee()
        val c = session(s).coupler("A", 123456, "Portier de poche")
        val e = echoue("annulé") {
            session(s).envoyer(c, P.ACTION_OUVRIR, avantEnvoi = { throw NukiErreur("annulé", NukiErreur.Type.ANNULE) })
        }
        assertEquals(NukiErreur.Type.ANNULE, e.type)
        assertFalse("annulée avant l'envoi", e.apresEnvoi)
        assertTrue(s.actionsRecues.isEmpty())
    }

    @Test fun defiTropAncienRedemandeUneFois() {
        // La serrure refuse le défi (0x22) sans rien faire : un nouveau défi, puis l'ordre passe.
        val s = SerrureSimulee(defisRefuses = 1)
        val c = session(s).coupler("A", 123456, "Portier de poche")
        assertTrue(session(s).action(c, P.ACTION_OUVRIR)!!.estOuverte)
        assertEquals(listOf(P.ACTION_OUVRIR), s.actionsRecues)
    }

    @Test fun regleDesNouveauxEssais() {
        assertTrue(NukiErreur.peutReessayer(NukiErreur("connexion perdue")))
        assertFalse(NukiErreur.peutReessayer(NukiErreur("connexion perdue", apresEnvoi = true)))
        assertFalse(NukiErreur.peutReessayer(NukiErreur("refus", NukiErreur.Type.REFUS)))
        assertFalse(NukiErreur.peutReessayer(NukiErreur("clé", NukiErreur.Type.AUTORISATION)))
        assertFalse(NukiErreur.peutReessayer(NukiErreur("annulé", NukiErreur.Type.ANNULE)))
    }

    @Test fun pilesFaibles() {
        val s = SerrureSimulee(octetPiles = (8 shl 2) or 0x01)   // 16 %, critiques
        val c = session(s).coupler("A", 123456, "Portier de poche")
        val e = session(s).action(c, P.ACTION_OUVRIR)!!
        assertEquals(16, e.pilesPourcent)
        assertTrue(e.pilesCritiques && e.pilesFaibles)
    }
}
