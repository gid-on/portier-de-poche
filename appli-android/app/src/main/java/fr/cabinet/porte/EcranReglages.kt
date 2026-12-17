// Les réglages du praticien, et les cartes communes avec les réglages avancés.
@file:SuppressLint("MissingPermission", "SetTextI18n") // autorisations vérifiées avant chaque appel ; appli en français uniquement

package fr.cabinet.porte

import android.annotation.SuppressLint
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Réglages du praticien : le son, l'essai, l'apparence. Tout le reste se règle une fois, dans les réglages avancés. */
internal fun MainActivity.afficherReglages() {
    val p = ui.p
    val col = ui.colonne()
    enTete(col, "Réglages", retour = true)

    col.addView(ui.section("Sonnerie"))
    val al = ui.groupe()
    if (Serveur.estRelie(this)) ui.ajouter(al, ui.ligne(R.drawable.ic_telephone, "Essayer la sonnette",
        "Le téléphone sonne, la vraie porte ne bouge pas") { essaiComplet() })
    ui.ajouter(al, ui.ligne(R.drawable.ic_cloche, "Réglages de la sonnette",
        Alertes.freins(this).let { if (it.isEmpty()) "Son, volume, durée, vibration" else "⚠️ " + it.joinToString(", ") }) { afficher(Ecran.SONNETTE) })
    ui.ajouter(al, ui.ligne(R.drawable.ic_vibreur, "Son et vibration des alertes",
        "Pour les visiteurs qui passent par l'affiche") { ouvrirReglagesAlertes() })
    col.addView(al)

    col.addView(ui.section("Apparence"))
    col.addView(ui.texte("Thème", 15f, true).apply { setPadding(ui.px(8), 0, 0, 0) })
    col.addView(ui.segments(listOf("Auto", "Clair", "Sombre"), Fonctions.theme(this), "Thème") { i ->
        Fonctions.reglerTheme(this, i); Porte.log("Réglage : thème = $i")
        construire(); afficher(Ecran.REGLAGES)
    })
    col.addView(ui.texte("« Auto » suit le téléphone (sombre le soir si ton téléphone le fait).", 13f, couleur = p.gris).apply { setPadding(ui.px(8), ui.px(6), 0, 0) })
    col.addView(ui.texte("Taille du texte", 15f, true).apply { setPadding(ui.px(8), ui.px(16), 0, 0) })
    col.addView(ui.segments(Coffre.NOMS_TAILLE.toList(), coffre.tailleTexte, "Taille du texte") { i ->
        coffre.tailleTexte = i
        Porte.log("Réglage : taille du texte = ${Coffre.NOMS_TAILLE[i]}")
        construire(); afficher(Ecran.REGLAGES)
    })

    if (!coffre.estCouplee) {
        col.addView(ui.section("Serrure"))
        col.addView(ui.groupe().also { g -> ui.ajouter(g, ui.ligne(R.drawable.ic_cadenas, "Aucune serrure couplée",
            "Le couplage se fait une seule fois, sur place, avec la personne qui a installé l'appli", couleurIcone = p.texteOrange, fondIcone = p.orangeClair)) })
    }

    // Numéro de version : 7 appuis ouvrent les réglages avancés (comme le « mode développeur » d'Android).
    col.addView(ui.texte("Portier de poche · version ${versionAppli()}", 13f, couleur = p.gris).apply {
        gravity = Gravity.CENTER; minHeight = ui.px(48); setPadding(0, ui.px(14), 0, ui.px(14))
        setOnClickListener {
            if (avanceDebloque) { afficher(Ecran.AVANCE); return@setOnClickListener }
            appuisVersion++
            val reste = 7 - appuisVersion
            when {
                reste <= 0 -> { avanceDebloque = true; Porte.log("Réglages avancés ouverts"); afficher(Ecran.AVANCE) }
                // Sur la ligne elle-même : un message en bas de l'écran la cacherait.
                reste <= 3 -> (it as TextView).text = "Encore $reste appui${if (reste > 1) "s" else ""} pour les réglages avancés"
            }
        }
    })

    poser(col)
}

/** Chaque fonction s'allume ou s'éteint d'un geste (toute la ligne est un interrupteur). */
internal fun MainActivity.ajouterFonctions(col: LinearLayout) {
    val voyant = fr.cabinet.porte.voyant.Voyant
    val p = ui.p
    col.addView(ui.section("Fonctions"))
    col.addView(ui.texte("Allume seulement ce qui te sert.", 14f, couleur = p.gris).apply { setPadding(ui.px(8), 0, 0, ui.px(8)) })
    val fn = ui.groupe()
    fun fonction(icone: Int, titre: String, sous: String, cle: String, valeur: Boolean) =
        ui.ajouter(fn, ui.ligneInterrupteur(icone, titre, sous, valeur) { v ->
            Fonctions.regler(this, cle, v); Porte.log("Réglage : $cle = $v")
        })
    fonction(R.drawable.ic_main, "Boutons « J'arrive »", "Répondre au visiteur « J'arrive dans 2 ou 5 min » sans décrocher", "jArrive", Fonctions.jArrive(this))
    fonction(R.drawable.ic_ecran, "Écran plein « Quelqu'un attend »", "Quand le téléphone est verrouillé", "pleinEcran", Fonctions.pleinEcran(this))
    fonction(R.drawable.ic_vibreur, "Vibration à l'ouverture", "Petite vibration quand la porte s'est ouverte", "vibration", Fonctions.vibration(this))
    fonction(R.drawable.ic_liste, "Liste « Déjà entrés »", "En bas de l'accueil", "dejaEntres", Fonctions.dejaEntres(this))
    if (voyant.estChoisi(this)) ui.ajouter(fn, ui.ligneInterrupteur(R.drawable.ic_ampoule, "Voyant extérieur",
        "Le SwitchBot fait sonner dehors au moment où tu ouvres", voyant.actif(this)) { on ->
        voyant.activer(this, on); Porte.log("Réglage : voyant extérieur = $on")
    })
    col.addView(fn)
}

/** Ce qui touche à la sécurité demande une confirmation. */
internal fun MainActivity.ajouterOuverture(col: LinearLayout) {
    val p = ui.p
    col.addView(ui.section("Ouverture de la porte"))
    val ov = ui.groupe()
    ui.ajouter(ov, ui.ligneInterrupteur(R.drawable.ic_porte, "Ouvrir en grand",
        "Tire le pêne. Éteint : la serrure se déverrouille seulement", coffre.ouvrirAvecPene) { v ->
        coffre.ouvrirAvecPene = v
        Porte.log("Réglage : ouvrir en grand = $v")
    })
    val km = getSystemService(android.app.KeyguardManager::class.java)
    val sansCode = coffre.exigerDeverrouillage && !km.isDeviceSecure
    ui.ajouter(ov, ui.ligneInterrupteur(R.drawable.ic_bouclier, "Empreinte ou code pour ouvrir",
        if (sansCode) "Ton téléphone n'a ni code ni empreinte : ajoute-en un (Paramètres → Écran verrouillé), sinon la porte ne pourra pas s'ouvrir."
        else if (coffre.exigerDeverrouillage) "Conseillé : personne d'autre ne peut ouvrir avec ton téléphone"
        else "Éteint : la porte s'ouvre aussi depuis l'écran verrouillé", coffre.exigerDeverrouillage) { v ->
        changerProtection(v)
    }.apply { if (sansCode) (getChildAt(1) as? LinearLayout)?.getChildAt(1)?.let { (it as TextView).setTextColor(p.texteRouge) } })
    if (coffre.exigerDeverrouillage) ui.ajouter(ov, ui.ligneInterrupteur(R.drawable.ic_cloche, "Sans code quand on vient de sonner",
        "Pendant 5 minutes après la sonnette, l'écran d'appel ouvre sans empreinte ni code. Éteint : toujours demandé", coffre.sansCodeSonnette) { v ->
        try { coffre.serrure.changerSansCode(v); Porte.log("Réglage : sans code après la sonnette = $v") }
        catch (e: Exception) { toast("Impossible : ${e.message}") }
        afficher(Ecran.AVANCE)
    })
    ui.ajouter(ov, ui.ligneInterrupteur(R.drawable.ic_main, "Ouvrir depuis la notification",
        "Sans maintenir le bouton. Éteint (conseillé) : la notification affiche le bouton à maintenir",
        coffre.ouvertureDirecteNotification) { v -> changerOuvertureDirecte(v) })
    col.addView(ov)
    col.addView(ui.texte("Durée d'appui sur le bouton « Ouvrir »", 15f, true).apply { setPadding(ui.px(8), ui.px(16), 0, 0) })
    val durees = listOf(500L to "Rapide · ½ s", 1000L to "Normale · 1 s")
    col.addView(ui.segments(durees.map { it.second }, durees.indexOfFirst { it.first == coffre.dureeAppui }, "Durée d'appui") { i ->
        coffre.dureeAppui = durees[i].first; Porte.log("Réglage : durée d'appui = ${durees[i].first} ms"); afficher(Ecran.AVANCE)
    })
}

internal fun MainActivity.ajouterRetourOrigine(col: LinearLayout) {
    col.addView(ui.lien("Revenir aux réglages d'origine", danger = true) {
        android.app.AlertDialog.Builder(this)
            .setMessage("Remettre les réglages d'origine ? (toutes les fonctions allumées, thème automatique, ouvrir en grand, " +
                "taille du texte normale, pas d'ouverture directe depuis la notification)\nLa serrure reste couplée.")
            .setPositiveButton("Remettre") { _, _ ->
                Fonctions.reinitialiser(this)
                // Peut relire la clé dans le coffre (exigence de déverrouillage) : jamais de plantage.
                try {
                    coffre.reinitialiserConfort()
                    Porte.log("Réglages remis à l'origine")
                } catch (e: Exception) {
                    Porte.log("Réglages d'origine : ${e.javaClass.simpleName}")
                    toast("Réglages remis à l'origine, sauf la protection de la clé : refais le couplage si l'ouverture échoue.")
                }
                construire(); afficher(Ecran.AVANCE)
            }
            .setNegativeButton("Annuler", null).show()
    })
}

/** « Empreinte ou code pour ouvrir » : l'éteindre demande une confirmation. L'écran est redessiné après. */
private fun MainActivity.changerProtection(v: Boolean) {
    if (v) {
        try { coffre.changerExigence(true); Porte.log("Réglage : exiger le déverrouillage = true") }
        catch (e: Exception) { toast("Impossible : ${e.message}") }
        afficher(Ecran.AVANCE)
        return
    }
    android.app.AlertDialog.Builder(this)
        .setTitle("Ouvrir sans déverrouiller ?")
        .setMessage("La porte pourra s'ouvrir depuis l'écran verrouillé (en maintenant toujours le bouton bleu), sans empreinte ni code.\n\n" +
            "Plus rapide, mais toute personne qui prend ton téléphone pourra ouvrir la porte.")
        .setPositiveButton("Ne plus exiger") { _, _ ->
            try { coffre.changerExigence(false); Porte.log("Réglage : exiger le déverrouillage = false") }
            catch (e: Exception) { toast("Impossible : ${e.message}") }
            afficher(Ecran.AVANCE)
        }
        .setNegativeButton("Annuler") { _, _ -> afficher(Ecran.AVANCE) }
        .setOnCancelListener { afficher(Ecran.AVANCE) }
        .show()
}

/** « Ouvrir depuis la notification » : l'allumer demande une confirmation. */
private fun MainActivity.changerOuvertureDirecte(v: Boolean) {
    if (!v) {
        coffre.ouvertureDirecteNotification = false
        Porte.log("Réglage : ouverture directe depuis la notification = false")
        return
    }
    android.app.AlertDialog.Builder(this)
        .setTitle("Ouvrir directement ?")
        .setMessage("Le bouton « Ouvrir la porte » de la notification ouvrira tout de suite, sans maintenir le bouton bleu.\n\n" +
            "Cela ne marche que si le téléphone est déjà déverrouillé et que la personne attend encore. " +
            "Attention : un toucher par erreur sur la notification ouvrira la porte.")
        .setPositiveButton("Activer") { _, _ ->
            coffre.ouvertureDirecteNotification = true
            Porte.log("Réglage : ouverture directe depuis la notification = true")
        }
        .setNegativeButton("Annuler") { _, _ -> afficher(Ecran.AVANCE) }
        .setOnCancelListener { afficher(Ecran.AVANCE) }
        .show()
}

internal fun MainActivity.textePiles(): String = when {
    coffre.pilesQuand == 0L -> "Piles : niveau connu après la première ouverture"
    else -> "Piles : " + (coffre.pilesPourcent?.let { "$it %" } ?: "niveau non indiqué") +
        (if (coffre.pilesCritiques) " (presque vides)" else "") +
        " · relevé à " + SimpleDateFormat("HH:mm 'le' dd/MM", Locale.FRANCE).format(Date(coffre.pilesQuand))
}

/** Android 14+ : l'écran plein « Quelqu'un attend » peut être refusé par le téléphone. */
internal fun MainActivity.pleinEcranAutorise(): Boolean = Alertes.pleinEcranAutorise(this)
