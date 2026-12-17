package fr.cabinet.porte

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Les erreurs réseau d'Android (en anglais) sont montrées en français au praticien. */
class MessageErreurTest {
    @Test fun adresseIntrouvableEnFrancais() {
        val m = messageErreurReseau(java.net.UnknownHostException("Unable to resolve host \"fcxbna\": No address associated with hostname"))
        assertTrue(m.startsWith("adresse du serveur introuvable"))
    }
    @Test fun delaiDepasseEnFrancais() {
        assertTrue(messageErreurReseau(java.net.SocketTimeoutException("timeout")).startsWith("le serveur ne répond pas"))
    }
    @Test fun nosMessagesGardes() {
        assertEquals("adresse du serveur non sécurisée", messageErreurReseau(IllegalArgumentException("adresse du serveur non sécurisée")))
    }
}
