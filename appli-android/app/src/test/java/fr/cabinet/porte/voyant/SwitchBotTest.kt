package fr.cabinet.porte.voyant

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Faux SwitchBot : répond comme la documentation officielle. */
private class BotSimule(
    val reponsesAppui: MutableList<ByteArray?> = mutableListOf(byteArrayOf(0x01, 0xFF.toByte(), 0x00)),
    val reponseInfos: ByteArray? = byteArrayOf(0x01, 87, 0x45),
    var connexionsRatees: Int = 0,
    val coupeApresEnvoi: Boolean = false,
) {
    val appuis = ArrayList<ByteArray>()
    var connexions = 0
    var fermetures = 0

    fun liaison(connectee: Boolean = false) = object : LiaisonBot {
        override val estConnectee = connectee
        private var attente: ByteArray? = null
        override fun connecter(adresse: String) {
            connexions++
            if (connexionsRatees > 0) { connexionsRatees--; throw VoyantErreur("pas de réponse (connexion)") }
        }
        override fun ecrire(donnees: ByteArray) {
            if (donnees.contentEquals(SwitchBotProtocole.APPUYER)) {
                appuis += donnees
                if (coupeApresEnvoi) throw VoyantErreur("connexion perdue")
                attente = reponsesAppui.removeAt(0)
            } else attente = reponseInfos
        }
        override fun recevoir(ms: Long) = attente.also { attente = null }
        override fun fermer() { fermetures++ }
    }
}

class SwitchBotTest {

    private fun appuyer(b: BotSimule) = LogiqueBot.appuyer({ b.liaison() }, "AA:BB:CC:DD:EE:FF", attente = {})

    @Test fun commandesDeLaDocumentationOfficielle() {
        assertArrayEquals(byteArrayOf(0x57, 0x01, 0x00), SwitchBotProtocole.APPUYER)
        assertArrayEquals(byteArrayOf(0x57, 0x02), SwitchBotProtocole.INFOS)
        assertEquals("cba20d00-224d-11e6-9fb8-0002a5d5c51b", SwitchBotProtocole.SERVICE.toString())
        assertEquals("cba20002-224d-11e6-9fb8-0002a5d5c51b", SwitchBotProtocole.ECRITURE.toString())
        assertEquals("cba20003-224d-11e6-9fb8-0002a5d5c51b", SwitchBotProtocole.REPONSE.toString())
    }

    @Test fun lectureDesReponses() {
        assertEquals(SwitchBotProtocole.Statut.OK, SwitchBotProtocole.statut(byteArrayOf(0x01, 0xFF.toByte(), 0x00)))
        assertEquals(SwitchBotProtocole.Statut.NON_PRIS_EN_CHARGE, SwitchBotProtocole.statut(byteArrayOf(0x05, 0x48, 0xC0.toByte())))
        assertEquals(SwitchBotProtocole.Statut.INCONNU, SwitchBotProtocole.statut(byteArrayOf(0x7F)))
        assertNull(SwitchBotProtocole.statut(byteArrayOf()))
        assertEquals(87, SwitchBotProtocole.piles(byteArrayOf(0x01, 87, 0x45)))
        assertNull(SwitchBotProtocole.piles(byteArrayOf(0x02, 87)))
        assertNull(SwitchBotProtocole.piles(byteArrayOf(0x01, 0xC8.toByte())))   // 200 % : absurde
    }

    @Test fun reconnaissanceDuBot() {
        val fd3d = "0000fd3d-0000-1000-8000-00805f9b34fb"
        assertTrue(SwitchBotProtocole.estUnBot(mapOf(fd3d to byteArrayOf(0x48, 0x00, 0x57)), null, emptyList()))
        assertTrue(SwitchBotProtocole.estUnBot(mapOf(fd3d to byteArrayOf(0xC8.toByte(), 0x00)), null, emptyList())) // bit « chiffré » ignoré
        assertFalse("un autre appareil SwitchBot (capteur 'T')", SwitchBotProtocole.estUnBot(mapOf(fd3d to byteArrayOf(0x54)), null, emptyList()))
        // Ancien Bot : code court 0d00, lu « 0d00 » ou « 000d » selon le téléphone
        assertTrue(SwitchBotProtocole.estUnBot(mapOf("00000d00-0000-1000-8000-00805f9b34fb" to byteArrayOf(0x48, 0x40)), null, emptyList()))
        assertTrue(SwitchBotProtocole.estUnBot(mapOf("0000000d-0000-1000-8000-00805f9b34fb" to byteArrayOf(0x48, 0x40)), null, emptyList()))
        assertTrue(SwitchBotProtocole.estUnBot(emptyMap(), "WoHand", emptyList()))
        assertFalse(SwitchBotProtocole.estUnBot(emptyMap(), "Nuki_1234", listOf("a92ee200-5501-11e4-916c-0800200c9a66")))
    }

    @Test fun appuiReussiAvecPiles() {
        val b = BotSimule()
        val r = appuyer(b)
        assertTrue(r.ok); assertEquals(87, r.piles); assertEquals(1, b.appuis.size); assertNull(r.conseil)
        assertTrue("connexion toujours fermée", b.fermetures >= b.connexions)
    }

    @Test fun pileFaibleSignalee() {
        val r = appuyer(BotSimule(reponseInfos = byteArrayOf(0x01, 9)))
        assertTrue(r.ok); assertTrue(r.message.contains("faible")); assertTrue(r.conseil!!.contains("CR2"))
    }

    @Test fun connexionRateeUneFoisPuisReussie() {
        val b = BotSimule(connexionsRatees = 1)
        assertTrue(appuyer(b).ok); assertEquals(2, b.connexions); assertEquals(1, b.appuis.size)
    }

    @Test fun botInjoignable() {
        val b = BotSimule(connexionsRatees = 5)
        val r = appuyer(b)
        assertFalse(r.ok); assertEquals(2, b.connexions); assertEquals(0, b.appuis.size); assertTrue(r.conseil!!.contains("10 m"))
    }

    @Test fun jamaisDeuxAppuisSiLaConnexionCoupeApresEnvoi() {
        val b = BotSimule(coupeApresEnvoi = true)
        val r = appuyer(b)
        assertFalse(r.ok); assertEquals(1, b.appuis.size); assertEquals(1, b.connexions)
    }

    @Test fun occupeAlorsUnSeulNouvelEssai() {
        val b = BotSimule(reponsesAppui = mutableListOf(byteArrayOf(0x03), byteArrayOf(0x01)))
        assertTrue(appuyer(b).ok); assertEquals(2, b.appuis.size)
        val b2 = BotSimule(reponsesAppui = mutableListOf(byteArrayOf(0x03), byteArrayOf(0x03)))
        assertFalse(appuyer(b2).ok); assertEquals(2, b2.appuis.size)
    }

    @Test fun modeInterrupteurOuMotDePasse() {
        val r = appuyer(BotSimule(reponsesAppui = mutableListOf(byteArrayOf(0x05))))
        assertFalse(r.ok); assertTrue(r.conseil!!.contains("Appuyer"))
        val r2 = appuyer(BotSimule(reponsesAppui = mutableListOf(byteArrayOf(0x07))))
        assertFalse(r2.ok); assertTrue(r2.conseil!!.contains("mot de passe"))
    }

    @Test fun pasDeReponseApresAppui() {
        val b = BotSimule(reponsesAppui = mutableListOf(null))
        val r = appuyer(b)
        assertFalse(r.ok); assertEquals(1, b.appuis.size); assertTrue(r.conseil!!.contains("voyant"))
    }

    // ---------------------------------------------------------------- connexion préparée pendant l'appui

    @Test fun connexionPrepareeUtiliseeSansSeReconnecter() {
        val b = BotSimule()
        val r = LogiqueBot.appuyer({ b.liaison() }, "AA", attente = {}, preparee = b.liaison(connectee = true))
        assertTrue(r.ok)
        assertEquals("aucune nouvelle connexion", 0, b.connexions)
        assertEquals(1, b.appuis.size); assertEquals("fermée après l'appui", 1, b.fermetures)
    }

    @Test fun connexionPrepareePerdueOnSeReconnecte() {
        val b = BotSimule()
        val r = LogiqueBot.appuyer({ b.liaison() }, "AA", attente = {}, preparee = b.liaison(connectee = false))
        assertTrue(r.ok)
        assertEquals(1, b.connexions); assertEquals(1, b.appuis.size)
        assertEquals("la préparée est fermée, puis la nouvelle", 2, b.fermetures)
    }

    @Test fun connexionPrepareeCoupeeALEnvoiJamaisDeuxAppuis() {
        val b = BotSimule(coupeApresEnvoi = true)
        val r = LogiqueBot.appuyer({ b.liaison() }, "AA", attente = {}, preparee = b.liaison(connectee = true))
        assertFalse(r.ok); assertEquals(1, b.appuis.size); assertEquals(0, b.connexions)
    }

    @Test fun connexionPrepareeBotOccupeDeuxiemeEssaiNormal() {
        val b = BotSimule(reponsesAppui = mutableListOf(byteArrayOf(0x03), byteArrayOf(0x01, 0xFF.toByte(), 0x00)))
        val r = LogiqueBot.appuyer({ b.liaison() }, "AA", attente = {}, preparee = b.liaison(connectee = true))
        assertTrue(r.ok); assertEquals(1, b.connexions); assertEquals(2, b.appuis.size)
    }

    // ---------------------------------------------------------------- sonnette d'abord

    @Test fun surAppuiDesQueLOrdreEstParti() {
        val b = BotSimule()
        var appuisVus = -1
        val r = LogiqueBot.appuyer({ b.liaison() }, "AA", attente = {}, surAppui = { appuisVus = b.appuis.size })
        assertTrue(r.ok)
        assertEquals("prévenu juste après l'envoi de l'ordre", 1, appuisVus)
    }

    @Test fun pasDeSurAppuiSiLeBotEstInjoignable() {
        val b = BotSimule(connexionsRatees = 2)
        var prevenu = false
        LogiqueBot.appuyer({ b.liaison() }, "AA", attente = {}, surAppui = { prevenu = true })
        assertFalse(prevenu)
    }

    /** Fausse liaison pour la connexion d'avance : on peut la couper « de l'extérieur ». */
    private class LiaisonGardee(val rate: Boolean = false) : LiaisonBot {
        var connectee = false
        var fermee = false
        var perte: (() -> Unit)? = null
        override val estConnectee get() = connectee
        override fun connecter(adresse: String) { if (rate) throw VoyantErreur("pas de réponse"); connectee = true }
        override fun ecrire(donnees: ByteArray) {}
        override fun recevoir(ms: Long): ByteArray? = null
        override fun fermer() { fermee = true; connectee = false }
        override fun quandPerdue(f: () -> Unit) { perte = f }
        fun couper() { connectee = false; perte?.invoke() }
    }

    private class Banc(val ratees: Int = 0) {
        val liaisons = ArrayList<LiaisonGardee>()
        val plusTard = ArrayList<Pair<Long, () -> Unit>>()
        val journal = ArrayList<String>()
        var heure = 0L
        val s = SonnettePrete("AA", { LiaisonGardee(rate = liaisons.size < ratees).also { liaisons += it } },
            { it() }, { ms, f -> plusTard += ms to f }, { heure }, { journal += it })
        /** Lance les actions différées de [ms] (nouvel essai, fin des 2 min). */
        fun avancer(ms: Long) { plusTard.filter { it.first == ms }.also { plusTard.removeAll(it) }.forEach { it.second() } }
    }

    @Test fun connexionDAvanceRenduePourSonner() {
        val b = Banc(); b.s.demarrer()
        assertEquals(1, b.liaisons.size)
        b.heure = 42_000
        val l = b.s.prendre()
        assertTrue(l === b.liaisons[0])
        assertFalse("pas fermée : elle va servir", b.liaisons[0].fermee)
        assertTrue(b.journal.any { it.contains("prête depuis 42 s") })
        assertTrue("prise une seule fois", b.s.finie)
    }

    @Test fun connexionCoupeeRefaiteTroisFoisAuPlus() {
        val b = Banc(); b.s.demarrer()
        repeat(4) { b.liaisons.last().couper() }
        assertEquals("1 + 3 reconnexions", 4, b.liaisons.size)
        assertNull("plus rien de prêt : l'appui se connectera lui-même", b.s.prendre())
    }

    @Test fun botInjoignableDAvanceNouvelEssaiApresUnePause() {
        val b = Banc(ratees = 1); b.s.demarrer()
        assertEquals(1, b.liaisons.size); assertTrue(b.liaisons[0].fermee)
        b.avancer(SonnettePrete.PAUSE_MS)
        assertEquals(2, b.liaisons.size)
        assertTrue(b.s.prendre() === b.liaisons[1])
    }

    @Test fun abandonDeuxMinutesPlusTardSansAppui() {
        val b = Banc(); b.s.demarrer()
        b.avancer(SonnettePrete.DUREE_MS)
        assertTrue(b.s.finie); assertTrue(b.liaisons[0].fermee)
        b.liaisons[0].couper()
        assertEquals("pas de reconnexion après l'abandon", 1, b.liaisons.size)
    }

    @Test fun connexionPerdueAvantDeSonnerFermeeEtRienRendu() {
        val b = Banc(); b.s.demarrer()
        b.liaisons[0].connectee = false               // coupée sans prévenir
        assertNull(b.s.prendre())
        assertTrue(b.liaisons[0].fermee)
    }

    @Test fun vieilleCoupureNeCassePasLaNouvelleConnexion() {
        val b = Banc(); b.s.demarrer()
        b.liaisons[0].couper()                        // reconnexion : liaison n°2
        b.liaisons[0].perte?.invoke()                 // signal en retard de l'ancienne
        assertEquals(2, b.liaisons.size)
        assertTrue(b.s.prendre() === b.liaisons[1])
    }

    @Test fun apresLaPriseUneCoupureNeReconnectePas() {
        val b = Banc(); b.s.demarrer()
        b.s.prendre()
        b.liaisons[0].couper()
        assertEquals(1, b.liaisons.size)
    }
}
