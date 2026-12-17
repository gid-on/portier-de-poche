package fr.cabinet.porte

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView

/**
 * Le style commun à l'écran d'appel et à la carte posée par-dessus les autres applis : fond anthracite,
 * texte blanc, et le bleu denim réservé à UNE chose, ouvrir la porte.
 */
class StyleAppel(private val c: Context, val echelle: Float) {
    private val d = c.resources.displayMetrics.density
    fun px(v: Int) = (v * d).toInt()

    fun texte(t: String, taille: Float, gras: Boolean = false, couleur: Int = Color.WHITE) = TextView(c).apply {
        text = t; textSize = taille * echelle; setTextColor(couleur)
        gravity = Gravity.CENTER; if (gras) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    fun fond(couleur: Int, rayon: Int) = GradientDrawable().apply { setColor(couleur); cornerRadius = px(rayon).toFloat() }

    /** Étiquette discrète : on voit toujours que la vraie porte ne bougera pas. */
    fun essai(t: String) = texte(t, 13f, couleur = AMBRE).apply {
        background = fond(SURFACE, 100); setPadding(px(14), px(6), px(14), px(6))
    }

    /** Bouton rond secondaire, avec son nom dessous (comme sur un appel). */
    fun rond(icone: Int, nom: String, taille: Int = 60, f: () -> Unit): View = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
        isClickable = true; isFocusable = true; contentDescription = nom
        addView(icone(icone, taille).apply { isDuplicateParentStateEnabled = true })
        addView(texte(nom, 14f, couleur = DOUX).apply { setPadding(0, px(8), 0, 0); minLines = 2; gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL })
        setOnClickListener { f() }
    }

    fun icone(icone: Int, taille: Int): ImageView = ImageView(c).apply {
        setImageResource(icone); imageTintList = ColorStateList.valueOf(Color.WHITE)
        scaleType = ImageView.ScaleType.FIT_CENTER
        val marge = px(taille * 30 / 100); setPadding(marge, marge, marge, marge)
        background = RippleDrawable(ColorStateList.valueOf(Color.argb(60, 255, 255, 255)), fond(SURFACE, 100), null)
        layoutParams = LinearLayout.LayoutParams(px(taille), px(taille))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Le cadre de la photo : sa place est prête dès le début, rien ne bouge quand elle arrive. */
    inner class Cadre(rayon: Int, petit: Boolean) {
        private val image = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0f }
        private val roue = ProgressBar(c).apply { indeterminateTintList = ColorStateList.valueOf(DOUX) }
        private val mot = texte("Photo en cours…", if (petit) 12f else 15f, couleur = DOUX)
        private val attente = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(px(6), 0, px(6), 0)
            addView(roue, LinearLayout.LayoutParams(px(if (petit) 24 else 32), px(if (petit) 24 else 32)))
            addView(mot.apply { setPadding(0, px(if (petit) 8 else 12), 0, 0) })
        }
        val vue = FrameLayout(c).apply {
            background = fond(SURFACE, rayon); clipToOutline = true
            contentDescription = "Photo en cours"
            val plein = { FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT) }
            addView(attente, plein()); addView(image, plein())
        }
        val vide get() = image.drawable == null

        fun montrer(b: android.graphics.Bitmap, anime: Boolean = true) {
            val premiere = vide
            image.setImageBitmap(b); attente.visibility = View.GONE
            vue.contentDescription = "Photo de la personne à la porte"
            if (premiere && anime) image.animate().alpha(1f).setDuration(250).start() else image.alpha = 1f
        }

        fun attendre() { image.setImageDrawable(null); image.alpha = 0f; roue.visibility = View.VISIBLE; mot.text = "Photo en cours…"; vue.contentDescription = "Photo en cours"; attente.visibility = View.VISIBLE }
        fun sansPhoto() { if (!vide) return; roue.visibility = View.GONE; mot.text = "Pas de photo"; vue.contentDescription = "Pas de photo"; attente.visibility = View.VISIBLE }
    }

    companion object {
        val FOND = Color.rgb(17, 20, 20)
        val SURFACE = Color.rgb(38, 43, 43)
        val DOUX = Color.rgb(172, 181, 179)
        /** Bleu denim : réservé au bouton « Ouvrir ». */
        val OUVRIR = Color.rgb(59, 108, 158)
        val AMBRE = Color.rgb(240, 198, 125)
        val ROUGE_DOUX = Color.rgb(255, 180, 171)
        val VERT_DOUX = Color.rgb(143, 224, 174)
    }
}
