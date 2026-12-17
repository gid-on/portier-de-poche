package fr.cabinet.porte.sonnette

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import fr.cabinet.porte.Affichage
import fr.cabinet.porte.Alertes
import fr.cabinet.porte.BoutonMaintenu
import fr.cabinet.porte.Coffre
import fr.cabinet.porte.Porte
import fr.cabinet.porte.Source
import fr.cabinet.porte.StyleAppel
import fr.cabinet.porte.SuiviResultats
import fr.cabinet.porte.Teinte

/**
 * La carte posée par-dessus les autres applis quand on sonne (vidéo Imou comprise) : la photo de la personne,
 * et le bouton à MAINTENIR pour lui ouvrir. C'est alors le SEUL affichage : ni bannière, ni écran d'appel.
 *
 * Elle se ferme avec la croix (« plus tard »), après l'ouverture, ou au bout de 3 minutes. Jamais sur l'écran
 * verrouillé (Android l'interdit ; l'écran d'appel s'en charge), et seulement si « Afficher par-dessus les
 * autres applis » est autorisé.
 */
// Seul le contexte de l'APPLICATION est gardé : pas de fuite d'écran.
@SuppressLint("StaticFieldLeak", "SetTextI18n")
object BulleSonnette {

    private const val DUREE_MAX_MS = 3 * 60_000L
    /** Côté des deux carrés de la carte (dp). */
    private const val COTE = 132

    private val principal = Handler(Looper.getMainLooper())
    private var vue: View? = null
    private var params: WindowManager.LayoutParams? = null
    private var bouton: BoutonMaintenu? = null
    private var ligne: TextView? = null
    private var cadre: StyleAppel.Cadre? = null
    /** La série de photos a commencé : si elle finit sans rien, on le dit. */
    private var photoAttendue = false
    private val surPhoto: (String) -> Unit = { id -> if (id == alerteId) { photoAttendue = true; majPhoto() } }
    private var appli: Context? = null
    /** L'arrivée concernée : un essai reste un essai (le moteur n'ouvre alors jamais la vraie porte). */
    private var alerteId: String? = null
    private val suivi = SuiviResultats()
    private val fermerTout = Runnable { cacher() }
    private val surPorte: (Porte.Etat) -> Unit = { e -> principal.post { montrerEtat(e) } }

    fun estAffichee() = vue != null

    /** Téléphone en cours d'utilisation : la carte suffit, aucune bannière ne doit s'afficher en plus. */
    fun suffit(c: Context) = Settings.canDrawOverlays(c) &&
        !c.getSystemService(KeyguardManager::class.java).isKeyguardLocked &&
        c.getSystemService(android.os.PowerManager::class.java).isInteractive

    /** « Plus tard » sur l'écran d'appel : la carte ne doit pas apparaître derrière lui. */
    fun ranger(c: Context) = principal.post { oublierAttente(c.applicationContext); cacher() }

    /** Nos écrans visibles en ce moment : la carte s'efface devant eux, et revient quand on passe à une autre appli. */
    private val nosEcrans = HashSet<Any>()
    private val ajuster = Runnable { vue?.visibility = if (nosEcrans.isEmpty()) View.VISIBLE else View.GONE }

    /** À appeler par chaque écran de l'appli, en arrivant et en partant (fil principal). */
    fun surNotreEcran(ecran: Any, visible: Boolean) {
        principal.removeCallbacks(ajuster)
        if (visible) { nosEcrans += ecran; ajuster.run() }
        // Passage d'un de nos écrans à l'autre : on laisse au suivant le temps d'arriver.
        else { nosEcrans -= ecran; principal.postDelayed(ajuster, 600) }
    }

    private var attente: BroadcastReceiver? = null

    /**
     * On vient de sonner : la bulle se pose toute seule, même si le praticien décroche dans Imou Life.
     * Téléphone verrouillé : Android l'interdit, elle attend le déverrouillage (3 min au plus).
     * Nos propres écrans la cachent (voir [surNotreEcran]) : ils ont déjà leur bouton.
     */
    fun surSonnerie(c: Context, id: String) {
        val a = c.applicationContext
        if (!Settings.canDrawOverlays(a)) return
        principal.post {
            oublierAttente(a)
            if (!a.getSystemService(KeyguardManager::class.java).isKeyguardLocked) {
                montrerDesQuePossible(a, id)
                return@post
            }
            cacher()      // la bulle du visiteur précédent ne doit pas réapparaître au déverrouillage
            val r = object : BroadcastReceiver() {
                override fun onReceive(x: Context, i: Intent) {
                    if (attente !== this) return
                    oublierAttente(a)
                    montrerSurVideo(a, id)
                }
            }
            attente = r
            // Annonce protégée : seul Android peut l'envoyer. « Exporté » pour l'entendre de l'interface système.
            if (Build.VERSION.SDK_INT >= 33) a.registerReceiver(r, IntentFilter(Intent.ACTION_USER_PRESENT), Context.RECEIVER_EXPORTED)
            else a.registerReceiver(r, IntentFilter(Intent.ACTION_USER_PRESENT))
            principal.postDelayed({ if (attente === r) oublierAttente(a) }, DUREE_MAX_MS)
        }
    }

    /** Le visiteur précédent est en train d'entrer (ouverture en cours) : la carte du suivant arrive juste après. */
    private fun montrerDesQuePossible(a: Context, id: String, essais: Int = 30) {
        if (!Alertes.enAttente(a, id)) return
        montrer(a, id)
        if (vue != null && alerteId != id && essais > 1) principal.postDelayed({ montrerDesQuePossible(a, id, essais - 1) }, 1_000)
    }

    private fun oublierAttente(a: Context) {
        attente?.let { r -> runCatching { a.unregisterReceiver(r) } }
        attente = null
    }

    /** La personne est entrée autrement (notre écran d'appel, « Déjà entré ») : la bulle n'a plus de raison d'être. */
    private val veiller = object : Runnable {
        override fun run() {
            val a = appli
            if (vue == null || a == null) return
            if (!reussie && alerteId != null && !Alertes.enAttente(a, alerteId)) { cacher(); if (vue == null) return }
            principal.postDelayed(this, 3_000)
        }
    }
    /** Ouverture réussie affichée : la bulle se ferme d'elle-même juste après. */
    private var reussie = false

    /**
     * Après l'ouverture d'Imou Life : le déverrouillage du téléphone peut prendre un instant (10 s au plus).
     * [enHaut] : la carte se pose en haut, pour laisser libre le bas de l'écran (le micro d'Imou).
     */
    fun montrerSurVideo(c: Context, id: String?, essais: Int = 20, enHaut: Boolean = false) {
        val a = c.applicationContext
        principal.postDelayed({
            if (id != null && !Alertes.enAttente(a, id)) return@postDelayed      // déjà entrée entre-temps
            if (a.getSystemService(KeyguardManager::class.java).isKeyguardLocked) { if (essais > 1) montrerSurVideo(a, id, essais - 1, enHaut) }
            else { montrer(a, id); if (enHaut) monter() }
        }, 600)
    }

    private fun monter() {
        val v = vue ?: return
        v.post {
            val p = params ?: return@post
            if (vue !== v) return@post
            val m = v.resources.displayMetrics
            p.y = maxOf(0, m.heightPixels - v.height - (56 * m.density).toInt())
            runCatching { appli?.getSystemService(WindowManager::class.java)?.updateViewLayout(v, p) }
        }
    }

    fun montrer(c: Context, id: String? = null) {
        val a = c.applicationContext
        if (!Settings.canDrawOverlays(a)) { Porte.log("Sonnette Imou : bulle non autorisée (réglage Android)"); return }
        if (a.getSystemService(KeyguardManager::class.java).isKeyguardLocked) return
        // Autre visiteur (ou un essai après un vrai) : la bulle est refaite, pour viser la bonne arrivée.
        if (vue != null && id != alerteId) { cacher(); if (vue != null) return }
        if (vue != null) { reinitialiser(); relancerMinuterie(); return }
        appli = a; alerteId = id
        val wm = a.getSystemService(WindowManager::class.java)
        val v = construire(a)
        if (nosEcrans.isNotEmpty()) v.visibility = View.GONE
        val d = a.resources.displayMetrics.density
        val p = WindowManager.LayoutParams(
            minOf(a.resources.displayMetrics.widthPixels - (24 * d).toInt(), (420 * d).toInt()),
            ViewGroup.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // Pas de clavier, et tout ce qui est HORS de la bulle va à l'appli Imou Life en dessous.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = (28 * d).toInt()
            title = "On sonne"
        }
        try {
            wm.addView(v, p)
        } catch (e: Exception) {
            Porte.log("Sonnette Imou : bulle refusée par Android (${e.javaClass.simpleName})"); return
        }
        vue = v; params = p
        // Elle arrive en douceur au lieu de surgir ; le bouton marche dès la première image.
        if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
            v.alpha = 0f; v.scaleX = 0.96f; v.scaleY = 0.96f
            v.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(200).setInterpolator(android.view.animation.DecelerateInterpolator(2f)).start()
        }
        suivi.dejaVu(Porte.etat)
        Porte.ecouter(surPorte)
        // Rappel d'une sonnerie ancienne : la série de photos est finie, inutile de faire patienter.
        photoAttendue = Alertes.liste(a).firstOrNull { it.id == id }?.let { System.currentTimeMillis() - it.heure > 60_000 } == true
        PhotoSonnette.ecouter(surPhoto); majPhoto(animee = false)
        relancerMinuterie()
        reussie = false
        principal.removeCallbacks(veiller); principal.postDelayed(veiller, 3_000)
        Porte.log("Sonnette Imou : carte « On sonne » affichée")
    }

    fun cacher() {
        val v = vue ?: return
        // Jamais au milieu d'une ouverture : on réessaie plus tard (le résultat doit se voir).
        if (bouton?.estAppuye == true || Porte.estOccupee()) { principal.removeCallbacks(fermerTout); principal.postDelayed(fermerTout, 5_000); return }
        principal.removeCallbacks(fermerTout); principal.removeCallbacks(veiller)
        Porte.arreterEcoute(surPorte)
        PhotoSonnette.arreterEcoute(surPhoto)
        runCatching { appli?.getSystemService(WindowManager::class.java)?.removeView(v) }
        vue = null; bouton = null; ligne = null; cadre = null; params = null
    }

    private fun relancerMinuterie() {
        principal.removeCallbacks(fermerTout)
        principal.postDelayed(fermerTout, DUREE_MAX_MS)
    }

    /**
     * Deux carrés côte à côte : la personne, et le bouton pour lui ouvrir. Toucher la photo l'agrandit ;
     * tirer la carte par le haut la déplace, pour ne pas cacher la vidéo Imou.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun construire(a: Context): View {
        val coffre = Coffre(a)
        val st = StyleAppel(a, coffre.facteurTexte)
        val essai = coffre.simulation || alerteId?.let { Alertes.estArriveeDEssai(a, it) } == true
        val col = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(st.px(18), st.px(10), st.px(18), st.px(18))
            background = st.fond(StyleAppel.FOND, 32)
            elevation = st.px(12).toFloat()
            accessibilityPaneTitle = "On sonne à la porte"
        }
        val haut = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        haut.addView(View(a).apply { background = st.fond(Color.rgb(84, 92, 91), 100) },
            LinearLayout.LayoutParams(st.px(36), st.px(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = st.px(8) })
        ligne = st.texte(consigne(), 14f, couleur = StyleAppel.DOUX).apply {
            gravity = Gravity.START; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE
        }
        haut.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL
                val titre = alerteId?.let { id -> Alertes.liste(a).firstOrNull { it.id == id }?.retard() } ?: "On sonne à la porte"
                addView(st.texte(if (essai) "On sonne · essai" else titre, 18f, gras = true).apply { gravity = Gravity.START })
                addView(ligne)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(st.icone(fr.cabinet.porte.R.drawable.ic_fermer, 48).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                contentDescription = "Fermer la carte : la personne reste en attente"
                setOnClickListener { plusTard(a) }
            })
        })
        haut.setOnTouchListener(Deplacement())
        col.addView(haut, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val b = BoutonMaintenu(a, StyleAppel.OUVRIR, COTE, coffre.facteurTexte, coffre.dureeAppui).apply {
            libelle = "Ouvrir"
            description = "Ouvrir la porte"
            sousLibelle = "Maintenir"
            surDebutAppui = { Porte.commencer(a, alerteId) }
            surAbandon = { Porte.abandonner() }
            surOuverture = { ouvrir(a) }
            surAppuiTropCourt = { ligne?.text = "Garde le doigt appuyé un instant" }
        }
        bouton = b
        col.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            if (alerteId != null) {
                val k = st.Cadre(28, petit = true)
                cadre = k
                k.vue.setOnClickListener { agrandir(a) }
                addView(k.vue, LinearLayout.LayoutParams(st.px(COTE - 8), st.px(COTE - 8)).apply { marginEnd = st.px(16) })
                majPhoto(animee = false)
            }
            addView(b)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = st.px(14) })
        return col
    }

    private fun consigne() = "Maintiens le bouton pour ouvrir"

    private fun plusTard(a: Context) {
        Porte.log("Sonnette : « Plus tard »")
        Alertes.plusTard(a, alerteId)
    }

    /** Photo touchée : l'écran d'appel, avec la photo en grand. */
    private fun agrandir(a: Context) {
        val id = alerteId ?: return
        if (Porte.estOccupee()) return
        runCatching { a.startActivity(fr.cabinet.porte.AlerteActivity.intent(a, id, Source.SONNETTE, direct = false)) }.onSuccess { cacher() }
    }

    /** Nouvelle sonnerie alors que la carte est encore là : on repart de zéro. */
    private fun reinitialiser() {
        cadre?.attendre(); majPhoto()
        ligne?.apply { text = consigne(); setTextColor(StyleAppel.DOUX) }
        bouton?.apply { libelle = "Ouvrir"; invalidate() }
        suivi.dejaVu(Porte.etat)
    }

    private fun majPhoto(animee: Boolean = true) {
        val id = alerteId ?: return
        val b = PhotoSonnette.directe(id)
        if (b != null) cadre?.montrer(b, animee) else if (!PhotoSonnette.enCours(id) && photoAttendue) cadre?.sansPhoto()
    }

    /** Tirer la carte vers le haut ou vers le bas. */
    private class Deplacement : View.OnTouchListener {
        private var depart = 0f; private var y0 = 0
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(v: View, e: android.view.MotionEvent): Boolean {
            val p = params ?: return false; val carte = vue ?: return false
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { depart = e.rawY; y0 = p.y }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val max = carte.resources.displayMetrics.heightPixels - carte.height
                    p.y = (y0 + (depart - e.rawY).toInt()).coerceIn(0, maxOf(0, max))
                    runCatching { appli?.getSystemService(WindowManager::class.java)?.updateViewLayout(carte, p) }
                }
            }
            return true
        }
    }

    private fun ouvrir(a: Context) {
        val km = a.getSystemService(KeyguardManager::class.java)
        // La bulle n'existe que téléphone déverrouillé ; s'il s'est verrouillé entre-temps, on n'ouvre pas.
        if (km.isKeyguardLocked && Coffre(a).exigerDeverrouillage) {
            Porte.abandonner(); ligne?.text = "Déverrouille d'abord le téléphone"; return
        }
        // Déjà entrée (ouverte ailleurs) : on n'ouvre pas une deuxième fois.
        if (alerteId != null && !Alertes.enAttente(a, alerteId)) { Porte.abandonner(); ligne?.text = "Cette personne est déjà entrée"; return }
        if (!Porte.ouvrir(a, alerteId, Source.SONNETTE)) ligne?.text = "Ouverture déjà en cours…"
    }

    private fun montrerEtat(e: Porte.Etat) {
        val b = bouton ?: return
        b.enCours = e is Porte.Etat.EnCours
        if (e is Porte.Etat.EnCours) {
            ligne?.text = if (e.commandeEnvoyee) "Ordre envoyé, la serrure s'ouvre…" else "Ouverture en cours…"; return
        }
        val f = suivi.nouveau(e) ?: return
        if (f.operation != Porte.Operation.OUVERTURE) return
        val res = Affichage.de(f)
        ligne?.text = fr.cabinet.porte.Ui.sansEmoji(res.ligne)   // la couleur dit déjà si c'est bon
        ligne?.setTextColor(when (res.teinte) {
            Teinte.VERT -> StyleAppel.VERT_DOUX; Teinte.ROUGE -> StyleAppel.ROUGE_DOUX
            Teinte.ORANGE -> StyleAppel.AMBRE; Teinte.GRIS -> Color.WHITE
        })
        if (res.reessayer) { b.libelle = "Réessayer"; b.invalidate() }
        res.fermerApresMs?.let {
            reussie = true
            // Seulement CETTE carte : entre-temps, celle du visiteur suivant a pu prendre sa place.
            val carte = vue
            principal.postDelayed({ if (vue === carte) cacher() }, it)
        }
    }
}
