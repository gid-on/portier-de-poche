package fr.cabinet.porte

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Enregistreur de plantage.
 *
 * Démarré par Android AVANT tout le reste de l'appli (y compris Firebase) : si l'appli plante,
 * l'erreur exacte est écrite dans un petit fichier, puis Android ferme l'appli comme d'habitude.
 * Plantage AU DÉMARRAGE : au lancement suivant, [MainActivity] affiche un écran tout simple (sans
 * rien de notre interface, qui pourrait être la cause) avec un bouton « Copier le rapport ».
 * Plantage PENDANT L'UTILISATION : l'appli redémarre normalement et l'accueil montre un petit
 * bandeau discret (l'ouverture de la porte reste accessible tout de suite).
 * Le rapport ne contient aucun nom de visiteur : seulement l'endroit du code qui a planté (les
 * messages d'erreur, qui pourraient contenir des données, ne sont gardés que pour les erreurs
 * produites par Android lui-même).
 */
class GardePlantage : ContentProvider() {

    override fun onCreate(): Boolean {
        val c = context ?: return true
        val precedent = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { fil, e ->
            try { enregistrer(c, e, fil.name) } catch (_: Throwable) { }
            precedent?.uncaughtException(fil, e)
        }
        return true
    }

    override fun query(u: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?) = null
    override fun getType(u: Uri): String? = null
    override fun insert(u: Uri, v: ContentValues?): Uri? = null
    override fun delete(u: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0

    companion object {
        private fun fichier(c: Context) = File(c.filesDir, "plantage.txt")
        private const val AU_DEMARRAGE = "· au démarrage"

        /** Vrai pendant l'ouverture de l'écran principal (posé par MainActivity). */
        @Volatile var enDemarrage = false

        /** Erreurs produites par la machine Java / Android : leur message ne contient pas de données. */
        private val MESSAGE_SUR = setOf(
            "java.lang.NullPointerException", "java.lang.ClassCastException", "java.lang.ArithmeticException",
            "java.lang.ArrayIndexOutOfBoundsException", "java.lang.StringIndexOutOfBoundsException",
            "java.lang.IndexOutOfBoundsException", "java.lang.OutOfMemoryError", "java.lang.StackOverflowError",
            "java.lang.NoSuchMethodError", "java.lang.NoClassDefFoundError", "android.view.WindowManager\$BadTokenException",
        )

        /** Pile d'appels SANS les messages d'erreur (sauf ceux, sûrs, d'Android). */
        fun traceSansDonnees(e: Throwable): String = buildString {
            var t: Throwable? = e
            var n = 0
            while (t != null && n < 6) {
                if (n > 0) append("Caused by: ")
                append(t.javaClass.name)
                if (t.javaClass.name in MESSAGE_SUR && t.message != null) append(": ").append(t.message!!.take(300))
                append('\n')
                t.stackTrace.take(if (n == 0) 40 else 15).forEach { append("\tat ").append(it).append('\n') }
                t = t.cause.takeIf { it !== t }
                n++
            }
        }

        fun enregistrer(c: Context, e: Throwable, ou: String, demarrage: Boolean = enDemarrage) {
            val trace = traceSansDonnees(e)
            val version = try { c.packageManager.getPackageInfo(c.packageName, 0).versionName } catch (_: Exception) { "?" }
            fichier(c).writeText(
                "PLANTAGE ${SimpleDateFormat("dd/MM HH:mm:ss", Locale.FRANCE).format(Date())} · fil $ou" +
                (if (demarrage) " $AU_DEMARRAGE" else " · pendant l'utilisation") + "\n" +
                "Appli ${c.packageName} $version · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · " +
                "${Build.MANUFACTURER} ${Build.MODEL}\n---\n" + trace.take(12_000))
        }

        /** Dernier plantage, sauf s'il date d'avant la dernière mise à jour de l'appli (déjà corrigé). */
        fun dernier(c: Context): String? {
            val f = fichier(c).takeIf { it.exists() } ?: return null
            val miseAJour = try { c.packageManager.getPackageInfo(c.packageName, 0).lastUpdateTime } catch (_: Exception) { 0L }
            if (f.lastModified() < miseAJour) { f.delete(); return null }
            return f.readText()
        }
        fun oublier(c: Context) { fichier(c).delete() }
        private fun auDemarrage(rapport: String) = rapport.lineSequence().firstOrNull()?.contains(AU_DEMARRAGE) == true

        /** Plantage pendant l'utilisation (pas au démarrage), à signaler discrètement sur l'accueil. */
        fun pendantUtilisation(c: Context): String? = dernier(c)?.takeIf { !auDemarrage(it) }

        fun copier(c: Context, rapport: String) =
            (c.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("plantage", rapport))

        /**
         * Écran de secours : uniquement des éléments Android de base. Renvoie true s'il est affiché
         * (l'appli ne démarre alors pas normalement, pour ne pas replanter en boucle).
         */
        fun afficherSiPlantage(a: Activity): Boolean {
            val rapport = dernier(a)?.takeIf { auDemarrage(it) } ?: return false
            val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 120, 40, 40) }
            col.addView(TextView(a).apply {
                text = "L'appli s'est fermée par erreur"; textSize = 24f
            })
            col.addView(TextView(a).apply {
                text = "Appuie sur « Copier le rapport » et envoie-le à la personne qui a installé l'appli (il ne contient aucun nom de visiteur). " +
                    "Ensuite, « Relancer l'appli »."
                textSize = 17f; setPadding(0, 24, 0, 24)
            })
            col.addView(Button(a).apply {
                text = "Copier le rapport"; textSize = 18f; isAllCaps = false
                setOnClickListener {
                    copier(a, rapport)
                    text = "Copié : colle-le dans un message"
                }
            })
            col.addView(Button(a).apply {
                text = "Relancer l'appli"; textSize = 18f; isAllCaps = false
                setOnClickListener { oublier(a); a.recreate() }
            })
            col.addView(TextView(a).apply { text = rapport; textSize = 11f; setPadding(0, 24, 0, 0); setTextIsSelectable(true) })
            a.setContentView(ScrollView(a).apply {
                addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            })
            return true
        }
    }
}
