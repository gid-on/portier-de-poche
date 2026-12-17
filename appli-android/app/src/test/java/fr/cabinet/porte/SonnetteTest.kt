package fr.cabinet.porte

import fr.cabinet.porte.sonnette.ReglesSonnette
import org.junit.Assert.*
import org.junit.Test

class SonnetteTest {
    private val id = "0123456789abcdef0123456789abcdef"
    private val t = 1_800_000_000_000L
    private fun recue(retardMs: Long) = Alerte.depuisServeur(id, "sonnette", "", "", "", t - retardMs, t)!!

    @Test fun `chaque niveau de volume choisi se relit pareil, jamais muet`() {
        for (max in 4..30) for (rang in 0..3) {
            val cran = ReglesSonnette.cranVolume(rang, max)
            assertTrue(cran in 1..max)
            assertEquals("max $max rang $rang", rang, ReglesSonnette.rangVolume(cran, max))
        }
        assertEquals(-1, ReglesSonnette.rangVolume(0, 15))
    }

    @Test fun `les durees restent sous la limite Android de 3 minutes`() =
        assertTrue(ReglesSonnette.DUREES.all { it.first + 15_000 < 180_000 })

    @Test fun `coffre-fort en panne - cle neuve, sinon memoire, jamais de plantage`() {
        var cles = 0
        assertEquals("ok", chiffrerSansPlanter({ if (cles == 0) error("clé morte") else "ok" }, { cles++ }, {}))
        assertEquals(1, cles)
        assertNull(chiffrerSansPlanter({ error("panne") }, { error("panne") }, {}))
        assertEquals("ok", chiffrerSansPlanter({ "ok" }, { fail("la clé ne doit pas changer") }, {}))
    }

    @Test fun `alerte normale - heure de reception, aucun retard affiche`() {
        assertEquals(t, recue(5_000).heure); assertNull(recue(5_000).retard(t))
    }

    @Test fun `alerte en retard - garde son heure et le dit`() {
        val a = recue(8 * 60_000L)
        assertEquals(t - 8 * 60_000L, a.heure)
        assertEquals("A sonné il y a 8 min", a.retard(t))
        val n = ListeAttente.contenuNotification(a, rappel = false, sansSon = false, pleinEcranPermis = true, exigerDeverrouillage = false, retard = a.retard(t))
        assertEquals("A sonné il y a 8 min", n.titre); assertEquals(n.titre, n.titrePublic)
    }
}
