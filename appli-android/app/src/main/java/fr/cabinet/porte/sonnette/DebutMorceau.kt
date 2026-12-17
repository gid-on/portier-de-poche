package fr.cabinet.porte.sonnette

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.media.Image
import android.media.MediaCodec
import android.media.MediaFormat
import androidx.annotation.WorkerThread
import java.io.ByteArrayOutputStream

/**
 * Tire la première image complète (« image clé ») du DÉBUT d'un morceau de vidéo, pendant qu'il arrive encore :
 * Imou envoie les morceaux en direct, à la vitesse où la sonnette filme (3 à 4 s, constaté lors des essais).
 */
object DebutMorceau {

    private const val PAQUET = 188

    /** Une image clé et ce qu'il faut au décodeur du téléphone pour la lire. */
    class ImageCle(val format: String, val entetes: List<ByteArray>, val donnees: ByteArray, val largeur: Int, val hauteur: Int)

    /**
     * Première image clé COMPLÈTE d'un début de morceau (format MPEG-TS), null si elle n'est pas encore toute là.
     * Lecture pure (testée). L'image est complète quand l'image suivante commence.
     */
    fun chercher(octets: ByteArray, taille: Int = octets.size): ImageCle? {
        var tables = -1; var video = -1; var hevc = false
        var courante: ByteArrayOutputStream? = null
        var p = 0
        while (p + PAQUET <= taille) {
            if (octets[p].toInt() != 0x47) return null   // pas du MPEG-TS : l'ancienne méthode s'en charge
            val debut = octets[p + 1].toInt() and 0x40 != 0
            val pid = entier(octets, p + 1, 2) and 0x1fff
            val options = (octets[p + 3].toInt() shr 4) and 3
            var i = p + 4
            val fin = p + PAQUET
            p = fin
            if (options and 1 == 0) continue
            if (options and 2 != 0) i += 1 + (octets[i].toInt() and 255)
            if (i >= fin) continue
            when {
                pid == 0 && debut && tables < 0 -> {
                    var t = i + 1 + (octets[i].toInt() and 255) + 8
                    while (t + 4 <= fin && tables < 0) { if (entier(octets, t, 2) != 0) tables = entier(octets, t + 2, 2) and 0x1fff; t += 4 }
                }
                pid == tables && debut && video < 0 -> {
                    val s = i + 1 + (octets[i].toInt() and 255)
                    if (s + 12 > fin) continue
                    val bout = minOf(fin, s + 3 + (entier(octets, s + 1, 2) and 0xfff) - 4)
                    var t = s + 12 + (entier(octets, s + 10, 2) and 0xfff)
                    while (t + 5 <= bout && video < 0) {
                        val genre = octets[t].toInt() and 255
                        if (genre == 0x1b || genre == 0x24) { video = entier(octets, t + 1, 2) and 0x1fff; hevc = genre == 0x24 }
                        t += 5 + (entier(octets, t + 3, 2) and 0xfff)
                    }
                }
                pid == video -> {
                    if (debut) {
                        courante?.let { lireImage(it.toByteArray(), hevc) }?.let { return it }
                        courante = ByteArrayOutputStream()
                        if (i + 9 > fin) return null
                        i += 9 + (octets[i + 8].toInt() and 255)
                    }
                    if (i < fin) courante?.write(octets, i, fin - i)
                }
            }
        }
        return null
    }

    /** null si ce n'est pas une image clé accompagnée de ses en-têtes. */
    private fun lireImage(d: ByteArray, hevc: Boolean): ImageCle? {
        val blocs = ArrayList<ByteArray>()
        var debut = -1; var i = 0
        while (i + 2 < d.size) {
            if (d[i].toInt() == 0 && d[i + 1].toInt() == 0 && d[i + 2].toInt() == 1) {
                // Un bloc ne finit jamais par un zéro : ceux-là appartiennent au repère suivant.
                if (debut >= 0) { var bout = i; while (bout > debut && d[bout - 1].toInt() == 0) bout--; blocs += d.copyOfRange(debut, bout) }
                debut = i + 3; i += 3
            } else i++
        }
        if (debut in 0 until d.size) blocs += d.copyOfRange(debut, d.size)
        fun genre(b: ByteArray) = if (b.isEmpty()) -1 else if (hevc) (b[0].toInt() shr 1) and 63 else b[0].toInt() and 31
        fun un(g: Int) = blocs.firstOrNull { genre(it) == g }
        if (blocs.none { genre(it).let { g -> if (hevc) g in 16..21 else g == 5 } }) return null
        if (hevc) {
            val e = listOf(un(32) ?: return null, un(33) ?: return null, un(34) ?: return null)
            return ImageCle(MediaFormat.MIMETYPE_VIDEO_HEVC, listOf(e.map { REPERE + it }.reduce { a, b -> a + b }), d, 1920, 1920)
        }
        val sps = un(7) ?: return null; val pps = un(8) ?: return null
        val (l, h) = runCatching { tailleAvc(sps) }.getOrDefault(1920 to 1920)   // indicatif : le décodeur lit la vraie taille
        return ImageCle(MediaFormat.MIMETYPE_VIDEO_AVC, listOf(REPERE + sps, REPERE + pps), d, l, h)
    }

    private val REPERE = byteArrayOf(0, 0, 0, 1)
    private fun entier(t: ByteArray, i: Int, n: Int): Int { var v = 0; for (k in 0 until n) v = (v shl 8) or (t[i + k].toInt() and 255); return v }

    /** Taille de l'image, écrite dans l'en-tête H.264 (SPS, norme H.264 § 7.3.2.1.1). */
    internal fun tailleAvc(sps: ByteArray): Pair<Int, Int> {
        // Les octets « 3 » glissés après deux zéros sont du remplissage.
        val o = ByteArrayOutputStream(); var zeros = 0
        for (b in sps) { if (zeros >= 2 && b.toInt() == 3) { zeros = 0; continue }; o.write(b.toInt()); zeros = if (b.toInt() == 0) zeros + 1 else 0 }
        val d = o.toByteArray(); var pos = 8
        fun bit(): Int { val v = (d[pos shr 3].toInt() shr (7 - (pos and 7))) and 1; pos++; return v }
        fun bits(n: Int): Int { var v = 0; repeat(n) { v = (v shl 1) or bit() }; return v }
        fun ue(): Int { var z = 0; while (bit() == 0) z++; return (1 shl z) - 1 + bits(z) }
        fun se(): Int { val v = ue(); return if (v and 1 == 1) (v + 1) / 2 else -v / 2 }
        val profil = bits(8); bits(16); ue()
        var chroma = 1
        if (profil in setOf(100, 110, 122, 244, 44, 83, 86, 118, 128)) {
            chroma = ue(); if (chroma == 3) bit()
            ue(); ue(); bit()
            if (bit() == 1) repeat(if (chroma == 3) 12 else 8) { k ->
                if (bit() == 1) { var dernier = 8; var suivant = 8; repeat(if (k < 6) 16 else 64) { if (suivant != 0) suivant = (dernier + se() + 256) % 256; if (suivant != 0) dernier = suivant } }
            }
        }
        ue()
        when (ue()) { 0 -> ue(); 1 -> { bit(); se(); se(); repeat(ue()) { se() } } }
        ue(); bit()
        val l = (ue() + 1) * 16; val hUnites = ue() + 1; val trames = bit()
        if (trames == 0) bit()
        bit()
        var rogneL = 0; var rogneH = 0
        if (bit() == 1) {
            val ux = if (chroma == 1 || chroma == 2) 2 else 1; val uy = (if (chroma == 1) 2 else 1) * (2 - trames)
            rogneL = (ue() + ue()) * ux; rogneH = (ue() + ue()) * uy
        }
        return (l - rogneL) to (hUnites * 16 * (2 - trames) - rogneH)
    }

    /** Décode UNE image clé avec le décodeur vidéo du téléphone. */
    @WorkerThread
    fun decoder(i: ImageCle): Bitmap {
        val codec = MediaCodec.createDecoderByType(i.format)
        try {
            val f = MediaFormat.createVideoFormat(i.format, i.largeur, i.hauteur)
            i.entetes.forEachIndexed { n, e -> f.setByteBuffer("csd-$n", java.nio.ByteBuffer.wrap(e)) }
            f.setInteger(MediaFormat.KEY_COLOR_FORMAT, android.media.MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxOf(i.donnees.size + 1024, 1 shl 20))
            codec.configure(f, null, null, 0)
            codec.start()
            val fin = System.currentTimeMillis() + 3_000
            var etape = 0   // 0 : donner l'image, 1 : annoncer la fin (le décodeur rend alors tout ce qu'il a)
            val info = MediaCodec.BufferInfo()
            while (System.currentTimeMillis() < fin) {
                if (etape < 2) {
                    val e = codec.dequeueInputBuffer(10_000)
                    if (e >= 0) {
                        if (etape == 0) { codec.getInputBuffer(e)!!.put(i.donnees); codec.queueInputBuffer(e, 0, i.donnees.size, 0, MediaCodec.BUFFER_FLAG_KEY_FRAME) }
                        else codec.queueInputBuffer(e, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        etape++
                    }
                }
                val s = codec.dequeueOutputBuffer(info, 10_000)
                if (s < 0) continue
                val image = if (info.size > 0) codec.getOutputImage(s) else null
                if (image != null) return image.use { enBitmap(it) }
                codec.releaseOutputBuffer(s, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            error("image non décodée")
        } finally { runCatching { codec.stop() }; codec.release() }
    }

    private fun enBitmap(image: Image): Bitmap {
        val r = image.cropRect
        val l = r.width() and 1.inv(); val h = r.height() and 1.inv()
        val nv21 = ByteArray(l * h * 3 / 2)
        fun plan(n: Int, debut: Int, pas: Int, largeur: Int, hauteur: Int, x0: Int, y0: Int) {
            val p = image.planes[n]; val b = p.buffer
            val ligne = ByteArray((largeur - 1) * p.pixelStride + 1)
            for (y in 0 until hauteur) {
                b.position((y0 + y) * p.rowStride + x0 * p.pixelStride); b.get(ligne)
                var o = debut + y * largeur * pas
                for (x in 0 until largeur) { nv21[o] = ligne[x * p.pixelStride]; o += pas }
            }
        }
        plan(0, 0, 1, l, h, r.left, r.top)
        plan(2, l * h, 2, l / 2, h / 2, r.left / 2, r.top / 2)
        plan(1, l * h + 1, 2, l / 2, h / 2, r.left / 2, r.top / 2)
        val jpeg = ByteArrayOutputStream()
        YuvImage(nv21, ImageFormat.NV21, l, h, null).compressToJpeg(Rect(0, 0, l, h), 94, jpeg)
        return BitmapFactory.decodeByteArray(jpeg.toByteArray(), 0, jpeg.size()) ?: error("image illisible")
    }
}
