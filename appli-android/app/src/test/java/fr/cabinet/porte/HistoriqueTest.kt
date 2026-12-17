package fr.cabinet.porte

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar

class HistoriqueTest {
    private val maintenant = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 3, 15, 0, 0) }.timeInMillis
    private fun o(heuresAvant: Long, ok: Boolean = true) =
        Ouverture(maintenant - heuresAvant * 3_600_000L, ok, Source.APPLI, false, if (ok) "Porte ouverte" else "Échec")

    @Test fun plusRecentesDAbord() {
        val l = Historique.garder(listOf(o(5), o(1), o(3)), maintenant)
        assertEquals(listOf(1L, 3L, 5L), l.map { (maintenant - it.heure) / 3_600_000L })
    }

    @Test fun gardeTrenteJours() {
        val l = Historique.garder(listOf(o(1), o(24L * 29), o(24L * 31)), maintenant)
        assertEquals(2, l.size)
    }

    @Test fun regroupeParJour() {
        // 15 h : il y a 1 h et 3 h = aujourd'hui ; il y a 20 h = hier ; il y a 50 h = avant-hier
        val jours = Historique.parJour(Historique.garder(listOf(o(1), o(3), o(20), o(50, ok = false)), maintenant), maintenant)
        assertEquals(listOf("Aujourd'hui", "Hier"), jours.take(2).map { it.first })
        assertEquals(2, jours[0].second.size)
        assertEquals(1, jours[1].second.size)
        assertEquals(3, jours.size)
        assertEquals("Mardi 1 décembre", jours[2].first)           // le 1er décembre 2026 est un mardi
        assertEquals(false, jours[2].second.single().ok)
    }

    @Test fun aucunePersonneNiNumero() {
        // Une ouverture ne contient que : heure, résultat, source, essai, message. Aucun champ pour un nom ou un numéro.
        val champs = Ouverture::class.java.declaredFields.filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }.map { it.name }.toSet()
        assertEquals(setOf("heure", "ok", "source", "simulation", "message"), champs)
    }
}
