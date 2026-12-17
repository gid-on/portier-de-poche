package fr.cabinet.porte

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import fr.cabinet.porte.sonnette.SonSonnette

/** Les écrans, et celui où mène « retour ». */
internal enum class Ecran(val parent: String?) {
    ACCUEIL(null), HISTORIQUE("ACCUEIL"), REGLAGES("ACCUEIL"), SONNETTE("REGLAGES"), AVANCE("REGLAGES"), COUPLAGE("AVANCE");
    val retour: Ecran get() = parent?.let { valueOf(it) } ?: ACCUEIL
}

/**
 * L'appli ouverte : cycle de vie, charpente de l'écran et navigation. Le contenu de chaque écran est dans son
 * propre fichier (EcranAccueil, EcranReglages, EcranSonnette, EcranCouplage…), sous forme d'extensions.
 */
@SuppressLint("SetTextI18n") // appli en français uniquement
class MainActivity : Activity() {

    internal val main = Handler(Looper.getMainLooper())
    internal val coffre by lazy { Coffre(this) }
    internal lateinit var ui: Ui
    /** L'écran a été dessiné au moins une fois. */
    internal val estConstruit get() = ::ui.isInitialized
    private lateinit var defilement: ScrollView
    private lateinit var conteneur: LinearLayout

    /** Défilement + pied : tout l'écran, sauf le message et la confirmation. */
    internal lateinit var page: LinearLayout

    /** Bas de l'écran qui ne défile pas : « Ouvrir » sur l'accueil, vide ailleurs. */
    private lateinit var pied: LinearLayout

    private var marges = listOf(0, 0, 0, 0)
    internal lateinit var confirmation: LinearLayout
    internal var ecran = Ecran.ACCUEIL
    internal val demandeSonnerie = 21
    internal val demandeMusique = 22

    /** Résultats déjà montrés (pour ne pas les remontrer, ni montrer un résultat périmé). */
    internal var suivi = SuiviResultats()

    // ================================================================= cycle de vie

    /** true = l'appli a planté juste avant : on affiche seulement l'écran de secours (GardePlantage). */
    private var modeSecours = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (GardePlantage.afficherSiPlantage(this)) { modeSecours = true; return }
        GardePlantage.enDemarrage = true
        try {
            // Pas d'écran toujours allumé : le téléphone se met en veille normalement (pas d'ouverture « dans la poche »).
            Securite.proteger(this)
            Alertes.creerCanal(this)
            Alertes.purger(this)
            ecran = savedInstanceState?.getString("ecran")?.let { runCatching { Ecran.valueOf(it) }.getOrNull() } ?: Ecran.ACCUEIL
            suivi = SuiviResultats(savedInstanceState?.getLong("montre") ?: 0L)
            avanceDebloque = savedInstanceState?.getBoolean("avance") ?: false
            construire()
            demanderAutorisations()
        } catch (e: Exception) {
            GardePlantage.enregistrer(this, e, "démarrage", demarrage = true)
            modeSecours = GardePlantage.afficherSiPlantage(this)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("ecran", ecran.name)
        outState.putLong("montre", suivi.dernierVu)
        outState.putBoolean("avance", avanceDebloque)
    }

    /** Pliage/dépliage, rotation, mode sombre : l'écran est simplement redessiné (rien n'est perdu). */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (modeSecours) return
        construire()
        afficher(ecran)
        confirmationAffichee?.let { montrerConfirmation(it, relance = true) }
    }

    private val surAlerte: () -> Unit = { main.post { rafraichirAccueil(); montrerSonnette() } }
    private val surPhoto: (String) -> Unit = { rafraichirAccueil() }

    /** Appli déjà ouverte : Android n'ouvre pas l'écran d'appel lui-même, on le fait (une fois par sonnerie). */
    private fun montrerSonnette() {
        if (Porte.estOccupee() || boutonOuvrir?.estAppuye == true) return
        val a = Alertes.aMontrer(this) ?: return
        Alertes.noterMontree(a.id)
        startActivity(AlerteActivity.intent(this, a.id, Source.ECRAN_ALERTE, direct = false))
    }

    private val montrerSuivant = Runnable { montrerSonnette() }

    private val surPorte: (Porte.Etat) -> Unit = { e ->
        montrerEtat(e)
        // Quelqu'un a sonné pendant l'ouverture : on laisse voir le résultat, puis son écran d'appel arrive.
        if (e is Porte.Etat.Fini) { main.removeCallbacks(montrerSuivant); main.postDelayed(montrerSuivant, 1_500) }
    }

    internal val rafraichir = object : Runnable {
        override fun run() {
            rafraichirAccueil()
            main.postDelayed(this, 30_000)
        }
    }

    /** Résumé de ce qu'affiche l'accueil (sans les heures) : on ne reconstruit que s'il change. */
    internal var signatureAccueil = ""

    /** Textes « il y a X min » mis à jour sur place (sans reconstruire l'écran). */
    internal val textesHeure = ArrayList<Pair<TextView, () -> String>>()

    override fun onResume() {
        super.onResume()
        if (modeSecours) return
        visible = true
        fr.cabinet.porte.sonnette.BulleSonnette.surNotreEcran(this, true)
        Alertes.ecouter(this, surAlerte)
        fr.cabinet.porte.sonnette.PhotoSonnette.ecouter(surPhoto)
        Porte.ecouter(surPorte)
        // Serrure couplée avec une version précédente : sa clé suit le réglage « sans code quand on vient de sonner ».
        if (!getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked) kotlin.concurrent.thread(isDaemon = true, name = "protection-cle") {
            runCatching { Coffre(applicationContext).serrure.alignerProtection() }.onFailure { Porte.log("Protection de la clé : ${it.message}") }
        }
        Serveur.signeDeVie(this)
        fr.cabinet.porte.sonnette.SanteSonnette.rafraichir(this) { rafraichirAccueil() }
        main.postDelayed({ GardePlantage.enDemarrage = false }, 3_000) // l'écran tient : démarrage réussi
        // Quelqu'un est arrivé pendant l'absence : c'est lui qu'on montre, pas l'écran laissé ouvert.
        val arrivee = quittee > 0 && ecran != Ecran.COUPLAGE && Alertes.liste(this).any { !it.ouverte && it.heure >= quittee }
        afficher(if (arrivee) Ecran.ACCUEIL else ecran)
        montrerEtat(Porte.etat)
        main.postDelayed(rafraichir, 30_000)
        main.post { montrerSonnette() }   // on sonnait déjà quand l'appli s'est ouverte
    }

    /** Quand l'appli a quitté l'écran (0 = jamais). */
    private var quittee = 0L

    override fun onPause() {
        SonSonnette.arreter()
        quittee = System.currentTimeMillis()
        visible = false
        fr.cabinet.porte.sonnette.BulleSonnette.surNotreEcran(this, false)
        fr.cabinet.porte.sonnette.PhotoSonnette.arreterEcoute(surPhoto)
        Alertes.arreterEcoute(this, surAlerte)
        Porte.arreterEcoute(surPorte)
        main.removeCallbacks(rafraichir); main.removeCallbacks(montrerSuivant)
        arreterRecherche(); arreterRechercheBot()
        super.onPause()
    }

    // ---------------------------------------------------------------- retour (bouton et geste)

    /** Retour « dans l'appli » : fermer la confirmation, ou revenir à l'écran précédent. */
    private fun retourInterne(): Boolean = when {
        modeSecours || !::confirmation.isInitialized -> false
        confirmation.visibility == View.VISIBLE -> { cacherConfirmation(); true }
        ecran != Ecran.ACCUEIL -> { afficher(ecran.retour); true }
        else -> false
    }

    /**
     * Android 13 et plus : le geste « retour » (glisser depuis le bord) ne passe plus par
     * onBackPressed. On s'inscrit seulement quand il y a un retour interne à faire ; sur
     * l'accueil, on se désinscrit pour qu'Android ferme l'appli normalement (avec son animation).
     */
    private var rappelRetour: OnBackInvokedCallback? = null

    internal fun majRetour() {
        if (Build.VERSION.SDK_INT < 33 || !::confirmation.isInitialized) return
        val besoin = confirmation.visibility == View.VISIBLE || ecran != Ecran.ACCUEIL
        val actuel = rappelRetour
        if (besoin && actuel == null) {
            val r = OnBackInvokedCallback { retourInterne() }
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, r)
            rappelRetour = r
        } else if (!besoin && actuel != null) {
            onBackInvokedDispatcher.unregisterOnBackInvokedCallback(actuel)
            rappelRetour = null
        }
    }

    /**
     * Android 12 et moins : bouton retour classique.
     * (Lint signale « GestureBackNavigation » : c'est voulu, le geste d'Android 13+ est géré par majRetour.)
     */
    @SuppressLint("GestureBackNavigation")
    @Deprecated("Android 12 et moins")
    override fun onBackPressed() {
        if (!retourInterne()) @Suppress("DEPRECATION") super.onBackPressed()
    }

    // ================================================================= charpente

    /** Fond + zone qui défile + grande confirmation par-dessus. */
    internal fun construire() {
        rappelRetour?.let { if (Build.VERSION.SDK_INT >= 33) onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
        rappelRetour = null
        ui = Ui(this, coffre.facteurTexte)
        conteneur = LinearLayout(this).apply { gravity = Gravity.CENTER_HORIZONTAL; orientation = LinearLayout.VERTICAL }
        defilement = ScrollView(this).apply { addView(conteneur); isFillViewport = true; isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(ui.px(20)) }
        pied = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE; clipToPadding = false; clipChildren = false
        }
        page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; clipChildren = false
            addView(defilement, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(pied, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        confirmation = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            visibility = View.GONE; isClickable = true
            setPadding(ui.px(24), ui.px(24), ui.px(24), ui.px(24))
            setOnClickListener { cacherConfirmation() }
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(ui.p.fond)
            addView(page, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(confirmation, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            bandeauMessage = TextView(this@MainActivity).apply {
                textSize = 17f * ui.echelle; setTextColor(Color.WHITE); setTypeface(null, Typeface.BOLD)
                background = ui.fond(Color.argb(240, 32, 35, 38), rayon = 22)
                setPadding(ui.px(18), ui.px(14), ui.px(18), ui.px(14))
                visibility = View.GONE
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                setOnClickListener { visibility = View.GONE }
            }
            addView(bandeauMessage, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM).apply { setMargins(ui.px(16), 0, ui.px(16), ui.px(24)) })
            // L'appli est dessinée jusqu'aux bords de l'écran : on laisse la place à la barre
            // du haut (heure, batterie), à la barre du bas et à l'encoche de la caméra.
            setOnApplyWindowInsetsListener { _, insets ->
                val (g, h, d, b) = margesSysteme(insets)
                marges = listOf(g, h, d, b)
                appliquerMarges()
                confirmation.setPadding(g + ui.px(24), h + ui.px(24), d + ui.px(24), b + ui.px(24))
                insets
            }
        })
        // APRÈS setContentView : avant, la fenêtre n'existe pas encore (plantage sur Android 17).
        reglerBarresSysteme()
    }

    /** Barres du téléphone : la place du bas revient au pied quand il y en a un, sinon à la page. */
    private fun appliquerMarges() {
        val (g, h, d, b) = marges
        val avecPied = pied.visibility == View.VISIBLE
        defilement.setPadding(g, h, d, if (avecPied) 0 else b)
        pied.setPadding(g + ui.px(20), ui.px(8), d + ui.px(20), b + ui.px(12))
    }

    private fun margesSysteme(insets: WindowInsets): List<Int> =
        if (Build.VERSION.SDK_INT >= 30) {
            val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            // Clavier ouvert : on laisse aussi sa hauteur, pour que le champ (code, adresse) et le
            // bouton en dessous puissent défiler au-dessus du clavier au lieu d'être cachés.
            val clavier = insets.getInsets(WindowInsets.Type.ime()).bottom
            listOf(i.left, i.top, i.right, maxOf(i.bottom, clavier))
        } else @Suppress("DEPRECATION") listOf(
            insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom
        )

    /** Icônes de la barre du haut foncées sur fond clair, claires sur fond sombre. */
    private fun reglerBarresSysteme() {
        val clair = !ui.p.sombre
        if (Build.VERSION.SDK_INT >= 30) {
            val f = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            // Simple question d'apparence : ne doit jamais empêcher l'appli de s'ouvrir.
            try { window.insetsController?.setSystemBarsAppearance(if (clair) f else 0, f) } catch (_: Exception) { }
        }
    }

    internal fun afficher(e: Ecran) {
        if (e != Ecran.COUPLAGE) arreterRecherche()
        val ancien = ecran
        ecran = e
        if (ancien != e) defilement.scrollTo(0, 0)     // avant [poser], qui garde la position
        when (e) {
            Ecran.ACCUEIL -> afficherAccueil()
            Ecran.HISTORIQUE -> afficherHistorique()
            Ecran.REGLAGES -> afficherReglages()
            Ecran.SONNETTE -> afficherSonnette()
            Ecran.AVANCE -> if (avanceDebloque) afficherAvance() else { ecran = Ecran.REGLAGES; afficherReglages() }
            Ecran.COUPLAGE -> if (avanceDebloque) afficherCouplage() else { ecran = Ecran.REGLAGES; afficherReglages() }
        }
        if (ancien != e) {
            // Fondu doux entre deux écrans (rien si les animations sont coupées dans Android).
            if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
                conteneur.alpha = 0f; conteneur.translationY = ui.px(12).toFloat()
                conteneur.animate().alpha(1f).translationY(0f).setDuration(200)
                    .setInterpolator(android.view.animation.DecelerateInterpolator(2f)).start()
            }
        }
        majRetour()
    }

    internal fun poser(col: LinearLayout, bas: List<View> = emptyList()) {
        val y = defilement.scrollY
        conteneur.removeAllViews()
        conteneur.addView(col)
        pied.removeAllViews()
        bas.forEach { pied.addView(it) }
        pied.visibility = if (bas.isEmpty()) View.GONE else View.VISIBLE
        appliquerMarges()
        defilement.post { defilement.scrollTo(0, y) }
    }

    internal fun enTete(col: LinearLayout, titre: String, retour: Boolean) {
        col.addView(
            if (retour) ui.barreTitre(titre, { afficher(ecran.retour) })
            else ui.barreTitre(titre, null,
                ui.boutonIcone(R.drawable.ic_historique, "Historique des ouvertures") { afficher(Ecran.HISTORIQUE) },
                ui.boutonIcone(R.drawable.ic_reglages, "Réglages") { afficher(Ecran.REGLAGES) })
        )
    }

    /**
     * Message en bas de l'écran, gros et lisible, qui reste 6 secondes (au lieu des petits messages
     * Android qui disparaissent trop vite). Toucher le ferme. Le lecteur d'écran l'annonce.
     */
    internal fun toast(t: String) {
        val b = bandeauMessage ?: return
        b.text = ui.signes(t, surFonce = true)
        b.contentDescription = Ui.sansEmoji(t)
        // Au-dessus du bouton « Ouvrir » : un message ne doit jamais le cacher.
        (b.layoutParams as FrameLayout.LayoutParams).bottomMargin =
            if (pied.visibility == View.VISIBLE) pied.height + ui.px(8) else marges[3] + ui.px(24)
        b.visibility = View.VISIBLE; b.requestLayout()
        main.removeCallbacks(cacherMessage)
        main.postDelayed(cacherMessage, 6000)
    }

    private var bandeauMessage: TextView? = null
    private val cacherMessage = Runnable { bandeauMessage?.visibility = View.GONE }

    // ================================================================= accueil

    internal var etatOuverture: TextView? = null
    internal var boutonOuvrir: BoutonMaintenu? = null
    internal var boutonAnnuler: Button? = null

    // ================================================================= état de la porte

    /** Dernier résultat du couplage (remontré si l'écran de couplage est redessiné). */
    internal var resultatCouplageTexte: Pair<String, Boolean>? = null

    /** Écran de résultat affiché en ce moment (pour le remontrer si l'écran est redessiné). */
    internal var confirmationAffichee: Affichage? = null

    internal val cacherConfirmationRunnable = Runnable { cacherConfirmation() }

    // ================================================================= réglages (pour le praticien)

    /** Nombre d'appuis sur le numéro de version (7 = accès aux réglages avancés). */
    internal var appuisVersion = 0

    internal var avanceDebloque = false

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(code: Int, resultat: Int, retour: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(code, resultat, retour)
        if (resultat != RESULT_OK) return
        if (code == demandeSonnerie) {
            @Suppress("DEPRECATION") val u = retour?.getParcelableExtra<Uri>(android.media.RingtoneManager.EXTRA_RINGTONE_PICKED_URI) ?: return
            sonnerieChoisie(if (SonSonnette.choisir(this, u)) null else "Ce son ne peut pas être utilisé. Essaie « Ma musique ».")
        } else if (code == demandeMusique) {
            val u = retour?.data ?: return
            kotlin.concurrent.thread {
                val souci = SonSonnette.importer(applicationContext, u)
                runOnUiThread { if (!isDestroyed) sonnerieChoisie(souci) }
            }
        }
    }

    // ================================================================= voyant extérieur (SwitchBot)

    /** Recherche du SwitchBot en cours (null = aucune) : règles dans [RechercheSwitchBot]. */
    internal var rechercheBot: RechercheSwitchBot? = null

    internal var ecouteBot: EcouteBluetooth? = null
    internal var infoBot: TextView? = null

    // ================================================================= autorisations

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        permissions.forEachIndexed { i, p ->
            Porte.log("Autorisation ${p.substringAfterLast('.')} : " +
                if (grantResults.getOrNull(i) == PackageManager.PERMISSION_GRANTED) "accordée" else "REFUSÉE")
        }
        if (ecran == Ecran.AVANCE) afficherAvance()
    }

    // ================================================================= couplage

    /** Recherche en cours (null = aucune) : les règles sont dans [RechercheSerrure]. */
    internal var recherche: RechercheSerrure? = null

    internal var ecoute: EcouteBluetooth? = null
    internal val enRecherche get() = recherche != null
    internal var infoRecherche: TextView? = null
    internal var resultatCouplage: TextView? = null

    /** Code tapé, gardé si l'écran est redessiné (pliage, rotation). Effacé après usage. */
    internal var pinSaisi = ""

    /** Compte à rebours affiché pendant la recherche, jusqu'à la décision de [RechercheSerrure]. */
    internal val compteARebours = object : Runnable {
        override fun run() {
            val r = recherche ?: return
            when (val d = r.decision(SystemClock.elapsedRealtime())) {
                is RechercheSerrure.Decision.Cherche -> {
                    infoRecherche?.setTextColor(ui.p.accent)
                    infoRecherche?.text = "Recherche de la serrure… ${(d.resteMs + 999) / 1000} s"
                    main.postDelayed(this, 250)
                }
                else -> if (arreterRecherche()) conclureRecherche(d)
            }
        }
    }

    internal var champPin: EditText? = null

    companion object {
        /** L'appli est à l'écran : elle montre l'appel elle-même (voir [montrerSonnette]). */
        @Volatile var visible = false
            private set
    }
}
