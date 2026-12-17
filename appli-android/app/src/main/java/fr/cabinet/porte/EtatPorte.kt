// Ouvrir la porte depuis l'accueil, et montrer le résultat en grand.
@file:SuppressLint("MissingPermission", "SetTextI18n") // autorisations vérifiées avant chaque appel ; appli en français uniquement

package fr.cabinet.porte

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

internal fun MainActivity.ouvrir(alerteId: String?, source: Source) {
    // Serrure non couplée : le moteur refuse lui-même, avec le même message sur tous les écrans.
    if (!coffre.simulation && coffre.estCouplee && !aBluetooth()) {
        Porte.abandonner()
        demanderAutorisations(parUnAppui = true); toast("Autorise le Bluetooth puis réessaie"); return
    }
    if (!Porte.ouvrir(this, alerteId, source)) toast("Ouverture déjà en cours…")
}

internal fun MainActivity.montrerEtatSurBouton(e: Porte.Etat) {
    val b = boutonOuvrir ?: return
    val enCours = e is Porte.Etat.EnCours && e.operation == Porte.Operation.OUVERTURE
    val envoyee = e is Porte.Etat.EnCours && e.commandeEnvoyee
    b.enCours = enCours
    b.isEnabled = !Porte.estOccupee()
    // « Annuler » seulement AVANT l'envoi de l'ordre : après, la porte est peut-être déjà en train de s'ouvrir.
    boutonAnnuler?.visibility = if (enCours && !envoyee) View.VISIBLE else View.GONE
    if (enCours) {
        direOuverture(if (envoyee) "Ordre envoyé, la serrure s'ouvre…" else "Ouverture en cours…", ui.p.accent)
    }
}

internal fun MainActivity.montrerEtat(e: Porte.Etat) {
    if (!estConstruit) return
    when (e) {
        is Porte.Etat.EnCours -> {
            if (ecran == Ecran.ACCUEIL) montrerEtatSurBouton(e)
            if (ecran == Ecran.COUPLAGE && e.operation == Porte.Operation.COUPLAGE) {
                resultatCouplage?.setTextColor(ui.p.accent); resultatCouplage?.text = "Couplage en cours… (jusqu'à 30 s)"
            }
        }
        is Porte.Etat.Fini -> {
            if (suivi.nouveau(e) == null) return
            when (e.operation) {
                Porte.Operation.OUVERTURE -> {
                    val a = Affichage.de(e)
                    afficher(Ecran.ACCUEIL)
                    direOuverture(a.signe + " " + a.titre, ui.couleur(a.teinte))
                    if (a.grandEcran) montrerConfirmation(a)
                }
                Porte.Operation.SUPPRESSION -> {
                    if (e.ok) { toast("Serrure oubliée : l'autorisation a été supprimée de la serrure"); afficher(ecran) }
                    else if (e.issue != Porte.Issue.ANNULEE) proposerOubliLocal(e.message)
                }
                Porte.Operation.COUPLAGE -> {
                    val texte = (if (e.ok) "✅ " else "❌ ") + e.message + (e.conseil?.let { "\n$it" }
                        ?: if (!e.ok) "\nRefais l'étape 2 (appui 5 s) puis réessaie." else "")
                    resultatCouplageTexte = texte to e.ok
                    if (ecran == Ecran.COUPLAGE) {
                        resultatCouplage?.setTextColor(if (e.ok) ui.p.texteVert else ui.p.texteRouge)
                        resultatCouplage?.text = ui.signes(texte)
                    } else toast(if (e.ok) "✅ Serrure couplée" else "❌ Couplage : ${e.message}")
                }
            }
        }
        Porte.Etat.Libre -> {}
    }
}

/**
 * Grande confirmation plein écran :
 *  - vert = porte ouverte (se ferme seule) ;
 *  - orange = essai (la porte n'a pas bougé) ou incertain (vérifie la porte) ;
 *  - rouge = échec (reste jusqu'à ce qu'on touche : il faut le voir).
 * Le conseil affiché dépend de l'erreur (jamais « réessaie » si l'ordre est peut-être parti).
 */
internal fun MainActivity.montrerConfirmation(a: Affichage, relance: Boolean = false) {
    confirmationAffichee = a
    val issue = a.issue
    confirmation.removeAllViews()
    confirmation.setBackgroundColor(when (a.teinte) {
        Teinte.VERT -> ui.p.vert
        Teinte.ORANGE -> Color.rgb(150, 90, 0)
        Teinte.ROUGE -> ui.p.rouge
        Teinte.GRIS -> Color.rgb(90, 90, 90)
    })
    confirmation.accessibilityPaneTitle = "Résultat"
    val pictoIssue = when (issue) {
        Porte.Issue.REUSSIE -> R.drawable.ic_coche; Porte.Issue.ESSAI -> R.drawable.ic_outil
        Porte.Issue.INCERTAIN -> R.drawable.ic_attention; Porte.Issue.ECHEC, Porte.Issue.ANNULEE -> R.drawable.ic_fermer
    }
    confirmation.addView(FrameLayout(this).apply {
        background = ui.fond(Color.argb(46, 255, 255, 255), rayon = 60)
        addView(ui.icone(pictoIssue, Color.WHITE, 72).apply { layoutParams = FrameLayout.LayoutParams(ui.px(72), ui.px(72), Gravity.CENTER) })
        layoutParams = LinearLayout.LayoutParams(ui.px(120), ui.px(120)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = ui.px(28) }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        // La pastille « pousse » à l'apparition (sauf si les animations sont coupées dans Android).
        if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
            scaleX = 0.9f; scaleY = 0.9f; alpha = 0f
            animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(240)
                .setInterpolator(android.view.animation.DecelerateInterpolator(2f)).start()
        }
    })
    confirmation.addView(TextView(this).apply {
        text = a.titre
        textSize = 30f * ui.echelle; setTextColor(Color.WHITE); gravity = Gravity.CENTER; setTypeface(null, Typeface.BOLD)
        // annoncé tout de suite par le lecteur d'écran
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE
    })
    val aide = a.conseil
    if (aide != null) confirmation.addView(TextView(this).apply {
        text = aide; textSize = 19f * ui.echelle; setTextColor(Color.WHITE); gravity = Gravity.CENTER
        setPadding(0, ui.px(16), 0, 0)
    })
    confirmation.addView(TextView(this).apply {
        text = "Touche l'écran pour fermer"; textSize = 15f * ui.echelle; setTextColor(Color.WHITE)
        gravity = Gravity.CENTER; setPadding(0, ui.px(40), 0, 0)
    })
    confirmation.visibility = View.VISIBLE
    // Le lecteur d'écran ne lit plus ce qu'il y a derrière.
    page.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    majRetour()
    main.removeCallbacks(cacherConfirmationRunnable)
    // Vert et essai se ferment seuls ; incertain et échec restent : il faut les voir.
    if (!relance) a.fermerApresMs?.let { main.postDelayed(cacherConfirmationRunnable, it) }
}

internal fun MainActivity.cacherConfirmation() {
    confirmationAffichee = null
    confirmation.visibility = View.GONE
    page.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    majRetour()
}
