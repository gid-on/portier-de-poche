package fr.cabinet.porte

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Petit panneau en bas de l'écran « Maintenir pour ouvrir », ouvert par le widget ou par le bouton
 * du menu rapide. Il faut y MAINTENIR le bouton bleu (pas d'ouverture par erreur) ; si le téléphone
 * est verrouillé, Android demande d'abord de le déverrouiller. Le résultat s'affiche dans le
 * panneau, qui se ferme tout seul en cas de réussite.
 * Panneau privé (non exporté), sauf par l’icône « Ouvrir la porte » (alias IconeOuvrir), qui ouvre dès qu’on
 * la touche si quelqu’un vient d’arriver, et demande de maintenir le bouton sinon.
 */
@SuppressLint("SetTextI18n") // appli en français uniquement
class OuvrirRapideActivity : Activity() {

    private val principal = Handler(Looper.getMainLooper())
    private lateinit var ui: Ui
    private var bouton: BoutonMaintenu? = null
    private var resultat: TextView? = null
    private var annuler: Button? = null
    private var source = Source.WIDGET
    /** Dernier résultat affiché (gardé quand le panneau est redessiné). */
    private var dernierTexte: CharSequence = ""
    private var derniereTeinte = Teinte.GRIS
    private val suivi = SuiviResultats()

    private val surPorte: (Porte.Etat) -> Unit = { e -> montrerEtat(e) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        source = runCatching { Source.valueOf(intent.getStringExtra(Alertes.EXTRA_SOURCE) ?: "") }.getOrDefault(
            // Icône « Ouvrir la porte » (alias du manifeste) : barre latérale Samsung, écran d'accueil.
            if (intent.component?.className?.endsWith(".IconeOuvrir") == true) Source.ICONE else Source.WIDGET)
        val coffre = Coffre(this)
        // Sans autorisation Bluetooth (et hors mode essai), on passe par l'appli qui la demandera.
        if (!coffre.simulation && Build.VERSION.SDK_INT >= 31 &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finish(); return
        }
        // Réglage « sans déverrouillage » : le panneau peut s'afficher sur l'écran verrouillé.
        if (!coffre.exigerDeverrouillage) setShowWhenLocked(true)
        Securite.proteger(this)
        suivi.dejaVu(Porte.etat)
        afficher()
        // Cadenas « Ouvrir la porte » (barre latérale Samsung) : le toucher suffit si quelqu'un vient d'arriver ; sinon il
        // faut maintenir le bouton du panneau (une autre appli pourrait lancer cette icône). Seulement téléphone déverrouillé, et une seule fois par toucher (jamais quand Android recrée l'écran).
        if (source == Source.ICONE && savedInstanceState == null) {
            if (getSystemService(KeyguardManager::class.java).isKeyguardLocked) ecrireResultat("Déverrouille d'abord le téléphone", Teinte.ORANGE)
            else if (Alertes.vientDArriver(this)) { Porte.log("Ouverture directe depuis l'icône"); lancer() }
            else ecrireResultat("Maintiens le bouton pour ouvrir", Teinte.GRIS)
        }
    }

    /** L'icône doit rouvrir un panneau NEUF à chaque toucher : le précédent ne reste pas caché derrière. */
    override fun onStop() {
        super.onStop()
        if (source == Source.ICONE && !isChangingConfigurations) finish()
    }

    /** Plier / déplier, rotation, police : le panneau est redessiné à la bonne taille. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::ui.isInitialized) afficher()
    }

    override fun onResume() {
        super.onResume()
        fr.cabinet.porte.sonnette.BulleSonnette.surNotreEcran(this, true)
        if (!::ui.isInitialized) return
        Porte.ecouter(surPorte)
        montrerEtat(Porte.etat)         // un résultat arrivé pendant la pause est affiché maintenant
    }

    override fun onPause() { fr.cabinet.porte.sonnette.BulleSonnette.surNotreEcran(this, false); Porte.arreterEcoute(surPorte); super.onPause() }

    private fun afficher() {
        val coffre = Coffre(this)
        ui = Ui(this, coffre.facteurTexte)
        val p = ui.p
        val attente = Alertes.liste(this).count { it.attendALaPorte }

        val panneau = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            background = GradientDrawable().apply {
                setColor(p.fond)
                val r = ui.px(28).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
            setPadding(ui.px(24), ui.px(14), ui.px(24), ui.px(28))
            isClickable = true   // un toucher sur le panneau ne le ferme pas
            accessibilityPaneTitle = "Ouvrir la porte"
        }
        panneau.addView(View(this).apply {   // petite poignée, comme les panneaux Android
            background = ui.fond(p.bord, rayon = 3)
            layoutParams = LinearLayout.LayoutParams(ui.px(36), ui.px(4)).apply { bottomMargin = ui.px(14) }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
        panneau.addView(ui.texte("Ouvrir la porte", 22f, true).apply { gravity = Gravity.CENTER })
        panneau.addView(ui.texte(when {
            coffre.simulation -> "🧪 Mode essai : la vraie porte ne bouge pas"
            !coffre.estCouplee -> "⚠️ Aucune serrure couplée sur ce téléphone"
            attente == 1 -> "Quelqu'un attend à la porte"
            attente > 1 -> "$attente personnes attendent"
            else -> "Personne n'attend pour l'instant"
        }, 15f, couleur = p.gris).apply { gravity = Gravity.CENTER })

        val ecranBas = resources.configuration.screenHeightDp < 560
        val b = BoutonMaintenu(this, p.ouvrir, if (ecranBas) 130 else 176, ui.echelle, coffre.dureeAppui).apply {
            libelle = "Ouvrir"
            description = "Ouvrir la porte"
            surOuverture = { ouvrir() }
            surDebutAppui = { Porte.commencer(this@OuvrirRapideActivity, null) }
            surAbandon = { Porte.abandonner() }
            surAppuiTropCourt = { ecrireResultat("Garde le doigt dessus jusqu'à ce que le contour soit rempli", Teinte.GRIS) }
        }
        bouton = b
        panneau.addView(FrameLayout(this).apply {
            setPadding(0, ui.px(if (ecranBas) 8 else 18), 0, 0)
            addView(b, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        })
        resultat = ui.texte(dernierTexte, 16f, true, ui.couleur(derniereTeinte)).apply {
            gravity = Gravity.CENTER; minHeight = ui.px(28)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE
        }
        panneau.addView(resultat)
        annuler = Button(this).apply {
            text = "Annuler"; isAllCaps = false; textSize = 15f * ui.echelle; setTextColor(p.texte)
            stateListAnimator = null; background = ui.toucher(ui.fond(p.tonal, rayon = 100), rayon = 100); minHeight = ui.px(52)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = ui.px(8) }
            setOnClickListener { if (Porte.estOccupee()) Porte.annuler() else finish() }
        }
        panneau.addView(annuler)

        // Toucher en dehors du panneau = fermer (sauf pendant une ouverture). Le panneau défile si besoin.
        val defile = ScrollView(this).apply {
            isFillViewport = true
            addView(FrameLayout(this@OuvrirRapideActivity).apply {
                setOnClickListener { if (!Porte.estOccupee()) finish() }
                addView(panneau, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
            }, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            setOnApplyWindowInsetsListener { _, ins ->
                @Suppress("DEPRECATION") val bas = if (Build.VERSION.SDK_INT >= 30)
                    ins.getInsets(android.view.WindowInsets.Type.systemBars()).bottom else ins.systemWindowInsetBottom
                panneau.setPadding(ui.px(24), ui.px(14), ui.px(24), ui.px(28) + bas); ins
            }
        }
        setContentView(defile)
        // Touches du bas lisibles sur le panneau : foncées en thème clair, claires en thème sombre.
        if (Build.VERSION.SDK_INT >= 30) {
            val f = android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if (p.sombre) 0 else f, f)
        }
        montrerEtat(Porte.etat)
    }

    private fun ouvrir() {
        val km = getSystemService(KeyguardManager::class.java)
        if (km.isKeyguardLocked && Coffre(this).exigerDeverrouillage) km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() { lancer() }
            override fun onDismissCancelled() { Porte.abandonner() }
            override fun onDismissError() { Porte.abandonner() }
        }) else lancer()
    }

    private fun lancer() {
        // Déverrouillage exigé par le réglage : jamais d'ouverture téléphone verrouillé.
        if (getSystemService(KeyguardManager::class.java).isKeyguardLocked && Coffre(this).exigerDeverrouillage) { Porte.abandonner(); return }
        if (!Porte.ouvrir(this, null, source)) ecrireResultat("Ouverture déjà en cours…", Teinte.GRIS)
    }

    private fun ecrireResultat(t: CharSequence, teinte: Teinte) {
        dernierTexte = t; derniereTeinte = teinte
        resultat?.setTextColor(ui.couleur(teinte))
        resultat?.text = t
    }

    private fun montrerEtat(e: Porte.Etat) {
        if (!::ui.isInitialized) return
        val b = bouton ?: return
        b.enCours = e is Porte.Etat.EnCours
        // « Annuler » seulement avant l'envoi de l'ordre.
        annuler?.isEnabled = !(e is Porte.Etat.EnCours && e.commandeEnvoyee)
        annuler?.alpha = if (annuler?.isEnabled == false) 0.6f else 1f
        annuler?.text = when {
            e is Porte.Etat.EnCours && e.commandeEnvoyee -> "Ordre envoyé…"
            e is Porte.Etat.EnCours -> "Annuler l'ouverture"
            else -> "Fermer"
        }
        val f = suivi.nouveau(e) ?: return
        if (f.operation != Porte.Operation.OUVERTURE) return
        val a = Affichage.de(f)
        ecrireResultat(a.ligne, a.teinte)
        a.fermerApresMs?.let { principal.postDelayed({ finish() }, it) }
        if (a.reessayer) { b.libelle = "Réessayer"; b.invalidate() }
    }

    companion object {
        fun intent(c: Context, source: Source) = Intent(c, OuvrirRapideActivity::class.java)
            .putExtra(Alertes.EXTRA_SOURCE, source.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }
}
