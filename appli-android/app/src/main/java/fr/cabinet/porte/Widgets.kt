package fr.cabinet.porte

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

/**
 * Widget « Porte » de l'écran d'accueil (taille 4 × 1, redimensionnable).
 *  - montre l'état (serrure prête / mode essai) et COMBIEN de personnes attendent,
 *    jamais leurs noms (l'écran d'accueil est visible par tout le monde autour) ;
 *  - « Ouvrir » ouvre un petit panneau où il faut MAINTENIR le bouton (pas d'ouverture par erreur) ;
 *  - toucher le reste ouvre l'appli.
 */
class WidgetPorte : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) {
        m.updateAppWidget(ids, Widgets.vues(c))
    }
}

object Widgets {

    /** Redessine tous les widgets posés (appelé à chaque arrivée, ouverture, réglage). */
    fun mettreAJour(c: Context) {
        try {
            val m = AppWidgetManager.getInstance(c) ?: return
            val ids = m.getAppWidgetIds(ComponentName(c, WidgetPorte::class.java))
            if (ids.isNotEmpty()) m.updateAppWidget(ids, vues(c))
        } catch (e: Exception) {
            Porte.log("widget : ${e.message}")
        }
    }

    /** Android 12+ : le lanceur choisit selon la place. Widget rétréci : le bouton ne garde que son cadenas. */
    fun vues(c: Context): RemoteViews = if (android.os.Build.VERSION.SDK_INT < 31) vue(c, etroit = false)
        else RemoteViews(mapOf(android.util.SizeF(100f, 40f) to vue(c, etroit = true), android.util.SizeF(270f, 40f) to vue(c, etroit = false)))

    fun vue(c: Context, etroit: Boolean): RemoteViews {
        val coffre = Coffre(c)
        val attente = Alertes.liste(c).count { it.attendALaPorte }
        val v = RemoteViews(c.packageName, R.layout.widget_porte)

        v.setTextViewText(R.id.etat, when {
            coffre.simulation -> "Mode essai"
            !coffre.estCouplee -> "Aucune serrure couplée"
            coffre.pilesFaibles -> "Piles faibles" + (coffre.pilesPourcent?.let { " · $it %" } ?: "")
            else -> "Serrure prête"
        })
        v.setTextViewText(R.id.attente, when (attente) {
            0 -> "Personne n'attend"
            1 -> "Quelqu'un attend à la porte"
            else -> "$attente personnes attendent"
        })
        v.setInt(android.R.id.background, "setBackgroundResource",
            if (attente > 0) R.drawable.widget_fond_attente else R.drawable.widget_fond)

        if (etroit) {
            val d = c.resources.displayMetrics.density
            v.setTextViewText(R.id.bouton, "")
            v.setViewPadding(R.id.bouton, (16 * d).toInt(), 0, (8 * d).toInt(), 0)   // 8 de plus à droite du dessin : centré
            if (attente > 0) v.setTextViewText(R.id.attente, if (attente == 1) "Quelqu'un attend" else "$attente attendent")
        }

        val drapeaux = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        v.setOnClickPendingIntent(R.id.bouton, PendingIntent.getActivity(c, 10,
            OuvrirRapideActivity.intent(c, Source.WIDGET),
            drapeaux))
        v.setOnClickPendingIntent(R.id.zone_infos, PendingIntent.getActivity(c, 11,
            Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            drapeaux))
        return v
    }
}
