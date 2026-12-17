package fr.cabinet.porte.nuki

import fr.cabinet.porte.nuki.NukiProtocole as P
import java.util.UUID

/**
 * Fausse serrure Nuki de 5e génération, pour les tests automatiques.
 * Elle joue le rôle de la serrure selon la doc Nuki BLE API v2.3.1 (§5 et §9) :
 * couplage (clés, défi, authentificateur, code PIN), puis ouverture chiffrée.
 * Les options permettent de simuler les pannes et les refus.
 */
class SerrureSimulee(
    private val pin: Int = 123456,
    var modeCouplage: Boolean = true,
    /** Résultat de l'action noté par la serrure : 0 réussie, 1 moteur bloqué… */
    var resultatAction: Int = 0,
    /** La connexion est coupée juste après la réception de la commande. */
    var coupureApresCommande: Boolean = false,
    /** Toutes les réponses arrivent collées dans les mêmes morceaux de 20 octets. */
    var reponsesCollees: Boolean = false,
    /** Octet « piles » : 0x64 = 50 %. */
    var octetPiles: Int = 0x64,
    /** L'envoi de la commande d'ouverture échoue côté téléphone (elle est peut-être partie quand même). */
    var echecEnvoiCommande: Boolean = false,
    /** La serrure répond avec un autre identifiant d'autorisation que celui de la demande. */
    var mauvaisIdentifiant: Boolean = false,
    /** Nombre de défis refusés comme « trop anciens » (0x22) avant d'accepter. */
    var defisRefuses: Int = 0,
    /** L'action se termine « réussie » mais le pêne n'a pas bougé (porte retenue, mal fermée…). */
    var porteRetenue: Boolean = false,
    /** Après une action, la connexion coupe quand le téléphone demande la position finale. */
    var coupureAvantEtatFinal: Boolean = false,
    /** Nombre de connexions qui échouent (Bluetooth capricieux) avant de réussir. */
    var echecsConnexion: Int = 0,
    /** La connexion coupe juste APRÈS « commande acceptée » (avant la fin de l'action). */
    var coupureApresAcceptation: Boolean = false,
    /** La serrure n'annonce jamais « commande acceptée » (seulement « terminé »). */
    var sansAcceptation: Boolean = false,
) : Liaison {

    private val skSerrure = P.aleatoire(32)
    private val pkSerrure = NaCl.scalarmultBase(skSerrure)
    private var service: UUID? = null
    private val sortie = ArrayDeque<ByteArray>()
    private var coupee = false

    // couplage en cours
    private var pkApp: ByteArray? = null
    private var cleCouplage: ByteArray? = null
    private var defiCouplage: ByteArray? = null

    /** Autorisations enregistrées : identifiant → (clé, App-ID). */
    val autorisations = mutableMapOf<Int, Pair<ByteArray, Int>>()
    private var prochainId = 34808
    private var defiAction: ByteArray? = null
    private var verrou = P.VERROU_VERROUILLE
    private var derniereAction = 0
    val actionsRecues = mutableListOf<Int>()

    // ---------------------------------------------------------------- Liaison

    override fun ouvrir(adresse: String, canaux: List<Pair<UUID, UUID>>): UUID {
        if (echecsConnexion > 0) { echecsConnexion--; throw NukiErreur("connexion impossible (simulée)") }
        coupee = false; sortie.clear()
        val dispo = listOf(P.SERVICE_COUPLAGE_GEN5, P.SERVICE_COMMANDE)
        return (canaux.firstOrNull { it.first in dispo } ?: throw NukiErreur("service absent")).first.also { service = it }
    }

    override fun ecrire(donnees: ByteArray) {
        if (coupee) throw NukiErreur("connexion perdue (simulée)")
        if (echecEnvoiCommande && service == P.SERVICE_COMMANDE && commandeDe(donnees) == P.CMD_LOCK_ACTION) {
            actionsRecues += -1        // la serrure l'a peut-être reçue…
            throw NukiErreur("envoi refusé (simulé)")
        }
        val reponses = ArrayList<ByteArray>()
        if (service == P.SERVICE_COMMANDE) commande(donnees, reponses) else couplage(donnees, reponses)
        // Découpage en indications Bluetooth de 20 octets
        if (reponsesCollees) reponses.fold(ByteArray(0)) { a, b -> a + b }.morceaux().forEach { sortie.addLast(it) }
        else reponses.forEach { r -> r.morceaux().forEach { sortie.addLast(it) } }
    }

    override fun recevoir(ms: Long): ByteArray? {
        if (sortie.isEmpty()) {
            if (coupee) throw NukiErreur("connexion perdue (simulée)")
            Thread.sleep(minOf(ms, 5))
            return null
        }
        return sortie.removeFirst()
    }

    override fun fermer() {}

    /** Commande contenue dans un message chiffré (lue avec la clé de l'autorisation, pour les tests). */
    private fun commandeDe(d: ByteArray): Int? {
        val (cle, _) = autorisations[P.litU32(d, 24)] ?: return null
        return P.lireChiffre(cle, d)?.commande
    }

    private fun ByteArray.morceaux() = toList().chunked(20).map { it.toByteArray() }

    private fun erreur(code: Int, cmd: Int) = P.messageClair(P.CMD_ERROR_REPORT, byteArrayOf(code.toByte()) + P.u16(cmd))

    // ---------------------------------------------------------------- couplage (canal GDIO, 5e génération)

    private fun couplage(d: ByteArray, r: MutableList<ByteArray>) {
        val clair = P.lireClair(d)
        if (clair != null) {
            when (clair.commande) {
                P.CMD_REQUEST_DATA -> {
                    if (!modeCouplage) { r += erreur(0x10, P.CMD_REQUEST_DATA); return }
                    if (P.litU16(clair.donnees, 0) == P.CMD_PUBLIC_KEY) r += P.messageClair(P.CMD_PUBLIC_KEY, pkSerrure)
                }
                P.CMD_PUBLIC_KEY -> {
                    pkApp = clair.donnees
                    cleCouplage = P.clePartagee(skSerrure, clair.donnees)
                    defiCouplage = P.aleatoire(32)
                    r += P.messageClair(P.CMD_CHALLENGE, defiCouplage!!)
                }
                P.CMD_AUTH_AUTHENTICATOR -> {
                    val attendu = P.authentificateur(cleCouplage!!, pkApp!!, pkSerrure, defiCouplage!!)
                    if (!attendu.contentEquals(clair.donnees)) { r += erreur(0x11, P.CMD_AUTH_AUTHENTICATOR); return }
                    r += P.messageClair(P.CMD_AUTH_INFO, byteArrayOf(1))
                }
            }
            return
        }
        // Message chiffré : Authorization Data (avec l'identifiant provisoire 0x7FFFFFFF)
        val m = P.lireChiffre(cleCouplage ?: return, d) ?: return
        if (m.authId != P.AUTH_ID_COUPLAGE || m.commande != P.CMD_AUTH_DATA) return
        val appId = P.litU32(m.donnees, 0)
        val pinRecu = P.litU32(m.donnees, 36)
        if (pinRecu != pin) { r += erreur(0x21, P.CMD_AUTH_DATA); return }
        val id = prochainId++
        autorisations[id] = cleCouplage!! to appId
        r += P.messageChiffre(cleCouplage!!, id, P.CMD_AUTH_ID, P.u32(id) + P.aleatoire(16))
        r += P.messageChiffre(cleCouplage!!, id, P.CMD_STATUS, byteArrayOf(P.STATUT_COMPLETE.toByte()))
    }

    // ---------------------------------------------------------------- commandes (canal USDIO, chiffré)

    private fun commande(d: ByteArray, r: MutableList<ByteArray>) {
        val authId = P.litU32(d, 24)
        val (cle, appId) = autorisations[authId] ?: run { r += erreur(0x20, 0); return }
        val m = P.lireChiffre(cle, d)
        if (m == null) {
            // Message illisible : la serrure ne peut pas chiffrer sa réponse, elle répond EN CLAIR
            // « non autorisé » (0x20, « payload could not be decrypted » dans la doc).
            r += erreur(0x20, 0)
            return
        }
        val idReponse = if (mauvaisIdentifiant) authId + 1 else authId
        fun chiffre(cmd: Int, donnees: ByteArray) = P.messageChiffre(cle, idReponse, cmd, donnees)
        when (m.commande) {
            P.CMD_REQUEST_DATA -> when (P.litU16(m.donnees, 0)) {
                P.CMD_CHALLENGE -> { defiAction = P.aleatoire(32); r += chiffre(P.CMD_CHALLENGE, defiAction!!) }
                P.CMD_KEYTURNER_STATES -> {
                    if (coupureAvantEtatFinal && derniereAction != 0) { coupee = true; return }
                    r += chiffre(P.CMD_KEYTURNER_STATES, etat())
                }
            }
            P.CMD_REMOVE_AUTH -> {
                val cible = P.litU32(m.donnees, 0)
                val nonce = m.donnees.copyOfRange(4, 36)
                val pinRecu = P.litU32(m.donnees, 36)
                if (defiAction == null || !nonce.contentEquals(defiAction!!)) { r += chiffre(P.CMD_ERROR_REPORT, byteArrayOf(0x22) + P.u16(P.CMD_REMOVE_AUTH)); return }
                defiAction = null
                if (pinRecu != pin) { r += chiffre(P.CMD_ERROR_REPORT, byteArrayOf(0x21) + P.u16(P.CMD_REMOVE_AUTH)); return }
                if (autorisations.remove(cible) == null) { r += chiffre(P.CMD_ERROR_REPORT, byteArrayOf(0x24) + P.u16(P.CMD_REMOVE_AUTH)); return }
                r += chiffre(P.CMD_STATUS, byteArrayOf(P.STATUT_COMPLETE.toByte()))
            }
            P.CMD_LOCK_ACTION -> {
                val action = m.donnees[0].toInt() and 0xff
                val appIdRecu = P.litU32(m.donnees, 1)
                val nonce = m.donnees.copyOfRange(m.donnees.size - 32, m.donnees.size)
                if (defiAction == null || !nonce.contentEquals(defiAction!!) || defisRefuses > 0) {
                    if (defisRefuses > 0) defisRefuses--
                    defiAction = null
                    r += chiffre(P.CMD_ERROR_REPORT, byteArrayOf(0x22) + P.u16(P.CMD_LOCK_ACTION)); return
                }
                if (appIdRecu != appId) { r += chiffre(P.CMD_ERROR_REPORT, byteArrayOf(0x20) + P.u16(P.CMD_LOCK_ACTION)); return }
                defiAction = null
                actionsRecues += action
                derniereAction = action
                if (coupureApresCommande) { coupee = true; return }
                if (!sansAcceptation) r += chiffre(P.CMD_STATUS, byteArrayOf(P.STATUT_ACCEPTED.toByte()))
                if (coupureApresAcceptation) { coupee = true; return }
                verrou = if (action == P.ACTION_OUVRIR) 0x07 else 0x02          // en cours
                r += chiffre(P.CMD_KEYTURNER_STATES, etat())
                if (resultatAction == 0 && !porteRetenue) verrou = if (action == P.ACTION_OUVRIR) P.VERROU_PENE_TIRE else P.VERROU_DEVERROUILLE
                else verrou = P.VERROU_VERROUILLE
                r += chiffre(P.CMD_STATUS, byteArrayOf(P.STATUT_COMPLETE.toByte()))
            }
        }
    }

    /** État de la serrure (Keyturner States, 0x000C). */
    private fun etat(): ByteArray = byteArrayOf(
        0x02, verrou.toByte(), 0x00,
        0xEA.toByte(), 0x07, 12, 3, 10, 30, 0,      // 2026-12-03 10:30:00
        0x3C, 0x00,                                 // fuseau +60 min
        octetPiles.toByte(), 0x00, 0x00,
        derniereAction.toByte(), 0x00, resultatAction.toByte(),
        0x02, 0x00,
    )
}
