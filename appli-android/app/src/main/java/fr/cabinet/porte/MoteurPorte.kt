package fr.cabinet.porte

import fr.cabinet.porte.Porte.Etat
import fr.cabinet.porte.Porte.Issue
import fr.cabinet.porte.Porte.Operation
import fr.cabinet.porte.nuki.Couplage
import fr.cabinet.porte.nuki.NukiErreur
import fr.cabinet.porte.nuki.NukiProtocole
import fr.cabinet.porte.nuki.NukiSession
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * La clé de la serrure et les réglages qui décident d'une Ouverture.
 * Dans l'appli : [Coffre] (puce de sécurité du téléphone). Dans les tests : un coffre en mémoire.
 */
interface CoffrePorte {
    val estCouplee: Boolean
    var simulation: Boolean
    val exigerDeverrouillage: Boolean
    /** Pas de code dans les minutes qui suivent un appui sur la sonnette (voir [TelephonePorte.vientDeSonner]). */
    val sansCodeSonnette: Boolean
    val ouvrirAvecPene: Boolean
    var nomSerrure: String?
    var derniereOuverture: Long
    fun lireCouplage(): Couplage
    fun enregistrerCouplage(c: Couplage?)
    fun enregistrerPiles(pourcent: Int?, critiques: Boolean)
}

/**
 * Le reste du téléphone, vu par le moteur : écran verrouillé ou non, personnes qui attendent,
 * serveur, voyant, historique, vibration. Dans les tests : un carnet qui note ce qui aurait été fait.
 */
interface TelephonePorte {
    fun bluetoothPermis(): Boolean
    /** Écran verrouillé en ce moment. */
    fun estVerrouille(): Boolean
    /** Le téléphone a un code ou une empreinte. */
    fun estSecurise(): Boolean
    /** [alerteId] est un appui sur la sonnette tout récent, et la personne attend encore. */
    fun vientDeSonner(alerteId: String?): Boolean
    /** [alerteId] désigne une Arrivée d'essai. */
    fun estArriveeDEssai(alerteId: String?): Boolean
    /** Fait Entrer les personnes qui attendaient à [debut] ; renvoie les identifiants à signaler au serveur. */
    fun faireEntrer(debut: Long, seulementEssais: Boolean): List<String>
    /** Identifiants des vraies personnes qui attendaient à [debut], SANS les marquer entrées. */
    fun quiAttend(debut: Long): List<String>
    /** Leur page était passée au vert trop tôt : la serrure n'a pas confirmé l'ouverture. */
    fun signalerRatee(ids: List<String>)
    fun signalerEntrees(ids: List<String>)
    /**
     * La sonnette (voyant extérieur) sonne, sans bloquer. [appuyee] est appelé une fois : dès que le
     * Bot a appuyé, ou tout de suite s'il n'y a pas de sonnette. [depuis] = fin de l'appui (rapport).
     */
    fun sonner(depuis: Long, appuyee: () -> Unit)
    /** Connexion à la sonnette ouverte d'avance (sans appuyer), si elle est choisie et allumée. */
    fun preparerVoyant()
    fun noterHistorique(o: Ouverture)
    fun remplacerHistorique(o: Ouverture)
    /** Une opération Bluetooth réelle commence (Android doit garder l'appli en vie). */
    fun operationCommencee(titre: String)
    /** Une opération est terminée (vibration, widgets). */
    fun operationTerminee(issue: Issue)
}

/** Résultat d'une opération : issue, message, et conseil adapté (null = rien à ajouter). */
class Sortie(val issue: Issue, val message: String, val conseil: String? = null)

/**
 * Le moteur de la porte : Ouverture (avec Préparation), Couplage et oubli de la serrure.
 * Une seule opération à la fois, faite sur [fil] ; l'état est publié sur [principal].
 *
 * Tout ce qui touche au téléphone passe par quatre branchements : [nouvelleSession] (la serrure),
 * [coffre] (la clé), [telephone] (le reste) et le temps ([fil], [principal], [pause]).
 * Dans les tests, la serrure est simulée et tout s'exécute tout de suite.
 */
class MoteurPorte(
    private val nouvelleSession: () -> NukiSession,
    private val coffre: () -> CoffrePorte,
    private val telephone: TelephonePorte,
    private val fil: (() -> Unit) -> Unit,
    private val principal: (() -> Unit) -> Unit,
    private val pause: (Long) -> Unit = { Thread.sleep(it) },
    private val maintenant: () -> Long = { System.currentTimeMillis() },
    private val log: (String) -> Unit = {},
    /** Attend l'appui de la sonnette au plus [ms] ; renvoie true s'il a eu lieu. */
    private val attendreSonnette: (CountDownLatch, Long) -> Boolean = { l, ms -> l.await(ms, TimeUnit.MILLISECONDS) },
) {
    private val ecouteurs = CopyOnWriteArraySet<(Etat) -> Unit>()

    /** Lu et modifié uniquement sur le fil principal (celui de l'écran). */
    var etat: Etat = Etat.Libre
        private set

    fun ecouter(f: (Etat) -> Unit) { ecouteurs += f }
    fun arreterEcoute(f: (Etat) -> Unit) { ecouteurs -= f }

    private fun changer(e: Etat) {
        etat = e
        ecouteurs.forEach { it(e) }
    }

    fun estOccupee() = etat is Etat.EnCours
    fun commandeEnvoyee() = (etat as? Etat.EnCours)?.commandeEnvoyee == true

    // ---------------------------------------------------------------- annulation

    /** Conversation Bluetooth en cours (pour pouvoir l'annuler). */
    @Volatile private var sessionEnCours: NukiSession? = null
    /** Annulation demandée pour l'opération en cours : vérifiée avant le 2e essai et avant l'envoi. */
    @Volatile private var annulationDemandee = false

    /** Bouton « Annuler » : sans effet une fois l'ordre parti (le bouton est d'ailleurs caché). */
    fun annuler() {
        if (commandeEnvoyee()) return
        annulationDemandee = true
        sessionEnCours?.annuler()
        log("Annulation demandée")
    }

    private fun verifierAnnulation() {
        if (annulationDemandee) throw NukiErreur("annulé", NukiErreur.Type.ANNULE)
    }

    // ---------------------------------------------------------------- Préparation

    /** Connexion préparée pendant le maintien du bouton. */
    private class Preparation(val session: NukiSession) {
        /** Clé lue dans le coffre par le fil de travail (pas sur l'écran : 50 à 300 ms). */
        @Volatile var couplage: Couplage? = null
        @Volatile var erreur: Exception? = null
        @Volatile var abandonnee = false
    }

    @Volatile private var preparation: Preparation? = null

    /**
     * Le doigt vient de toucher le bouton : on se connecte déjà à la serrure (sans rien commander).
     * Silencieux : si quelque chose manque (pas de serrure, téléphone verrouillé, Bluetooth…),
     * on ne prépare rien et l'ouverture fera la connexion normalement.
     */
    fun commencer(alerteId: String?) {
        if (estOccupee()) return
        // Une Préparation encore là vient d'un appui précédent qui n'a mené à rien (ouverture
        // refusée avant de démarrer) : on la ferme, sinon plus aucun appui ne préparerait.
        if (preparation != null) abandonner()
        if (!telephone.bluetoothPermis()) return
        // Clé protégée par le déverrouillage et téléphone verrouillé : elle est illisible,
        // préparer échouerait forcément. L'ouverture se connectera après le déverrouillage.
        if (telephone.estVerrouille() && codeExige(coffre(), alerteId)) return
        val p = Preparation(nouvelleSession())
        preparation = p
        // Tout le travail lent (coffre, liste des arrivées, Bluetooth) hors de l'écran : l'animation
        // et la vibration du bouton restent fluides.
        fil {
            try {
                val c = coffre()
                if (p.abandonnee || doitSimuler(c, alerteId) || !c.estCouplee) return@fil
                val couplage = c.lireCouplage()
                p.couplage = couplage
                if (!p.abandonnee) p.session.preparer(couplage)
                // La serrure d'abord (la porte ne s'ouvre jamais plus lentement), puis la sonnette
                // (sans effet si elle est déjà reliée d'avance parce que quelqu'un attend).
                if (!p.abandonnee) telephone.preparerVoyant()
            } catch (e: Exception) { p.erreur = e }
        }
    }

    /** Le doigt a été relâché trop tôt : on coupe la connexion préparée. Rien n'a été commandé. */
    fun abandonner() {
        val p = preparation ?: return
        preparation = null
        abandonnerPreparation(p)
    }

    private fun abandonnerPreparation(p: Preparation) {
        p.abandonnee = true
        p.session.annuler()
        // La connexion à la sonnette, elle, est gardée (2 min au plus) : le praticien va sans doute réessayer.
        fil { p.couplage?.cle?.fill(0) }        // après la fin éventuelle de la préparation
    }

    // ---------------------------------------------------------------- opérations

    /** Lance l'opération sur [fil]. Renvoie false si une opération est déjà en cours. À appeler depuis l'écran. */
    private fun lancer(op: Operation, simulee: Boolean = false,
                       avant: () -> Unit = {}, apres: (Sortie) -> Unit = {},
                       travail: () -> Sortie): Boolean {
        if (estOccupee()) return false
        annulationDemandee = false
        changer(Etat.EnCours(op))
        if (!simulee) telephone.operationCommencee(when (op) {
            Operation.OUVERTURE -> "Ouverture de la porte…"
            Operation.COUPLAGE -> "Couplage avec la serrure…"
            Operation.SUPPRESSION -> "Suppression de l'autorisation…"
        })
        avant()
        fil {
            val sortie = try {
                travail()
            } catch (e: NukiErreur) {
                sortieErreur(e)
            } catch (e: CoffreErreur) {
                Sortie(Issue.ECHEC, e.message ?: "clé illisible", "Refais le couplage dans les Réglages avancés.")
            } catch (e: SecurityException) {
                Sortie(Issue.ECHEC, "autorisation Bluetooth manquante", "Ouvre l'appli et autorise le Bluetooth.")
            } catch (e: Exception) {
                Sortie(Issue.ECHEC, e.message ?: e.javaClass.simpleName, null)
            } finally {
                sessionEnCours = null
            }
            log(when (sortie.issue) { Issue.REUSSIE -> "✅ "; Issue.ESSAI -> "🧪 "; Issue.INCERTAIN -> "⚠️ "; Issue.ECHEC -> "❌ "; Issue.ANNULEE -> "⏹ " } + sortie.message)
            try { apres(sortie) } catch (e: Exception) { log("après-opération : ${e.message}") }
            telephone.operationTerminee(sortie.issue)
            principal { changer(Etat.Fini(op, sortie.issue, sortie.message, sortie.conseil)) }
        }
        return true
    }

    /** Téléphone verrouillé : faut-il l'empreinte ou le code ? Oui, sauf pour quelqu'un qui vient de sonner. */
    private fun codeExige(c: CoffrePorte, alerteId: String?): Boolean =
        c.exigerDeverrouillage && !(c.sansCodeSonnette && telephone.vientDeSonner(alerteId))

    /** Version de test : mode essai, ou ouverture pour une Arrivée d'essai (toujours simulée). */
    private fun doitSimuler(c: CoffrePorte, alerteId: String?): Boolean =
        c.simulation || (alerteId != null && telephone.estArriveeDEssai(alerteId))

    /**
     * Ouvre la porte (fin du maintien du bouton). [source] = d'où vient l'ordre (historique).
     * Utilise la Préparation faite par [commencer] si elle existe.
     */
    fun ouvrir(alerteId: String?, source: Source): Boolean {
        if (estOccupee()) { abandonner(); return false }   // la connexion préparée ne servira pas
        val c = coffre()
        val essai = doitSimuler(c, alerteId)          // lu UNE fois : historique et action d'accord
        val prepa = preparation.also { preparation = null }
        // Règle de sécurité, ici ET dans les écrans (deuxième barrière) : déverrouillage exigé et
        // téléphone verrouillé → jamais d'ouverture, même en essai.
        if (telephone.estVerrouille() && codeExige(c, alerteId)) {
            prepa?.let { abandonnerPreparation(it) }
            annoncerRefus(Operation.OUVERTURE, "Déverrouille d'abord le téléphone",
                "Le réglage « Exiger le déverrouillage » est allumé.")
            return true
        }
        if (!essai && !c.estCouplee) {
            prepa?.let { abandonnerPreparation(it) }
            annoncerRefus(Operation.OUVERTURE, "Aucune serrure couplée sur ce téléphone",
                "La porte ne peut pas s'ouvrir depuis ce téléphone : refais le couplage (Réglages avancés → Serrure).")
            return true
        }
        if (!essai && c.exigerDeverrouillage && !telephone.estSecurise()) {
            // Déverrouillage exigé mais téléphone sans code ni empreinte : la protection ne vaut rien.
            prepa?.let { abandonnerPreparation(it) }
            annoncerRefus(Operation.OUVERTURE, "Ton téléphone n'a ni code ni empreinte",
                "Ajoute un code de verrouillage au téléphone, ou désactive « Exiger le déverrouillage » dans les Réglages.")
            return true
        }
        val debut = maintenant()
        return lancer(Operation.OUVERTURE, simulee = essai,
            // Noté DÈS le début : si Android arrête l'appli au milieu, l'historique garde une trace.
            avant = { telephone.noterHistorique(Ouverture(debut, false, source, essai, Historique.INTERROMPUE)) },
            apres = { s -> telephone.remplacerHistorique(Ouverture(debut, s.issue == Issue.REUSSIE || s.issue == Issue.ESSAI, source, essai, s.message)) },
        ) {
            if (essai) { prepa?.let { abandonnerPreparation(it) }; ouvrirEnEssai(debut) }
            else ouvrirVraiment(debut, prepa)
        }
    }

    /** Refus immédiat (sans opération Bluetooth) : affiché comme un échec normal. */
    private fun annoncerRefus(op: Operation, message: String, conseil: String) {
        log("❌ $message")
        changer(Etat.Fini(op, Issue.ECHEC, message, conseil))
    }

    /**
     * Version de test : RIEN de réel ne se passe. Seules les Arrivées d'essai sont Entrées,
     * le serveur n'est jamais prévenu.
     */
    private fun ouvrirEnEssai(debut: Long): Sortie {
        log("Ouverture SIMULÉE (essai)")
        pause(700)
        telephone.faireEntrer(debut, seulementEssais = true)
        return Sortie(Issue.ESSAI, "Essai : la porte n'a pas bougé")
    }

    private fun ouvrirVraiment(debut: Long, prepa: Preparation?): Sortie {
        val c = coffre()
        val action = if (c.ouvrirAvecPene) NukiProtocole.ACTION_OUVRIR else NukiProtocole.ACTION_DEVERROUILLER
        log("Ouverture : action 0x%02X".format(action))
        var dejaEnvoyee = false
        val surEnvoi: () -> Unit = {
            dejaEnvoyee = true
            principal { if (estOccupee()) changer(Etat.EnCours(Operation.OUVERTURE, commandeEnvoyee = true)) }
        }
        // Sonnette d'abord : elle part MAINTENANT (fin du maintien), et l'ordre à la serrure attend
        // son appui au plus 1 s. Le visiteur l'entend donc avant que la poignée ne s'ouvre.
        val sonnette = CountDownLatch(1)
        telephone.sonner(debut) { sonnette.countDown() }
        var sonnetteAttendue = false
        val avantEnvoi: () -> Unit = {
            verifierAnnulation()
            if (!sonnetteAttendue) {            // une seule fois, même au 2e essai
                sonnetteAttendue = true
                if (!attendreSonnette(sonnette, ATTENTE_SONNETTE_MS))
                    log("Sonnette pas encore appuyée après ${ATTENTE_SONNETTE_MS} ms : la porte n'attend plus")
                verifierAnnulation()
            }
        }
        // Annonce anticipée : dès que la serrure ACCEPTE l'ordre (elle lance son moteur), la page des
        // personnes qui attendaient passe au vert, sans attendre la fin de l'action (la porte n'est
        // ouverte que quelques secondes). null = rien annoncé encore.
        var annoncees: List<String>? = null
        val surAcceptee: () -> Unit = {
            if (annoncees == null) {
                log("Serrure : ordre accepté (${maintenant() - debut} ms après la fin de l'appui)")
                val ids = telephone.quiAttend(debut)
                annoncees = ids
                telephone.signalerEntrees(ids)
            }
        }

        val sortie = try {
            // 1er essai : avec la connexion préparée pendant le maintien (le plus rapide).
            val etatFinal = try {
                val couplagePrepare = prepa?.couplage
                if (prepa != null && couplagePrepare != null && prepa.erreur == null && !prepa.abandonnee) {
                    sessionEnCours = prepa.session
                    verifierAnnulation()
                    try { prepa.session.envoyer(couplagePrepare, action, avantEnvoi, surEnvoi, surAcceptee) }
                    finally { couplagePrepare.cle.fill(0) }
                } else {
                    prepa?.let { p ->
                        p.erreur?.let { log("Préparation ratée (${it.message}) : nouvelle connexion") }
                        p.session.annuler() // jamais deux connexions à la serrure en même temps
                        p.couplage?.cle?.fill(0)
                    }
                    tentative(c, action, avantEnvoi, surEnvoi, surAcceptee)
                }
            } catch (e: NukiErreur) {
                // 2e essai seulement si le Bluetooth a raté AVANT l'envoi, et sans annulation demandée.
                if (dejaEnvoyee || !NukiErreur.peutReessayer(e)) throw e
                log("1er essai raté (${e.message}), nouvel essai…")
                pause(400)
                verifierAnnulation()
                tentative(c, action, avantEnvoi, surEnvoi, surAcceptee)
            }
            if (etatFinal != null) c.enregistrerPiles(etatFinal.pilesPourcent, etatFinal.pilesCritiques)
            verdict(etatFinal, if (c.ouvrirAvecPene) "Porte ouverte" else "Porte déverrouillée")
        } catch (e: Exception) {
            corrigerAnnonce(annoncees)
            throw e
        }
        c.derniereOuverture = maintenant()
        // Seule une Ouverture confirmée fait Entrer les personnes : si la porte est incertaine, elles
        // restent dans la liste et le praticien vérifie (et une page passée au vert trop tôt est corrigée).
        if (sortie.issue == Issue.REUSSIE) {
            val entrees = telephone.faireEntrer(debut, seulementEssais = false)
            val dejaAnnoncees = annoncees
            if (dejaAnnoncees == null) {
                // La serrure n'a jamais dit « acceptée » : la page passe au vert maintenant.
                telephone.signalerEntrees(entrees)
            } else (entrees - dejaAnnoncees.toSet()).takeIf { it.isNotEmpty() }?.let { telephone.signalerEntrees(it) }
        } else corrigerAnnonce(annoncees)
        return sortie
    }

    /** L'ordre accepté n'a pas abouti à une Ouverture confirmée : les pages passées au vert sont corrigées. */
    private fun corrigerAnnonce(annoncees: List<String>?) {
        if (annoncees.isNullOrEmpty()) return
        log("Ouverture non confirmée : page du visiteur corrigée")
        telephone.signalerRatee(annoncees)
    }

    /** Une tentative complète (connexion + ordre) avec une clé fraîchement lue puis effacée. */
    private fun tentative(c: CoffrePorte, action: Int, avantEnvoi: () -> Unit, surEnvoi: () -> Unit,
                          surAcceptee: () -> Unit): NukiProtocole.EtatSerrure? {
        val couplage = c.lireCouplage()
        try {
            val s = nouvelleSession().also { sessionEnCours = it }
            verifierAnnulation()
            return s.envoyer(couplage, action, avantEnvoi, surEnvoi, surAcceptee)
        } finally { couplage.cle.fill(0) }
    }

    fun coupler(adresse: String, nomSerrure: String?, pin: Int): Boolean {
        if (coffre().exigerDeverrouillage && !telephone.estSecurise()) {
            annoncerRefus(Operation.COUPLAGE, "Ton téléphone n'a ni code ni empreinte",
                "Ajoute un code de verrouillage au téléphone avant de coupler la serrure.")
            return true
        }
        return lancer(Operation.COUPLAGE) {
            val c = coffre()
            // Refaire le couplage : on supprime d'abord l'ancienne autorisation de la serrure (même PIN),
            // pour ne pas laisser une clé abandonnée valable. Sans succès, on continue quand même.
            if (c.estCouplee) try {
                val ancien = c.lireCouplage()
                try { nouvelleSession().also { sessionEnCours = it }.supprimerAutorisation(ancien, pin) }
                finally { ancien.cle.fill(0) }
            } catch (e: Exception) {
                log("Ancienne autorisation non supprimée (${e.message}) : à supprimer dans l'appli Nuki")
            }
            verifierAnnulation()
            log("Couplage avec la serrure…")
            val nouveau = nouvelleSession().also { sessionEnCours = it }.coupler(adresse, pin, "Portier de poche")
            c.enregistrerCouplage(nouveau)
            nouveau.cle.fill(0)
            c.nomSerrure = nomSerrure
            c.simulation = false
            Sortie(Issue.REUSSIE, "Serrure couplée",
                "Vérifie dans l'appli Nuki que « Portier de poche » est apparu dans les utilisateurs, puis essaie d'ouvrir depuis l'accueil.")
        }
    }

    /** « Oublier la serrure » : supprime l'autorisation DANS la serrure (code PIN), puis sur le téléphone. */
    fun oublier(pin: Int): Boolean =
        lancer(Operation.SUPPRESSION) {
            val c = coffre()
            val couplage = c.lireCouplage()
            try { nouvelleSession().also { sessionEnCours = it }.supprimerAutorisation(couplage, pin) }
            finally { couplage.cle.fill(0) }
            c.enregistrerCouplage(null)
            Sortie(Issue.REUSSIE, "Serrure oubliée : l'autorisation a été supprimée de la serrure")
        }

    /** Oublier seulement sur ce téléphone (serrure injoignable ou remise à zéro). */
    fun oublierSurCeTelephone() {
        coffre().enregistrerCouplage(null)
        log("Serrure oubliée sur ce téléphone seulement (autorisation à supprimer dans l'appli Nuki)")
    }

    // ---------------------------------------------------------------- Issue

    companion object {
        /** L'ordre à la serrure attend l'appui de la sonnette au plus ce temps. */
        const val ATTENTE_SONNETTE_MS = 1_000L

        /** Message et conseil adaptés au type d'erreur. */
        internal fun sortieErreur(e: NukiErreur): Sortie = when {
            e.apresEnvoi && (e.type == NukiErreur.Type.CONNEXION || e.type == NukiErreur.Type.ANNULE) ->
                Sortie(Issue.INCERTAIN, "Commande envoyée, mais pas de confirmation",
                    "Vérifie si la porte s'est ouverte AVANT de réessayer.")
            e.type == NukiErreur.Type.ANNULE -> Sortie(Issue.ANNULEE, "Annulé", null)
            e.type == NukiErreur.Type.AUTORISATION -> Sortie(Issue.ECHEC, e.message ?: "autorisation refusée",
                "Refais le couplage dans les Réglages avancés.")
            e.type == NukiErreur.Type.REFUS -> Sortie(Issue.ECHEC, e.message ?: "la serrure refuse",
                if (e.apresEnvoi) "Vérifie l'état de la porte." else null)
            else -> Sortie(Issue.ECHEC, e.message ?: "pas de réponse", "Rapproche-toi de la porte et réessaie.")
        }

        /**
         * Ce que la serrure dit d'elle-même après l'action :
         *  - son verdict sur l'action (réussie, moteur bloqué…) fait foi ;
         *  - position lue pas « ouverte / déverrouillée » : INCERTAIN (à vérifier) ;
         *  - action terminée mais position illisible : Ouverture confirmée « non confirmée par la serrure »
         *    (la serrure a bien annoncé la fin de l'action).
         */
        internal fun verdict(e: NukiProtocole.EtatSerrure?, messageOk: String): Sortie {
            if (e == null) return Sortie(Issue.REUSSIE, "$messageOk (état non confirmé par la serrure)")
            val r = e.resultatDerniereAction
            if (r != null && r != 0x00) throw NukiErreur("la serrure signale : " + NukiProtocole.nomResultatAction(r),
                NukiErreur.Type.REFUS, apresEnvoi = true)
            if (!e.estOuverte) return Sortie(Issue.INCERTAIN, "La serrure indique : ${e.texteVerrou}", "Vérifie l'état de la porte.")
            return Sortie(Issue.REUSSIE, messageOk)
        }
    }
}
