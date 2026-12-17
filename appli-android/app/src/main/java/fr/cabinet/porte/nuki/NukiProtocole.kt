package fr.cabinet.porte.nuki

import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Format des messages de la serrure Nuki (doc Nuki BLE API v2.3.1, §3 et §5).
 * Tout est en petit-boutiste (octet de poids faible en premier).
 */
object NukiProtocole {

    // ---------------------------------------------------------------- Bluetooth

    private fun uuid(court: String) = UUID.fromString("$court-5501-11e4-916c-0800200c9a66")

    val SERVICE_COUPLAGE_GEN5: UUID = uuid("a92ee300")
    val GDIO_COUPLAGE_GEN5: UUID = uuid("a92ee301")
    val SERVICE_COUPLAGE_ANCIEN: UUID = uuid("a92ee100")
    val GDIO_COUPLAGE_ANCIEN: UUID = uuid("a92ee101")
    val SERVICE_COMMANDE: UUID = uuid("a92ee200")
    val USDIO: UUID = uuid("a92ee202")
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    // ---------------------------------------------------------------- commandes

    const val CMD_REQUEST_DATA = 0x0001
    const val CMD_PUBLIC_KEY = 0x0003
    const val CMD_CHALLENGE = 0x0004
    const val CMD_AUTH_AUTHENTICATOR = 0x0005
    const val CMD_AUTH_DATA = 0x0006
    const val CMD_AUTH_ID = 0x0007
    const val CMD_REMOVE_AUTH = 0x0008
    const val CMD_KEYTURNER_STATES = 0x000C
    const val CMD_LOCK_ACTION = 0x000D
    const val CMD_STATUS = 0x000E
    const val CMD_ERROR_REPORT = 0x0012
    const val CMD_AUTH_INFO = 0x004C

    const val ACTION_DEVERROUILLER = 0x01
    const val ACTION_OUVRIR = 0x03          // « unlatch » : déverrouille et tire le pêne

    const val STATUT_COMPLETE = 0x00
    const val STATUT_ACCEPTED = 0x01

    /** Authorization-ID provisoire utilisé pendant le couplage (5e génération). */
    const val AUTH_ID_COUPLAGE = 0x7FFFFFFF

    private val hasard = SecureRandom()
    fun aleatoire(n: Int) = ByteArray(n).also { hasard.nextBytes(it) }

    // ---------------------------------------------------------------- outils octets

    fun u16(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte())
    fun u32(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
    fun litU16(b: ByteArray, o: Int) = (b[o].toInt() and 0xff) or ((b[o + 1].toInt() and 0xff) shl 8)
    fun litU32(b: ByteArray, o: Int) = litU16(b, o) or (litU16(b, o + 2) shl 16)

    fun hex(b: ByteArray) = b.joinToString("") { "%02X".format(it) }
    fun deHex(s: String): ByteArray {
        val t = s.filter { !it.isWhitespace() }
        return ByteArray(t.length / 2) { t.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    }

    /** CRC-CCITT, polynôme 0x1021, valeur initiale 0xFFFF. */
    fun crc(data: ByteArray, debut: Int = 0, fin: Int = data.size): Int {
        var c = 0xFFFF
        for (i in debut until fin) {
            c = c xor ((data[i].toInt() and 0xff) shl 8)
            for (k in 0..7) c = if (c and 0x8000 != 0) ((c shl 1) xor 0x1021) and 0xFFFF else (c shl 1) and 0xFFFF
        }
        return c
    }

    // ---------------------------------------------------------------- messages non chiffrés (couplage)

    /** commande (2) + données + CRC (2). */
    fun messageClair(commande: Int, donnees: ByteArray = ByteArray(0)): ByteArray {
        val corps = u16(commande) + donnees
        return corps + u16(crc(corps))
    }

    class Message(val commande: Int, val donnees: ByteArray)

    /** Lit un message non chiffré complet ; null si le CRC est faux. */
    fun lireClair(m: ByteArray): Message? {
        if (m.size < 4) return null
        if (crc(m, 0, m.size - 2) != litU16(m, m.size - 2)) return null
        return Message(litU16(m, 0), m.copyOfRange(2, m.size - 2))
    }

    /** Taille attendue d'un message non chiffré, d'après sa commande (null = inconnue). */
    fun tailleClair(commande: Int): Int? = when (commande) {
        CMD_PUBLIC_KEY, CMD_CHALLENGE -> 2 + 32 + 2
        CMD_STATUS -> 2 + 1 + 2
        CMD_ERROR_REPORT -> 2 + 3 + 2
        CMD_AUTH_INFO -> 2 + 1 + 2
        else -> null
    }

    // ---------------------------------------------------------------- messages chiffrés

    /**
     * Chiffre : nonce (24) + auth-id (4) + longueur (2) + secretbox(auth-id + commande + données + CRC).
     */
    fun messageChiffre(cle: ByteArray, authId: Int, commande: Int, donnees: ByteArray, nonce: ByteArray = aleatoire(24)): ByteArray {
        val clair = u32(authId) + u16(commande) + donnees
        val pdata = clair + u16(crc(clair))
        val boite = NaCl.secretbox(pdata, nonce, cle)
        return nonce + u32(authId) + u16(boite.size) + boite
    }

    /** Taille totale d'un message chiffré dont on a reçu au moins les 30 premiers octets. */
    fun tailleChiffre(debut: ByteArray): Int? = if (debut.size < 30) null else 30 + litU16(debut, 28)

    class MessageDechiffre(val authId: Int, val commande: Int, val donnees: ByteArray)

    /** Déchiffre un message complet ; null si la clé est fausse, le message altéré ou le CRC faux. */
    fun lireChiffre(cle: ByteArray, m: ByteArray): MessageDechiffre? {
        if (m.size < 30 + 16 + 8) return null
        val nonce = m.copyOfRange(0, 24)
        val longueur = litU16(m, 28)
        if (m.size != 30 + longueur) return null
        val p = NaCl.secretboxOpen(m.copyOfRange(30, m.size), nonce, cle) ?: return null
        if (p.size < 8 || crc(p, 0, p.size - 2) != litU16(p, p.size - 2)) return null
        return MessageDechiffre(litU32(p, 0), litU16(p, 4), p.copyOfRange(6, p.size - 2))
    }

    // ---------------------------------------------------------------- couplage

    /** kdf1(dh1(clé privée, clé publique de la serrure)) = clé secrète partagée à long terme. */
    fun clePartagee(clePrivee: ByteArray, clePubliqueSerrure: ByteArray): ByteArray {
        val dh = NaCl.scalarmult(clePrivee, clePubliqueSerrure)
        try { return NaCl.hsalsa20(ByteArray(16), dh) } finally { dh.fill(0) }   // secret intermédiaire effacé
    }

    /** h1 : HMAC-SHA256 avec la clé partagée. */
    fun authentificateur(cle: ByteArray, vararg morceaux: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(cle, "HmacSHA256"))
        morceaux.forEach { mac.update(it) }
        return mac.doFinal()
    }

    /** Nom affiché dans l'appli Nuki, sur 32 octets complétés par des zéros. */
    fun nom32(nom: String): ByteArray {
        var t = nom
        while (t.toByteArray(Charsets.UTF_8).size > 32) t = t.dropLast(1)
        return t.toByteArray(Charsets.UTF_8).copyOf(32)
    }

    /** Authorization Data (0x0006), 5e génération : App-ID + nom + code PIN (6 chiffres). */
    fun donneesAutorisationGen5(appId: Int, nom: String, pin: Int): ByteArray = u32(appId) + nom32(nom) + u32(pin)

    // ---------------------------------------------------------------- suppression d'une autorisation

    /** Remove Authorization Entry (0x0008), 5e génération : identifiant + nonce de la serrure + PIN (uint32). */
    fun donneesSuppression(authId: Int, nonceSerrure: ByteArray, pin: Int): ByteArray = u32(authId) + nonceSerrure + u32(pin)

    // ---------------------------------------------------------------- ouverture

    /** Lock Action (0x000D) : action + App-ID + drapeaux + nonce de la serrure. */
    fun donneesAction(action: Int, appId: Int, nonceSerrure: ByteArray): ByteArray =
        byteArrayOf(action.toByte()) + u32(appId) + byteArrayOf(0) + nonceSerrure

    // ---------------------------------------------------------------- état de la serrure (0x000C)

    /**
     * État envoyé par la serrure (Keyturner States). Octets utilisés :
     * 0 état Nuki · 1 position du verrou · 12 piles · 17 résultat de la dernière action.
     */
    class EtatSerrure(val verrou: Int, private val octetPiles: Int, val resultatDerniereAction: Int?) {
        /** Bit 0 : piles critiques. */
        val pilesCritiques: Boolean get() = octetPiles and 0x01 != 0
        /** Bits 2 à 7 : niveau en pas de 2 %. null si la serrure ne l'indique pas. */
        val pilesPourcent: Int? get() = (((octetPiles ushr 2) and 0x3F) * 2).let { p ->
            when { p in 1..100 -> p; p == 0 && pilesCritiques -> 0; else -> null }
        }
        val pilesFaibles: Boolean get() = pilesFaibles(pilesPourcent, pilesCritiques)

        val estOuverte: Boolean get() = verrou == VERROU_DEVERROUILLE || verrou == VERROU_PENE_TIRE ||
            verrou == VERROU_DEVERROUILLE_LNG
        val texteVerrou: String get() = nomVerrou(verrou)
    }

    /** Règle unique « piles faibles » : critiques, ou 20 % et moins. */
    fun pilesFaibles(pourcent: Int?, critiques: Boolean) = critiques || (pourcent ?: 100) <= 20

    const val VERROU_VERROUILLE = 0x01
    const val VERROU_DEVERROUILLE = 0x03
    const val VERROU_PENE_TIRE = 0x05
    const val VERROU_DEVERROUILLE_LNG = 0x06

    fun lireEtat(d: ByteArray): EtatSerrure? {
        if (d.size < 13) return null
        return EtatSerrure(
            verrou = d[1].toInt() and 0xff,
            octetPiles = d[12].toInt() and 0xff,
            resultatDerniereAction = if (d.size > 17) d[17].toInt() and 0xff else null,
        )
    }

    fun nomVerrou(v: Int): String = when (v) {
        0x00 -> "non calibrée"
        0x01 -> "verrouillée"
        0x02 -> "en cours de déverrouillage"
        0x03 -> "déverrouillée"
        0x04 -> "en cours de verrouillage"
        0x05 -> "ouverte (pêne tiré)"
        0x06 -> "déverrouillée (lock'n'go)"
        0x07 -> "en cours d'ouverture"
        0xFC -> "en calibration"
        0xFD -> "en démarrage"
        0xFE -> "moteur bloqué"
        else -> "état inconnu"
    }

    /** Résultat de la dernière action, tel que noté par la serrure. */
    fun nomResultatAction(r: Int): String = when (r) {
        0x00 -> "réussie"
        0x01 -> "moteur bloqué"
        0x02 -> "annulée"
        0x03 -> "trop rapprochée de la précédente"
        0x04 -> "serrure occupée"
        0x05 -> "tension du moteur trop faible (piles)"
        0x06 -> "problème d'embrayage"
        0x07 -> "panne d'alimentation du moteur"
        0x08 -> "incomplète"
        0x09 -> "refusée"
        0x0A -> "refusée (mode nuit)"
        else -> "code 0x%02X".format(r)
    }

    fun nomErreur(code: Int): String = when (code and 0xff) {
        0xFD -> "message abîmé (CRC)"
        0xFE -> "longueur incorrecte"
        0x10 -> "la serrure n'est pas en mode couplage (appui 5 s sur le bouton)"
        0x11 -> "authentificateur refusé"
        0x12 -> "paramètre refusé (code PIN ?)"
        0x13 -> "trop d'appareils déjà couplés"
        0x20 -> "téléphone non autorisé (couplage à refaire)"
        0x21 -> "code PIN incorrect"
        0x22 -> "nonce refusé"
        0x23 -> "paramètre refusé"
        0x25 -> "autorisation désactivée"
        0x27 -> "accès non autorisé à cette heure"
        0x28 -> "trop d'essais de code PIN"
        0x40 -> "ouverture automatique trop récente"
        0x42 -> "moteur bloqué"
        0x43 -> "problème d'embrayage"
        0x44 -> "le moteur n'a pas atteint sa position"
        0x45 -> "serrure occupée"
        0x46 -> "annulé par le bouton de la serrure"
        0x47 -> "serrure non calibrée"
        0x49 -> "piles trop faibles pour le moteur"
        0x4C -> "piles trop faibles"
        0x4D -> "mise à jour de la serrure obligatoire"
        else -> "erreur 0x%02X".format(code and 0xff)
    }
}
