package fr.cabinet.porte.sonnette

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import fr.cabinet.porte.Alerte
import fr.cabinet.porte.Alertes
import fr.cabinet.porte.Porte
import fr.cabinet.porte.Serveur

/**
 * La photo du visiteur : à la sonnerie, le serveur ouvre la vidéo d'Imou quelques secondes et donne son adresse https
 * temporaire ; le téléphone en tire UNE image (voir ImageVideo), puis le serveur coupe. L'image reste en mémoire,
 * jamais enregistrée. (La sonnette refuse la capture directe, et la photo qu'Imou annonce n'est jamais déposée :
 * constaté lors des essais.) Si ça échoue : pas de photo, et l'ouverture marche quand même.
 */
object PhotoSonnette {

    /** L'appli Imou Life (Google Play). */
    private const val PAQUET_IMOU = "com.mm.android.smartlifeiot"
    private const val COTE_MAX = 1024
    private val principal = Handler(Looper.getMainLooper())

    /** Une fausse sonnerie en dessine plusieurs ; Imou n'en donne qu'une par appui. */
    private const val PHOTOS_MAX = 6
    /** Au-delà, on n'attend plus la photo. */
    private const val DUREE_PHOTOS = 40_000L
    private const val PAUSE_PHOTO = 2_000L
    /** Réponse du serveur tant qu'Imou n'a pas donné la vidéo (identique à celle de cloudflare-worker.js). */
    private const val VIDEO_EN_COURS = "Imou ouvre la vidéo"
    private val ID_SERVEUR = Regex("[0-9a-f]{32}")
    private const val COTE_NOTIF = 640
    /** Dernière photo en direct, avec l'alerte à laquelle elle appartient (en mémoire seulement). */
    @Volatile private var direct: Pair<String, Bitmap>? = null
    /** Alerte dont on suit les photos en ce moment. */
    @Volatile private var serie: String? = null
    private val ecouteurs = java.util.concurrent.CopyOnWriteArrayList<(String) -> Unit>()

    fun directe(alerteId: String): Bitmap? = direct?.takeIf { it.first == alerteId }?.second
    fun enCours(alerteId: String): Boolean = serie == alerteId
    /** La même, réduite : une image trop lourde peut faire refuser la notification par Android. */
    fun pourNotification(alerteId: String): Bitmap? = directe(alerteId)?.let { b ->
        val grand = maxOf(b.width, b.height)
        if (grand <= COTE_NOTIF) b
        else Bitmap.createScaledBitmap(b, maxOf(1, b.width * COTE_NOTIF / grand), maxOf(1, b.height * COTE_NOTIF / grand), true)
    }
    /** Prévenu (sur l'écran) à chaque photo, et à la fin de la série. */
    fun ecouter(f: (String) -> Unit) { if (f !in ecouteurs) ecouteurs += f }
    fun arreterEcoute(f: (String) -> Unit) { ecouteurs -= f }

    /**
     * Demande des photos en direct DÈS la réception de l'alerte, écran ouvert ou non : elles vont sur l'écran
     * d'appel ET dans la notification. Une seule série à la fois. Renvoie un signal : 1re photo, ou fin de la série.
     */
    @Synchronized
    fun suivre(c: Context, a: Alerte): java.util.concurrent.CountDownLatch {
        val signal = java.util.concurrent.CountDownLatch(1)
        if (serie == a.id || a.ouverte || System.currentTimeMillis() - a.heure !in 0..DUREE_PHOTOS) { signal.countDown(); return signal }
        serie = a.id
        val appli = c.applicationContext
        // Garde-fou : une série coincée est notée, et n'empêche pas la photo du visiteur suivant.
        principal.postDelayed({
            if (serie == a.id) {
                JournalSonnette.photo(appli, a.id, "photo bloquée à l'étape : ${ImageVideo.etape}")
                synchronized(this) { if (serie == a.id) serie = null }
                signal.countDown()
                ecouteurs.forEach { it(a.id) }
            }
        }, DUREE_PHOTOS + 15_000L)
        // Fil à part pour chaque série : elle dure jusqu'à 40 s et ne doit rien bloquer d'autre.
        kotlin.concurrent.thread(isDaemon = true, name = "photo-sonnette") {
            val erreurs = LinkedHashSet<String>()   // chaque raison une seule fois, pour le journal
            var derniereErreur = ""
            var debutVideo = 0L
            var recues = 0
            var n = 0
            // Fausse sonnerie faite sur ce téléphone : image dessinée. « Essai complet » par le serveur : vraie photo.
            val dessin = a.essai && !ID_SERVEUR.matches(a.id)
            val voulues = if (dessin) PHOTOS_MAX else 1
            while (serie == a.id && recues < voulues && System.currentTimeMillis() - a.heure < DUREE_PHOTOS && Alertes.enAttente(appli, a.id)) {
                n++
                val temps = ArrayList<String>()   // heure d'arrivée de chaque image, pour le journal
                val b = runCatching {
                    when {
                        dessin -> { Thread.sleep(1_000); photoDEssai(n) }
                        else -> {
                            val adresse = Serveur.videoSonnette(appli)
                            if (debutVideo == 0L) debutVideo = System.currentTimeMillis() - a.heure
                            reduire(ImageVideo.meilleure(adresse, minOf(a.heure + DUREE_PHOTOS, System.currentTimeMillis() + 20_000L)) { image, belle ->
                                temps += (if (belle) "HD" else "petite") + " %.1f s".format(java.util.Locale.ROOT, (System.currentTimeMillis() - a.heure) / 1000.0)
                                if (serie == a.id) montrer(appli, a.id, reduire(image), signal)
                            })
                                .also { Serveur.imou(appli, "photo-finie") { _, _ -> } }   // le serveur coupe la vidéo tout de suite
                        }
                    }
                }
                    .onFailure { derniereErreur = it.message ?: it.javaClass.simpleName; if (erreurs.size < 4) erreurs += derniereErreur }.getOrNull()
                if (b != null && serie == a.id) {
                    if (dessin) montrer(appli, a.id, b, signal)
                    if (recues++ == 0) {
                        Porte.log("Sonnette : 1re photo ${(System.currentTimeMillis() - a.heure) / 1000} s après l'alerte")
                        JournalSonnette.photo(appli, a.id, "photo ${temps.joinToString(", ")} après [vidéo demandée à ${debutVideo / 100 / 10.0}s : ${ImageVideo.trace}]")
                    }
                }
                // Échecs répétés : on insiste moins vite, jusqu'à la photo de fin d'appel.
                if (recues < voulues) Thread.sleep(when {
                    // Le serveur est en train d'ouvrir la vidéo : on redemande vite.
                    recues == 0 && !dessin && n < 16 && derniereErreur == VIDEO_EN_COURS -> 400L
                    recues == 0 && n > 3 -> 3_000L
                    else -> PAUSE_PHOTO
                })
            }
            if (recues == 0) {
                Porte.log("Sonnette : pas de photo en direct (${erreurs.joinToString(" ; ")})")
                JournalSonnette.photo(appli, a.id, "pas de photo (${erreurs.joinToString(" ; ")}) [${ImageVideo.trace}]")
            }
            synchronized(this) { if (serie == a.id) serie = null }
            signal.countDown()
            principal.post { ecouteurs.forEach { it(a.id) } }
        }
        return signal
    }

    /** Affiche cette image partout. La notification n'est reposée qu'à la première : la reposer peut refaire sonner. */
    private fun montrer(appli: Context, id: String, b: Bitmap, signal: java.util.concurrent.CountDownLatch) {
        val premiere = direct?.first != id
        direct = id to b
        if (premiere) Alertes.photoArrivee(appli, id)
        signal.countDown()
        principal.post { ecouteurs.forEach { it(id) } }
    }

    /** Image dessinée sur place pour la fausse sonnerie : prouve que l'affichage marche, sans la sonnette. */
    private fun photoDEssai(n: Int): Bitmap {
        val b = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888)
        val toile = android.graphics.Canvas(b)
        toile.drawColor(android.graphics.Color.rgb(70, 110, 160))
        val encre = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE; textAlign = android.graphics.Paint.Align.CENTER }
        toile.drawCircle(320f, 170f, 70f, encre)
        toile.drawRoundRect(200f, 255f, 440f, 400f, 60f, 60f, encre)
        toile.drawText("PHOTO D'ESSAI n° $n", 320f, 455f, encre.apply { textSize = 40f })
        return b
    }

    private fun reduire(b: Bitmap): Bitmap {
        val grand = maxOf(b.width, b.height)
        return if (grand <= COTE_MAX) b
        else Bitmap.createScaledBitmap(b, maxOf(1, b.width * COTE_MAX / grand), maxOf(1, b.height * COTE_MAX / grand), true)
    }

    /** Ouvre l'appli Imou Life (vidéo en direct, parler à la personne). false si elle n'est pas installée. */
    fun ouvrirImou(c: Context): Boolean = runCatching {
        val i = c.packageManager.getLaunchIntentForPackage(PAQUET_IMOU) ?: return false
        // La vidéo réveille la sonnette : le serveur doit savoir que ce n'est pas un visiteur.
        if (Serveur.estRelie(c)) Serveur.imou(c, "video") { _, _ -> }
        c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        Porte.log("Sonnette : vidéo Imou ouverte")
        true
    }.getOrDefault(false)
}

/**
 * Les dernières sonneries vues par CE téléphone (heure, délai depuis l'envoi du serveur, photo) : affichées
 * dans « Voir les dernières sonneries », pour savoir si un retard vient d'Imou, du réseau ou de l'appli.
 */
object JournalSonnette {
    private const val MAX = 5
    private fun p(c: Context) = c.getSharedPreferences("journalSonnette", Context.MODE_PRIVATE)
    private fun lire(c: Context) = (p(c).getString("lignes", "") ?: "").split("\n").filter { it.isNotBlank() }

    @Synchronized
    fun recue(c: Context, a: Alerte, envoi: Long) {
        val m = System.currentTimeMillis()
        val heure = java.text.SimpleDateFormat("dd/MM HH:mm:ss", java.util.Locale.FRANCE).format(java.util.Date(m))
        val freins = Alertes.freins(c).joinToString(", ")
        val ligne = "${a.id}|$heure${if (a.essai) " · 🧪 essai" else ""} · reçue ${(m - envoi) / 1000} s après l'envoi" +
            if (freins.isEmpty()) "" else " · ⚠️ $freins"
        p(c).edit().putString("lignes", (listOf(ligne) + lire(c)).take(MAX).joinToString("\n")).apply()
    }

    @Synchronized
    fun photo(c: Context, id: String, texte: String) {
        val propre = texte.replace(Regex("[\\n|]"), " ").take(900)
        p(c).edit().putString("lignes", lire(c).joinToString("\n") { if (it.startsWith("$id|")) "$it · $propre" else it }).apply()
    }

    fun lignes(c: Context): List<String> = lire(c).map { it.substringAfter("|") }
}
