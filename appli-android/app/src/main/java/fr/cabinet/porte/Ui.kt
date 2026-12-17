package fr.cabinet.porte

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.os.Build
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView

/**
 * Couleurs de l'appli : FIXES, jamais celles du fond d'écran. Une couleur = un sens :
 * bleu denim = ouvrir (le bouton), vert = c'est ouvert / tout va bien, rouge = échec, jaune = quelqu'un attend, orange = attention ;
 * tout le reste est neutre (gris et anthracite, comme l'écran d'appel).
 */
class Palette(val sombre: Boolean) {
    val fond = if (sombre) Color.rgb(17, 20, 20) else Color.rgb(246, 248, 247)
    val carte = if (sombre) Color.rgb(30, 35, 35) else Color.WHITE
    val tonal = if (sombre) Color.rgb(46, 52, 52) else Color.rgb(230, 235, 234)
    val bord = if (sombre) Color.rgb(62, 70, 69) else Color.rgb(215, 222, 220)
    val texte = if (sombre) Color.rgb(230, 236, 234) else Color.rgb(23, 32, 30)
    val gris = if (sombre) Color.rgb(172, 181, 179) else Color.rgb(85, 97, 94)
    /** Boutons pleins, interrupteurs allumés, liens. */
    val accent = if (sombre) Color.rgb(218, 226, 224) else Color.rgb(38, 46, 45)
    val surAccent = if (sombre) Color.rgb(23, 32, 30) else Color.WHITE

    // couleurs qui ont un sens : fixes
    /** Le bouton « Ouvrir », partout le même (texte blanc : 5,5:1). */
    val ouvrir = StyleAppel.OUVRIR
    val vert = if (sombre) Color.rgb(30, 135, 82) else Color.rgb(22, 121, 74) // texte blanc lisible (4,5:1 minimum) dans les deux modes
    val texteVert = if (sombre) Color.rgb(143, 224, 174) else Color.rgb(15, 106, 61)
    val rouge = if (sombre) Color.rgb(200, 58, 50) else Color.rgb(179, 38, 30)
    val texteRouge = if (sombre) Color.rgb(255, 180, 171) else Color.rgb(179, 38, 30)
    val vertClair = if (sombre) Color.rgb(23, 58, 40) else Color.rgb(212, 242, 223)
    val orangeClair = if (sombre) Color.rgb(62, 46, 16) else Color.rgb(255, 233, 199)
    val texteOrange = if (sombre) Color.rgb(255, 213, 148) else Color.rgb(107, 69, 0)
    val attente = if (sombre) Color.rgb(58, 49, 32) else Color.rgb(255, 244, 214)
    val bordAttente = if (sombre) Color.rgb(176, 138, 46) else Color.rgb(232, 184, 74)
}

/**
 * Briques d'écran : le « système de design » de l'appli (style Material 3 / One UI 2026).
 *  - Typographie : titre d'écran 28, titre de carte 20, texte 17, texte secondaire 15 (sp).
 *  - Grille de 8 dp : marges d'écran 20, entre cartes 12, intérieur des cartes 20.
 *  - Arrondis : 24 dp (cartes), 28 dp (grands éléments), pastilles entièrement rondes.
 *  - Icônes au trait (res/drawable/ic_*.xml), teintées : plus d'émojis dans l'interface.
 * Accessibilité : les tailles suivent la police du téléphone et le réglage de l'appli, les zones
 * à toucher font au moins 48 dp, les boutons grandissent avec leur texte.
 */
class Ui(private val a: Activity, /** taille du texte choisie dans l'appli (×1, ×1,2, ×1,4) */ val echelle: Float = 1f) {

    val p = Palette(when (Fonctions.theme(a)) {
        Fonctions.THEME_CLAIR -> false
        Fonctions.THEME_SOMBRE -> true
        else -> (a.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    })

    fun px(v: Int) = (v * a.resources.displayMetrics.density).toInt()

    /** Couleur du texte d'un résultat (règle commune : [Affichage]). */
    fun couleur(t: Teinte) = when (t) {
        Teinte.VERT -> p.texteVert; Teinte.ORANGE -> p.texteOrange; Teinte.ROUGE -> p.texteRouge; Teinte.GRIS -> p.gris
    }

    /** Police « moyenne » (500) : titres et boutons, plus moderne que le gras. */
    val moyenne: Typeface = Typeface.create(Typeface.DEFAULT, 500, false)

    fun fond(couleur: Int, rayon: Int = 24, bord: Int? = null) = GradientDrawable().apply {
        setColor(couleur); cornerRadius = px(rayon).toFloat()
        if (bord != null) setStroke(px(if (bord == p.bordAttente) 2 else 1), bord)
    }

    /** Fond qui réagit au toucher (onde), sur la forme donnée. */
    fun toucher(contenu: Drawable?, rayon: Int = 24): Drawable {
        val masque = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = px(rayon).toFloat() }
        val onde = if (p.sombre) Color.argb(40, 255, 255, 255) else Color.argb(28, 0, 0, 0)
        return RippleDrawable(ColorStateList.valueOf(onde), contenu, masque)
    }

    /** Colonne principale. Sur un grand écran (téléphone déplié), limitée à 600 dp et centrée. */
    fun colonne(): LinearLayout = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(px(20), px(4), px(20), px(48))
        val largeur = a.resources.configuration.screenWidthDp
        layoutParams = LinearLayout.LayoutParams(
            if (largeur > 600) px(600) else ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    fun texte(t: CharSequence, taille: Float = 17f, gras: Boolean = false, couleur: Int = p.texte) = TextView(a).apply {
        text = signes(t); textSize = taille * echelle; setTextColor(couleur)
        lectureSansEmoji(this, t)
        if (gras) typeface = moyenne
        setPadding(0, px(2), 0, px(2))
        setLineSpacing(0f, 1.2f)
    }

    /**
     * Les signes ✅ ❌ ⚠️ 🧪 des messages deviennent nos icônes au trait, dans la couleur de leur sens :
     * les textes restent lisibles dans le rapport, l'écran garde un seul style de dessin.
     */
    fun signes(t: CharSequence, surFonce: Boolean = p.sombre): CharSequence {
        if (!SIGNE.containsMatchIn(t)) return t
        val s = android.text.SpannableString(t)
        val c = if (surFonce == p.sombre) p else Palette(surFonce)
        val cote = (19 * echelle * a.resources.configuration.fontScale).toInt()
        for (m in SIGNE.findAll(t)) {
            val (icone, couleur) = when (m.value[0]) {
                '✅', '✓' -> R.drawable.ic_coche to c.texteVert
                '❌', '✕' -> R.drawable.ic_fermer to c.texteRouge
                '⚠' -> R.drawable.ic_attention to c.texteOrange
                '⏹' -> R.drawable.ic_fermer to c.gris
                else -> R.drawable.ic_outil to c.texteOrange
            }
            s.setSpan(android.text.style.ImageSpan(dessin(icone, couleur, cote), android.text.style.ImageSpan.ALIGN_CENTER),
                m.range.first, m.range.last + 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return s
    }

    /** Le lecteur d'écran lit le texte SANS les émojis (sinon : « calendrier », « cadenas ouvert »…). */
    private fun lectureSansEmoji(v: TextView, t: CharSequence) {
        val propre = sansEmoji(t.toString())
        if (propre != t.toString()) v.contentDescription = propre
    }

    /** Titre de carte (20 sp). */
    fun titre(t: String) = texte(t, 20f, true).apply {
        isFocusable = true
        isAccessibilityHeading = true
        setPadding(0, 0, 0, px(4))
    }

    /** Petit titre de section, au-dessus d'un groupe (« Fonctions », « Apparence »…). */
    fun section(t: String) = texte(t, 15f, true, p.accent).apply {
        isAccessibilityHeading = true
        setPadding(px(8), px(24), px(8), px(8))
    }

    private fun params(haut: Int) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        .apply { topMargin = px(haut) }

    /** Icône au trait, teintée. */
    fun dessin(id: Int, couleur: Int = p.texte, taille: Int = 24): Drawable =
        a.getDrawable(id)!!.mutate().apply { setTint(couleur); setBounds(0, 0, px(taille), px(taille)) }

    fun icone(id: Int, couleur: Int = p.texte, taille: Int = 24) = ImageView(a).apply {
        setImageDrawable(dessin(id, couleur, taille))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        layoutParams = LinearLayout.LayoutParams(px(taille), px(taille))
    }

    /** Icône dans une pastille ronde colorée (début des lignes de réglage, cartes). */
    fun pastilleIcone(id: Int, fondCouleur: Int = p.tonal, couleur: Int = p.texte, cote: Int = 40) = FrameLayout(a).apply {
        background = fond(fondCouleur, rayon = cote / 2)
        addView(icone(id, couleur, 22).apply {
            layoutParams = FrameLayout.LayoutParams(px(22), px(22), Gravity.CENTER)
        })
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        layoutParams = LinearLayout.LayoutParams(px(cote), px(cote)).apply { marginEnd = px(16) }
    }

    /** Bouton rond à icône (48 dp), pour la barre de titre. */
    fun boutonIcone(id: Int, lecture: String, couleur: Int = p.texte, fondCouleur: Int? = null, f: () -> Unit) = FrameLayout(a).apply {
        background = toucher(fondCouleur?.let { fond(it, rayon = 24) }, rayon = 24)
        addView(icone(id, couleur, 24).apply { layoutParams = FrameLayout.LayoutParams(px(24), px(24), Gravity.CENTER) })
        contentDescription = lecture
        isClickable = true; isFocusable = true
        layoutParams = LinearLayout.LayoutParams(px(48), px(48))
        setOnClickListener { f() }
    }

    /** Barre de titre (64 dp) : retour à gauche, titre, actions à droite. */
    fun barreTitre(titre: String, retour: (() -> Unit)?, vararg actions: View) = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        minimumHeight = px(64)
        setPadding(0, px(8), 0, px(8))
        if (retour != null) addView(boutonIcone(R.drawable.ic_retour, "Retour") { retour() }.apply {
            (layoutParams as LinearLayout.LayoutParams).marginEnd = px(4)
            (layoutParams as LinearLayout.LayoutParams).marginStart = -px(12)
        })
        addView(texte(titre, if (retour == null) 30f else 26f, true).apply {
            isAccessibilityHeading = true
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        actions.forEach { addView(it) }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    /**
     * Bouton plein (forme de pilule). [lecture] = ce que lit le lecteur d'écran (sans émoji).
     */
    fun bouton(t: String, couleur: Int = p.accent, hauteurMin: Int = 56, taille: Float = 17f, lecture: String? = null,
               icone: Int? = null, f: () -> Unit) =
        Button(a).apply {
            text = t; isAllCaps = false; textSize = taille * echelle
            val texteCouleur = if (couleur == p.accent) p.surAccent else Color.WHITE
            setTextColor(texteCouleur)
            typeface = moyenne
            background = toucher(fond(couleur, rayon = 100), rayon = 100)
            stateListAnimator = null
            minHeight = px(hauteurMin); minimumHeight = px(hauteurMin)
            setPadding(px(24), px(12), px(24), px(12))
            if (icone != null) { setCompoundDrawablesRelative(dessin(icone, texteCouleur, 20), null, null, null); compoundDrawablePadding = px(8) }
            layoutParams = params(12)
            if (lecture != null) contentDescription = lecture else lectureSansEmoji(this, t)
            setOnClickListener { f() }
        }

    /** Bouton « tonal » (fond doux), pour les actions secondaires. */
    fun boutonDiscret(t: String, lecture: String? = null, icone: Int? = null, f: () -> Unit) = Button(a).apply {
        text = t; isAllCaps = false; textSize = 16f * echelle; setTextColor(p.texte)
        typeface = moyenne
        background = toucher(fond(p.tonal, rayon = 100), rayon = 100)
        stateListAnimator = null
        minHeight = px(52); minimumHeight = px(52)
        setPadding(px(20), px(10), px(20), px(10))
        if (icone != null) { setCompoundDrawablesRelative(dessin(icone, p.texte, 20), null, null, null); compoundDrawablePadding = px(8) }
        layoutParams = params(8)
        if (lecture != null) contentDescription = lecture else lectureSansEmoji(this, t)
        setOnClickListener { f() }
    }

    /** Bouton texte (actions rares) ; en rouge pour ce qui efface ou oublie. */
    fun lien(t: String, danger: Boolean = false, f: () -> Unit) = TextView(a).apply {
        text = t; textSize = 16f * echelle; setTextColor(if (danger) p.texteRouge else p.accent)
        typeface = moyenne
        gravity = Gravity.CENTER
        minHeight = px(48)
        setPadding(px(16), px(12), px(16), px(12))
        background = toucher(null, rayon = 100)
        isClickable = true; isFocusable = true
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = px(8); gravity = Gravity.CENTER_HORIZONTAL }
        lectureSansEmoji(this, t)
        setOnClickListener { f() }
    }

    fun carte(couleur: Int = p.carte, bord: Int? = null) = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(px(20), px(18), px(20), px(18))
        background = fond(couleur, rayon = 24, bord = bord)
        layoutParams = params(12)
    }

    /** Groupe de lignes de réglage (une carte sans marges intérieures, lignes séparées par un filet). */
    fun groupe(): LinearLayout = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        background = fond(p.carte, rayon = 24)
        clipToOutline = true
        layoutParams = params(0)
    }

    /** Ajoute une ligne au groupe, avec un filet si ce n'est pas la première. */
    fun ajouter(g: LinearLayout, v: View) {
        if (g.childCount > 0) g.addView(View(a).apply {
            setBackgroundColor(p.bord)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { marginStart = px(72) }
        })
        g.addView(v)
    }

    /**
     * Ligne de réglage : icône, titre, explication, et à droite un interrupteur ou une flèche.
     * Toute la ligne est une seule cible (≥ 64 dp) pour le doigt et pour TalkBack.
     */
    fun ligne(icone: Int?, titre: String, sous: String? = null, droite: View? = null, couleurIcone: Int = p.texte,
              fondIcone: Int = p.tonal, f: (() -> Unit)? = null) = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        minimumHeight = px(64)
        setPadding(px(16), px(12), px(16), px(12))
        if (icone != null) addView(pastilleIcone(icone, fondIcone, couleurIcone))
        val textes = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        textes.addView(texte(titre, 17f, true))
        if (sous != null) textes.addView(texte(sous, 14f, couleur = p.gris))
        addView(textes, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (droite != null) addView(droite)
        else if (f != null) addView(icone(R.drawable.ic_chevron, p.gris, 20).apply {
            (layoutParams as LinearLayout.LayoutParams).marginStart = px(8)
        })
        if (f != null) {
            background = toucher(null, rayon = 0)
            isClickable = true; isFocusable = true
            setOnClickListener { f() }
        }
    }

    /** Interrupteur moderne (piste arrondie, pastille ronde), couleur d'accent quand il est allumé. */
    @SuppressLint("UseSwitchCompatOrMaterialCode")
    fun interrupteur(valeur: Boolean, lecture: String, f: (Boolean) -> Unit) = Switch(a).apply {
        val etats = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        trackDrawable = StateListDrawable().apply {
            addState(etats[0], GradientDrawable().apply { setColor(p.accent); cornerRadius = px(16).toFloat(); setSize(px(52), px(32)) })
            addState(etats[1], GradientDrawable().apply { setColor(p.tonal); setStroke(px(2), p.gris); cornerRadius = px(16).toFloat(); setSize(px(52), px(32)) })
        }
        thumbDrawable = StateListDrawable().apply {
            addState(etats[0], GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(p.surAccent); setStroke(px(4), Color.TRANSPARENT); setSize(px(28), px(28)) })
            addState(etats[1], GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(p.gris); setStroke(px(7), Color.TRANSPARENT); setSize(px(28), px(28)) })
        }
        switchMinWidth = px(52)
        showText = false; text = null
        isChecked = valeur
        contentDescription = lecture
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { marginStart = px(12) }
        setOnCheckedChangeListener { _, v -> f(v) }
    }

    /** Ligne avec interrupteur : toucher la ligne entière bascule l'interrupteur. */
    fun ligneInterrupteur(icone: Int, titre: String, sous: String?, valeur: Boolean, f: (Boolean) -> Unit): LinearLayout {
        val sw = interrupteur(valeur, titre, f).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        return ligne(icone, titre, sous, sw) { sw.toggle() }.apply {
            // TalkBack lit « titre, explication, activé » comme un seul interrupteur.
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = Switch::class.java.name
                    info.isCheckable = true; info.isChecked = sw.isChecked
                }
            }
        }
    }

    /** Choix exclusif en segments (48 dp), coche devant l'option choisie. */
    fun segments(options: List<String>, choisi: Int, lecture: String, f: (Int) -> Unit) = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL
        isBaselineAligned = false   // textes de tailles différentes : sinon les pastilles se décalent et sont coupées
        background = fond(p.carte, rayon = 100, bord = p.bord)
        setPadding(px(4), px(4), px(4), px(4))
        layoutParams = params(8)
        options.forEachIndexed { i, t ->
            val actif = i == choisi
            addView(TextView(a).apply {
                text = t; textSize = 16f * echelle; gravity = Gravity.CENTER
                typeface = moyenne
                setTextColor(if (actif) p.surAccent else p.texte)
                background = toucher(if (actif) fond(p.accent, rayon = 100) else null, rayon = 100)
                if (actif) { setCompoundDrawablesRelative(dessin(R.drawable.ic_coche, p.surAccent, 18), null, null, null); compoundDrawablePadding = px(6) }
                minHeight = px(48)
                setPadding(px(8), px(8), px(8), px(8))
                // Toujours sur une ligne : en grand texte, la police rétrécit un peu au lieu de couper le mot.
                maxLines = 1
                setAutoSizeTextTypeUniformWithConfiguration(10, (16 * echelle).toInt().coerceAtLeast(11), 1, android.util.TypedValue.COMPLEX_UNIT_SP)
                isSelected = actif; isClickable = true; isFocusable = true
                contentDescription = "$lecture : $t"
                if (Build.VERSION.SDK_INT >= 30) stateDescription = if (actif) "choisi" else "non choisi"
                setOnClickListener { if (!actif) f(i) }
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
        }
    }

    /** Pastille d'état (« Serrure prête », « Alertes actives ») avec icône ; touchable si [f]. */
    fun puce(icone: Int, t: String, fondCouleur: Int, couleur: Int, f: (() -> Unit)? = null) = TextView(a).apply {
        text = t; textSize = 14f * echelle; setTextColor(couleur); typeface = moyenne
        gravity = Gravity.CENTER_VERTICAL
        setCompoundDrawablesRelative(dessin(icone, couleur, 18), null, null, null); compoundDrawablePadding = px(6)
        background = if (f != null) toucher(fond(fondCouleur, rayon = 100), rayon = 100) else fond(fondCouleur, rayon = 100)
        minHeight = px(if (f != null) 48 else 40)
        setPadding(px(14), px(8), px(16), px(8))
        if (f != null) { isClickable = true; isFocusable = true; setOnClickListener { f() } }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { marginEnd = px(8); bottomMargin = px(8) }
    }

    fun espace(h: Int) = View(a).apply { layoutParams = LinearLayout.LayoutParams(1, px(h)) }

    companion object {
        private val EMOJI = Regex("[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{2B00}-\\x{2BFF}\\x{FE0F}\\x{200D}\\x{20E3}]")

        private val SIGNE = Regex("(?:[✅✓❌✕⚠⏹]|🧪)\\x{FE0F}?")

        /** Texte sans émojis ni espaces en trop (règle pure, testée). */
        fun sansEmoji(t: String): String = EMOJI.replace(t, "").replace(Regex(" {2,}"), " ").trim()
    }
}
