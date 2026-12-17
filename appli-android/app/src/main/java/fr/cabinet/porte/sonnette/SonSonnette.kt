package fr.cabinet.porte.sonnette

import android.content.ContentValues
import android.content.Context
import android.media.AudioAttributes
import android.media.MediaMetadataRetriever
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import fr.cabinet.porte.Alertes
import fr.cabinet.porte.Porte
import fr.cabinet.porte.R

/**
 * Le son de la sonnette : un « ding-dong » (par défaut), une sonnerie du téléphone ou sa musique.
 *
 * Android fige le son d'un canal de notification à sa création. Chaque changement crée donc de nouveaux canaux (numéro
 * [numero]), pour les DEUX façons de sonner à la fois : téléphone verrouillé et téléphone en main.
 */
object SonSonnette {
    private const val TAILLE_MAX = 20_000_000L
    private fun p(c: Context) = c.getSharedPreferences("sonSonnette", Context.MODE_PRIVATE)
    private fun numero(c: Context) = p(c).getInt("numero", 0)
    private fun suffixe(n: Int) = if (n == 0) "" else "-$n"

    fun canalAppel(c: Context) = Alertes.CANAL_APPEL + suffixe(numero(c))
    fun canalCarte(c: Context) = Alertes.CANAL_CARTE + suffixe(numero(c))
    /** Les canaux des sons précédents, encore présents sur le téléphone : à supprimer. */
    fun anciens(c: Context, presents: List<String>): List<String> =
        presents.filter { it.startsWith(Alertes.CANAL_APPEL) && it != canalAppel(c) && it != canalCarte(c) }

    /** Android refuse le son choisi : la sonnette DOIT sonner quand même. */
    fun revenirAuSonDeLAppli(c: Context) = enregistrer(c, null, null)

    const val NOM_DEFAUT = "Ding-dong"
    private fun interne(c: Context, son: Int): Uri =
        Uri.parse("android.resource://${c.packageName}/raw/${c.resources.getResourceEntryName(son)}")
    private fun defaut(c: Context) = interne(c, R.raw.ding_dong)

    fun uri(c: Context): Uri = p(c).getString("uri", null)?.let(Uri::parse) ?: defaut(c)
    fun nom(c: Context): String = p(c).getString("nom", null) ?: NOM_DEFAUT
    fun choisi(c: Context): Uri? = p(c).getString("uri", null)?.let(Uri::parse)

    /** Le son choisi existe-t-il toujours ? Effacé du téléphone, la sonnette deviendrait muette : on revient au son de l'appli. */
    fun verifier(c: Context) {
        val u = choisi(c) ?: return
        if (lisible(c, u)) return
        Porte.log("Sonnerie choisie introuvable : retour à « $NOM_DEFAUT »")
        enregistrer(c, null, null)
    }

    private fun lisible(c: Context, u: Uri) =
        runCatching { c.contentResolver.openAssetFileDescriptor(u, "r")?.use { true } }.getOrNull() == true

    private fun enregistrer(c: Context, u: Uri?, nom: String?) {
        val ancienne = p(c).getString("copie", null)
        val e = p(c).edit().putInt("numero", numero(c) + 1)
        if (u == null) e.remove("uri").remove("nom") else e.putString("uri", u.toString()).putString("nom", nom)
        e.apply()
        // Notre copie d'une musique remplacée ne sert plus.
        if (ancienne != null && ancienne != u?.toString()) {
            runCatching { c.contentResolver.delete(Uri.parse(ancienne), null, null) }
            p(c).edit().remove("copie").apply()
        }
    }

    /** null = le son de l'appli. Renvoie false si Android refuse de lire ce son (rien n'est changé). */
    fun choisir(c: Context, u: Uri?, nom: String? = null): Boolean {
        if (u != null && !lisible(c, u)) return false
        enregistrer(c, u, if (u == null) null else nom ?: runCatching { RingtoneManager.getRingtone(c, u)?.getTitle(c) }.getOrNull() ?: "Sonnerie du téléphone")
        Alertes.creerCanal(c)
        Porte.log("Réglage : sonnerie de la sonnette changée")
        return true
    }

    /**
     * Sa musique : copiée dans les sonneries du téléphone. Sans copie, Android n'aurait pas le droit de la jouer, et elle
     * disparaîtrait avec le fichier d'origine. À appeler hors de l'écran. Renvoie le problème en clair, ou null.
     */
    fun importer(c: Context, source: Uri): String? {
        val r = c.contentResolver
        var nom = source.lastPathSegment.orEmpty().substringAfterLast('/')
        runCatching {
            r.query(source, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
                if (it.moveToFirst()) {
                    it.getString(0)?.let { n -> nom = n }
                    if (it.getLong(1) > TAILLE_MAX) return "Ce fichier est trop lourd (20 Mo au plus)"
                }
            }
        }
        val duree = runCatching {
            val m = MediaMetadataRetriever()
            try {
                m.setDataSource(c, source)
                if (m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != "yes") 0L
                else m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            } finally { m.release() }
        }.getOrDefault(0L)
        if (duree < 300) return "Ce fichier n'est pas une musique lisible"
        var copie: Uri? = null
        return try {
            val fiche = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, "Sonnette $nom")
                put(MediaStore.Audio.Media.MIME_TYPE, r.getType(source) ?: "audio/mpeg")
                put(MediaStore.Audio.Media.RELATIVE_PATH, "Ringtones/")
                put(MediaStore.Audio.Media.IS_RINGTONE, true)
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            copie = r.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), fiche) ?: return "Le téléphone a refusé la copie"
            r.openInputStream(source)!!.use { i -> r.openOutputStream(copie)!!.use { o -> i.copyTo(o) } }
            r.update(copie, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
            if (!choisir(c, copie, nom.substringBeforeLast('.'))) error("illisible")
            p(c).edit().putString("copie", copie.toString()).apply()
            null
        } catch (e: Exception) {
            copie?.let { runCatching { r.delete(it, null, null) } }
            Porte.log("Musique de la sonnette refusée (${e.javaClass.simpleName})")
            "Ce fichier n'a pas pu être copié"
        }
    }

    // ------------------------------------------------------------ durée, vibration, volume

    /** Durées proposées, sous la limite d'Android pour garder l'appli éveillée (3 min). */
    val DUREES get() = ReglesSonnette.DUREES
    fun duree(c: Context): Long = p(c).getLong("duree", 60_000L)
    fun rangDuree(c: Context) = DUREES.indexOfFirst { it.first == duree(c) }
    fun reglerDuree(c: Context, rang: Int) = p(c).edit().putLong("duree", DUREES[rang].first).apply()

    fun vibre(c: Context) = p(c).getBoolean("vibre", true)
    /** La vibration est figée dans le canal, comme le son : nouveaux canaux. */
    fun reglerVibration(c: Context, v: Boolean) {
        p(c).edit().putBoolean("vibre", v).putInt("numero", numero(c) + 1).apply()
        Alertes.creerCanal(c)
    }

    private const val FLUX = android.media.AudioManager.STREAM_NOTIFICATION
    private fun audio(c: Context) = c.getSystemService(android.media.AudioManager::class.java)
    /** Volume des notifications, en quarts : 0 = doux … 3 = maximum. */
    fun niveau(c: Context): Int = audio(c).let { ReglesSonnette.rangVolume(it.getStreamVolume(FLUX), it.getStreamMaxVolume(FLUX)) }
    /** false si Android refuse (téléphone en vibreur, en silencieux ou « Ne pas déranger »). */
    fun reglerNiveau(c: Context, rang: Int): Boolean = runCatching {
        val a = audio(c)
        if (a.ringerMode != android.media.AudioManager.RINGER_MODE_NORMAL) return false
        a.setStreamVolume(FLUX, ReglesSonnette.cranVolume(rang, a.getStreamMaxVolume(FLUX)), 0)
        niveau(c) == rang
    }.getOrDefault(false)

    // ------------------------------------------------------------ écoute
    private val principal = Handler(Looper.getMainLooper())
    private var enCours: Ringtone? = null
    private val fin = Runnable { arreter() }

    /** Fait entendre le son quelques secondes, au volume réel de la sonnette. */
    fun ecouter(c: Context) {
        arreter()
        enCours = runCatching { RingtoneManager.getRingtone(c.applicationContext, uri(c)) }.getOrNull()?.apply {
            audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build()
            runCatching { play() }.onFailure { Porte.log("Écoute du son impossible (${it.javaClass.simpleName})") }
        }
        principal.postDelayed(fin, 6_000)
    }

    fun arreter() {
        principal.removeCallbacks(fin)
        enCours?.let { runCatching { it.stop() } }
        enCours = null
    }
}

/** Les règles pures de la sonnette (sans Android), testées. */
object ReglesSonnette {
    val DUREES = listOf(20_000L to "20 s", 30_000L to "30 s", 60_000L to "1 min", 120_000L to "2 min")
    /** Cran d'Android → rang proposé (-1 = muet), et l'inverse. */
    fun rangVolume(cran: Int, max: Int) = if (cran <= 0) -1 else ((cran * 4 + max - 1) / max - 1).coerceIn(0, 3)
    fun cranVolume(rang: Int, max: Int) = maxOf(1, max * (rang + 1) / 4)
}
