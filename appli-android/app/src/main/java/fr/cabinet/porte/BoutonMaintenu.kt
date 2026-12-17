package fr.cabinet.porte

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.drawable.Drawable
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.SystemClock
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.PathInterpolator
import kotlin.math.min

/**
 * Gros bouton « maintenir pour ouvrir » : un carré très arrondi, comme les icônes du téléphone.
 *
 * Pourquoi maintenir ? Un simple appui peut ouvrir la porte par erreur (téléphone dans la poche,
 * doigt qui glisse). Il faut garder le doigt [dureeMs] : un anneau se remplit, le téléphone vibre
 * au début et à la fin. Un appui trop court affiche seulement une aide.
 *
 * Le doigt doit rester sur le bouton : s'il glisse dehors, c'est annulé.
 * Accessibilité : TalkBack, Voice Access ou Switch Access ouvrent par leur action « activer »
 * (geste volontaire, sans maintien). Les autres applis et les touches de clavier ne peuvent pas.
 */
@SuppressLint("ViewConstructor")
class BoutonMaintenu(
    context: Context,
    private val couleur: Int,
    private val diametreDp: Int,
    private val echelleTexte: Float,
    /** Durée du maintien (réglage : 500 ms « Rapide » ou 1000 ms « Normale »). */
    private val dureeMs: Long = 500L,
) : View(context) {

    var libelle = "Ouvrir"
        set(v) { field = v; texteAjuste = false; invalidate() }
    /** Le doigt vient de toucher le bouton (l'appli se connecte déjà à la serrure, sans rien commander). */
    var surDebutAppui: () -> Unit = {}
    /** Le doigt est parti avant la fin : la connexion préparée est abandonnée. */
    var surAbandon: () -> Unit = {}
    /** Un doigt maintient le bouton en ce moment (l'écran ne doit pas être reconstruit). */
    val estAppuye: Boolean get() = debutAppui != 0L
    /** Ce que lisent les lecteurs d'écran (gardé même pendant l'ouverture). */
    var description = "Ouvrir la porte"
        set(v) { field = v; if (!enCours) contentDescription = v }
    var sousLibelle: String? = "Maintenir appuyé"
    var surOuverture: () -> Unit = {}
    var surAppuiTropCourt: () -> Unit = {}

    /** Ouverture en cours : l'anneau tourne, le bouton ne réagit plus. */
    var enCours = false
        set(v) {
            field = v
            if (v) rotation.start() else rotation.cancel()
            contentDescription = if (v) "$description : ouverture en cours" else description
            invalidate()
        }

    private val dens = resources.displayMetrics.density
    private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v * echelleTexte, resources.displayMetrics)

    private val fondPeint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = couleur }
    private val anneauPeint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 7 * dens; strokeCap = Paint.Cap.ROUND; color = Color.WHITE
    }
    // Pinceaux préparés une fois (dessiner ne doit rien créer : sinon l'animation peut saccader).
    private fun pinceauTexte(taille: Float, gras: Boolean, opacite: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; alpha = opacite; textAlign = Paint.Align.CENTER; textSize = sp(taille)
        typeface = if (gras) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }
    private val petit = diametreDp < 160
    private fun dessin(id: Int): Drawable = context.getDrawable(id)!!.mutate().apply { setTint(Color.WHITE) }
    private val dessinIcone = dessin(R.drawable.ic_cadenas_ouvert)   // blanc, au-dessus du libellé
    private val dessinAttente = dessin(R.drawable.ic_horloge)
    private var tailleIcone = (if (diametreDp >= 200) 52f else if (petit) 34f else 44f) * dens * min(echelleTexte, 1.3f)
    private val peintLibelle = pinceauTexte(if (petit) 16f else 19f, true, 255)
    private val peintSous = pinceauTexte(13f, false, 255)   // blanc plein : lisible sur le bleu (5,5:1)
    // Dimensions des lignes, mesurées une fois : [haut au-dessus de la ligne de base, hauteur totale].
    private var mLibelle = peintLibelle.fontMetrics.let { floatArrayOf(-it.ascent, it.descent - it.ascent) }
    private var mSous = peintSous.fontMetrics.let { floatArrayOf(-it.ascent, it.descent - it.ascent) }
    private val cadre = RectF()
    private val contour = Path()
    private val morceau = Path()
    private val mesure = PathMeasure()
    private var contourPour = -1f

    private var progres = 0f          // 0 → 1 pendant le maintien
    private var echelle = 1f          // 1 au repos, 0,96 pendant l'appui
    private var angle = 0f            // rotation de l'anneau pendant l'ouverture
    private var debutAppui = 0L

    private val rotation = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 1000; repeatCount = ValueAnimator.INFINITE
        interpolator = null
        addUpdateListener { angle = it.animatedValue as Float; invalidate() }
    }

    init {
        isClickable = true; isFocusable = true
        contentDescription = description
        // Une appli posée par-dessus (calque transparent) ne peut pas faire maintenir ce bouton.
        filterTouchesWhenObscured = true
        // Android 14+ : seuls les VRAIS outils d'accessibilité (TalkBack, Switch Access, Voice Access)
        // peuvent agir sur ce bouton, pas une appli quelconque à qui on aurait donné « l'accessibilité ».
        if (Build.VERSION.SDK_INT >= 34) setAccessibilityDataSensitive(ACCESSIBILITY_DATA_SENSITIVE_YES)
        elevation = 8 * dens
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) {
                val r = rayon() * echelle
                o.setRoundRect((width / 2f - r).toInt(), (height / 2f - r).toInt(), (width / 2f + r).toInt(), (height / 2f + r).toInt(), r * 2 * ARRONDI)
            }
        }
    }

    /** Demi-côté du carré arrondi (laisse la place à l'ombre). */
    private fun rayon() = min(width, height) / 2f - 4 * dens

    /**
     * Le texte doit toujours tenir dans le bouton, même avec la plus grande police du téléphone
     * × « Très grand » dans l'appli : si une ligne est trop large, la taille est réduite.
     */
    private var texteAjuste = false
    private fun ajusterTexte() {
        if (texteAjuste || width == 0) return
        texteAjuste = true
        val largeurMax = rayon() * 2 * 0.80f
        for ((peint, t) in listOf(peintLibelle to libelle, peintSous to (sousLibelle ?: ""))) {
            val l = peint.measureText(t)
            if (l > largeurMax && l > 0) peint.textSize = peint.textSize * largeurMax / l
        }
        val hauteurMax = rayon() * 2 * 0.70f
        val total = tailleIcone + listOf(peintLibelle, peintSous).sumOf { it.fontMetrics.let { f -> (f.descent - f.ascent).toDouble() } }.toFloat()
        if (total > hauteurMax) {
            val k = hauteurMax / total
            tailleIcone *= k
            listOf(peintLibelle, peintSous).forEach { it.textSize = it.textSize * k }
        }
        mLibelle = peintLibelle.fontMetrics.let { floatArrayOf(-it.ascent, it.descent - it.ascent) }
        mSous = peintSous.fontMetrics.let { floatArrayOf(-it.ascent, it.descent - it.ascent) }
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        texteAjuste = false
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Le bouton grandit un peu avec la taille du texte, sans dépasser la largeur disponible.
        val voulu = (diametreDp * dens * min(echelleTexte * resources.configuration.fontScale, 1.3f)).toInt()
        val dispo = MeasureSpec.getSize(widthMeasureSpec)
        val d = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) voulu else min(voulu, dispo)
        setMeasuredDimension(d, d)
    }

    /**
     * Contour du carré arrondi, qui commence en haut au milieu et tourne dans le sens des aiguilles
     * d'une montre : l'anneau de progression le parcourt. Recalculé seulement si la taille change.
     */
    private fun preparerContour(cx: Float, cy: Float, r: Float) {
        if (r == contourPour) return
        contourPour = r
        val rc = r * 2 * ARRONDI
        cadre.set(cx - r, cy - r, cx + r, cy + r)
        contour.reset()
        contour.moveTo(cx, cadre.top)
        contour.lineTo(cadre.right - rc, cadre.top)
        contour.arcTo(cadre.right - 2 * rc, cadre.top, cadre.right, cadre.top + 2 * rc, -90f, 90f, false)
        contour.lineTo(cadre.right, cadre.bottom - rc)
        contour.arcTo(cadre.right - 2 * rc, cadre.bottom - 2 * rc, cadre.right, cadre.bottom, 0f, 90f, false)
        contour.lineTo(cadre.left + rc, cadre.bottom)
        contour.arcTo(cadre.left, cadre.bottom - 2 * rc, cadre.left + 2 * rc, cadre.bottom, 90f, 90f, false)
        contour.lineTo(cadre.left, cadre.top + rc)
        contour.arcTo(cadre.left, cadre.top, cadre.left + 2 * rc, cadre.top + 2 * rc, 180f, 90f, false)
        contour.close()
        mesure.setPath(contour, false)
    }

    /** Morceau du contour entre [debut] et [debut] + [part] (fractions de 0 à 1, peut faire le tour). */
    private fun tracer(c: Canvas, debut: Float, part: Float) {
        val l = mesure.length
        morceau.reset()
        val a = (debut % 1f) * l
        val b = a + part * l
        if (b <= l) mesure.getSegment(a, b, morceau, true)
        else { mesure.getSegment(a, l, morceau, true); mesure.getSegment(0f, b - l, morceau, true) }
        c.drawPath(morceau, anneauPeint)
    }

    override fun onDraw(c: Canvas) {
        ajusterTexte()
        val cx = width / 2f; val cy = height / 2f
        val r = rayon() * echelle
        fondPeint.alpha = if (isEnabled) 255 else 170
        val rc = r * 2 * ARRONDI
        c.drawRoundRect(cx - r, cy - r, cx + r, cy + r, rc, rc, fondPeint)

        // L'anneau suit le bord du bouton, un peu à l'intérieur.
        preparerContour(cx, cy, rayon() - 10 * dens)
        c.save()
        c.scale(echelle, echelle, cx, cy)
        if (enCours) tracer(c, angle / 360f, 0.22f)
        else if (progres > 0f) tracer(c, 0f, progres)
        c.restore()

        // icône + libellés, centrés verticalement
        val sous = if (enCours) null else sousLibelle
        val hSous = if (sous != null) mSous[1] else 0f
        val ecart = 6 * dens
        var y = cy - (tailleIcone + mLibelle[1] + hSous + ecart * (if (sous != null) 2 else 1)) / 2f
        val d = if (enCours) dessinAttente else dessinIcone
        val demi = tailleIcone / 2f
        d.setBounds((cx - demi).toInt(), y.toInt(), (cx + demi).toInt(), (y + tailleIcone).toInt())
        d.draw(c)
        y += tailleIcone + ecart
        y = ligne(c, if (enCours) "Ouverture…" else libelle, peintLibelle, mLibelle, cx, y) + ecart
        if (sous != null) ligne(c, sous, peintSous, mSous, cx, y)
    }

    /** Dessine une ligne dont le haut est en [haut] ; renvoie le bas de la ligne. */
    private fun ligne(c: Canvas, t: String, p: Paint, m: FloatArray, cx: Float, haut: Float): Float {
        c.drawText(t, cx, haut + m[0], p)
        return haut + m[1]
    }

    // ---------------------------------------------------------------- toucher

    private var ressort: ValueAnimator? = null
    private var retrait: ValueAnimator? = null

    /** Réponse immédiate au doigt. Une seule animation à la fois : la nouvelle repart d'où en était l'ancienne. */
    private fun animerEchelle(vers: Float) {
        ressort?.cancel()
        ressort = ValueAnimator.ofFloat(echelle, vers).apply {
            duration = 140; interpolator = SORTIE
            addUpdateListener { echelle = it.animatedValue as Float; invalidateOutline(); invalidate() }
            start()
        }
    }

    /** Doigt parti trop tôt : l'anneau se vide vite au lieu de disparaître d'un coup. Dessin seulement, rien n'attend. */
    private fun viderAnneau() {
        retrait?.cancel()
        retrait = ValueAnimator.ofFloat(progres, 0f).apply {
            duration = 160; interpolator = SORTIE
            addUpdateListener { progres = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    private val avance = object : Runnable {
        override fun run() {
            if (debutAppui == 0L) return
            progres = min(1f, (SystemClock.uptimeMillis() - debutAppui) / dureeMs.toFloat())
            invalidate()
            if (progres >= 1f) {
                debutAppui = 0L; progres = 0f; animerEchelle(1f)
                performHapticFeedback(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.LONG_PRESS)
                surOuverture()
            } else postOnAnimation(this)
        }
    }

    // Le toucher n'appelle pas performClick() : un simple appui ne doit PAS ouvrir.
    // performClick() reste l'action du lecteur d'écran (double appui), voir plus bas.
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!isEnabled || enCours) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                retrait?.cancel(); progres = 0f
                debutAppui = SystemClock.uptimeMillis()
                surDebutAppui()
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                animerEchelle(0.96f)
                parent?.requestDisallowInterceptTouchEvent(true)
                postOnAnimation(avance)
            }
            MotionEvent.ACTION_MOVE -> {
                // Le doigt sort du bouton (glisse, poche…) : on annule.
                val dx = kotlin.math.abs(e.x - width / 2f); val dy = kotlin.math.abs(e.y - height / 2f)
                if (debutAppui != 0L && (dx > rayon() || dy > rayon())) {
                    debutAppui = 0L; viderAnneau(); animerEchelle(1f)
                    surAbandon()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (debutAppui != 0L) {
                    val tropCourt = SystemClock.uptimeMillis() - debutAppui < dureeMs
                    debutAppui = 0L; viderAnneau(); animerEchelle(1f)
                    surAbandon()
                    if (tropCourt && e.actionMasked == MotionEvent.ACTION_UP) surAppuiTropCourt()
                }
            }
        }
        return true
    }

    /**
     * performClick n'est JAMAIS appelé par le toucher (voir onTouchEvent) : il ne vient que des
     * outils d'accessibilité (TalkBack, Voice Access, Switch Access) ou d'un clavier. Pour eux, le
     * maintien n'a pas de sens : l'action ouvre directement (ils exigent déjà un geste volontaire).
     */
    override fun performClick(): Boolean {
        super.performClick()
        if (isEnabled && !enCours) surOuverture()
        return true
    }

    /** Touches Entrée / OK d'un clavier ou d'une télécommande : ignorées (jamais d'ouverture par une touche). */
    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean =
        if (estToucheValidation(keyCode)) true else super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent): Boolean =
        if (estToucheValidation(keyCode)) true else super.onKeyUp(keyCode, event)

    private fun estToucheValidation(k: Int) = k == android.view.KeyEvent.KEYCODE_ENTER ||
        k == android.view.KeyEvent.KEYCODE_DPAD_CENTER || k == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER ||
        k == android.view.KeyEvent.KEYCODE_SPACE || k == android.view.KeyEvent.KEYCODE_BUTTON_A

    /** Annoncé comme un « bouton » par les lecteurs d'écran. */
    private companion object {
        /** Arrondi des coins, en part du côté (0,5 = cercle). */
        const val ARRONDI = 0.32f
        /** Part vite, finit en douceur. */
        val SORTIE = PathInterpolator(0.23f, 1f, 0.32f, 1f)
    }

    override fun getAccessibilityClassName(): CharSequence = android.widget.Button::class.java.name

    override fun onDetachedFromWindow() {
        rotation.cancel(); ressort?.cancel(); retrait?.cancel()
        super.onDetachedFromWindow()
    }

}
