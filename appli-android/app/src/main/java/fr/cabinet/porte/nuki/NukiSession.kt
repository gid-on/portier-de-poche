package fr.cabinet.porte.nuki

import fr.cabinet.porte.nuki.NukiProtocole as P

/** Ce que le téléphone garde après le couplage (la clé est protégée par le coffre Android). */
class Couplage(val adresse: String, val authId: Int, val appId: Int, val cle: ByteArray)

/**
 * Erreur de dialogue avec la serrure.
 * [type] dit de quelle sorte d'erreur il s'agit (les règles ne dépendent jamais du texte du message).
 * [apresEnvoi] = la commande d'ouverture était peut-être déjà partie : on ne la renvoie jamais
 * automatiquement.
 */
class NukiErreur(
    message: String,
    val type: Type = Type.CONNEXION,
    val apresEnvoi: Boolean = false,
    /** Code d'erreur renvoyé par la serrure (doc §6), s'il y en a un. */
    val code: Int? = null,
) : Exception(message) {
    enum class Type {
        /** Bluetooth raté (connexion, délai) : un nouvel essai a du sens. */
        CONNEXION,
        /** La serrure a répondu « non » (PIN, pas en couplage, moteur…). */
        REFUS,
        /** Clé ou autorisation qui ne correspond plus : couplage à refaire. */
        AUTORISATION,
        /** Annulé par l'utilisateur. */
        ANNULE,
    }

    companion object {
        /** Règle des nouveaux essais (testée) : seulement une panne Bluetooth AVANT l'envoi de la commande. */
        fun peutReessayer(e: NukiErreur) = e.type == Type.CONNEXION && !e.apresEnvoi
    }
}

/**
 * La CONVERSATION avec la serrure (doc Nuki BLE API v2.3.1) : couplage et ouverture.
 * Elle ne connaît que [Liaison] : en vrai c'est le Bluetooth, dans les tests une serrure simulée.
 * Fonctions BLOQUANTES : à appeler hors de l'écran.
 */
class NukiSession(private val liaison: Liaison, private val journal: (String) -> Unit) {

    /** Horloge qui ne recule jamais (insensible aux changements d'heure du téléphone), en ms. */
    private fun maintenant() = System.nanoTime() / 1_000_000

    /** Octets reçus mais pas encore utilisés (début du message suivant). */
    private var tampon = ByteArray(0)

    @Volatile private var annule = false

    /** Annule l'opération en cours (bouton « Annuler ») : la connexion est fermée tout de suite. */
    fun annuler() {
        annule = true
        try { liaison.fermer() } catch (_: Exception) { }
    }

    private fun verifierAnnulation() { if (annule) throw NukiErreur("annulé", NukiErreur.Type.ANNULE) }

    /** Résultat d'une lecture : message clair ou message chiffré déchiffré. */
    private class Reponse(val commande: Int, val donnees: ByteArray)

    /**
     * Rassemble les morceaux reçus (indications Bluetooth de 20 octets) jusqu'à un message complet.
     * Accepte un message clair (CRC valide) ou chiffré (avec [cle]). Ce qui dépasse est gardé
     * pour la lecture suivante.
     */
    private fun lire(cle: ByteArray?, ms: Long, clairPossible: Boolean = true): Reponse {
        val fin = maintenant() + ms
        while (true) {
            verifierAnnulation()
            extraire(cle, clairPossible)?.let { return it }
            if (tampon.size > 512) throw NukiErreur("réponse trop longue")
            val reste = fin - maintenant()
            if (reste <= 0) throw NukiErreur("pas de réponse de la serrure")
            val morceau = liaison.recevoir(minOf(reste, 250)) ?: continue
            tampon += morceau
        }
    }

    /** Sort un message complet du tampon s'il y en a un. */
    private fun extraire(cle: ByteArray?, clairPossible: Boolean): Reponse? {
        // 0) Rapport d'erreur en clair : la serrure répond ainsi quand elle ne peut pas déchiffrer
        //    (autorisation supprimée, mauvaise clé). Accepté partout, mais seulement pour SIGNALER
        //    l'erreur : un message clair ne peut jamais valoir succès sur le canal chiffré.
        if (tampon.size >= 7 && P.litU16(tampon, 0) == P.CMD_ERROR_REPORT) {
            val m = P.lireClair(tampon.copyOf(7))
            if (m != null) { consommer(7); return Reponse(m.commande, m.donnees) }
        }
        // 1) message clair ?
        if (clairPossible && tampon.size >= 4) {
            val cmd = P.litU16(tampon, 0)
            val taille = P.tailleClair(cmd) ?: if (cmd == P.CMD_AUTH_ID) 24 else null
            if (taille != null && tampon.size >= taille) {
                val m = P.lireClair(tampon.copyOf(taille))
                if (m != null) { consommer(taille); return Reponse(m.commande, m.donnees) }
            }
        }
        // 2) message chiffré ?
        if (cle != null) {
            val taille = P.tailleChiffre(tampon)
            if (taille != null && tampon.size >= taille) {
                val m = P.lireChiffre(cle, tampon.copyOf(taille))
                    ?: throw NukiErreur("réponse illisible : la clé ne correspond plus, refaire le couplage", NukiErreur.Type.AUTORISATION)
                consommer(taille)
                authIdAttendu?.let { if (m.authId != it) throw NukiErreur("réponse destinée à une autre autorisation", NukiErreur.Type.AUTORISATION) }
                return Reponse(m.commande, m.donnees)
            }
        }
        return null
    }

    private fun consommer(n: Int) { tampon = tampon.copyOfRange(n, tampon.size) }

    /** Identifiant d'autorisation attendu dans les réponses chiffrées (null pendant le couplage). */
    private var authIdAttendu: Int? = null

    /** Lit une réponse et transforme un rapport d'erreur de la serrure en exception claire. */
    private fun lireAttendu(cle: ByteArray?, ms: Long, vararg attendues: Int, clairPossible: Boolean = true): Reponse {
        val r = lire(cle, ms, clairPossible)
        if (r.commande == P.CMD_ERROR_REPORT && r.donnees.isNotEmpty()) {
            val code = r.donnees[0].toInt() and 0xff
            val type = if (code == 0x20 || code == 0x24 || code == 0x25) NukiErreur.Type.AUTORISATION else NukiErreur.Type.REFUS
            throw NukiErreur("la serrure refuse : " + P.nomErreur(code), type, code = code)
        }
        if (r.commande !in attendues) throw NukiErreur("réponse inattendue 0x%04X".format(r.commande), NukiErreur.Type.REFUS)
        return r
    }

    // ---------------------------------------------------------------- couplage

    /**
     * Couple le téléphone avec la serrure (le bouton de la serrure doit avoir été appuyé 5 s).
     * Le code PIN (6 chiffres) est celui de la serrure : il n'est ni enregistré ni transmis ailleurs.
     */
    fun coupler(adresse: String, pin: Int, nom: String): Couplage {
        try {
            val service = liaison.ouvrir(adresse, listOf(
                P.SERVICE_COUPLAGE_GEN5 to P.GDIO_COUPLAGE_GEN5,
                P.SERVICE_COUPLAGE_ANCIEN to P.GDIO_COUPLAGE_ANCIEN,
            ))
            if (service != P.SERVICE_COUPLAGE_GEN5) throw NukiErreur("serrure d'ancienne génération : non prise en charge par cette appli", NukiErreur.Type.REFUS)

            journal("Demande de la clé publique de la serrure…")
            liaison.ecrire(P.messageClair(P.CMD_REQUEST_DATA, P.u16(P.CMD_PUBLIC_KEY)))
            val pkSerrure = lireAttendu(null, 10_000, P.CMD_PUBLIC_KEY).donnees

            val sk = P.aleatoire(32)
            val pk = NaCl.scalarmultBase(sk)
            liaison.ecrire(P.messageClair(P.CMD_PUBLIC_KEY, pk))
            val cle = P.clePartagee(sk, pkSerrure)
            sk.fill(0)

            val defi = lireAttendu(null, 10_000, P.CMD_CHALLENGE).donnees
            journal("Échange de clés fait, envoi de la preuve…")
            liaison.ecrire(P.messageClair(P.CMD_AUTH_AUTHENTICATOR, P.authentificateur(cle, pk, pkSerrure, defi)))
            val info = lireAttendu(null, 10_000, P.CMD_AUTH_INFO)
            journal("Serrure : code PIN ${if (info.donnees.firstOrNull()?.toInt() == 1) "défini" else "non indiqué"}")

            val appId = (P.aleatoire(4).let { P.litU32(it, 0) } and 0x7FFFFFFF).coerceAtLeast(1)
            liaison.ecrire(P.messageChiffre(cle, P.AUTH_ID_COUPLAGE, P.CMD_AUTH_DATA, P.donneesAutorisationGen5(appId, nom, pin)))
            // La doc 5e génération décrit cette réponse chiffrée ; son exemple n'est pas clair sur ce
            // point, on accepte donc aussi la forme claire (elle n'apporte qu'un numéro, vérifié ensuite).
            val rep = lireAttendu(cle, 15_000, P.CMD_AUTH_ID)
            if (rep.donnees.size < 4) throw NukiErreur("identifiant reçu incomplet", NukiErreur.Type.REFUS)
            val authId = P.litU32(rep.donnees, 0)
            journal("✅ Couplage accepté (identifiant $authId)")
            // La serrure peut encore envoyer un statut « terminé » : on le lit s'il arrive, sans l'exiger.
            try { lire(cle, 1_500) } catch (_: NukiErreur) { }
            return Couplage(adresse, authId, appId, cle)
        } finally {
            liaison.fermer()
        }
    }

    // ---------------------------------------------------------------- suppression de l'autorisation

    /**
     * Supprime une autorisation enregistrée dans la serrure (par défaut celle de ce téléphone),
     * pour qu'aucune clé abandonnée ne reste valable. Exige le code PIN de la serrure.
     */
    fun supprimerAutorisation(c: Couplage, pin: Int, authIdASupprimer: Int = c.authId) {
        try {
            liaison.ouvrir(c.adresse, listOf(P.SERVICE_COMMANDE to P.USDIO))
            verifierAnnulation()
            authIdAttendu = c.authId
            liaison.ecrire(P.messageChiffre(c.cle, c.authId, P.CMD_REQUEST_DATA, P.u16(P.CMD_CHALLENGE)))
            val defi = lireAttendu(c.cle, 5_000, P.CMD_CHALLENGE, clairPossible = false).donnees
            liaison.ecrire(P.messageChiffre(c.cle, c.authId, P.CMD_REMOVE_AUTH, P.donneesSuppression(authIdASupprimer, defi, pin)))
            val fin = maintenant() + 8_000
            while (true) {
                val r = lireAttendu(c.cle, maxOf(1, fin - maintenant()), P.CMD_STATUS, clairPossible = false)
                if (r.donnees.firstOrNull()?.toInt() == P.STATUT_COMPLETE) {
                    journal("Autorisation $authIdASupprimer supprimée de la serrure")
                    return
                }
            }
        } finally {
            liaison.fermer()
        }
    }

    // ---------------------------------------------------------------- ouverture

    /** Demande l'état de la serrure après l'action. Un échec ici n'annule pas l'action. */
    private fun lireEtatFinal(c: Couplage): P.EtatSerrure? = try {
        liaison.ecrire(P.messageChiffre(c.cle, c.authId, P.CMD_REQUEST_DATA, P.u16(P.CMD_KEYTURNER_STATES)))
        val r = lireAttendu(c.cle, 3_000, P.CMD_KEYTURNER_STATES, clairPossible = false)
        P.lireEtat(r.donnees)?.also { e ->
            journal("État : ${e.texteVerrou}, piles ${e.pilesPourcent?.let { "$it %" } ?: "?"}" +
                (if (e.pilesCritiques) " (CRITIQUES)" else "") +
                (e.resultatDerniereAction?.let { ", dernière action ${P.nomResultatAction(it)}" } ?: ""))
        }
    } catch (e: NukiErreur) {
        journal("État final non lu (${e.message})")
        null
    }

    // ---------------------------------------------------------------- ouverture en deux temps (rapide)

    /** Défi (nonce) de la serrure obtenu par [preparer], à utiliser pour la commande. */
    @Volatile private var defiPrepare: ByteArray? = null
    @Volatile private var t0 = 0L

    /**
     * 1er temps, lancé dès que le doigt touche le bouton : connexion, abonnement et demande du
     * défi de la serrure. Rien n'est commandé. Pendant que l'utilisateur maintient le bouton,
     * la connexion se fait : à la fin du maintien, il ne reste qu'à envoyer l'ordre.
     */
    fun preparer(c: Couplage) {
        t0 = maintenant()
        try {
            liaison.ouvrir(c.adresse, listOf(P.SERVICE_COMMANDE to P.USDIO))
            verifierAnnulation()
            authIdAttendu = c.authId
            defiPrepare = demanderDefi(c)
        } catch (e: Exception) {
            // Préparation ratée ou abandonnée : on libère tout de suite le Bluetooth (sinon la
            // serrure resterait occupée et la vraie ouverture échouerait).
            defiPrepare = null
            try { liaison.fermer() } catch (_: Exception) { }
            throw e
        }
        journal("Serrure prête en ${maintenant() - t0} ms")
    }

    private fun demanderDefi(c: Couplage): ByteArray {
        liaison.ecrire(P.messageChiffre(c.cle, c.authId, P.CMD_REQUEST_DATA, P.u16(P.CMD_CHALLENGE)))
        return lireAttendu(c.cle, 5_000, P.CMD_CHALLENGE, clairPossible = false).donnees
    }

    /**
     * 2e temps : envoie l'ordre, attend la confirmation, lit l'état réel (verrou, piles).
     * [avantEnvoi] est appelé juste avant d'envoyer (dernière chance d'annuler : il peut lever une
     * erreur) ; [commandeEnvoyee] juste après (à partir de là, plus d'annulation possible).
     * Si [preparer] n'a pas été appelé, la connexion se fait maintenant.
     */
    /**
     * Envoie l'ordre et attend la fin de l'action. [acceptee] est appelé (une fois) dès que la serrure
     * annonce « commande acceptée » : elle a reconnu le téléphone et lance son moteur.
     */
    fun envoyer(c: Couplage, action: Int, avantEnvoi: () -> Unit = {}, commandeEnvoyee: () -> Unit = {},
                acceptee: () -> Unit = {}): P.EtatSerrure? {
        try {
            if (defiPrepare == null) preparer(c)
            var defi = defiPrepare!!
            defiPrepare = null
            var nouvelEssaiDefi = true
            while (true) {
                verifierAnnulation()
                avantEnvoi()
                // À partir d'ici, la commande peut être partie : toute erreur est marquée « après envoi »
                // (jamais de nouvel essai automatique, pour ne pas actionner la porte deux fois).
                try {
                    liaison.ecrire(P.messageChiffre(c.cle, c.authId, P.CMD_LOCK_ACTION, P.donneesAction(action, c.appId, defi)))
                    commandeEnvoyee()
                    journal("Commande envoyée (${maintenant() - t0} ms après le début)")
                    return attendreFin(c, acceptee)
                } catch (e: NukiErreur) {
                    // Défi refusé (trop ancien : bouton maintenu longtemps) : la serrure n'a RIEN fait,
                    // on peut redemander un défi et renvoyer une fois sans risque.
                    if (e.code == 0x22 && nouvelEssaiDefi) {
                        nouvelEssaiDefi = false
                        journal("Défi refusé par la serrure (trop ancien) : nouveau défi")
                        defi = demanderDefi(c)
                        continue
                    }
                    if (e.type == NukiErreur.Type.CONNEXION || e.type == NukiErreur.Type.ANNULE)
                        throw NukiErreur("commande envoyée mais pas de confirmation : vérifie la porte", e.type, apresEnvoi = true)
                    throw NukiErreur(e.message ?: "erreur", e.type, apresEnvoi = true, code = e.code)
                }
            }
        } finally {
            liaison.fermer()
        }
    }

    private fun attendreFin(c: Couplage, acceptee: () -> Unit): P.EtatSerrure? {
        val fin = maintenant() + 20_000
        var dejaAcceptee = false
        while (true) {
            val r = lireAttendu(c.cle, maxOf(1, fin - maintenant()), P.CMD_STATUS, P.CMD_KEYTURNER_STATES, clairPossible = false)
            if (r.commande == P.CMD_STATUS) {
                val s = r.donnees.firstOrNull()?.toInt() ?: -1
                if (s == P.STATUT_ACCEPTED && !dejaAcceptee) {
                    dejaAcceptee = true
                    journal("Serrure : commande acceptée (${maintenant() - t0} ms après le début)")
                    acceptee()
                }
                if (s == P.STATUT_COMPLETE) {
                    journal("Serrure : terminé en ${maintenant() - t0} ms")
                    return lireEtatFinal(c)
                }
            }
        }
    }

    /** Ouverture en un seul temps (connexion puis ordre). */
    fun action(c: Couplage, action: Int): P.EtatSerrure? = envoyer(c, action)
}
