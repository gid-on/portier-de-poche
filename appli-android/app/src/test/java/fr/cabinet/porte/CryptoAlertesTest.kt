package fr.cabinet.porte

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class CryptoAlertesTest {

    @Test fun hkdfVecteurOfficielRfc5869() {
        // RFC 5869, cas de test 1
        val ikm = ByteArray(22) { 0x0b }
        val sel = (0x00..0x0c).map { it.toByte() }.toByteArray()
        val info = (0xf0..0xf9).map { it.toByte() }.toByteArray()
        val okm = CryptoAlertes.hkdf(ikm, sel, info, 42)
        assertEquals("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865",
            okm.joinToString("") { "%02x".format(it) })
    }

    @Test fun allerRetour() {
        val tel = CryptoAlertes.genererPaire()
        val (e, n, c) = CryptoAlertes.chiffrer(tel.publique, "bonjour".toByteArray(), "v1|alerte")
        assertArrayEquals("bonjour".toByteArray(), CryptoAlertes.dechiffrer(tel.privee, tel.publique, e, n, c, "v1|alerte"))
    }

    @Test fun messageAltereOuDetourneRefuse() {
        val tel = CryptoAlertes.genererPaire()
        val autre = CryptoAlertes.genererPaire()
        val (e, n, c) = CryptoAlertes.chiffrer(tel.publique, "secret".toByteArray(), "v1|alerte")
        fun echoue(f: () -> Unit) { try { f(); fail("aurait dû échouer") } catch (_: Exception) {} }
        echoue { CryptoAlertes.dechiffrer(autre.privee, autre.publique, e, n, c, "v1|alerte") }          // autre téléphone
        echoue { CryptoAlertes.dechiffrer(tel.privee, tel.publique, e, n, c.copyOf().also { it[0] = (it[0] + 1).toByte() }, "v1|alerte") }
        echoue { CryptoAlertes.dechiffrer(tel.privee, tel.publique, e, n, c, "v1|rappel") }              // type changé
    }
    // Messages du serveur (règles et vecteur chiffré) : voir ContratMessagesTest et serveur/messages.json.
}
