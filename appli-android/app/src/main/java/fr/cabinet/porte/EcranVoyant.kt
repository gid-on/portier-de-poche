// Le voyant extérieur (robot SwitchBot) : le chercher, le choisir, le tester.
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

internal fun MainActivity.arreterRechercheBot() {
    if (rechercheBot == null) return
    rechercheBot = null
    ecouteBot?.arreter(); ecouteBot = null
}

/** Voyant extérieur (SwitchBot) : chercher, tester, oublier. L'interrupteur est dans « Fonctions ». */
internal fun MainActivity.carteVoyant(): View {
    val p = ui.p
    val v = ui.carte()
    val voyant = fr.cabinet.porte.voyant.Voyant
    val haut = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    haut.addView(ui.pastilleIcone(R.drawable.ic_ampoule))
    val textes = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    haut.addView(textes, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    v.addView(haut)
    if (!voyant.estChoisi(this)) {
        textes.addView(ui.texte("Voyant extérieur", 17f, true))
        textes.addView(ui.texte("Facultatif · SwitchBot Bot", 14f, couleur = p.gris))
        v.addView(ui.texte("Au moment où tu ouvres, un SwitchBot Bot appuie sur le bouton de la sonnette sans fil : " +
            "le récepteur dehors sonne et s'allume. Il sonne aussi si la serrure ne répond pas ensuite.", 14f, couleur = p.gris).apply {
            setPadding(0, ui.px(10), 0, 0)
        })
        infoBot = ui.texte(if (rechercheBot != null) "Recherche…" else "Tiens le téléphone près du SwitchBot, puis :", 15f).apply {
            setPadding(0, ui.px(10), 0, 0)
        }
        v.addView(infoBot)
        v.addView(ui.boutonDiscret("Chercher le SwitchBot", icone = R.drawable.ic_recherche) { chercherBot() })
        return v
    }
    val d = voyant.dernier(this)
    textes.addView(ui.texte(voyant.nom(this), 17f, true))
    textes.addView(ui.texte((if (voyant.actif(this)) "Allumé" else "Éteint") + (voyant.piles(this)?.let { " · pile $it %" } ?: ""),
        14f, couleur = p.gris))
    if (d != null) v.addView(ui.texte("Dernier appui : " + (if (d.second) "✅ " else "⚠️ ") + d.third + " (" +
        SimpleDateFormat("HH:mm 'le' dd/MM", Locale.FRANCE).format(Date(d.first)) + ")",
        14f, couleur = if (!d.second) p.texteOrange else p.gris).apply { setPadding(0, ui.px(10), 0, 0) })
    v.addView(ui.boutonDiscret("Tester le voyant", lecture = "Tester le voyant : le robot appuie une fois", icone = R.drawable.ic_ampoule) {
        toast("Appui en cours…")
        voyant.tester(this, Porte::log) { r ->
            toast((if (r.ok) "✅ " else "❌ ") + r.message + (r.conseil?.let { "\n$it" } ?: ""))
            if (ecran == Ecran.AVANCE) afficher(Ecran.AVANCE)
        }
    })
    v.addView(ui.lien("Oublier ce SwitchBot", danger = true) {
        android.app.AlertDialog.Builder(this).setMessage("Oublier ce SwitchBot ? Le voyant ne s'allumera plus.")
            .setPositiveButton("Oublier") { _, _ -> voyant.oublier(this); Porte.log("SwitchBot oublié"); afficher(Ecran.AVANCE) }
            .setNegativeButton("Annuler", null).show()
    })
    return v
}

private fun MainActivity.chercherBot() {
    if (rechercheBot != null) return
    val scanner = scannerPret("de la recherche", parUnAppui = false) ?: return
    val r = RechercheSwitchBot()
    rechercheBot = r
    infoBot?.text = "Recherche… (8 s)"
    ecouteBot = EcouteBluetooth(scanner, main, { a ->
        val avant = r.nombre
        r.vue(a)
        if (r.nombre != avant) infoBot?.text = "Recherche… ${r.nombre} SwitchBot trouvé(s)"
    }) { code -> arreterRechercheBot(); infoBot?.text = texteEchecRecherche(code) }.also { it.demarrer() }
    main.postDelayed({
        if (rechercheBot !== r) return@postDelayed
        arreterRechercheBot()
        proposerBots(r.liste())
    }, 8_000)
}

/** Liste des SwitchBot trouvés (le plus proche en premier) : l'utilisateur choisit et confirme. */
private fun MainActivity.proposerBots(liste: List<RechercheSwitchBot.Bot>) {
    if (liste.isEmpty()) {
        infoBot?.text = "Aucun SwitchBot trouvé. Rapproche-toi, vérifie sa pile, et réessaie."
        return
    }
    val noms = liste.map { b -> "${b.nom} · ${RechercheSwitchBot.distance(b.signal)} · …${b.adresse.takeLast(5)}" }.toTypedArray()
    infoBot?.text = "${liste.size} SwitchBot trouvé(s)"
    android.app.AlertDialog.Builder(this)
        .setTitle(if (liste.size == 1) "SwitchBot trouvé" else "Lequel est celui de la sonnette ?")
        .setItems(noms) { _, i ->
            val b = liste[i]
            android.app.AlertDialog.Builder(this)
                .setMessage("Choisir ce SwitchBot (${noms[i]}) ?\n\nIl va appuyer une fois pour vérifier : la sonnette doit sonner.")
                .setPositiveButton("Choisir et tester") { _, _ ->
                    fr.cabinet.porte.voyant.Voyant.choisir(this, b.adresse, b.nom, b.typeAdresse)
                    Porte.log("SwitchBot choisi : …${b.adresse.takeLast(5)}")
                    afficher(Ecran.AVANCE)
                    toast("Appui en cours…")
                    fr.cabinet.porte.voyant.Voyant.tester(this, Porte::log) { r ->
                        toast((if (r.ok) "✅ " else "❌ ") + r.message + (r.conseil?.let { "\n$it" } ?: ""))
                        if (ecran == Ecran.AVANCE) afficher(Ecran.AVANCE)
                    }
                }
                .setNegativeButton("Annuler", null).show()
        }
        .setNegativeButton("Annuler", null).show()
}
