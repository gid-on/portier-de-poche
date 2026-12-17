package fr.cabinet.porte

import java.util.concurrent.CopyOnWriteArrayList

/*
 * La liste d'attente : qui est arrivé, qui attend encore, qui est entré, et l'effacement à 12 h.
 * Uniquement des règles, aucune pièce du téléphone : elle est branchée sur trois prises
 * (rangement, notifications, réveil). Dans l'appli ces prises sont le vrai téléphone (Alertes.kt) ;
 * dans les tests, de fausses prises en mémoire.
 */

/** Où la liste est rangée (chiffrée sur le téléphone). */
interface RangementArrivees {
    fun lire(): List<Alerte>
    fun ecrire(l: List<Alerte>)
    /** Numéro de notification unique (compteur). */
    fun prochainNumero(): Int
}

/** Les notifications d'arrivée. */
interface AfficheurArrivees {
    fun afficher(n: ContenuNotif)
    fun retirer(numero: Int)
    fun retirerTout()
    /** La notification est-elle encore affichée (pas balayée, pas expirée) ? */
    fun estAffichee(numero: Int): Boolean
}

/** Le réveil qui efface les noms à 12 h, même appli fermée. */
interface ReveilPurge {
    /** null = aucune arrivée : pas de réveil. */
    fun programmer(instant: Long?)
}

/** Réglages du praticien qui changent la notification (Réglages → Fonctions et Sécurité). */
interface ReglagesAlertes {
    fun pleinEcran(): Boolean
    fun deuxiemeSonnerie(): Boolean
    fun exigerDeverrouillage(): Boolean
    fun sansCodeSonnette(): Boolean
}

/**
 * Ce que montre une notification d'arrivée (règles de confidentialité, testées). Elle ne contient
 * JAMAIS le nom ni le numéro : elle peut s'afficher sur l'écran verrouillé, l'écran externe du Flip
 * ou une montre. Le nom n'apparaît que dans l'appli, téléphone déverrouillé.
 */
class ContenuNotif(
    val alerteId: String,
    val numero: Int,
    val titre: String,
    val texte: String,
    /** Version montrée sur l'écran verrouillé. */
    val titrePublic: String,
    val textePublic: String,
    val heure: Long,
    /** Écran plein « Quelqu'un attend » (comme un appel). */
    val pleinEcran: Boolean,
    /** Mise à jour sans son (deuxième sonnerie éteinte). */
    val sansSon: Boolean,
    /** Le bouton « Ouvrir la porte » exige le déverrouillage du téléphone. */
    val deverrouillageExige: Boolean,
    /** Sonnette : sonne en continu comme un appel, montre la photo, et un appui ouvre l'écran d'appel. */
    val appel: Boolean = false,
)

class ListeAttente(
    private val rangement: RangementArrivees,
    private val afficheur: AfficheurArrivees,
    private val reveil: ReveilPurge,
    private val reglages: ReglagesAlertes,
    private val maintenant: () -> Long = System::currentTimeMillis,
    private val log: (String) -> Unit = {},
) {
    private val ecouteurs = CopyOnWriteArrayList<() -> Unit>()

    /** Prévenu à chaque changement de la liste (accueil, écran « Quelqu'un attend », widget…). */
    fun ecouter(f: () -> Unit) { if (f !in ecouteurs) ecouteurs += f }
    fun arreterEcoute(f: () -> Unit) { ecouteurs -= f }
    fun prevenir() = ecouteurs.forEach { it() }

    /**
     * Les arrivées de moins de 12 h, la plus récente d'abord. Ce qui est plus vieux est EFFACÉ du
     * téléphone (pas seulement caché), avec sa notification.
     */
    @Synchronized
    fun liste(): List<Alerte> {
        val toutes = rangement.lire()
        val gardees = gardees(toutes, maintenant())
        if (gardees.size != toutes.size) enregistrer(toutes, gardees)
        return gardees
    }

    /**
     * Efface ce qui a plus de 12 h ET reprogramme le réveil (au démarrage de l'appli, par le réveil,
     * au redémarrage du téléphone : Android y oublie les réveils programmés).
     */
    @Synchronized
    fun purger() {
        val toutes = rangement.lire()
        enregistrer(toutes, gardees(toutes, maintenant()))
        prevenir()
    }

    /** Ajoute une arrivée. Une arrivée déjà connue (même identifiant) est ignorée : renvoie false. */
    @Synchronized
    fun ajouter(nouvelle: Alerte): Boolean {
        val l = liste()
        if (l.any { it.id == nouvelle.id }) return false
        val a = nouvelle.copy(tel = Alerte.telValide(nouvelle.tel), notif = rangement.prochainNumero())
        enregistrer(l, listOf(a) + l)
        notifier(a, rappel = false)
        prevenir()
        return true
    }

    /**
     * Rappel du serveur : la personne attend toujours → la notification sonne de nouveau. Si la
     * deuxième sonnerie est éteinte, elle est seulement mise à jour (« Toujours là »), sans son ni
     * écran plein — et jamais reposée si le praticien l'a déjà balayée (elle sonnerait).
     */
    @Synchronized
    fun rappeler(id: String) {
        val a = liste().firstOrNull { it.id == id && !it.ouverte } ?: return
        notifier(a, rappel = true)
    }

    /**
     * Ouvrir : toutes les personnes qui attendaient au moment de l'appui ([debut]) sont
     * marquées entrées. Renvoie les identifiants à signaler au serveur (jamais les arrivées d'essai).
     */
    @Synchronized
    fun faireEntrer(debut: Long, seulementEssais: Boolean): List<String> =
        marquer { doitEtreMarquee(it, debut, seulementEssais) }

    /** « Déjà entré, sans ouvrir » sur une seule carte. Renvoie les identifiants à signaler au serveur. */
    @Synchronized
    fun marquerEntree(id: String): List<String> = marquer { it.id == id && !it.ouverte }

    /** Identifiants des vraies personnes qui attendaient à [debut] (sans rien marquer). */
    fun quiAttend(debut: Long): List<String> =
        liste().filter { doitEtreMarquee(it, debut) && !it.essai }.map { it.id }

    /**
     * Quelqu'un vient-il d'arriver (il attend encore, depuis [RECENTE] au plus) ? C'est la condition pour que l'icône
     * cadenas ouvre dès qu'on la touche : Android laisse n'importe quelle appli installée lancer une icône. Un essai ne compte pas.
     */
    fun vientDArriver(maintenant: Long): Boolean = liste().any { it.attendALaPorte && maintenant - it.heure in 0..RECENTE }

    /**
     * Cette personne vient-elle de SONNER (bouton de la sonnette, depuis [SANS_CODE] au plus) et attend-elle encore ?
     * Seul cas où la porte s'ouvre sans empreinte ni code. Un essai compte : son ouverture est toujours simulée.
     */
    fun vientDeSonner(id: String?, maintenant: Long): Boolean = id != null &&
        liste().any { it.id == id && !it.ouverte && it.motif == "sonnette" && maintenant - it.heure in 0..SANS_CODE }

    /** L'arrivée attend-elle toujours ? (pour refuser un bouton de notification devenu sans objet) */
    fun enAttente(id: String?): Boolean = id != null && liste().any { it.id == id && !it.ouverte }

    fun estArriveeDEssai(id: String?): Boolean = id != null && liste().any { it.id == id && it.essai }

    @Synchronized
    fun effacer() {
        rangement.ecrire(emptyList())
        reveil.programmer(null)
        afficheur.retirerTout()
        prevenir()
    }

    // ---------------------------------------------------------------- intérieur

    private fun marquer(quiEntre: (Alerte) -> Boolean): List<String> {
        val l = liste()
        val aSignaler = ArrayList<String>()
        val apres = l.map {
            if (!quiEntre(it)) it else {
                afficheur.retirer(it.notif)
                if (!it.essai) aSignaler += it.id
                it.copy(ouverte = true)
            }
        }
        enregistrer(l, apres)
        prevenir()
        return aSignaler
    }

    /** Range la nouvelle liste (40 au plus), retire les notifications des arrivées oubliées, reprogramme le réveil. */
    private fun enregistrer(avant: List<Alerte>, apres: List<Alerte>) {
        val gardee = limiter(apres)
        val ids = gardee.map { it.id }.toSet()
        avant.filter { it.id !in ids }.forEach { afficheur.retirer(it.notif) }
        rangement.ecrire(gardee)
        reveil.programmer(prochainePurge(gardee))
    }

    private fun notifier(a: Alerte, rappel: Boolean) {
        val sansSon = rappel && !reglages.deuxiemeSonnerie()
        if (sansSon && !afficheur.estAffichee(a.notif)) return
        afficheur.afficher(contenuNotification(a, rappel, sansSon, reglages.pleinEcran(),
            // Le bouton n'ouvre que l'écran d'appel : c'est lui qui demande le code s'il le faut.
            reglages.exigerDeverrouillage() && !(a.motif == "sonnette" && reglages.sansCodeSonnette()),
            retard = if (rappel) null else a.retard(maintenant())))
        log("Alerte affichée (${a.motif}${if (a.essai) ", essai" else ""})")
    }

    companion object {
        /** Durée de vie d'une arrivée sur le téléphone. */
        const val DUREE = 12 * 3600 * 1000L
        /** Nombre d'arrivées gardées au plus. */
        const val MAX = 40
        /** Une arrivée est « toute fraîche » pendant 3 minutes (voir [vientDArriver]). */
        const val RECENTE = 3 * 60_000L
        /** Après la sonnette, temps pendant lequel la porte s'ouvre sans empreinte ni code. */
        const val SANS_CODE = 5 * 60_000L

        /** Arrivées de moins de 12 h, la plus récente d'abord. */
        fun gardees(l: List<Alerte>, maintenant: Long): List<Alerte> =
            l.filter { maintenant - it.heure < DUREE }.sortedByDescending { it.heure }

        /**
         * 40 arrivées au plus. Si on doit en oublier, ce sont d'abord celles déjà entrées (les plus
         * anciennes) : on n'oublie jamais quelqu'un qui attend encore avant une personne entrée.
         */
        fun limiter(l: List<Alerte>): List<Alerte> {
            if (l.size <= MAX) return l
            val prioritaires = l.filter { !it.ouverte }.sortedByDescending { it.heure } +
                l.filter { it.ouverte }.sortedByDescending { it.heure }
            val ids = prioritaires.take(MAX).map { it.id }.toSet()
            return l.filter { it.id in ids }
        }

        /** Le réveil sonne quand la plus ancienne arrivée atteint 12 h (+1 min de marge) ; aucune arrivée → aucun réveil. */
        fun prochainePurge(l: List<Alerte>): Long? = l.minOfOrNull { it.heure }?.let { it + DUREE + 60_000 }

        /**
         * Une ouverture fait entrer TOUTES les personnes qui attendaient au moment de l'appui (il n'y
         * a qu'une porte), quelle que soit la durée de leur attente. Celles arrivées pendant ou après
         * restent en attente. En essai, seules les fausses arrivées sont concernées.
         */
        fun doitEtreMarquee(a: Alerte, debut: Long, seulementEssais: Boolean = false): Boolean =
            !a.ouverte && (!seulementEssais || a.essai) && a.heure <= debut

        /** Règles de confidentialité de la notification (voir [ContenuNotif]). */
        fun contenuNotification(a: Alerte, rappel: Boolean, sansSon: Boolean, pleinEcranPermis: Boolean,
                                exigerDeverrouillage: Boolean, retard: String? = null): ContenuNotif {
            val texte = listOfNotNull(
                if (a.tel.isNotBlank()) "a laissé son numéro" else null,
                if (a.langue.isNotBlank() && a.langue != "fr") "parle ${a.langue}" else null,
            ).joinToString(" · ").ifBlank { "Touche pour voir qui c'est" }
            return ContenuNotif(
                alerteId = a.id,
                numero = a.notif,
                titre = (if (a.essai) "ESSAI · " else "") + (if (rappel) "Toujours là · " else "") + (retard ?: a.texteAnonyme),
                texte = texte,
                titrePublic = retard ?: a.texteAnonyme,
                textePublic = "Déverrouille pour voir qui c'est",
                heure = a.heure,
                pleinEcran = pleinEcranPermis && !sansSon,
                sansSon = sansSon,
                deverrouillageExige = exigerDeverrouillage,
                appel = a.motif == "sonnette",
            )
        }
    }
}
