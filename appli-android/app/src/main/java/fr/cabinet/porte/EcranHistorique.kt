// L'historique des ouvertures.
@file:SuppressLint("MissingPermission", "SetTextI18n") // autorisations vérifiées avant chaque appel ; appli en français uniquement

package fr.cabinet.porte

import android.annotation.SuppressLint
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal fun MainActivity.afficherHistorique() {
    val p = ui.p
    val col = ui.colonne()
    enTete(col, "Historique", retour = true)
    val maintenant = System.currentTimeMillis()
    val liste = Historique.liste(this, maintenant)
    val jours = Historique.parJour(liste, maintenant)

    val resume = ui.carte(p.tonal)
    val aujourdhui = jours.firstOrNull { it.first == "Aujourd'hui" }?.second?.count { it.ok && !it.simulation } ?: 0
    resume.addView(ui.texte(when (aujourdhui) { 0 -> "Aucune ouverture aujourd'hui"; 1 -> "1 ouverture aujourd'hui"; else -> "$aujourdhui ouvertures aujourd'hui" }, 18f, true))
    val echecs = liste.count { !it.ok }
    resume.addView(ui.texte("${liste.count { it.ok && !it.simulation }} sur les ${Historique.JOURS} derniers jours" +
        when (echecs) { 0 -> ""; 1 -> " · 1 échec"; else -> " · $echecs échecs" }, 14f, couleur = p.gris))
    col.addView(resume)

    if (liste.isEmpty()) {
        col.addView(ui.texte("Aucune ouverture enregistrée pour l'instant.", 16f, couleur = p.gris).apply {
            gravity = Gravity.CENTER; setPadding(0, ui.px(24), 0, 0)
        })
    }
    val heure = SimpleDateFormat("HH:mm", Locale.FRANCE)
    for ((jour, ouvertures) in jours) {
        col.addView(ui.section("$jour · ${ouvertures.size}"))
        val k = ui.carte()
        ouvertures.forEachIndexed { i, o ->
            val ligne = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(0, ui.px(8), 0, ui.px(8))
            }
            ligne.addView(ui.texte(heure.format(Date(o.heure)), 16f, true).apply {
                fontFeatureSettings = "tnum"   // chiffres de même largeur : les heures s'alignent
                layoutParams = LinearLayout.LayoutParams(ui.px(64), ViewGroup.LayoutParams.WRAP_CONTENT)
            })
            val textes = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            textes.addView(ui.texte((if (o.simulation) "🧪 " else if (o.ok) "✓ " else "✕ ") + o.message.removePrefix("Échec : ").replaceFirstChar { it.uppercase() },
                15f, true, if (o.simulation || o.message == Historique.INTERROMPUE) p.texteOrange else if (o.ok) p.texteVert else p.texteRouge))
            textes.addView(ui.texte(o.source.texte.replaceFirstChar { it.uppercase() } + if (o.simulation) " · essai" else "", 13f, couleur = p.gris))
            ligne.addView(textes, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            ligne.contentDescription = "${heure.format(Date(o.heure))}, ${if (o.ok) "réussie" else "échec"}, ${o.message}, ${o.source.texte}"
            // Lue d'un seul bloc par TalkBack (et non morceau par morceau).
            ligne.isFocusable = true; ligne.isScreenReaderFocusable = true
            ligne.minimumHeight = ui.px(48)
            k.addView(ligne)
            if (i < ouvertures.size - 1) k.addView(View(this).apply {
                setBackgroundColor(p.bord)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
            })
        }
        col.addView(k)
    }
    col.addView(ui.texte("Gardé ${Historique.JOURS} jours sur ce téléphone. Aucun nom de visiteur n'y figure.", 13f, couleur = p.gris).apply {
        gravity = Gravity.CENTER; setPadding(ui.px(8), ui.px(18), ui.px(8), 0)
    })
    poser(col)
}
