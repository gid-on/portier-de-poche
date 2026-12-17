package fr.cabinet.porte.sonnette

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DebutMorceauTest {
    private fun hexa(s: String) = s.split(" ").map { it.toInt(16).toByte() }.toByteArray()
    /** En-tête H.264 annonçant 1280x720 (profil High). */
    private val sps = hexa("67 64 00 1f ac d9 40 50 05 bb 01 10 00 00 03 00 10 00 00 03 03 c0 f1 83 19 60")
    private val pps = hexa("68 eb e3 cb 22 c0")
    private val repere = byteArrayOf(0, 0, 0, 1)

    /** Découpe [d] en paquets de 188 octets pour le canal [pid] ; le dernier est complété par du remplissage. */
    private fun paquets(pid: Int, d: ByteArray): ByteArray {
        var s = ByteArray(0); var i = 0
        while (i < d.size) {
            val n = minOf(184, d.size - i)
            val vide = 184 - n
            val tete = byteArrayOf(0x47, ((if (i == 0) 0x40 else 0) or (pid shr 8)).toByte(), pid.toByte(), (if (vide > 0) 0x30 else 0x10).toByte())
            val bourre = if (vide == 0) ByteArray(0) else ByteArray(vide) { k -> if (k == 0) (vide - 1).toByte() else if (k == 1) 0 else -1 }
            s += tete + bourre + d.copyOfRange(i, i + n); i += n
        }
        return s
    }
    private val tables = paquets(0, hexa("00 00 b0 0d 00 01 c1 00 00 00 01 e1 00 00 00 00 00")) +
        // son (0f, canal 257) puis vidéo H.264 (1b, canal 256)
        paquets(256 + 0, ByteArray(0)) + paquets(0x100, hexa("00 02 b0 17 00 01 c1 00 00 e1 01 f0 00 0f e1 02 f0 00 1b e1 01 f0 00 00 00 00 00"))
    private fun image(d: ByteArray) = paquets(0x101, hexa("00 00 01 e0 00 00 80 80 05 21 00 01 00 01") + d)
    private val cle = repere + sps + repere + pps + repere + byteArrayOf(0x65) + ByteArray(600) { 7 }
    private val partielle = repere + byteArrayOf(0x41, 1, 2, 3)

    @Test fun `image cle rendue des que la suivante commence`() {
        val son = paquets(0x102, ByteArray(300) { 5 })
        val avant = tables + image(partielle) + son + image(cle)
        assertNull(DebutMorceau.chercher(avant))   // pas sûr qu'elle soit complète
        val i = DebutMorceau.chercher(avant + son + image(partielle))
        assertNotNull(i); i!!
        assertEquals("video/avc", i.format)
        assertEquals(1280 to 720, i.largeur to i.hauteur)
        assertArrayEquals(cle, i.donnees)
        assertArrayEquals(repere + sps, i.entetes[0]); assertArrayEquals(repere + pps, i.entetes[1])
    }

    @Test fun `rien d'utilisable, sans plantage`() {
        assertNull(DebutMorceau.chercher(ByteArray(0)))
        assertNull(DebutMorceau.chercher("<html>erreur</html>".repeat(40).toByteArray()))
        assertNull(DebutMorceau.chercher(tables + image(partielle) + image(partielle)))
        val complet = tables + image(cle) + image(partielle)
        for (n in complet.indices step 37) DebutMorceau.chercher(complet.copyOf(n))
    }
}
