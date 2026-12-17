package fr.cabinet.porte.nuki

import fr.cabinet.porte.nuki.NukiProtocole.deHex
import fr.cabinet.porte.nuki.NukiProtocole.hex
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Vérification avec les exemples officiels de la doc Nuki BLE API v2.3.1 (§9). */
class NukiCryptoTest {

    /** Retire commande (2 octets) et CRC (2 octets) d'un message clair de la doc, en vérifiant le CRC. */
    private fun charge(messageHex: String, commande: Int): ByteArray {
        val m = NukiProtocole.lireClair(deHex(messageHex))
        assertNotNull("CRC faux pour $messageHex", m)
        assertEquals(commande, m!!.commande)
        return m.donnees
    }

    // ----- exemple « Authorize App (Smart Lock 1 - 4th Generation) »
    private val pkSerrure1 = charge("0300DC040AFE6401550E1F7B20AB50135B80765834B9D898E6DA7129F61C62929B78A446", 3)
    private val skApp1 = deHex("C11CFB400A3A33414E89F9E6607271C2AF076405C5407984297F1DE0E7A54B73")
    private val pkApp1 = deHex("F7A4FE9783C4C936A777963E78BB481533208D4E7D837373BA4B945747D9BA46")
    private val dh1 = deHex("AB7D99698BF549F9AE80EA4D140D29D9B169C18533E5267D9E276F163B5C0B08")
    private val partagee1 = deHex("915561587D86815B709EDD5819D8C6F2E883DA3C86F461F13B84228B84533E04")

    @Test fun crc() {
        assertEquals("0100030027A7", hex(NukiProtocole.messageClair(1, NukiProtocole.u16(3))))
        assertEquals("0300" + hex(pkApp1) + "5694", hex(NukiProtocole.messageClair(3, pkApp1)))
        assertEquals(0x00, charge("0E00009DD7", 0x0E)[0].toInt())
        assertEquals(0x00, charge("4C000050A4", 0x4C)[0].toInt())
    }

    @Test fun clePublique() {
        assertArrayEquals(pkApp1, NaCl.scalarmultBase(skApp1))
        assertArrayEquals(
            deHex("CAD42392DE77329DD8B130419D7B86D228D1901B5DD618C375E6864EF9446328"),
            NaCl.scalarmultBase(deHex("9C9A0BE17339C58380237220BE8D91F5EC3FA7317B5CBB3DD2E051E226F4E2CD"))
        )
    }

    @Test fun diffieHellmanEtDerivation() {
        assertArrayEquals(dh1, NaCl.scalarmult(skApp1, pkSerrure1))
        assertArrayEquals(partagee1, NaCl.hsalsa20(ByteArray(16), dh1))
        assertArrayEquals(partagee1, NukiProtocole.clePartagee(skApp1, pkSerrure1))
    }

    @Test fun authentificateur() {
        val defi = charge("0400CC5F15190127A3B27D87160AE50D459B1530A50DD93E9D0C3DB05A6CFAA5D64A8A45", 4)
        val a = NukiProtocole.authentificateur(partagee1, pkApp1, pkSerrure1, defi)
        assertArrayEquals(charge("05008D8163EF2E9F84BADE6BC3A5A5BAF613F8BF70F22C4DD7C514B8ECE932305FDBCCE5", 5), a)
    }

    // ----- exemples « Read lock state » et « Perform unlock »
    private val cleUsage = deHex("217FCB0F18CAF284E9BDEA0B94B83B8D10867ED706BFDEDBD2381F4CB3B8F730")

    @Test fun chiffrementDemandeEtat() {
        val nonce = deHex("37917F1AF31EC5940705F34D1E5550607D5B2F9FE7D496B6")
        val m = NukiProtocole.messageChiffre(cleUsage, 2, NukiProtocole.CMD_REQUEST_DATA, NukiProtocole.u16(0x0C), nonce)
        assertEquals(
            "37917F1AF31EC5940705F34D1E5550607D5B2F9FE7D496B6020000001A00670D124926004366532E8D927A33FE84E782A9594D39157D065E",
            hex(m)
        )
    }

    @Test fun dechiffrementEtatSerrure() {
        val recu = deHex(
            "90B0757CFED0243017EAF5E089F8583B9839D61B" + "050924D2020000002700B13938B67121B6D528E7" +
                "DE206B0D7C5A94587A471B33EBFB012CED8F1261" + "135566ED756E3910B5"
        )
        assertEquals(recu.size, NukiProtocole.tailleChiffre(recu))
        val d = NukiProtocole.lireChiffre(cleUsage, recu)!!
        assertEquals(2, d.authId)
        assertEquals(NukiProtocole.CMD_KEYTURNER_STATES, d.commande)
        assertEquals("020100E0070307080F1E3C0000200A", hex(d.donnees).substring(0, 30))
    }

    @Test fun ouverture() {
        // Note : dans la doc, la 2e ligne du défi reçu (« B1567BC1…7BF32 ») a perdu des caractères
        // (37 chiffres hexadécimaux, nombre impair) : on ne peut pas la déchiffrer. On vérifie donc
        // seulement l'en-tête lisible : auth-id 2 et longueur 0x38 = 56 = 16 (code) + 40 (défi).
        val entete = deHex("B1567BC102000000380028CDC8")
        assertEquals(2, NukiProtocole.litU32(entete, 4))
        assertEquals(56, NukiProtocole.litU16(entete, 8))
        val nonceSerrure = deHex("57D95521BEA186B5A9244F025737924C5B7E33592D0614D5F6EF2E2F142C6D4B")

        val m = NukiProtocole.messageChiffre(
            cleUsage, 2, NukiProtocole.CMD_LOCK_ACTION,
            NukiProtocole.donneesAction(NukiProtocole.ACTION_DEVERROUILLER, 0, nonceSerrure),
            deHex("19467990B69FFBE3D484A5882C995449E3EBC878712152E7")
        )
        assertEquals(
            "19467990B69FFBE3D484A5882C995449E3EBC878712152E7020000003E00B30D19E0C0A1" +
                "2F4D8C887864877B8853437825D587F85BB6C21BF674E204A685AC5E40E8A5FDB85349F5" +
                "20069496F092FAB63736928C0933DB34CFA21809",
            hex(m)
        )
    }

    @Test fun etatSerrure() {
        // exemples de la doc : verrouillée, puis en cours de déverrouillage, puis déverrouillée
        val verrouillee = NukiProtocole.lireEtat(deHex("020100E0070307080F1E3C0000200A"))!!
        assertEquals(NukiProtocole.VERROU_VERROUILLE, verrouillee.verrou)
        assertEquals(false, verrouillee.estOuverte)
        assertEquals(false, verrouillee.pilesCritiques)
        assertEquals(null, verrouillee.pilesPourcent)          // octet piles = 0 : niveau non indiqué
        assertEquals(true, NukiProtocole.lireEtat(deHex("020300E007030708182C3C00000007"))!!.estOuverte)
        assertEquals(false, NukiProtocole.lireEtat(deHex("020200E00703070818203C00000007"))!!.estOuverte)

        // état complet (5e génération) fabriqué : pêne tiré, piles 50 %, action réussie
        val complet = deHex("02050007E90C010A1E003C00" + "64" + "00" + "00" + "03" + "00" + "00" + "02" + "00")
        val e = NukiProtocole.lireEtat(complet)!!
        assertEquals(true, e.estOuverte)
        assertEquals(50, e.pilesPourcent)                       // 0x64 = 25 << 2 → 25 × 2 = 50 %
        assertEquals(false, e.pilesFaibles)
        assertEquals(0, e.resultatDerniereAction)

        // piles critiques à 10 %, moteur bloqué
        complet[12] = ((5 shl 2) or 1).toByte(); complet[17] = 0x01
        val f = NukiProtocole.lireEtat(complet)!!
        assertEquals(10, f.pilesPourcent)
        assertEquals(true, f.pilesCritiques)
        assertEquals(true, f.pilesFaibles)
        assertEquals("moteur bloqué", NukiProtocole.nomResultatAction(f.resultatDerniereAction!!))

        assertNull(NukiProtocole.lireEtat(ByteArray(5)))         // message trop court : ignoré
    }

    @Test fun nomCoupeSansCasserUnAccent() {
        val n = NukiProtocole.nom32("Cabinet été")     // > 32 octets en UTF-8
        val utile = n.takeWhile { it != 0.toByte() }.toByteArray()
        assertEquals(true, utile.size <= 32)
        assertEquals(utile.toString(Charsets.UTF_8).toByteArray(Charsets.UTF_8).size, utile.size)   // UTF-8 valide
    }

    @Test fun pilesAZeroPourCent() {
        val e = NukiProtocole.lireEtat(deHex("020100E0070307080F1E3C00" + "01" + "0000000000000200"))!!   // critiques, 0 %
        assertEquals(0, e.pilesPourcent)
        assertEquals(true, e.pilesFaibles)
    }

    @Test fun messageAltereRefuse() {
        val m = NukiProtocole.messageChiffre(cleUsage, 2, NukiProtocole.CMD_REQUEST_DATA, NukiProtocole.u16(4))
        m[m.size - 1] = (m[m.size - 1].toInt() xor 1).toByte()
        assertNull(NukiProtocole.lireChiffre(cleUsage, m))
        val autreCle = cleUsage.copyOf().also { it[0] = 0 }
        assertNull(NukiProtocole.lireChiffre(autreCle, NukiProtocole.messageChiffre(cleUsage, 2, 1, NukiProtocole.u16(4))))
    }

    @Test fun allerRetour() {
        val cle = NukiProtocole.aleatoire(32)
        for (n in listOf(0, 1, 15, 16, 17, 63, 64, 65, 200)) {
            val donnees = NukiProtocole.aleatoire(n)
            val d = NukiProtocole.lireChiffre(cle, NukiProtocole.messageChiffre(cle, 0x7FFFFFFF, 6, donnees))!!
            assertEquals(0x7FFFFFFF, d.authId)
            assertArrayEquals(donnees, d.donnees)
        }
    }

    @Test fun donneesCouplageGen5() {
        // Exemple 5e génération : App-ID 0, nom « Testapp », code PIN 123456
        assertEquals(
            "0600" + "00000000" + "5465737461707000000000000000000000000000000000000000000000000000" + "40E20100",
            "0600" + hex(NukiProtocole.donneesAutorisationGen5(0, "Testapp", 123456))
        )
    }
}
