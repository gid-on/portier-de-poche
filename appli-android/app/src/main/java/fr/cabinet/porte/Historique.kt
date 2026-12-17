package fr.cabinet.porte

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/** D'où est venu l'ordre d'ouverture. */
enum class Source(val texte: String) {
    APPLI("depuis l'appli"),
    NOTIFICATION("depuis la notification"),
    ECRAN_ALERTE("depuis l'écran « Quelqu'un attend »"),
    MENU_RAPIDE("depuis le menu du haut"),
    WIDGET("depuis le widget"),
    SONNETTE("depuis la sonnette"),
    ICONE("depuis l'icône « Ouvrir la porte »"),
}

/** Une ouverture (réussie ou non). Aucun nom de visiteur : seulement l'heure et le résultat. */
data class Ouverture(
    val heure: Long,
    val ok: Boolean,
    val source: Source,
    val simulation: Boolean,
    val message: String,
) {
    fun json(): JSONObject = JSONObject().put("h", heure).put("ok", ok).put("src", source.name)
        .put("sim", simulation).put("msg", message)

    companion object {
        fun deJson(o: JSONObject) = Ouverture(
            o.getLong("h"), o.optBoolean("ok"),
            runCatching { Source.valueOf(o.optString("src")) }.getOrDefault(Source.APPLI),
            o.optBoolean("sim"), o.optString("msg"),
        )
    }
}

/**
 * Historique des ouvertures de la porte, gardé 30 jours sur le téléphone.
 * Il ne contient aucune donnée de visiteur (ni nom, ni numéro) : seulement quand, comment, et le résultat.
 */
object Historique {

    const val JOURS = 30
    private const val MAX = 400

    private fun prefs(c: Context) = c.getSharedPreferences("historique", Context.MODE_PRIVATE)

    @Synchronized
    fun liste(c: Context, maintenant: Long = System.currentTimeMillis()): List<Ouverture> {
        val t = runCatching { JSONArray(prefs(c).getString("liste", "[]")) }.getOrDefault(JSONArray())
        return garder((0 until t.length()).mapNotNull { runCatching { Ouverture.deJson(t.getJSONObject(it)) }.getOrNull() }, maintenant)
    }

    @Synchronized
    fun noter(c: Context, o: Ouverture) {
        val l = garder(listOf(o) + liste(c, o.heure), o.heure)
        val t = JSONArray(); l.forEach { t.put(it.json()) }
        prefs(c).edit().putString("liste", t.toString()).apply()
    }

    /** Message noté au début d'une ouverture ; il reste si l'appli est arrêtée avant la fin. */
    const val INTERROMPUE = "Interrompue : vérifie si la porte s'est ouverte"

    /** Remplace l'ouverture commencée à la même heure (résultat final). */
    @Synchronized
    fun remplacer(c: Context, o: Ouverture) {
        val l = garder(listOf(o) + liste(c, o.heure).filter { it.heure != o.heure }, o.heure)
        val t = JSONArray(); l.forEach { t.put(it.json()) }
        prefs(c).edit().putString("liste", t.toString()).apply()
    }

    @Synchronized
    fun effacer(c: Context) = prefs(c).edit().remove("liste").apply()

    // ---------------------------------------------------------------- règles pures (testées)

    /** Les plus récentes d'abord, 30 jours au plus, 400 au plus. */
    fun garder(l: List<Ouverture>, maintenant: Long): List<Ouverture> =
        l.filter { maintenant - it.heure < JOURS * 86_400_000L }.sortedByDescending { it.heure }.take(MAX)

    /** Regroupe par jour : « Aujourd'hui », « Hier », puis « lundi 1 décembre »… */
    fun parJour(l: List<Ouverture>, maintenant: Long): List<Pair<String, List<Ouverture>>> {
        val debutJour = { t: Long ->
            Calendar.getInstance().apply {
                timeInMillis = t; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            }.timeInMillis
        }
        val aujourdhui = debutJour(maintenant)
        return l.groupBy { debutJour(it.heure) }.entries.sortedByDescending { it.key }.map { (jour, ouvertures) ->
            val jours = Math.round((aujourdhui - jour) / 86_400_000.0).toInt()
            val titre = when (jours) {
                0 -> "Aujourd'hui"
                1 -> "Hier"
                else -> java.text.SimpleDateFormat("EEEE d MMMM", java.util.Locale.FRANCE).format(java.util.Date(jour))
                    .replaceFirstChar { it.uppercase() }
            }
            titre to ouvertures
        }
    }
}
