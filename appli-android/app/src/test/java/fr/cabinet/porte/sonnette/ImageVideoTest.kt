package fr.cabinet.porte.sonnette

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageVideoTest {
    private val adresse = "https://video.exemple.com:8890/a/b/direct.m3u8?proto=https"

    @Test fun `morceaux relatifs et absolus completes`() {
        val l = ImageVideo.lireListe("#EXTM3U\r\n#EXTINF:2.0,\r\nm1.ts?x=1\r\n#EXTINF:2.0,\r\nhttps://autre.exemple.com/m2.ts\r\n", adresse)
        assertEquals(listOf("https://video.exemple.com:8890/a/b/m1.ts?x=1", "https://autre.exemple.com/m2.ts"), l.morceaux)
        assertNull(l.autreListe); assertNull(l.entete); assertFalse(l.chiffree)
    }

    @Test fun `liste de listes suivie`() {
        val l = ImageVideo.lireListe("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\n/c/petit.m3u8\n", adresse)
        assertEquals("https://video.exemple.com:8890/c/petit.m3u8", l.autreListe)
        assertTrue(l.morceaux.isEmpty())
    }

    @Test fun `entete commun et chiffrement reconnus`() {
        val l = ImageVideo.lireListe("#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXT-X-MAP:URI=\"init.mp4\"\nm1.m4s", adresse)
        assertEquals("https://video.exemple.com:8890/a/b/init.mp4", l.entete)
        assertTrue(l.chiffree)
        assertFalse(ImageVideo.lireListe("#EXT-X-KEY:METHOD=NONE\nm.ts", adresse).chiffree)
    }

    @Test fun `une demande sans reponse ne fait pas attendre`() {
        val t = System.currentTimeMillis()
        val r = ImageVideo.course(1, 100, 5_000, 10, { n -> if (n == 0) Thread.sleep(4_000); n }, { true })
        assertEquals(1, r)
        assertTrue(System.currentTimeMillis() - t < 2_000)
    }

    @Test fun `erreurs et listes vides ecartees, puis abandon a l'heure`() {
        val erreurs = ArrayList<String>()
        assertEquals(3, ImageVideo.course(1, 20, 5_000, 10, { n -> if (n == 0) error("404"); n }, { it == 3 }, { erreurs += it.message!! }))
        assertEquals(listOf("404"), erreurs)
        val t = System.currentTimeMillis()
        assertNull(ImageVideo.course(2, 50, 300, 4, { Thread.sleep(3_000); 1 }, { true }))
        assertTrue(System.currentTimeMillis() - t in 250..1_500)
    }

    @Test fun `liste encore vide`() = assertTrue(ImageVideo.lireListe("#EXTM3U\n", adresse).morceaux.isEmpty())

    @Test fun `la seconde image remplace une premiere blanche, jamais par bien pire`() {
        assertTrue(ImageVideo.secondeMeilleure(80, 20))
        assertTrue(ImageVideo.secondeMeilleure(25, 30))
        assertFalse(ImageVideo.secondeMeilleure(25, 80))
    }
}
