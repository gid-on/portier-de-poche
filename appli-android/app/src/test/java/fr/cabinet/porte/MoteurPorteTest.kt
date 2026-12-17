package fr.cabinet.porte

import fr.cabinet.porte.Porte.Etat
import fr.cabinet.porte.Porte.Issue
import fr.cabinet.porte.nuki.Couplage
import fr.cabinet.porte.nuki.NukiProtocole as P
import fr.cabinet.porte.nuki.NukiSession
import fr.cabinet.porte.nuki.SerrureSimulee
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Le moteur de la porte en entier, avec la serrure simulée, un coffre en mémoire et un carnet
 * à la place du reste du téléphone. Tout s'exécute tout de suite (pas de fil ni d'attente).
 * Ce sont les scénarios de la vraie vie : ouverture confirmée, porte incertaine, pannes, essai…
 */
class MoteurPorteTest {

    private val PIN = 123456

    /** Coffre en mémoire : rend une COPIE de la clé à chaque lecture (le moteur l'efface après usage). */
    private class CoffreMemoire : CoffrePorte {
        var couplage: Couplage? = null
        val clesRendues = ArrayList<ByteArray>()
        override val estCouplee get() = couplage != null
        override var simulation = false
        override var exigerDeverrouillage = true
        override var sansCodeSonnette = true
        override var ouvrirAvecPene = true
        override var nomSerrure: String? = null
        override var derniereOuverture = 0L
        var piles: Int? = null
        override fun lireCouplage(): Couplage {
            val c = couplage ?: throw CoffreErreur("aucune serrure couplée")
            return Couplage(c.adresse, c.authId, c.appId, c.cle.copyOf()).also { clesRendues += it.cle }
        }
        override fun enregistrerCouplage(c: Couplage?) {
            couplage = c?.let { Couplage(it.adresse, it.authId, it.appId, it.cle.copyOf()) }
        }
        override fun enregistrerPiles(pourcent: Int?, critiques: Boolean) { piles = pourcent }
    }

    /** Le reste du téléphone : note tout ce qui aurait été fait. */
    private class Carnet : TelephonePorte {
        var permis = true
        var verrouille = false
        var securise = true
        val arriveesDEssai = mutableSetOf<String>()
        val sonneries = mutableSetOf<String>()
        override fun vientDeSonner(alerteId: String?) = alerteId in sonneries
        val entrees = ArrayList<Pair<Long, Boolean>>()       // (début, seulementEssais)
        var aSignaler = listOf("a".repeat(32))
        /** Qui attendait à l'appui (vu avant la fin de l'action). */
        var attendaient = listOf("a".repeat(32))
        val signales = ArrayList<List<String>>()
        val ratees = ArrayList<List<String>>()
        /** Ordre des événements : « sonnette », « annonce », « entrée », « ratée ». */
        val ordre = ArrayList<String>()
        var voyants = 0
        val historique = ArrayList<Ouverture>()
        val commencees = ArrayList<String>()
        val terminees = ArrayList<Issue>()
        var pendantOperation: () -> Unit = {}
        override fun bluetoothPermis() = permis
        override fun estVerrouille() = verrouille
        override fun estSecurise() = securise
        override fun estArriveeDEssai(alerteId: String?) = alerteId in arriveesDEssai
        override fun faireEntrer(debut: Long, seulementEssais: Boolean): List<String> { entrees += debut to seulementEssais; ordre += "entrée"; return aSignaler }
        override fun quiAttend(debut: Long) = attendaient
        override fun signalerRatee(ids: List<String>) { ratees += ids; ordre += "ratée" }
        override fun signalerEntrees(ids: List<String>) { signales += ids; ordre += "annonce" }
        /** false : le Bot ne répond pas (la porte ne doit l'attendre que 1 s). */
        var sonnetteRepond = true
        /** Ordres déjà reçus par la serrure au moment où la sonnette a été demandée. */
        var ordresAvantSonnette = -1
        var lireOrdres: () -> Int = { 0 }
        override fun sonner(depuis: Long, appuyee: () -> Unit) {
            voyants++; ordre += "sonnette"; voyant += "sonné"; ordresAvantSonnette = lireOrdres()
            if (sonnetteRepond) appuyee()
        }
        var voyantsPrepares = 0
        /** Liste des événements voyant : « préparé », « sonné ». */
        val voyant = ArrayList<String>()
        override fun preparerVoyant() { voyantsPrepares++; voyant += "préparé" }
        override fun noterHistorique(o: Ouverture) { historique += o }
        override fun remplacerHistorique(o: Ouverture) { historique[historique.size - 1] = o }
        override fun operationCommencee(titre: String) { commencees += titre; pendantOperation() }
        override fun operationTerminee(issue: Issue) { terminees += issue }
    }

    private val serrure = SerrureSimulee(pin = PIN)
    private val coffre = CoffreMemoire()
    private val carnet = Carnet()
    private var sessions = 0
    private val etats = ArrayList<Etat>()
    private var heure = 1_000_000L
    /** Attentes de la sonnette : (délai maximum, ordres déjà reçus par la serrure à ce moment). */
    private val attentes = ArrayList<Pair<Long, Int>>()
    private var attentesAnnulent: () -> Unit = {}

    private val moteur = MoteurPorte(
        nouvelleSession = { sessions++; NukiSession(serrure) {} },
        coffre = { coffre },
        telephone = carnet,
        fil = { it() },
        principal = { it() },
        pause = {},
        maintenant = { heure },
        attendreSonnette = { l, ms -> attentes += ms to serrure.actionsRecues.size; attentesAnnulent(); l.count == 0L },
    ).also { m -> m.ecouter { etats += it }; carnet.lireOrdres = { serrure.actionsRecues.size } }

    private fun coupler() {
        coffre.enregistrerCouplage(NukiSession(serrure) {}.coupler("54:D2:72:00:00:01", PIN, "Portier de poche"))
    }

    private fun fin() = moteur.etat as Etat.Fini

    // ---------------------------------------------------------------- Ouverture confirmée

    @Test fun ouvertureConfirmeeFaitEntrerCeuxQuiAttendaient() {
        coupler()
        assertTrue(moteur.ouvrir(null, Source.APPLI))
        val f = fin()
        assertEquals(Issue.REUSSIE, f.issue); assertEquals("Porte ouverte", f.message)
        assertEquals(listOf(P.ACTION_OUVRIR), serrure.actionsRecues)
        assertEquals("les personnes qui attendaient à l'appui entrent", listOf(heure to false), carnet.entrees)
        assertEquals("leur page passe au vert", listOf(carnet.aSignaler), carnet.signales)
        assertEquals("voyant allumé", 1, carnet.voyants)
        assertEquals(heure, coffre.derniereOuverture)
        assertEquals(50, coffre.piles)
        assertEquals(1, carnet.historique.size); assertTrue(carnet.historique[0].ok)
        assertEquals(listOf(Issue.REUSSIE), carnet.terminees)
    }

    @Test fun deverrouillerSeulementSelonLeReglage() {
        coupler(); coffre.ouvrirAvecPene = false
        moteur.ouvrir(null, Source.APPLI)
        assertEquals(listOf(P.ACTION_DEVERROUILLER), serrure.actionsRecues)
        assertEquals("Porte déverrouillée", fin().message)
    }

    @Test fun laCleEstEffaceeApresUsage() {
        coupler()
        moteur.ouvrir(null, Source.APPLI)
        assertTrue(coffre.clesRendues.isNotEmpty())
        assertTrue("aucune copie de la clé ne reste en mémoire", coffre.clesRendues.all { k -> k.all { it == 0.toByte() } })
    }

    @Test fun annulerTropTardNEmpechePasLOuverture() {
        // Une fois l'ordre parti, « Annuler » ne fait plus rien (et on ne prétend pas avoir annulé).
        coupler()
        moteur.ecouter { e -> if (e is Etat.EnCours && e.commandeEnvoyee) moteur.annuler() }
        moteur.ouvrir(null, Source.APPLI)
        assertTrue(etats.any { it is Etat.EnCours && it.commandeEnvoyee })
        assertEquals(Issue.REUSSIE, fin().issue)
    }

    // ---------------------------------------------------------------- Issue incertaine

    @Test fun porteRetenuePersonneNEntre() {
        coupler(); serrure.porteRetenue = true
        moteur.ouvrir(null, Source.APPLI)
        val f = fin()
        assertEquals(Issue.INCERTAIN, f.issue); assertTrue(f.conseil!!.contains("Vérifie"))
        assertTrue("personne n'Entre sur une porte incertaine", carnet.entrees.isEmpty())
        // La serrure avait accepté : page et voyant partis tôt, puis la page est corrigée.
        assertEquals("la page passée au vert est corrigée", listOf(carnet.attendaient), carnet.ratees)
        assertFalse(carnet.historique[0].ok)
    }

    @Test fun coupureApresLOrdreIncertainSansDeuxiemeEnvoi() {
        coupler(); serrure.coupureApresCommande = true
        moteur.ouvrir(null, Source.APPLI)
        val f = fin()
        assertEquals(Issue.INCERTAIN, f.issue)
        assertTrue("jamais « réessaie » sans vérifier", f.conseil!!.contains("AVANT de réessayer"))
        assertEquals("un seul ordre : la porte n'est jamais actionnée deux fois", 1, serrure.actionsRecues.size)
        assertTrue(carnet.entrees.isEmpty()); assertTrue(carnet.signales.isEmpty())
    }

    @Test fun moteurBloqueEchecPersonneNEntre() {
        coupler(); serrure.resultatAction = 0x01
        moteur.ouvrir(null, Source.APPLI)
        val f = fin()
        assertEquals(Issue.ECHEC, f.issue)
        assertTrue(f.message.contains("moteur bloqué")); assertTrue(f.conseil!!.contains("Vérifie l'état"))
        assertTrue(carnet.entrees.isEmpty())
        assertEquals("page corrigée (la serrure avait accepté)", listOf(carnet.attendaient), carnet.ratees)
    }

    // ---------------------------------------------------------------- « terminé » sans position

    @Test fun termineSansPositionLisibleVautConfirmation() {
        coupler(); serrure.coupureAvantEtatFinal = true
        moteur.ouvrir(null, Source.APPLI)
        val f = fin()
        assertEquals(Issue.REUSSIE, f.issue); assertTrue(f.message.contains("non confirmé"))
        assertEquals(1, carnet.entrees.size); assertEquals(1, carnet.signales.size)
    }

    // ---------------------------------------------------------------- pannes de connexion

    @Test fun connexionRateeUneFoisDeuxiemeEssaiReussi() {
        coupler(); serrure.echecsConnexion = 1
        moteur.ouvrir(null, Source.APPLI)
        assertEquals(Issue.REUSSIE, fin().issue)
        assertEquals(1, serrure.actionsRecues.size)
    }

    @Test fun connexionRateeDeuxFoisEchecSansRienCommander() {
        coupler(); serrure.echecsConnexion = 2
        moteur.ouvrir(null, Source.APPLI)
        val f = fin()
        assertEquals(Issue.ECHEC, f.issue); assertTrue(f.conseil!!.contains("Rapproche-toi"))
        assertTrue(serrure.actionsRecues.isEmpty()); assertTrue(carnet.entrees.isEmpty())
    }

    @Test fun autorisationSupprimeeDansLaSerrure() {
        coupler(); serrure.autorisations.clear()
        moteur.ouvrir(null, Source.APPLI)
        val f = fin()
        assertEquals(Issue.ECHEC, f.issue); assertTrue(f.conseil!!.contains("couplage"))
        assertTrue(serrure.actionsRecues.isEmpty())
    }

    @Test fun aucuneSerrureCoupleeEchecClair() {
        moteur.ouvrir(null, Source.APPLI)
        val f = fin()
        assertEquals(Issue.ECHEC, f.issue); assertTrue(f.conseil!!.contains("couplage"))
        assertEquals(0, sessions)
    }

    // ---------------------------------------------------------------- Préparation

    @Test fun preparationPuisOuvertureUneSeuleConnexion() {
        coupler()
        moteur.commencer(null)
        assertTrue("rien n'est commandé pendant la préparation", serrure.actionsRecues.isEmpty())
        moteur.ouvrir(null, Source.APPLI)
        assertEquals(Issue.REUSSIE, fin().issue)
        assertEquals("la connexion préparée a servi", 1, sessions)
    }

    @Test fun preparationRateeNouvelleConnexion() {
        coupler(); serrure.echecsConnexion = 1
        moteur.commencer(null)
        moteur.ouvrir(null, Source.APPLI)
        assertEquals(Issue.REUSSIE, fin().issue)
        assertEquals(2, sessions)
        assertEquals(1, serrure.actionsRecues.size)
    }

    @Test fun doigtReleveTropTotRienNeSePasse() {
        coupler()
        moteur.commencer(null)
        moteur.abandonner()
        assertTrue(serrure.actionsRecues.isEmpty())
        assertTrue(moteur.etat is Etat.Libre)
        assertTrue(carnet.historique.isEmpty())
    }

    @Test fun preparationOublieeRemplaceeAuProchainAppui() {
        coupler()
        moteur.commencer(null)          // appui qui n'a mené à rien (ouverture refusée par l'écran)
        moteur.commencer(null)          // appui suivant : il prépare de nouveau
        assertEquals(2, sessions)
        moteur.ouvrir(null, Source.APPLI)
        assertEquals(Issue.REUSSIE, fin().issue)
        assertEquals(1, serrure.actionsRecues.size)
    }

    @Test fun pasDePreparationEcranVerrouilleSiDeverrouillageExige() {
        coupler(); carnet.verrouille = true
        moteur.commencer(null)
        assertEquals("la clé est illisible écran verrouillé : rien à préparer", 0, sessions)
    }

    @Test fun pasDePreparationSansAutorisationBluetooth() {
        coupler(); carnet.permis = false
        moteur.commencer(null)
        assertEquals(0, sessions)
    }

    // ---------------------------------------------------------------- annonce anticipée (voyant, page du visiteur)

    @Test fun voyantEtPageDesQueLaSerrureAccepteAvantLaListe() {
        coupler()
        moteur.ouvrir(null, Source.APPLI)
        assertEquals(Issue.REUSSIE, fin().issue)
        assertEquals("sonnette d'abord, page verte à l'acceptation, la liste seulement après confirmation",
            listOf("sonnette", "annonce", "entrée"), carnet.ordre)
        assertEquals("une seule annonce, pas de doublon à la fin", listOf(carnet.attendaient), carnet.signales)
        assertEquals(1, carnet.voyants); assertTrue(carnet.ratees.isEmpty())
    }

    @Test fun quelquUnDeNouveauALaFinEstAnnonceAussi() {
        // « Déjà entré » ou liste qui change entre l'acceptation et la fin : rien n'est perdu.
        coupler(); carnet.attendaient = listOf("b".repeat(32)); carnet.aSignaler = listOf("b".repeat(32), "c".repeat(32))
        moteur.ouvrir(null, Source.APPLI)
        assertEquals(listOf(listOf("b".repeat(32)), listOf("c".repeat(32))), carnet.signales)
    }

    @Test fun accepteeMaisCoupureLaPageEstCorrigee() {
        coupler(); serrure.coupureApresAcceptation = true
        moteur.ouvrir(null, Source.APPLI)
        assertEquals(Issue.INCERTAIN, fin().issue)
        assertEquals(listOf("sonnette", "annonce", "ratée"), carnet.ordre)
        assertEquals(listOf(carnet.attendaient), carnet.ratees)
        assertTrue("personne n'entre dans la liste", carnet.entrees.isEmpty())
    }

    @Test fun sansAcceptationToutPartALaFinCommeAvant() {
        coupler(); serrure.sansAcceptation = true
        moteur.ouvrir(null, Source.APPLI)
        assertEquals(Issue.REUSSIE, fin().issue)
        assertEquals(listOf("sonnette", "entrée", "annonce"), carnet.ordre)
    }

    @Test fun jamaisDAnnonceSiLaSerrureNAPasAccepte() {
        coupler(); serrure.coupureApresCommande = true
        moteur.ouvrir(null, Source.APPLI)
        assertEquals(Issue.INCERTAIN, fin().issue)
        assertEquals("la sonnette a sonné (avant l'ordre), mais ni page verte ni correction",
            listOf("sonnette"), carnet.ordre)
    }

    @Test fun personneNAttendaitPasDeCorrection() {
        coupler(); carnet.attendaient = emptyList(); serrure.porteRetenue = true
        moteur.ouvrir(null, Source.APPLI)
        assertTrue(carnet.ratees.isEmpty())
        assertEquals("la sonnette sonne quand même", 1, carnet.voyants)
    }

    @Test fun voyantPrepareApresLaSerrurePuisAllume() {
        coupler()
        moteur.commencer(null)
        assertEquals("préparé après la connexion à la serrure", 1, carnet.voyantsPrepares)
        moteur.ouvrir(null, Source.APPLI)
        assertEquals(Issue.REUSSIE, fin().issue)
        assertEquals(listOf("préparé", "sonné"), carnet.voyant)
    }

    @Test fun doigtReleveTropTotLaSonnetteNeSonnePas() {
        coupler()
        moteur.commencer(null)
        moteur.abandonner()
        assertEquals("reliée d'avance (gardée pour le prochain essai), jamais sonnée", listOf("préparé"), carnet.voyant)
        assertEquals(0, carnet.voyants)
    }

    @Test fun ouvertureRefuseeLaSonnetteNeSonnePas() {
        coupler()
        moteur.commencer(null)
        carnet.verrouille = true                     // verrouillé entre-temps : refus
        moteur.ouvrir(null, Source.WIDGET)
        assertEquals(Issue.ECHEC, fin().issue)
        assertEquals(listOf("préparé"), carnet.voyant)
        assertTrue(attentes.isEmpty())
    }

    // ---------------------------------------------------------------- sonnette d'abord

    @Test fun laSonnetteSonneAvantLOrdreALaSerrure() {
        coupler()
        moteur.commencer(null)
        moteur.ouvrir(null, Source.APPLI)
        assertEquals(Issue.REUSSIE, fin().issue)
        assertEquals("sonnette demandée avant tout ordre", 0, carnet.ordresAvantSonnette)
        assertEquals("l'ordre attend l'appui (1 s au plus), une seule fois", listOf(1_000L to 0), attentes)
        assertEquals(1, serrure.actionsRecues.size)
    }

    @Test fun sonnetteMuetteLaPorteSOuvreQuandMeme() {
        coupler(); carnet.sonnetteRepond = false
        moteur.ouvrir(null, Source.APPLI)
        assertEquals("après 1 s sans appui, la porte n'attend plus", Issue.REUSSIE, fin().issue)
        assertEquals(listOf(1_000L to 0), attentes)
    }

    @Test fun deuxiemeEssaiNiNouvelleSonnetteNiNouvelleAttente() {
        // Connexion ratée puis défi refusé : l'envoi est tenté plusieurs fois.
        coupler(); serrure.echecsConnexion = 1; serrure.defisRefuses = 1; carnet.sonnetteRepond = false
        moteur.ouvrir(null, Source.APPLI)
        assertEquals(Issue.REUSSIE, fin().issue)
        assertEquals("une seule sonnette pour une ouverture", 1, carnet.voyants)
        assertEquals("au plus 1 s d'attente en tout", 1, attentes.size)
    }

    @Test fun annulationPendantLAttenteRienNEstCommande() {
        coupler(); carnet.sonnetteRepond = false
        val m = moteur
        // Annulation demandée pendant que l'ordre attend la sonnette.
        attentesAnnulent = { m.annuler() }
        m.ouvrir(null, Source.APPLI)
        assertEquals(Issue.ANNULEE, fin().issue)
        assertTrue(serrure.actionsRecues.isEmpty())
    }

    @Test fun pasDePreparationDuVoyantEnEssaiNiSansSerrure() {
        coffre.simulation = true
        moteur.commencer(null)
        assertEquals(0, carnet.voyantsPrepares)
        coffre.simulation = false
        moteur.commencer(null)
        assertEquals("aucune serrure couplée", 0, carnet.voyantsPrepares)
    }

    @Test fun enEssaiRienNePartPlusTot() {
        coffre.simulation = true
        moteur.ouvrir(null, Source.APPLI)
        assertEquals(Issue.ESSAI, fin().issue)
        assertTrue(carnet.signales.isEmpty()); assertEquals(0, carnet.voyants); assertTrue(carnet.ratees.isEmpty())
    }

    // ---------------------------------------------------------------- annulation, une seule opération

    @Test fun annulerAvantLEnvoiNeCommandeRien() {
        coupler()
        carnet.pendantOperation = { moteur.annuler() }
        moteur.ouvrir(null, Source.APPLI)
        val f = fin()
        assertEquals("une annulation n'est pas un échec", Issue.ANNULEE, f.issue); assertEquals("Annulé", f.message); assertNull(f.conseil)
        assertTrue(serrure.actionsRecues.isEmpty())
    }

    @Test fun uneSeuleOperationALaFois() {
        coupler()
        var deuxieme: Boolean? = null
        carnet.pendantOperation = { deuxieme = moteur.ouvrir(null, Source.WIDGET) }
        moteur.ouvrir(null, Source.APPLI)
        assertEquals(false, deuxieme)
        assertEquals(1, serrure.actionsRecues.size)
    }

    // ---------------------------------------------------------------- essai : jamais la vraie porte

    @Test fun modeEssaiNeToucheNiLaPorteNiLesVraisPatients() {
        coupler(); coffre.simulation = true
        moteur.ouvrir(null, Source.APPLI)
        assertEquals(Issue.ESSAI, fin().issue)
        assertTrue(serrure.actionsRecues.isEmpty()); assertEquals(0, sessions)
        assertEquals("seules les Arrivées d'essai entrent", listOf(heure to true), carnet.entrees)
        assertTrue("le serveur n'est jamais prévenu", carnet.signales.isEmpty())
        assertEquals(0, carnet.voyants)
        assertTrue("pas de service Android pour un essai", carnet.commencees.isEmpty())
        assertTrue(carnet.historique[0].simulation)
    }

    @Test fun arriveeDEssaiJamaisLaVraiePorte() {
        coupler(); carnet.arriveesDEssai += "essai-1"
        moteur.commencer("essai-1")
        moteur.ouvrir("essai-1", Source.ECRAN_ALERTE)
        assertEquals(Issue.ESSAI, fin().issue)
        assertTrue(serrure.actionsRecues.isEmpty())
    }

    // ---------------------------------------------------------------- protection du téléphone

    @Test fun telephoneSansCodeRefuseLOuverture() {
        coupler(); carnet.securise = false
        moteur.ouvrir(null, Source.APPLI)
        val f = fin()
        assertEquals(Issue.ECHEC, f.issue); assertTrue(f.message.contains("ni code ni empreinte"))
        assertEquals(0, sessions); assertTrue(carnet.historique.isEmpty())
    }

    @Test fun telephoneVerrouilleJamaisDOuvertureSiDeverrouillageExige() {
        // Deuxième barrière : même si un écran oublie de demander le déverrouillage.
        coupler(); carnet.verrouille = true
        moteur.commencer(null)
        assertTrue(moteur.ouvrir(null, Source.WIDGET))
        val f = fin()
        assertEquals(Issue.ECHEC, f.issue); assertEquals("Déverrouille d'abord le téléphone", f.message)
        assertTrue(serrure.actionsRecues.isEmpty()); assertTrue(carnet.historique.isEmpty()); assertTrue(carnet.entrees.isEmpty())
        assertFalse("rien ne reste en cours", moteur.estOccupee())
    }

    @Test fun telephoneVerrouilleOuvreSansCodePourQuiVientDeSonner() {
        coupler(); carnet.verrouille = true; carnet.sonneries += "sonne"
        moteur.commencer("sonne"); moteur.ouvrir("sonne", Source.ECRAN_ALERTE)
        assertEquals(Issue.REUSSIE, fin().issue)
    }

    @Test fun telephoneVerrouilleCodeExigePourLeReste() {
        coupler(); carnet.verrouille = true; carnet.sonneries += "sonne"
        for (id in listOf(null, "autre")) { moteur.ouvrir(id, Source.MENU_RAPIDE); assertEquals(Issue.ECHEC, fin().issue) }
        coffre.sansCodeSonnette = false
        moteur.ouvrir("sonne", Source.ECRAN_ALERTE); assertEquals(Issue.ECHEC, fin().issue)
        assertTrue(serrure.actionsRecues.isEmpty())
    }

    @Test fun telephoneVerrouilleRefuseMemeEnEssai() {
        coffre.simulation = true; carnet.verrouille = true
        moteur.ouvrir(null, Source.NOTIFICATION)
        assertEquals(Issue.ECHEC, fin().issue); assertTrue(carnet.entrees.isEmpty())
    }

    @Test fun telephoneVerrouilleAccepteSiDeverrouillageNonExige() {
        coupler(); carnet.verrouille = true; coffre.exigerDeverrouillage = false
        moteur.ouvrir(null, Source.ECRAN_ALERTE)
        assertEquals(Issue.REUSSIE, fin().issue)
    }

    @Test fun aucuneSerrureCoupleeMemeMessagePartout() {
        for (source in Source.entries) {
            etats.clear()
            moteur.ouvrir(null, source)
            val f = fin()
            assertEquals(Issue.ECHEC, f.issue); assertEquals("Aucune serrure couplée sur ce téléphone", f.message)
            assertTrue(f.conseil!!.contains("refais le couplage"))
        }
        assertEquals("aucune connexion Bluetooth tentée", 0, sessions)
        assertTrue(carnet.historique.isEmpty())
    }

    @Test fun sansSerrureLEssaiMarcheQuandMeme() {
        coffre.simulation = true
        moteur.ouvrir(null, Source.APPLI)
        assertEquals(Issue.ESSAI, fin().issue)
    }

    @Test fun telephoneSansCodeAccepteSiDeverrouillageNonExige() {
        coupler(); carnet.securise = false; coffre.exigerDeverrouillage = false
        moteur.ouvrir(null, Source.APPLI)
        assertEquals(Issue.REUSSIE, fin().issue)
    }

    // ---------------------------------------------------------------- Couplage

    @Test fun couplageEnregistreLaSerrure() {
        coffre.simulation = true
        moteur.coupler("54:D2:72:00:00:01", "Nuki_Cabinet", PIN)
        assertEquals(Issue.REUSSIE, fin().issue)
        assertTrue(coffre.estCouplee); assertEquals("Nuki_Cabinet", coffre.nomSerrure)
        assertFalse("le couplage quitte le mode essai", coffre.simulation)
        assertEquals(1, serrure.autorisations.size)
    }

    @Test fun refaireLeCouplageSupprimeLAncienneAutorisation() {
        coupler()
        val ancien = coffre.couplage!!.authId
        moteur.coupler("54:D2:72:00:00:01", "Nuki_Cabinet", PIN)
        assertEquals(Issue.REUSSIE, fin().issue)
        assertFalse("aucune clé abandonnée ne reste valable", ancien in serrure.autorisations.keys)
        assertEquals(1, serrure.autorisations.size)
    }

    @Test fun couplageRefuseSurTelephoneSansCode() {
        carnet.securise = false
        moteur.coupler("A", "Nuki", PIN)
        assertEquals(Issue.ECHEC, fin().issue); assertFalse(coffre.estCouplee)
    }

    @Test fun oublierSupprimeDansLaSerruePuisSurLeTelephone() {
        coupler()
        moteur.oublier(PIN)
        assertEquals(Issue.REUSSIE, fin().issue)
        assertTrue(serrure.autorisations.isEmpty()); assertFalse(coffre.estCouplee)
    }

    @Test fun oublierAvecMauvaisCodeNeSupprimeRien() {
        coupler()
        moteur.oublier(111111)
        val f = fin()
        assertEquals(Issue.ECHEC, f.issue); assertTrue(f.message.contains("code PIN incorrect"))
        assertNull("un refus avant envoi n'invite pas à se rapprocher", f.conseil)
        assertTrue(coffre.estCouplee); assertEquals(1, serrure.autorisations.size)
    }

    @Test fun serrureRemiseAZeroOublieeSurCeTelephone() {
        coupler()
        moteur.oublierSurCeTelephone()
        assertFalse(coffre.estCouplee); assertEquals(0, sessions)
    }
}
