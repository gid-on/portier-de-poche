package fr.cabinet.porte

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * La liste d'attente, avec de fausses prises (rangement, notifications, réveil) : arrivées,
 * rappels, Faire entrer, effacement à 12 h, limite de 40 et confidentialité des notifications.
 */
class ListeAttenteTest {

    private val MIN = 60_000L
    private val H = 60 * MIN

    // ---------------------------------------------------------------- fausses prises

    private class Rangement : RangementArrivees {
        var l: List<Alerte> = emptyList()
        var ecritures = 0
        private var n = 1000
        override fun lire() = l
        override fun ecrire(l: List<Alerte>) { this.l = l; ecritures++ }
        override fun prochainNumero() = ++n
    }

    private class Afficheur : AfficheurArrivees {
        val affichees = LinkedHashMap<Int, ContenuNotif>()
        val historique = ArrayList<ContenuNotif>()
        override fun afficher(n: ContenuNotif) { affichees[n.numero] = n; historique += n }
        override fun retirer(numero: Int) { affichees.remove(numero) }
        override fun retirerTout() = affichees.clear()
        override fun estAffichee(numero: Int) = numero in affichees
    }

    private class Reveil : ReveilPurge {
        var instant: Long? = -1
        override fun programmer(instant: Long?) { this.instant = instant }
    }

    private class Reglages(var pleinEcran: Boolean = true, var deuxieme: Boolean = true, var deverrouiller: Boolean = true) : ReglagesAlertes {
        override fun pleinEcran() = pleinEcran
        override fun deuxiemeSonnerie() = deuxieme
        override fun exigerDeverrouillage() = deverrouiller
        override fun sansCodeSonnette() = true
    }

    private var maintenant = 1_800_000_000_000L
    private val rangement = Rangement()
    private val afficheur = Afficheur()
    private val reveil = Reveil()
    private val reglages = Reglages()
    private val liste = ListeAttente(rangement, afficheur, reveil, reglages, { maintenant })

    private fun arrivee(id: String, nom: String = "Marie Dupont", motif: String = "rdv", tel: String = "",
                        langue: String = "", essai: Boolean = false, il_y_a: Long = 0) =
        Alerte(id, motif, nom, tel, langue, maintenant - il_y_a, essai = essai)

    @Test fun `sans code seulement 5 minutes apres la sonnette`() {
        liste.ajouter(arrivee("s", motif = "sonnette")); liste.ajouter(arrivee("r"))
        assertTrue(liste.vientDeSonner("s", maintenant + 299_000))
        assertFalse(liste.vientDeSonner("s", maintenant + 301_000)); assertFalse(liste.vientDeSonner("s", maintenant - 1))
        assertFalse(liste.vientDeSonner("r", maintenant)); assertFalse(liste.vientDeSonner(null, maintenant))
    }

    private fun ouverte(id: String) = liste.liste().first { it.id == id }.ouverte

    // ---------------------------------------------------------------- arrivées

    @Test fun uneArriveeEstRangeeEtSonne() {
        assertTrue(liste.ajouter(arrivee("A")))
        assertEquals(listOf("A"), rangement.l.map { it.id })
        val n = afficheur.affichees.values.single()
        assertEquals("A", n.alerteId)
        assertFalse(n.sansSon); assertTrue(n.pleinEcran)
        assertEquals("le réveil sonnera à 12 h + 1 min", maintenant + 12 * H + MIN, reveil.instant)
    }

    @Test fun uneArriveeDejaConnueEstIgnoree() {
        assertTrue(liste.ajouter(arrivee("A")))
        assertFalse(liste.ajouter(arrivee("A")))
        assertEquals(1, liste.liste().size)
        assertEquals("elle ne sonne pas deux fois", 1, afficheur.historique.size)
    }

    @Test fun chaqueArriveeASaPropreNotification() {
        liste.ajouter(arrivee("A")); liste.ajouter(arrivee("B"))
        assertEquals(2, afficheur.affichees.size)
    }

    @Test fun laPlusRecenteEnPremier() {
        liste.ajouter(arrivee("VIEILLE", il_y_a = 10 * MIN)); liste.ajouter(arrivee("NEUVE"))
        assertEquals(listOf("NEUVE", "VIEILLE"), liste.liste().map { it.id })
    }

    @Test fun unNumeroDouteuxNEstPasGarde() {
        liste.ajouter(arrivee("A", motif = "demande", tel = "tel:0601020304"))
        assertEquals("", liste.liste().single().tel)
    }

    // ---------------------------------------------------------------- icône cadenas : ouverture directe

    @Test fun leCadenasNOuvreDirectementQueSiQuelquUnVientDArriver() {
        assertFalse("personne", liste.vientDArriver(maintenant))
        liste.ajouter(arrivee("ESSAI", essai = true))
        assertFalse("un essai ne compte pas", liste.vientDArriver(maintenant))
        liste.ajouter(arrivee("A", motif = "sonnette"))
        assertTrue(liste.vientDArriver(maintenant))
        assertTrue(liste.vientDArriver(maintenant + 3 * MIN))
        assertFalse("trop vieux", liste.vientDArriver(maintenant + 3 * MIN + 1))
        liste.faireEntrer(maintenant, seulementEssais = false)
        assertFalse("déjà entré", liste.vientDArriver(maintenant))
    }

    // ---------------------------------------------------------------- écouteurs

    @Test fun tousLesEcransSontPrevenus() {
        var accueil = 0; var ecran1 = 0; var ecran2 = 0
        val e1: () -> Unit = { ecran1++ }
        liste.ecouter { accueil++ }; liste.ecouter(e1); liste.ecouter { ecran2++ }
        liste.ajouter(arrivee("A"))
        assertEquals(listOf(1, 1, 1), listOf(accueil, ecran1, ecran2))
        liste.arreterEcoute(e1)
        liste.faireEntrer(maintenant, seulementEssais = false)
        assertEquals(listOf(2, 1, 2), listOf(accueil, ecran1, ecran2))
    }

    // ---------------------------------------------------------------- faire entrer

    @Test fun ouvrirFaitEntrerTousCeuxQuiAttendaientALAppui() {
        liste.ajouter(arrivee("A", il_y_a = 300 * MIN)); liste.ajouter(arrivee("B", il_y_a = 5 * MIN))
        val debut = maintenant
        maintenant += 800
        liste.ajouter(arrivee("PENDANT"))                                  // arrivée pendant l'ouverture
        val aSignaler = liste.faireEntrer(debut, seulementEssais = false)
        assertEquals(setOf("A", "B"), aSignaler.toSet())
        assertTrue(ouverte("A")); assertTrue(ouverte("B")); assertFalse("arrivée après l'appui : attend toujours", ouverte("PENDANT"))
        assertEquals("seule sa notification reste", setOf(liste.liste().first { it.id == "PENDANT" }.notif), afficheur.affichees.keys)
    }

    @Test fun unEssaiNeFaitEntrerQueLesFaussesArrivees() {
        liste.ajouter(arrivee("VRAI")); liste.ajouter(arrivee("FAUX", essai = true))
        val aSignaler = liste.faireEntrer(maintenant, seulementEssais = true)
        assertTrue("le serveur n'est jamais prévenu pour un essai", aSignaler.isEmpty())
        assertFalse(ouverte("VRAI")); assertTrue(ouverte("FAUX"))
    }

    @Test fun lesArriveesDEssaiNeSontJamaisSignaleesAuServeur() {
        liste.ajouter(arrivee("VRAI")); liste.ajouter(arrivee("FAUX", essai = true))
        assertEquals(listOf("VRAI"), liste.faireEntrer(maintenant, seulementEssais = false))
        assertTrue(ouverte("FAUX"))
    }

    @Test fun dejaEntreeNEstPasSignaleeDeuxFois() {
        liste.ajouter(arrivee("A"))
        assertEquals(listOf("A"), liste.faireEntrer(maintenant, false))
        assertTrue(liste.faireEntrer(maintenant, false).isEmpty())
    }

    @Test fun dejaEntreSansOuvrirNeToucheQueCetteCarte() {
        // La liste dit qui est entré ; l'écran prévient le serveur.
        liste.ajouter(arrivee("A")); liste.ajouter(arrivee("B"))
        assertEquals(listOf("A"), liste.marquerEntree("A"))
        assertTrue(ouverte("A")); assertFalse(ouverte("B"))
        assertTrue("déjà entrée : rien à signaler", liste.marquerEntree("A").isEmpty())
        assertTrue("inconnue : rien à signaler", liste.marquerEntree("INCONNUE").isEmpty())
        assertTrue(liste.marquerEntree("ZZ").isEmpty())
    }

    @Test fun quiAttendNeMarqueRienEtIgnoreLesEssais() {
        liste.ajouter(arrivee("A", il_y_a = 5 * MIN)); liste.ajouter(arrivee("E", essai = true)); liste.ajouter(arrivee("B"))
        liste.marquerEntree("B")
        val debut = maintenant
        maintenant += 500
        liste.ajouter(arrivee("APRES"))
        assertEquals(listOf("A"), liste.quiAttend(debut))
        assertFalse("rien n'est marqué", ouverte("A"))
    }

    @Test fun enAttenteEtArriveeDEssai() {
        liste.ajouter(arrivee("A")); liste.ajouter(arrivee("E", essai = true))
        assertTrue(liste.enAttente("A")); assertFalse(liste.enAttente(null)); assertFalse(liste.enAttente("X"))
        assertTrue(liste.estArriveeDEssai("E")); assertFalse(liste.estArriveeDEssai("A")); assertFalse(liste.estArriveeDEssai(null))
        liste.marquerEntree("A")
        assertFalse(liste.enAttente("A"))
    }

    // ---------------------------------------------------------------- rappels

    @Test fun unRappelSonneDeNouveau() {
        liste.ajouter(arrivee("A"))
        afficheur.affichees.clear()                                         // le praticien l'a balayée
        liste.rappeler("A")
        val n = afficheur.historique.last()
        assertTrue(n.titre.contains("Toujours là")); assertFalse(n.sansSon); assertTrue(n.pleinEcran)
        assertEquals(2, afficheur.historique.size)
    }

    @Test fun deuxiemeSonnerieEteinteMiseAJourSansSon() {
        reglages.deuxieme = false
        liste.ajouter(arrivee("A"))
        liste.rappeler("A")
        val n = afficheur.historique.last()
        assertTrue(n.sansSon); assertFalse("jamais d'écran plein sans son", n.pleinEcran)
        assertTrue(n.titre.contains("Toujours là"))
    }

    @Test fun deuxiemeSonnerieEteinteNotificationBalayeeNonReposee() {
        reglages.deuxieme = false
        liste.ajouter(arrivee("A"))
        afficheur.affichees.clear()
        liste.rappeler("A")
        assertEquals("rien de reposé (elle sonnerait)", 1, afficheur.historique.size)
    }

    @Test fun pasDeRappelPourQuelquUnDejaEntreOuInconnu() {
        liste.ajouter(arrivee("A"))
        liste.faireEntrer(maintenant, false)
        liste.rappeler("A"); liste.rappeler("INCONNU")
        assertEquals(1, afficheur.historique.size)
        assertTrue(afficheur.affichees.isEmpty())
    }

    // ---------------------------------------------------------------- effacement à 12 h

    @Test fun auDelaDe12HToutEstEfface() {
        liste.ajouter(arrivee("A"))
        maintenant += 12 * H - 1
        assertEquals(1, liste.liste().size)
        maintenant += 1
        assertTrue("jamais montrée", liste.liste().isEmpty())
        assertTrue("effacée du téléphone, pas seulement cachée", rangement.l.isEmpty())
        assertTrue("sa notification aussi", afficheur.affichees.isEmpty())
        assertNull("plus rien à effacer : plus de réveil", reveil.instant)
    }

    @Test fun leReveilSuitLaPlusAncienne() {
        liste.ajouter(arrivee("A", il_y_a = 2 * H)); liste.ajouter(arrivee("B"))
        assertEquals(maintenant - 2 * H + 12 * H + MIN, reveil.instant)
        maintenant += 10 * H + 1
        liste.purger()
        assertEquals(listOf("B"), rangement.l.map { it.id })
        assertEquals("prochain réveil : celui de B", maintenant - 10 * H - 1 + 12 * H + MIN, reveil.instant)
    }

    @Test fun laPurgeReprogrammeToujoursLeReveil() {
        // Au redémarrage du téléphone, Android oublie les réveils : la purge doit le reprogrammer
        // même s'il n'y a rien à effacer (défaut corrigé en 0.17).
        rangement.l = listOf(arrivee("A", il_y_a = H))
        reveil.instant = -1
        liste.purger()
        assertEquals(maintenant - H + 12 * H + MIN, reveil.instant)
    }

    @Test fun lireSansRienAEffacerNEcritRien() {
        liste.ajouter(arrivee("A"))
        val avant = rangement.ecritures
        liste.liste(); liste.enAttente("A")
        assertEquals(avant, rangement.ecritures)
    }

    @Test fun effacerToutVideLaListeLesNotificationsEtLeReveil() {
        liste.ajouter(arrivee("A")); liste.ajouter(arrivee("B"))
        liste.effacer()
        assertTrue(liste.liste().isEmpty()); assertTrue(afficheur.affichees.isEmpty()); assertNull(reveil.instant)
    }

    // ---------------------------------------------------------------- limite de 40

    @Test fun auPlus40ArriveesLesPlusAnciennesOubliees() {
        for (i in 1..41) liste.ajouter(arrivee("E$i", il_y_a = (100 - i) * MIN))
        liste.faireEntrer(maintenant, false)
        liste.ajouter(arrivee("NOUVELLE"))
        val ids = liste.liste().map { it.id }
        assertEquals(40, ids.size)
        assertTrue("NOUVELLE" in ids)
        assertFalse("les plus anciennes entrées sont oubliées", "E1" in ids || "E2" in ids)
    }

    @Test fun jamaisOublierQuelquUnQuiAttendAvantUnePersonneEntree() {
        rangement.l = listOf(arrivee("ATTEND_DEPUIS_LONGTEMPS", il_y_a = 5 * H)) +
            (1..39).map { arrivee("ENTREE$it", il_y_a = it * MIN).copy(ouverte = true) }
        liste.ajouter(arrivee("NOUVELLE"))
        val ids = liste.liste().map { it.id }
        assertEquals(40, ids.size)
        assertTrue("ATTEND_DEPUIS_LONGTEMPS" in ids)
        assertFalse("ENTREE39" in ids)
        assertEquals("ordre d'affichage inchangé", "NOUVELLE", ids.first())
        assertEquals("ATTEND_DEPUIS_LONGTEMPS", ids.last())
    }

    // ---------------------------------------------------------------- confidentialité

    @Test fun laNotificationNeContientJamaisLeNomNiLeNumero() {
        liste.ajouter(arrivee("A", nom = "Marie Dupont", motif = "demande", tel = "0601020304", langue = "ar"))
        val n = afficheur.affichees.values.single()
        for (t in listOf(n.titre, n.texte, n.titrePublic, n.textePublic)) {
            assertFalse(t, t.contains("Marie") || t.contains("Dupont") || t.contains("0601"))
        }
        assertEquals("a laissé son numéro · parle ar", n.texte)
        assertEquals("Déverrouille pour voir qui c'est", n.textePublic)
    }

    @Test fun texteParDefautEtEssai() {
        liste.ajouter(arrivee("A")); liste.ajouter(arrivee("E", essai = true))
        val (a, e) = afficheur.historique
        assertEquals("Touche pour voir qui c'est", a.texte)
        assertEquals("Un visiteur attend · Rendez-vous", a.titre)
        assertTrue(e.titre.startsWith("ESSAI · "))
        assertFalse("l'écran verrouillé ne dit pas « essai » mais reste anonyme", e.titrePublic.contains("ESSAI"))
    }

    @Test fun ecranPleinSeulementSiLaFonctionEstAllumee() {
        reglages.pleinEcran = false
        liste.ajouter(arrivee("A"))
        assertFalse(afficheur.historique.last().pleinEcran)
        assertFalse("la notification sonne quand même", afficheur.historique.last().sansSon)
    }

    @Test fun leBoutonOuvrirSuitLeReglageDeVerrouillage() {
        liste.ajouter(arrivee("A"))
        assertTrue(afficheur.historique.last().deverrouillageExige)
        reglages.deverrouiller = false
        liste.ajouter(arrivee("B"))
        assertFalse(afficheur.historique.last().deverrouillageExige)
    }

    @Test fun reglesPuresDeFaireEntrer() {
        val t0 = maintenant
        assertTrue(ListeAttente.doitEtreMarquee(arrivee("B", il_y_a = 0), t0))
        assertFalse(ListeAttente.doitEtreMarquee(arrivee("C").copy(heure = t0 + 800), t0))
        assertFalse(ListeAttente.doitEtreMarquee(arrivee("A").copy(ouverte = true), t0))
    }
}
