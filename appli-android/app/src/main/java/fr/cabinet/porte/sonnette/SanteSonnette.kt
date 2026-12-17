package fr.cabinet.porte.sonnette

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import fr.cabinet.porte.MainActivity
import fr.cabinet.porte.Porte
import fr.cabinet.porte.R
import fr.cabinet.porte.Serveur
import org.json.JSONObject

/**
 * La sonnette peut-elle encore prévenir ? Le serveur la contrôle toutes les heures (branchement Imou, en ligne,
 * batterie). L'appli affiche le souci sur l'accueil, et une notification quand le serveur le signale : sans
 * cela, une panne ne se verrait que le jour où un visiteur reste dehors.
 */
object SanteSonnette {

    /** Un souci connu, avec ses mots. Un code inconnu (serveur plus récent) est ignoré. */
    enum class Souci(val code: String, val titre: String, val conseil: String, val bouton: String) {
        DEBRANCHEE("debranchee", "La sonnette ne prévient plus", "Imou n'envoie plus rien au serveur : ce téléphone ne sonnera pas.", "Rebrancher la sonnette"),
        IMOU("imou", "Imou ne répond plus", "La sonnette risque de ne pas prévenir. Regarde aussi l'appli Imou Life.", "Rebrancher la sonnette"),
        HORS_LIGNE("hors-ligne", "Sonnette hors ligne", "Vérifie son Wi-Fi et sa batterie : ce téléphone ne sonnera pas.", "Ouvrir Imou Life"),
        BATTERIE("batterie", "Batterie de la sonnette faible", "Recharge-la bientôt, sinon elle ne préviendra plus.", "Ouvrir Imou Life");

        val rebranchable: Boolean get() = this == DEBRANCHEE || this == IMOU
        companion object { fun de(code: String?): Souci? = entries.firstOrNull { it.code == code } }
    }

    private const val CANAL = "sonnette-etat"
    private const val NOTIF = 2_000_044
    private const val PAUSE = 10 * 60_000L
    /** Sans nouvelles du serveur depuis ce temps, on n'affirme plus rien. */
    private const val PERIME = 36 * 3_600_000L

    private fun p(c: Context) = c.getSharedPreferences("santeSonnette", Context.MODE_PRIVATE)

    fun souci(c: Context): Souci? =
        if (!Serveur.estRelie(c) || System.currentTimeMillis() - p(c).getLong("lu", 0) !in 0..PERIME) null else Souci.de(p(c).getString("code", ""))

    /** À l'ouverture de l'appli : demande l'état au serveur (10 min entre deux demandes, sauf [toutDeSuite]). */
    fun rafraichir(c: Context, toutDeSuite: Boolean = false, fini: () -> Unit) {
        if (!Serveur.estRelie(c)) return
        val m = System.currentTimeMillis()
        if (!toutDeSuite && m - p(c).getLong("demande", 0) in 0..PAUSE) return
        p(c).edit().putLong("demande", m).apply()
        val appli = c.applicationContext
        Serveur.imou(appli, "sante") { r, _ ->
            // Pas de réponse, ancien serveur ou sonnette pas configurée : on garde ce qu'on savait.
            val code = r?.optJSONObject("sante")?.optString("code") ?: return@imou
            retenir(appli, code)
            if (Souci.de(code) == null) retirerNotification(appli)
            fini()
        }
    }

    private fun retenir(c: Context, code: String) =
        p(c).edit().putString("code", code).putLong("lu", System.currentTimeMillis()).apply()

    /** Message du serveur : un souci vient d'apparaître, ou il est réparé (code vide). N'agit jamais sur la porte. */
    fun recue(c: Context, code: String) {
        retenir(c, code)
        val s = Souci.de(code)
        Porte.log("Sonnette : " + (s?.titre ?: "tout va bien"))
        if (s == null) { retirerNotification(c); return }
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CANAL, "Sonnette en panne", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Quand la sonnette ne peut plus prévenir, ou que sa batterie est faible"
        })
        val ouvrir = PendingIntent.getActivity(c, NOTIF,
            Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        try {
            nm.notify(NOTIF, Notification.Builder(c, CANAL).setSmallIcon(R.drawable.ic_tuile)
                .setContentTitle(s.titre).setContentText(s.conseil).setStyle(Notification.BigTextStyle().bigText(s.conseil))
                .setContentIntent(ouvrir).setAutoCancel(true).build())
        } catch (_: SecurityException) { /* notifications refusées : le bandeau de l'accueil le dit */ }
    }

    private fun retirerNotification(c: Context) = c.getSystemService(NotificationManager::class.java).cancel(NOTIF)

    /** Pour « Voir les dernières sonneries » : preuve que le contrôle tourne. */
    fun resume(s: JSONObject?, maintenant: Long = System.currentTimeMillis()): List<String> {
        if (s == null) return emptyList()
        val t = s.optLong("t")
        val age = (maintenant - t) / 60_000
        val controle = when {
            t <= 0 -> "Surveillance : premier contrôle pas encore fait"
            age > 180 -> "⚠️ Surveillance arrêtée depuis ${age / 60} h : vérifie le « Cron » dans Cloudflare"
            else -> Souci.de(s.optString("code")).let { (if (it == null) "✅" else "⚠️") + " Sonnette contrôlée il y a ${maxOf(0, age)} min : " + (it?.titre ?: "tout va bien") }
        }
        val etat = when (if (s.isNull("etat")) -1 else s.optInt("etat", -1)) {
            0 -> "hors ligne"; 1 -> "en ligne"; 3 -> "en mise à jour"; 4 -> "en ligne (en sommeil)"; else -> null
        }
        val batterie = if (s.isNull("batterie")) null else "batterie ${s.optInt("batterie")} %"
        return listOfNotNull(controle, listOfNotNull(etat, batterie).joinToString(" · ").ifEmpty { null })
    }
}
