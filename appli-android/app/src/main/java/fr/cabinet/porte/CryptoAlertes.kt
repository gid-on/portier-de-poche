package fr.cabinet.porte

import fr.cabinet.porte.nuki.NaCl
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Chiffrement de bout en bout des alertes (voir docs/DONNEES-PERSONNELLES.md).
 *
 *  - Le téléphone a une paire de clés X25519 ; la clé privée ne le quitte jamais.
 *  - Le serveur chiffre chaque alerte pour cette clé publique, avec une clé éphémère :
 *      secret = X25519(éphémère, téléphone)
 *      clé    = HKDF-SHA256(secret, sel = éph_pub ‖ tel_pub, info = "porte-cabinet/alerte/v1"), 32 octets
 *      texte  = AES-256-GCM(clé, nonce 12 octets, données associées = « v1|type »)
 *  - Firebase (Google) ne transporte qu'un bloc illisible.
 *
 * Fonctions pures (sans Android) : testées sur l'ordinateur, y compris contre des messages
 * fabriqués par le code du serveur (test d'interopérabilité).
 */
object CryptoAlertes {

    const val INFO = "porte-cabinet/alerte/v1"
    private val hasard = SecureRandom()

    class Paire(val privee: ByteArray, val publique: ByteArray)

    fun genererPaire(): Paire {
        val sk = ByteArray(32).also { hasard.nextBytes(it) }
        return Paire(sk, NaCl.scalarmultBase(sk))
    }

    /** HKDF-SHA256 (RFC 5869), une seule étape suffit pour 32 octets. */
    fun hkdf(secret: ByteArray, sel: ByteArray, info: ByteArray, longueur: Int = 32): ByteArray {
        val extrait = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(sel, "HmacSHA256")); doFinal(secret) }
        val sortie = ByteArray(longueur)
        var precedent = ByteArray(0)
        var fait = 0
        var compteur = 1
        while (fait < longueur) {
            val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(extrait, "HmacSHA256")) }
            mac.update(precedent); mac.update(info); mac.update(compteur.toByte())
            precedent = mac.doFinal()
            val n = minOf(precedent.size, longueur - fait)
            System.arraycopy(precedent, 0, sortie, fait, n)
            fait += n; compteur++
        }
        extrait.fill(0)
        return sortie
    }

    private fun cle(secret: ByteArray, ephPub: ByteArray, telPub: ByteArray): ByteArray =
        hkdf(secret, ephPub + telPub, INFO.toByteArray(Charsets.UTF_8))

    /** Déchiffre un message reçu. Lève une exception si le message a été altéré ou ne nous est pas destiné. */
    fun dechiffrer(telPrivee: ByteArray, telPub: ByteArray, ephPub: ByteArray, nonce: ByteArray,
                   chiffre: ByteArray, donneesAssociees: String): ByteArray {
        require(ephPub.size == 32 && nonce.size == 12 && chiffre.size >= 16) { "message mal formé" }
        val secret = NaCl.scalarmult(telPrivee, ephPub)
        require(!secret.all { it == 0.toByte() }) { "clé éphémère invalide" }
        val k = cle(secret, ephPub, telPub)
        try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, nonce))
            c.updateAAD(donneesAssociees.toByteArray(Charsets.UTF_8))
            return c.doFinal(chiffre)
        } finally { secret.fill(0); k.fill(0) }
    }

    /** Chiffrement (même algorithme que le serveur) : sert aux tests. */
    fun chiffrer(telPub: ByteArray, clair: ByteArray, donneesAssociees: String,
                 eph: Paire = genererPaire(), nonce: ByteArray = ByteArray(12).also { hasard.nextBytes(it) }): Triple<ByteArray, ByteArray, ByteArray> {
        val secret = NaCl.scalarmult(eph.privee, telPub)
        val k = cle(secret, eph.publique, telPub)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, nonce))
        c.updateAAD(donneesAssociees.toByteArray(Charsets.UTF_8))
        return Triple(eph.publique, nonce, c.doFinal(clair))
    }
}
