package fr.cabinet.porte

import android.annotation.SuppressLint
import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import fr.cabinet.porte.sonnette.PhotoSonnette

/**
 * Écran « Quelqu'un attend », comme un appel entrant. Il s'ouvre :
 *  - tout seul, en plein écran, quand un visiteur arrive (même téléphone verrouillé) ;
 *  - quand on touche « Ouvrir la porte » dans la notification.
 *
 * Règles :
 *  - pour ouvrir, il faut MAINTENIR le bouton, et le téléphone doit être déverrouillé
 *    (Android demande l'empreinte ou le code) ;
 *  - exception choisie par le praticien dans les Réglages (« Ouvrir directement depuis la
 *    notification ») : le bouton de la notification ouvre sans maintien, mais SEULEMENT si le
 *    téléphone est déjà déverrouillé et que la personne attend encore ;
 *  - tant que le téléphone est verrouillé, le NOM du visiteur n'est pas affiché.
 * Cet écran n'est pas « exporté » : seules les notifications de l'appli peuvent l'ouvrir.
 */
@SuppressLint("SetTextI18n") // appli en français uniquement
class AlerteActivity : Activity() {

    private var alerteId: String? = null
        set(v) { field = v; if (v != null) Alertes.noterMontree(v) }
    private var source = Source.ECRAN_ALERTE
    private val km by lazy { getSystemService(KeyguardManager::class.java) }
    private val poche by lazy { Poche(this) }
    private val surAlerte: () -> Unit = { runOnUiThread {
        if (!Porte.estOccupee() && bouton?.estAppuye != true) {
            // Nouveau visiteur pendant que l'écran est ouvert : il prend la place du précédent.
            val nouveau = Alertes.aMontrer(this)
            if (nouveau != null) { alerteId = nouveau.id; source = Source.ECRAN_ALERTE; afficher(); garderAllume() }
            else if (!Alertes.enAttente(this, alerteId)) finish()
        }
    } }
    /** Texte sous le bouton (aide, résultat quand on ouvre depuis l'écran verrouillé). */
    private var indice: TextView? = null
    private var bouton: BoutonMaintenu? = null
    /** Sonnette : le cadre de la photo, rempli dès qu'elle arrive. */
    private var cadre: StyleAppel.Cadre? = null
    private val surPhoto: (String) -> Unit = { id -> if (id == alerteId) majPhoto(id) }
    private val suivi = SuiviResultats()
    /** Ouverture lancée depuis CET écran, téléphone verrouillé (réglage « sans déverrouillage »). */
    private var ouvertureIci = false
    private val surPorte: (Porte.Etat) -> Unit = { e -> runOnUiThread { montrerEtat(e) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        Securite.proteger(this)
        traiter(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // La porte s'ouvre pour le visiteur précédent : on garde son résultat à l'écran, le suivant s'affiche juste après.
        if (ouvertureIci && Porte.estOccupee() && !intent.getBooleanExtra(Alertes.EXTRA_DIRECT, false)) return
        traiter(intent)
    }

    /** Plier / déplier le Flip, rotation, police : l'écran est redessiné à la bonne taille. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        afficher()
    }

    /**
     * À chaque retour à l'écran (rallumage, verrouillage, déverrouillage) on redessine selon l'état
     * RÉEL du verrouillage : le nom n'apparaît jamais sur l'écran verrouillé.
     */
    override fun onResume() {
        super.onResume()
        visible = true
        poche.surveiller()
        fr.cabinet.porte.sonnette.BulleSonnette.surNotreEcran(this, true)
        PhotoSonnette.ecouter(surPhoto)
        Alertes.ecouter(this, surAlerte)
        Porte.ecouter(surPorte)
        if (!Porte.estOccupee() && alerteId != null) afficher()
        surAlerte()
        garderAllume()
        if (Alertes.enAttente(this, alerteId) && !Alertes.estArriveeDEssai(this, alerteId)) Porte.preparerSonnette(this)
    }

    override fun onPause() {
        visible = false
        poche.arreter()
        fr.cabinet.porte.sonnette.BulleSonnette.surNotreEcran(this, false)
        PhotoSonnette.arreterEcoute(surPhoto)
        Alertes.arreterEcoute(this, surAlerte)
        Porte.arreterEcoute(surPorte)
        super.onPause()
    }

    private val eteindre = Runnable { window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }

    /** Tant que ça sonne, l'écran ne s'éteint pas (le téléphone l'éteint sinon au bout de quelques secondes). */
    private fun garderAllume() {
        val a = Alertes.liste(this).firstOrNull { it.id == alerteId && !it.ouverte && it.motif == "sonnette" } ?: return
        val duree = maxOf(45_000L, fr.cabinet.porte.sonnette.SonSonnette.duree(this) + 15_000L)
        val reste = duree - (System.currentTimeMillis() - a.heure)
        if (reste !in 1..duree) return
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.apply { removeCallbacks(eteindre); postDelayed(eteindre, reste) }
    }

    /** Bouton de volume pendant la sonnerie : elle se tait, comme pour un appel. L'alerte reste affichée. */
    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        val volume = keyCode == android.view.KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP
        return (volume && Alertes.calmer(this, alerteId)) || super.onKeyDown(keyCode, event)
    }

    private fun traiter(i: Intent?) {
        alerteId = i?.getStringExtra(Alertes.EXTRA_ID)
        source = runCatching { Source.valueOf(i?.getStringExtra(Alertes.EXTRA_SOURCE) ?: "") }.getOrDefault(Source.ECRAN_ALERTE)
        val direct = i?.getBooleanExtra(Alertes.EXTRA_DIRECT, false) == true
        i?.removeExtra(Alertes.EXTRA_DIRECT)     // un ordre direct ne sert qu'une fois

        if (!Alertes.enAttente(this, alerteId)) {
            Toast.makeText(this, "Plus personne n'attend pour cette alerte", Toast.LENGTH_LONG).show()
            finish(); return
        }
        // Ouverture directe : réglage choisi + téléphone déverrouillé + personne encore là.
        if (direct && Coffre(this).ouvertureDirecteNotification && !km.isKeyguardLocked) {
            Porte.log("Ouverture directe depuis la notification")
            lancerOuverture()
            return
        }
        afficher()
    }

    private fun afficher() {
        val a = Alertes.liste(this).firstOrNull { it.id == alerteId && !it.ouverte } ?: run {
            // Il est entré : le visiteur suivant, s'il y en a un, prend sa place.
            val suivant = Alertes.aMontrer(this) ?: run { finish(); return }
            alerteId = suivant.id; source = Source.ECRAN_ALERTE
            suivant
        }
        val coffre = Coffre(this)
        val st = StyleAppel(this, coffre.facteurTexte)
        val verrouille = km.isKeyguardLocked
        val ecran = resources.configuration
        val bas = ecran.screenHeightDp < 560      // écran externe du Flip, ou paysage

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(st.px(24), st.px(if (bas) 12 else 28), st.px(24), st.px(if (bas) 16 else 36))
        }
        fun marge(haut: Int, largeur: Int = ViewGroup.LayoutParams.WRAP_CONTENT) =
            LinearLayout.LayoutParams(largeur, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = st.px(haut) }
        fun ressort() = View(this).also { col.addView(it, LinearLayout.LayoutParams(1, 0, 1f)) }

        // 1. Qui, en une ligne.
        if (coffre.simulation || a.essai) col.addView(st.essai("Essai · la vraie porte ne bougera pas"), marge(0))
        val qui = if (verrouille || a.sansNom) a.texteAnonyme.substringBefore(" ·") else a.nomAffiche
        col.addView(st.texte(qui, if (bas) 22f else 28f, gras = true).apply {
            // Nom très long : deux lignes au plus, pour que « Ouvrir » reste à l'écran (le nom entier est sur l'accueil).
            maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
        }, marge(if (bas) 8 else 18))
        val detail = listOfNotNull(
            a.retard(),
            a.motifTexte.takeIf { !a.sansNom },
            if (verrouille && !a.sansNom) "nom visible après déverrouillage" else if (a.motif == "sonnette") null else "à la porte",
        ).joinToString(" · ")
        if (detail.isNotEmpty()) col.addView(st.texte(detail, 16f, couleur = StyleAppel.DOUX), marge(6))

        // 2. Voir la personne.
        cadre = null
        // Normalement déjà lancé à la réception de l'alerte ; sans effet s'il est en cours ou trop tard.
        if (a.motif == "sonnette" && (a.essai || Serveur.estRelie(this)) && PhotoSonnette.directe(a.id) == null) PhotoSonnette.suivre(this, a)
        if (a.motif == "sonnette") {
            // La photo de la sonnette est carrée : le cadre aussi. Sa taille ne change jamais, le bouton ne bouge pas.
            val cote = minOf(ecran.screenWidthDp - 48, ecran.screenHeightDp * (if (bas) 38 else 44) / 100, 420)
            val k = st.Cadre(28, petit = false)
            cadre = k
            PhotoSonnette.directe(a.id)?.let { k.montrer(it, anime = false) }
            col.addView(k.vue, LinearLayout.LayoutParams(st.px(cote), st.px(cote)).apply { topMargin = st.px(if (bas) 10 else 24) })
            majPhoto(a.id)
        } else {
            ressort()
            val cote = if (bas) 72 else 120
            col.addView(st.icone(a.icone, cote), LinearLayout.LayoutParams(st.px(cote), st.px(cote)).apply { topMargin = st.px(12) })
        }
        ressort()

        // 3. Agir : ouvrir au milieu, sous le pouce ; le reste de chaque côté.
        indice = st.texte(if (verrouille && codeExige()) "Ton empreinte sera demandée" else "", 15f, couleur = StyleAppel.DOUX).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE
            minHeight = st.px(24)
        }
        col.addView(indice, marge(12, ViewGroup.LayoutParams.MATCH_PARENT))
        val bouton = BoutonMaintenu(this, StyleAppel.OUVRIR, if (bas) 124 else 148, st.echelle, coffre.dureeAppui).apply {
            libelle = "Ouvrir"
            description = "Ouvrir la porte"
            surOuverture = { ouvrir() }
            surDebutAppui = { Porte.commencer(this@AlerteActivity, alerteId) }
            surAbandon = { Porte.abandonner() }
            surAppuiTropCourt = { indice?.text = "Garde le doigt appuyé un instant" }
        }
        this.bouton = bouton
        val plusTard = st.rond(R.drawable.ic_horloge, if (Fonctions.rappel(this)) "Rappel\ndans 3 min" else "Plus tard") {
            Alertes.plusTard(this, alerteId)
            finish()
        }
        // Sonnette : on parle à la personne dans Imou Life (notre appli n'a pas de micro), et le nom du bouton le dit.
        val video = if (a.motif == "sonnette") st.rond(R.drawable.ic_micro, "Parler\nvia Imou") { voirVideo() }.apply { contentDescription = "Parler à la personne, dans l'appli Imou Life" }
            else View(this)
        col.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(plusTard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(bouton)
            addView(video, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }, marge(8, ViewGroup.LayoutParams.MATCH_PARENT))

        // Tout défile : rien ne sort de l'écran, même en paysage ou avec une très grande police.
        val defile = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(StyleAppel.FOND)
            addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            setOnApplyWindowInsetsListener { v, ins ->
                val (haut, dessous) = if (Build.VERSION.SDK_INT >= 30)
                    ins.getInsets(WindowInsets.Type.systemBars()).let { it.top to it.bottom }
                else @Suppress("DEPRECATION") (ins.systemWindowInsetTop to ins.systemWindowInsetBottom)
                v.setPadding(0, haut, 0, dessous); ins
            }
        }
        setContentView(defile)
        // Fond sombre : icônes de la barre du haut (heure, batterie) en CLAIR, même en thème clair.
        if (Build.VERSION.SDK_INT >= 30) try {
            window.insetsController?.setSystemBarsAppearance(0,
                android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
        } catch (_: Exception) { }
    }

    /** Nouvelle photo en direct, ou fin de la série sans photo. */
    private fun majPhoto(id: String) {
        val b = PhotoSonnette.directe(id)
        if (b != null) cadre?.montrer(b)
        else if (!PhotoSonnette.enCours(id)) cadre?.sansPhoto()
    }

    /** Imou Life s'ouvre derrière l'écran verrouillé : on demande d'abord le déverrouillage. */
    private fun voirVideo() {
        Alertes.calmer(this, alerteId)
        val lancer = {
            // Notre bouton « Entrer » se pose par-dessus la vidéo (si le praticien l'a autorisé dans les réglages).
            if (PhotoSonnette.ouvrirImou(this)) fr.cabinet.porte.sonnette.BulleSonnette.montrerSurVideo(this, alerteId, enHaut = true)
            else
                Toast.makeText(this, "L'appli Imou Life n'est pas installée", Toast.LENGTH_LONG).show()
        }
        if (km.isKeyguardLocked) km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() { lancer() }
        }) else lancer()
    }

    /** Empreinte ou code à demander ? Non si cette personne vient de sonner et que le téléphone n'est pas dans la poche. */
    private fun codeExige(): Boolean {
        val c = Coffre(this)
        return c.exigerDeverrouillage && (poche.couvert || !(c.sansCodeSonnette && Alertes.vientDeSonner(this, alerteId)))
    }

    /** Déverrouillage du téléphone d'abord (si le réglage l'exige), puis ouverture. */
    private fun ouvrir() {
        if (km.isKeyguardLocked && codeExige()) {
            if (poche.couvert) Porte.log("Code demandé : capteur de poche couvert")
            km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() { lancerOuverture() }
                override fun onDismissCancelled() { Porte.abandonner() }
                override fun onDismissError() { Porte.abandonner() }
            })
        } else lancerOuverture()
    }

    /**
     * Téléphone déverrouillé : l'accueil de l'appli montre le résultat (grand écran coloré).
     * Téléphone verrouillé (réglage « sans déverrouillage ») : le résultat s'affiche ICI.
     */
    private fun lancerOuverture() {
        val verrouille = km.isKeyguardLocked
        if (verrouille && codeExige()) { Porte.abandonner(); afficher(); return }   // jamais : déverrouillage exigé
        if (!Alertes.enAttente(this, alerteId)) { Porte.abandonner(); finish(); return }
        Alertes.calmer(this, alerteId)   // il a répondu : la sonnerie s'arrête tout de suite
        suivi.dejaVu(Porte.etat)
        // Avant d'ouvrir : un refus immédiat du moteur doit s'afficher ICI.
        ouvertureIci = verrouille
        if (!Porte.ouvrir(this, alerteId, source)) { ouvertureIci = false; indice?.text = "La porte s'ouvre déjà…"; return }
        if (verrouille) return
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }

    /** Résultat affiché sur cet écran (ouverture depuis l'écran verrouillé). */
    private fun montrerEtat(e: Porte.Etat) {
        if (!ouvertureIci) return
        val b = bouton ?: return
        b.enCours = e is Porte.Etat.EnCours
        if (e is Porte.Etat.EnCours) { indice?.text = if (e.commandeEnvoyee) "Ordre envoyé, la serrure s'ouvre…" else "Ouverture en cours…"; return }
        val f = suivi.nouveau(e) ?: return
        if (f.operation != Porte.Operation.OUVERTURE) return
        ouvertureIci = false
        val a = Affichage.de(f)
        indice?.text = Ui.sansEmoji(a.ligne)
        a.fermerApresMs?.let { Handler(Looper.getMainLooper()).postDelayed({ surAlerte(); if (!Alertes.enAttente(this, alerteId)) finish() }, it) }
        if (a.reessayer) { b.libelle = "Réessayer"; b.invalidate() }
    }

    companion object {
        /** L'écran d'appel est devant les yeux du praticien (il montre la photo lui-même). */
        @Volatile var visible = false
            private set


        fun intent(c: Context, id: String, source: Source, direct: Boolean) = Intent(c, AlerteActivity::class.java)
            .putExtra(Alertes.EXTRA_ID, id)
            .putExtra(Alertes.EXTRA_SOURCE, source.name)
            .putExtra(Alertes.EXTRA_DIRECT, direct)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
    }
}
