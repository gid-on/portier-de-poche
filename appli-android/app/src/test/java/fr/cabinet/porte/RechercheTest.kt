package fr.cabinet.porte

import fr.cabinet.porte.RechercheSerrure.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Recherche de la serrure au Couplage (règle de sécurité « une seule serrure, jamais sans
 * confirmation ») et recherche du SwitchBot, avec des annonces Bluetooth inventées.
 */
class RechercheTest {

    private val COMMANDE = "a92ee200-5501-11e4-916c-0800200c9a66"
    private val COUPLAGE_GEN5 = "a92ee300-5501-11e4-916c-0800200c9a66"
    private val COUPLAGE_ANCIEN = "a92ee100-5501-11e4-916c-0800200c9a66"

    private fun nuki(adresse: String, couplage: Boolean = false, signal: Int = -60, nom: String? = "Nuki_1A2B") =
        Annonce(adresse, nom, listOf(if (couplage) COUPLAGE_GEN5 else COMMANDE), signal)

    private fun r() = RechercheSerrure(debut = 0)

    // ---------------------------------------------------------------- une seule serrure

    @Test fun uneSerrureEnModeCouplageConclutApres1Seconde5() {
        val r = r()
        r.vue(nuki("A", couplage = true), 2_000)
        assertTrue("on attend encore une éventuelle 2e serrure", r.decision(3_400) is Decision.Cherche)
        val d = r.decision(3_500)
        assertTrue(d is Decision.Une); d as Decision.Une
        assertEquals("A", d.serrure.adresse); assertTrue(d.serrure.annonceCouplage)
    }

    @Test fun deuxSerruresEnModeCouplageRefus() {
        val r = r()
        r.vue(nuki("A", couplage = true), 1_000)
        r.vue(nuki("B", couplage = true), 2_000)
        val d = r.decision(2_500)
        assertTrue(d is Decision.Plusieurs); assertEquals(2, (d as Decision.Plusieurs).nombre)
    }

    @Test fun laSerrureEnModeCouplagePasseAvantLesAutres() {
        // La serrure du voisin (pas en mode couplage) ne gêne pas.
        val r = r()
        r.vue(nuki("VOISIN"), 500)
        r.vue(nuki("CABINET", couplage = true), 1_000)
        val d = r.decision(2_500) as Decision.Une
        assertEquals("CABINET", d.serrure.adresse)
    }

    @Test fun deuxSerruresSansModeCouplageRefusAuBoutDe12Secondes() {
        val r = r()
        r.vue(nuki("A"), 500); r.vue(nuki("B"), 600)
        assertTrue(r.decision(11_999) is Decision.Cherche)
        assertEquals(2, (r.decision(12_000) as Decision.Plusieurs).nombre)
    }

    @Test fun uneSeuleSerrurePasEnModeCouplageProposeeQuandMeme() {
        // Proposée (avec un avertissement à l'écran), car l'annonce peut manquer.
        val r = r()
        r.vue(nuki("A"), 500)
        val d = r.decision(12_000) as Decision.Une
        assertFalse(d.serrure.annonceCouplage)
    }

    @Test fun rienEntenduIntrouvable() {
        val r = r()
        assertEquals(12_000, (r.decision(0) as Decision.Cherche).resteMs)
        assertTrue(r.decision(12_000) is Decision.Introuvable)
    }

    @Test fun lesAutresAppareilsSontIgnores() {
        val r = r()
        r.vue(Annonce("X", "WoHand", listOf("cba20d00-224d-11e6-9fb8-0002a5d5c51b"), -40), 100)
        r.vue(Annonce("Y", "Galaxy Buds", emptyList(), -30), 200)
        r.vue(Annonce("Z", null, emptyList(), -30), 300)
        assertTrue(r.decision(12_000) is Decision.Introuvable)
    }

    @Test fun reconnueParSonServiceSansNom() {
        val r = r()
        r.vue(nuki("A", couplage = true, nom = null), 100)
        val d = r.decision(1_600) as Decision.Une
        assertEquals("Nuki", d.serrure.nom)
    }

    @Test fun anciennesSerruresEnModeCouplageReconnues() {
        // Le mode couplage des anciens modèles est reconnu aussi.
        val r = r()
        r.vue(Annonce("A", "Nuki_ANCIEN", listOf(COUPLAGE_ANCIEN), -60), 100)
        r.vue(nuki("VOISIN"), 200)
        val d = r.decision(1_600) as Decision.Une
        assertEquals("A", d.serrure.adresse); assertTrue(d.serrure.annonceCouplage)
    }

    @Test fun memeSerrureEntenduePlusieursFoisCompteUneFois() {
        val r = r()
        r.vue(nuki("A", signal = -80), 100)
        r.vue(nuki("A", couplage = true, signal = -50, nom = null), 200)
        val d = r.decision(1_700) as Decision.Une
        assertEquals(-50, d.serrure.signal)
        assertEquals("le nom connu est gardé", "Nuki_1A2B", d.serrure.nom)
        assertTrue(d.serrure.annonceCouplage)
    }

    @Test fun deuxiemeSerrureArriveePendantLAttenteRefus() {
        val r = r()
        r.vue(nuki("A", couplage = true), 1_000)
        r.vue(nuki("B", couplage = true), 2_400)     // pendant les 1,5 s d'attente
        assertTrue(r.decision(2_500) is Decision.Plusieurs)
    }

    // ---------------------------------------------------------------- SwitchBot

    private val fd3d = "0000fd3d-0000-1000-8000-00805f9b34fb"
    private fun bot(adresse: String, signal: Int, type: Int = -1) =
        Annonce(adresse, null, emptyList(), signal, mapOf(fd3d to byteArrayOf(0x48, 0x00, 0x57)), type)

    @Test fun switchBotsDuPlusProcheAuPlusLoin() {
        val r = RechercheSwitchBot()
        r.vue(bot("LOIN", -90)); r.vue(bot("PRES", -50)); r.vue(bot("MOYEN", -70))
        r.vue(nuki("NUKI", signal = -20))                       // pas un SwitchBot
        assertEquals(listOf("PRES", "MOYEN", "LOIN"), r.liste().map { it.adresse })
        assertEquals(listOf("tout près", "proche", "loin"), r.liste().map { RechercheSwitchBot.distance(it.signal) })
    }

    @Test fun switchBotMeilleurSignalEtTypeDAdresseGardes() {
        val r = RechercheSwitchBot()
        r.vue(bot("A", -80, type = 1)); r.vue(bot("A", -55))
        val b = r.liste().single()
        assertEquals(-55, b.signal); assertEquals(1, b.typeAdresse); assertEquals("SwitchBot Bot", b.nom)
    }
}
