package fr.cabinet.porte

import android.app.Activity
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.widget.ImageView
import android.widget.LinearLayout

/**
 * Version de TEST seulement : les deux icônes et le widget, pour les voir sans les poser.
 * D'abord trois dessins (au repos, quelqu'un attend, étroit), puis deux VRAIS widgets (large, étroit) si la pose est autorisée.
 */
class ApercuActivity : Activity() {
    private val hote by lazy { AppWidgetHost(applicationContext, 1) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.rgb(120, 130, 140)); setPadding((20 * d).toInt(), (80 * d).toInt(), (20 * d).toInt(), 0) }
        fun place(largeur: Int) = LinearLayout.LayoutParams((largeur * d).toInt(), (76 * d).toInt()).apply { topMargin = (20 * d).toInt() }
        col.addView(LinearLayout(this).apply {
            listOf(R.mipmap.ic_launcher, R.mipmap.ic_ouvrir).forEach { i ->
                addView(ImageView(this@ApercuActivity).apply { setImageResource(i) }, LinearLayout.LayoutParams((72 * d).toInt(), (72 * d).toInt()).apply { marginEnd = (24 * d).toInt() })
            }
        })
        for ((largeur, attend) in listOf(320 to false, 320 to true, 200 to false)) {
            val v = Widgets.vue(this, etroit = largeur < 270)
            if (attend) {
                v.setTextViewText(R.id.etat, "Serrure prête"); v.setTextViewText(R.id.attente, "Quelqu'un attend à la porte")
                v.setInt(android.R.id.background, "setBackgroundResource", R.drawable.widget_fond_attente)
            }
            col.addView(v.apply(this, col), place(largeur))
        }
        if (Build.VERSION.SDK_INT >= 31) {
            val m = AppWidgetManager.getInstance(this)
            hote.deleteHost()
            for (largeur in listOf(320, 200)) {
                val id = hote.allocateAppWidgetId()
                if (!m.bindAppWidgetIdIfAllowed(id, ComponentName(this, WidgetPorte::class.java))) break
                val vue = hote.createView(applicationContext, id, m.getAppWidgetInfo(id))
                vue.setPadding(0, 0, 0, 0)
                vue.updateAppWidgetSize(Bundle(), listOf(SizeF(largeur.toFloat(), 76f)))
                col.addView(vue, place(largeur))
            }
        }
        setContentView(col)
    }

    override fun onStart() { super.onStart(); hote.startListening() }
    override fun onStop() { hote.stopListening(); super.onStop() }
}
