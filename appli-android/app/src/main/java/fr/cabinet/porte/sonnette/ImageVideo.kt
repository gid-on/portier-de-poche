package fr.cabinet.porte.sonnette

import android.graphics.Bitmap
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import androidx.annotation.WorkerThread
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/**
 * UNE photo tirée de la vidéo de la sonnette (la sonnette refuse la capture directe : constaté lors des essais).
 *
 * Le serveur ouvre la vidéo d'Imou à la sonnerie et donne son adresse https temporaire. On télécharge un seul
 * petit morceau, on en garde une image, et le serveur coupe. Rien n'est écrit sur le téléphone : tout reste en mémoire.
 */
object ImageVideo {

    private const val MORCEAU_MAX = 8 * 1024 * 1024
    private const val LISTE_MAX = 64 * 1024

    /** Un morceau en direct peut ne jamais finir : au-delà, on garde ce qui est arrivé. */
    private const val MORCEAU_MS = 7_000L
    /** Une demande de plus tant qu'Imou ne répond pas (voir [course]). */
    private const val CADENCE_LISTE_MS = 400L
    private const val CADENCE_MORCEAU_MS = 400L
    /** Le lecteur vidéo d'Android peut rester bloqué : au-delà, on l'abandonne. */
    private const val LECTURE_MS = 5_000L

    /** Où on en est (pour le journal, si ça bloque) : jamais d'adresse. */
    @Volatile var etape = ""
        private set
    /** Déroulé daté de la dernière tentative (codes, tailles, formats), pour le journal. */
    val trace: String get() = carnets.map { it.texte }.filter { it.isNotEmpty() }.joinToString(" / ")
    private val carnets = java.util.concurrent.CopyOnWriteArrayList<Carnet>()

    private class Carnet(private val nom: String) {
        private val debut = System.currentTimeMillis()
        private val notes = ArrayList<String>()
        private var derniere = ""
        @Volatile var texte = ""
            private set
        @Synchronized fun noter(t: String) {
            if (t == derniere || notes.size >= 12) return
            derniere = t
            notes += "%.1fs %s".format(java.util.Locale.ROOT, (System.currentTimeMillis() - debut) / 1000.0, t)
            texte = nom + " : " + notes.joinToString(", ")
        }
    }

    /** Les adresses données par le serveur : [petite] (la voie éprouvée) et [hd], la même en grand. */
    class Adresses(val petite: String, val hd: String)

    /** Une image arrivée. [finale] : cette recherche-là est terminée ; sinon une image mieux réglée va suivre. */
    private class Arrivee(val belle: Boolean, val image: Result<Bitmap>, val finale: Boolean)

    /** La toute première image est parfois blanche (la caméra se réveille) : temps laissé à la suivante. */
    private const val SUITE_MS = 7_000L

    /** Une fois la petite image affichée, la belle a encore ce temps pour arriver. */
    private const val BONUS_HD_MS = 6_000L

    /**
     * La petite image et la belle sont cherchées EN MÊME TEMPS : la première arrivée est donnée aussitôt à [surImage],
     * et la belle remplace la petite. Si la belle échoue, on garde la petite : jamais moins bien qu'avant.
     */
    @WorkerThread
    fun meilleure(a: Adresses, fin: Long, surImage: (Bitmap, Boolean) -> Unit): Bitmap {
        val stop = java.util.concurrent.atomic.AtomicBoolean()
        val arrivees = java.util.concurrent.LinkedBlockingQueue<Arrivee>()
        carnets.clear()
        fun chercher(belle: Boolean, f: () -> Bitmap) {
            Thread({ arrivees.add(Arrivee(belle, runCatching(f), true)) }, if (belle) "photo-hd" else "photo-petite").apply { isDaemon = true; start() }
        }
        var attendues = 0
        if (a.hd.isNotEmpty() && a.hd != a.petite) {
            attendues++
            val c = Carnet("HD").also { carnets += it }
            chercher(true) { prendre(a.hd, fin, c, stop, cadenceMorceau = 1_200L) { b -> arrivees.add(Arrivee(true, Result.success(b), false)) } }
        }
        if (a.petite.isNotEmpty()) {
            attendues++
            val c = Carnet("petite").also { carnets += it }
            chercher(false) { prendre(a.petite, fin, c, stop) }
        }
        var gardee: Bitmap? = null
        var belleVue = false
        var raison = "la vidéo n'est pas arrivée à temps"
        var limite = fin
        try {
            while (attendues > 0) {
                val r = arrivees.poll(maxOf(0L, limite - System.currentTimeMillis()), java.util.concurrent.TimeUnit.MILLISECONDS) ?: break
                if (r.finale) attendues--
                r.image.onSuccess {
                    if (belleVue && !r.belle) return@onSuccess   // la petite n'efface jamais la belle
                    if (it !== gardee) surImage(it, r.belle)
                    gardee = it
                    if (r.belle && r.finale) return it
                    belleVue = r.belle
                    limite = minOf(fin, System.currentTimeMillis() + if (r.belle) SUITE_MS + 1_000L else BONUS_HD_MS)
                }.onFailure { raison = motif(it as? Exception ?: RuntimeException(it.javaClass.simpleName)) }
            }
            return gardee ?: error(raison)
        } finally {
            stop.set(true)
        }
    }

    /** Écran d'erreur envoyé par Imou à la place de la vidéo (constaté lors des essais) : presque tout noir. */
    internal const val PART_NOIRE_MAX = 95   // l'écran d'erreur est noir à 98 % ; une entrée la nuit l'est moins
    fun partNoire(b: Bitmap): Int {
        var noirs = 0; var total = 0
        for (y in 0 until 40) for (x in 0 until 40) {
            val p = b.getPixel(x * (b.width - 1) / 39, y * (b.height - 1) / 39)
            total++
            if (maxOf((p shr 16) and 255, (p shr 8) and 255, p and 255) < 24) noirs++
        }
        return noirs * 100 / total
    }

    /** Part de l'image où l'on ne voit rien : points brûlés (blancs) ou noirs, en %. */
    private fun partPerdue(b: Bitmap): Int {
        var blancs = 0; var total = 0
        for (y in 0 until 40) for (x in 0 until 40) {
            val p = b.getPixel(x * (b.width - 1) / 39, y * (b.height - 1) / 39)
            total++
            if (minOf((p shr 16) and 255, (p shr 8) and 255, p and 255) > 244) blancs++
        }
        return blancs * 100 / total + partNoire(b)
    }

    /** La seconde image, mieux réglée, est préférée, sauf si on y voit nettement moins. */
    internal fun secondeMeilleure(perdu1: Int, perdu2: Int) = perdu2 <= perdu1 + 10

    /** Une liste de lecture HLS : ses morceaux, son éventuel en-tête commun, ou l'adresse d'une autre liste. */
    data class Liste(val morceaux: List<String>, val entete: String?, val autreListe: String?, val chiffree: Boolean)

    /** Lecture pure (testée) : les adresses relatives sont complétées à partir de [adresse]. */
    fun lireListe(texte: String, adresse: String): Liste {
        val lignes = texte.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        fun complete(u: String) = URI(adresse).resolve(u).toString()
        val liens = lignes.filter { !it.startsWith("#") }.map(::complete)
        val deListes = lignes.any { it.startsWith("#EXT-X-STREAM-INF") }
        val entete = lignes.firstOrNull { it.startsWith("#EXT-X-MAP") }?.let { Regex("URI=\"([^\"]+)\"").find(it)?.groupValues?.get(1) }
        return Liste(
            morceaux = if (deListes) emptyList() else liens,
            entete = entete?.let(::complete),
            autreListe = if (deListes) liens.firstOrNull() else null,
            chiffree = lignes.any { it.startsWith("#EXT-X-KEY") && !it.contains("METHOD=NONE") },
        )
    }

    /** Attend le premier morceau lisible, jusqu'à [fin] (heure du téléphone). Erreur expliquée si rien n'arrive. */
    @WorkerThread
    private fun prendre(adresse: String, fin: Long, carnet: Carnet, stop: java.util.concurrent.atomic.AtomicBoolean, cadenceMorceau: Long = CADENCE_MORCEAU_MS, dAbord: ((Bitmap) -> Unit)? = null): Bitmap {
        var enAvance = true   // lire l'image dès le début du morceau ; au premier échec, retour au morceau entier
        var liste = adresse
        var raison = "la vidéo n'est pas arrivée à temps"
        val vus = HashSet<String>()
        val debutMs = System.currentTimeMillis()
        fun noter(texte: String) = carnet.noter(texte)
        var listes = 0
        var limite = fin
        var premiere: Bitmap? = null
        /** Rend l'image à garder, ou null s'il faut encore attendre la suivante. */
        fun choisir(b: Bitmap): Bitmap? {
            val p = premiere
            if (p != null) return if (secondeMeilleure(partPerdue(p), partPerdue(b))) b else p
            if (dAbord == null) return b
            premiere = b
            dAbord(b)
            limite = minOf(fin, System.currentTimeMillis() + SUITE_MS)
            return null
        }
        while (System.currentTimeMillis() < limite && !stop.get()) {
            try {
                etape = "liste ${listes + 1}"
                val ici = liste
                val l = course(1, CADENCE_LISTE_MS, limite - System.currentTimeMillis(), 30,
                    demande = { lireListe(String(telecharger(ici, LISTE_MAX)), ici) },
                    bon = { it.chiffree || it.autreListe != null || it.morceaux.any { m -> m !in vus } },
                    echec = { raison = motif(it); noter(raison) }) ?: continue
                listes++
                noter("liste ${l.morceaux.size}" + (if (l.autreListe != null) " vers autre" else "") + (if (l.chiffree) " chiffrée" else ""))
                check(!l.chiffree) { "vidéo chiffrée" }
                if (l.autreListe != null && l.autreListe != liste) { liste = l.autreListe; continue }
                // Les plus anciens : le dernier annoncé n'est pas encore prêt chez Imou (constaté lors des essais).
                // Trois à la fois, le premier arrivé gagne ; un morceau raté est redemandé au tour suivant.
                val choix = l.morceaux.filter { it !in vus }.take(3)
                if (choix.isNotEmpty()) {
                    etape = "téléchargement d'un morceau"
                    val debut = l.entete?.let { telecharger(it, MORCEAU_MAX) } ?: ByteArray(0)
                    val gagnant = java.util.concurrent.atomic.AtomicReference<String?>()
                    val fini = java.util.concurrent.atomic.AtomicBoolean()
                    val (m, recus, cle) = try { course(choix.size, cadenceMorceau, minOf(MORCEAU_MS, maxOf(1L, limite - System.currentTimeMillis())), 12,
                        demande = { n ->
                            val t0 = System.currentTimeMillis()
                            var premier = 0L
                            var trouvee: DebutMorceau.ImageCle? = null
                            val lu = telecharger(choix[n % choix.size], MORCEAU_MAX) { octets, taille ->
                                if (premier == 0L) premier = System.currentTimeMillis() - t0
                                if (enAvance && l.entete == null) trouvee = DebutMorceau.chercher(octets(), taille)
                                trouvee != null || fini.get() || stop.get()
                            }
                            Triple(choix[n % choix.size], lu, trouvee)
                                .also { gagnant.compareAndSet(null, "demande ${n + 1}, début $premier ms, " + (if (trouvee != null) "image à " else "entier à ") + "${System.currentTimeMillis() - t0} ms") }
                        },
                        bon = { it.second.isNotEmpty() },
                        echec = { raison = motif(it); noter(raison) }) } finally { fini.set(true) } ?: error("morceau pas arrivé")
                    if (cle != null) {
                        etape = "lecture du début d'un morceau"
                        noter("${recus.size / 1024} ko (${gagnant.get()})")
                        val b = limite({ raison = "début de morceau illisible, $it"; noter(it) }) { DebutMorceau.decoder(cle) }
                        val noir = b?.let(::partNoire) ?: 100
                        if (b != null) noter("image ${b.width}x${b.height} noire à $noir %, perdue à ${partPerdue(b)} %")
                        if (b != null && noir < PART_NOIRE_MAX) {
                            choisir(b)?.let { return it }
                            vus += l.morceaux.take(l.morceaux.indexOf(m) + 1)   // la suivante viendra d'un morceau plus récent
                            continue
                        }
                        enAvance = false
                        continue
                    }
                    vus += m
                    val octets = debut + recus
                    val recu = "morceau de ${octets.size / 1024} ko à ${(System.currentTimeMillis() - debutMs) / 1000} s"
                    etape = "lecture d'un $recu"
                    noter("${octets.size / 1024} ko (${gagnant.get()})")
                    val b = imageLimitee(octets) { raison = "$recu illisible, $it"; noter(it) }
                    if (b != null) {
                        val noir = partNoire(b)
                        noter("image ${b.width}x${b.height} noire à $noir %, perdue à ${partPerdue(b)} %")
                        if (noir < PART_NOIRE_MAX) { choisir(b)?.let { return it }; continue }
                        raison = "écran noir d'Imou"
                    }
                    continue
                }
            } catch (e: Exception) {
                raison = motif(e)
                noter(raison)
            }
            Thread.sleep(200)
        }
        premiere?.let { return it }
        error("$raison, $listes liste(s), ${vus.size} morceau(x)")
    }

    /**
     * Course : lance [depart] demandes, puis une de plus toutes les [cadence] ms tant qu'aucune n'a donné un résultat
     * [bon], et rend le premier. Imou laisse souvent la toute première demande sans réponse alors que la suivante
     * répond aussitôt (mesuré lors des essais : 7 s perdues). null si rien n'arrive avant [delai] ms.
     */
    internal fun <T : Any> course(depart: Int, cadence: Long, delai: Long, max: Int, demande: (Int) -> T, bon: (T) -> Boolean, echec: (Exception) -> Unit = {}): T? {
        val fils = java.util.concurrent.Executors.newCachedThreadPool { Thread(it, "imou-course").apply { isDaemon = true } }
        val arrivees = java.util.concurrent.LinkedBlockingQueue<Result<T>>()
        val fin = System.nanoTime() + delai * 1_000_000
        var lancees = 0; var recues = 0
        fun lancer() { val n = lancees++; fils.execute { arrivees.add(runCatching { demande(n) }) } }
        try {
            repeat(minOf(depart, max)) { lancer() }
            var prochaine = System.nanoTime() + cadence * 1_000_000
            while (System.nanoTime() < fin && (recues < lancees || lancees < max)) {
                val limite = if (lancees < max) minOf(fin, prochaine) else fin
                val r = arrivees.poll(maxOf(1L, limite - System.nanoTime()), java.util.concurrent.TimeUnit.NANOSECONDS)
                if (r != null) {
                    recues++
                    r.onSuccess { if (bon(it)) return it }.onFailure { echec(it as? Exception ?: RuntimeException(it.javaClass.simpleName)) }
                }
                if (lancees < max && System.nanoTime() >= prochaine) { lancer(); prochaine = System.nanoTime() + cadence * 1_000_000 }
            }
            return null
        } finally { fils.shutdownNow() }
    }

    private fun imageLimitee(octets: ByteArray, echec: (String) -> Unit): Bitmap? {
        var raison = "sans raison"
        return limite({ echec(if (it == "sans image") raison else it) }) { image(octets) { raison = it } }
    }

    /** Sur un fil à part, abandonné s'il ne répond pas : le visiteur suivant aura quand même sa photo. */
    private fun limite(echec: (String) -> Unit, lire: () -> Bitmap?): Bitmap? {
        val reponse = java.util.concurrent.atomic.AtomicReference<Result<Bitmap?>?>()
        val t = Thread({ reponse.set(runCatching(lire)) }, "image-video").apply { isDaemon = true; start() }
        t.join(LECTURE_MS)
        val r = reponse.get() ?: run { echec("lecteur bloqué"); return null }
        return r.getOrNull().also { if (it == null) echec(r.exceptionOrNull()?.javaClass?.simpleName ?: "sans image") }
    }

    private fun image(octets: ByteArray, echec: (String) -> Unit): Bitmap? {
        val lecteur = MediaMetadataRetriever()
        var connu = "non reconnu"
        return try {
            lecteur.setDataSource(EnMemoire(octets))
            val duree = lecteur.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            connu = "${lecteur.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)} ${duree} ms, vidéo ${lecteur.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)}"
            val b = (if (duree > 400) lecteur.getFrameAtTime((duree - 200) * 1000, MediaMetadataRetriever.OPTION_CLOSEST) else null)
                ?: lecteur.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: lecteur.frameAtTime
            if (b == null) echec(pistes(octets) + " [" + connu + "]")
            b
        } catch (e: RuntimeException) { echec(pistes(octets) + " [" + connu + ", " + e.javaClass.simpleName + "]"); null } finally { runCatching { lecteur.release() } }
    }

    /** Pour le journal : ce qu'Android voit dans le morceau (formats seulement). */
    private fun pistes(octets: ByteArray): String {
        val x = android.media.MediaExtractor()
        return runCatching {
            x.setDataSource(EnMemoire(octets))
            (0 until x.trackCount).joinToString("+") { i ->
                val f = x.getTrackFormat(i)
                f.getString(android.media.MediaFormat.KEY_MIME) + if (f.containsKey("width")) " ${f.getInteger("width")}x${f.getInteger("height")}" else ""
            }.ifEmpty { "aucune piste" }
        }.getOrElse { "pistes : " + it.javaClass.simpleName }.also { x.release() }
    }

    private class EnMemoire(private val octets: ByteArray) : MediaDataSource() {
        override fun getSize() = octets.size.toLong()
        override fun readAt(position: Long, tampon: ByteArray, debut: Int, taille: Int): Int {
            if (position >= octets.size) return -1
            val n = minOf(taille.toLong(), octets.size - position).toInt()
            System.arraycopy(octets, position.toInt(), tampon, debut, n)
            return n
        }
        override fun close() {}
    }

    /** Jamais d'adresse au journal (elle contient le numéro de la sonnette). */
    private fun motif(e: Exception) = e.message?.takeIf { '/' !in it && it.length <= 60 } ?: e.javaClass.simpleName

    /** [assez] reçoit ce qui est déjà arrivé, et dit si on peut s'arrêter là. */
    private fun telecharger(adresse: String, max: Int, assez: ((() -> ByteArray, Int) -> Boolean)? = null): ByteArray {
        require(adresse.startsWith("https://")) { "adresse non sécurisée" }
        val cx = URL(adresse).openConnection() as HttpURLConnection
        var complet = false   // lu jusqu'au bout : la connexion sert pour la demande suivante (gain de temps)
        try {
            cx.connectTimeout = 5_000; cx.readTimeout = 7_000; cx.useCaches = false
            val fin = System.currentTimeMillis() + MORCEAU_MS
            check(cx.responseCode in 200..299) { "vidéo : Imou a répondu ${cx.responseCode}" }
            return cx.inputStream.use { entree ->
                val sortie = ByteArrayOutputStream()
                val bloc = ByteArray(16 * 1024)
                while (true) {
                    if (System.currentTimeMillis() > fin) break
                    val n = try { entree.read(bloc) } catch (e: java.net.SocketTimeoutException) { if (sortie.size() == 0) throw e else break }
                    if (n < 0) { complet = true; break }
                    sortie.write(bloc, 0, n)
                    require(sortie.size() <= max) { "morceau de vidéo trop lourd" }
                    if (assez != null && assez({ sortie.toByteArray() }, sortie.size())) break
                }
                sortie.toByteArray()
            }
        } finally { if (!complet) cx.disconnect() }
    }
}
