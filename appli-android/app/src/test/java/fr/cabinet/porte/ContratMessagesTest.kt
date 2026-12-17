package fr.cabinet.porte

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

/**
 * Contrat commun avec le serveur : serveur/messages.json (lu aussi par serveur/serveur.test.mjs).
 * L'appli doit afficher EXACTEMENT ce que le serveur envoie, appliquer les MÊMES règles que lui,
 * refuser les mêmes messages douteux et relire son chiffrement.
 */
class ContratMessagesTest {

    @Suppress("UNCHECKED_CAST")
    private val contrat: Map<String, Any?> by lazy {
        // Les tests tournent dans appli-android/app : le contrat est dans le dossier serveur du projet.
        val f = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "serveur/messages.json") }.first { it.exists() }
        LecteurJson(f.readText()).lire() as Map<String, Any?>
    }

    @Suppress("UNCHECKED_CAST")
    private fun liste(cle: String) = contrat[cle] as List<Map<String, Any?>>
    @Suppress("UNCHECKED_CAST")
    private fun Map<String, Any?>.objet(cle: String) = this[cle] as Map<String, Any?>
    private fun Map<String, Any?>.texte(cle: String) = this[cle] as String? ?: ""

    private val maintenant = 1_800_000_000_000L
    private val ID = "0123456789abcdef0123456789abcdef"

    private fun recu(m: Map<String, Any?>, ageMinutes: Long = 0) = Alerte.depuisServeur(
        id = m["id"] as String? ?: ID, motif = m.texte("motif"), nom = m.texte("nom"), tel = m.texte("tel"),
        langue = m.texte("langue"), envoi = maintenant - ageMinutes * 60_000, maintenant = maintenant)

    @Test fun lAppliAfficheCeQueLeServeurEnvoie() {
        for (a in liste("arrivees")) {
            val m = a.objet("message")
            val alerte = recu(m)
            assertNotNull(a["cas"] as String, alerte); alerte!!
            assertEquals(a["cas"] as String, listOf(m["motif"], m["nom"], m["tel"], m["langue"]),
                listOf(alerte.motif, alerte.nom, alerte.tel, alerte.langue))
        }
    }

    @Test fun lAppliAppliqueLesMemesReglesQueLeServeur() {
        // Le formulaire brut du visiteur, passé directement à l'appli, donne le même résultat que le serveur.
        for (a in liste("arrivees")) {
            val f = a.objet("formulaire"); val m = a.objet("message")
            val alerte = recu(f)!!
            assertEquals(a["cas"] as String, listOf(m["motif"], m["nom"], m["tel"], m["langue"]),
                listOf(alerte.motif, alerte.nom, alerte.tel, alerte.langue))
        }
    }

    @Test fun lAppliRefuseLesMessagesDouteux() {
        for (a in liste("messagesRefusesParLAppli"))
            assertNull(a["cas"] as String, recu(a.objet("message"), (a["ageMinutes"] as Double? ?: 0.0).toLong()))
        val r = contrat["messageAccepteRecent"] as Map<String, Any?>
        assertNotNull(r["cas"] as String, recu(r.objet("message"), (r["ageMinutes"] as Double).toLong()))
    }

    @Test fun laSonnetteImouArriveCommeUneAlerteSansNom() {
        for (a in liste("sonnettes")) {
            val m = a.objet("message")
            val alerte = Alerte.depuisServeur(ID, m.texte("motif"), "Nom ajouté par erreur", "0601020304", m.texte("langue"),
                maintenant, maintenant)
            assertNotNull(a["cas"] as String, alerte); alerte!!
            assertEquals(a["cas"] as String, listOf("sonnette", "", ""), listOf(alerte.motif, alerte.nom, alerte.tel))
            assertEquals("On sonne à la porte", alerte.nomAffiche)
            assertEquals(true, alerte.sansNom)
        }
        // Adresse de la vidéo : seulement en https, sans espace.
        assertEquals("https://x/y.m3u8", Alerte.adresseSure("https://x/y.m3u8"))
        assertEquals("", Alerte.adresseSure("http://x/y.m3u8"))
        assertEquals("", Alerte.adresseSure("https://x/y z.m3u8"))
    }

    @Test fun unMessageNePeutPasSeFairePasserPourUnEssai() {
        // « essai » vient seulement du TYPE du message (protégé par le chiffrement), jamais de son contenu.
        val m = liste("arrivees")[0].objet("message")
        assertEquals(false, recu(m)!!.essai)
        assertEquals(true, Alerte.depuisServeur(ID, m.texte("motif"), m.texte("nom"), "", "", maintenant, maintenant, test = true)!!.essai)
    }

    @Test fun lAppliRelitLeChiffrementDuServeur() {
        @Suppress("UNCHECKED_CAST") val v = contrat["chiffrement"] as Map<String, Any?>
        val b = java.util.Base64.getDecoder()
        val privee = v.texte("priveeTelephone").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val pub = b.decode(v.texte("publiqueTelephone"))
        assertEquals(pub.toList(), fr.cabinet.porte.nuki.NaCl.scalarmultBase(privee.copyOf()).toList())
        val clair = CryptoAlertes.dechiffrer(privee.copyOf(), pub, b.decode(v.texte("e")), b.decode(v.texte("n")),
            b.decode(v.texte("c")), "v1|" + v.texte("type"))
        assertEquals(v.texte("clair"), String(clair, Charsets.UTF_8))
        // Le même message présenté avec un autre type (alerte → test) est refusé : le type est protégé.
        try {
            CryptoAlertes.dechiffrer(privee.copyOf(), pub, b.decode(v.texte("e")), b.decode(v.texte("n")), b.decode(v.texte("c")), "v1|test")
            org.junit.Assert.fail("le type devrait être protégé")
        } catch (_: Exception) {}
    }
}

/** Petit lecteur JSON pour les tests (objets, listes, textes, nombres, vrai/faux/nul) : aucune bibliothèque. */
private class LecteurJson(private val s: String) {
    private var i = 0

    fun lire(): Any? = valeur().also { blancs(); require(i == s.length) { "texte en trop à la position $i" } }

    private fun blancs() { while (i < s.length && s[i] in " \t\r\n") i++ }

    private fun valeur(): Any? {
        blancs()
        return when (val c = s[i]) {
            '{' -> objet()
            '[' -> liste()
            '"' -> texte()
            't' -> mot("true", true)
            'f' -> mot("false", false)
            'n' -> mot("null", null)
            else -> if (c == '-' || c.isDigit()) nombre() else error("caractère inattendu « $c » à la position $i")
        }
    }

    private fun mot(m: String, v: Any?): Any? { require(s.startsWith(m, i)); i += m.length; return v }

    private fun nombre(): Double {
        val debut = i
        while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
        return s.substring(debut, i).toDouble()
    }

    private fun objet(): Map<String, Any?> {
        val m = LinkedHashMap<String, Any?>(); i++
        blancs(); if (s[i] == '}') { i++; return m }
        while (true) {
            blancs(); val k = texte(); blancs(); require(s[i] == ':'); i++
            m[k] = valeur(); blancs()
            when (s[i++]) { ',' -> continue; '}' -> return m; else -> error("virgule ou } attendue") }
        }
    }

    private fun liste(): List<Any?> {
        val l = ArrayList<Any?>(); i++
        blancs(); if (s[i] == ']') { i++; return l }
        while (true) {
            l += valeur(); blancs()
            when (s[i++]) { ',' -> continue; ']' -> return l; else -> error("virgule ou ] attendue") }
        }
    }

    private fun texte(): String {
        require(s[i] == '"'); i++
        val b = StringBuilder()
        while (true) {
            val c = s[i++]
            when (c) {
                '"' -> return b.toString()
                '\\' -> when (val e = s[i++]) {
                    'n' -> b.append('\n'); 't' -> b.append('\t'); 'r' -> b.append('\r')
                    'b' -> b.append('\b'); 'f' -> b.append('\u000c')
                    'u' -> { b.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                    else -> b.append(e)                       // \" \\ \/
                }
                else -> b.append(c)
            }
        }
    }
}
