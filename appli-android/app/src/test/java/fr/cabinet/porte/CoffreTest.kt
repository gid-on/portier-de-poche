package fr.cabinet.porte

import fr.cabinet.porte.CoffreSerrure.Companion.ALIAS
import fr.cabinet.porte.CoffreSerrure.Companion.ALIAS_LIBRE
import fr.cabinet.porte.CoffreSerrure.Companion.ALIAS_V1
import fr.cabinet.porte.nuki.Couplage
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Le coffre de la clé de la serrure et les réglages, avec un faux tiroir et une fausse puce de
 * sécurité : protection selon « Exiger le déverrouillage », conversion des anciennes clés,
 * messages d'erreur, réglages d'origine.
 */
class CoffreTest {

    /** Faux fichier de réglages : garde aussi le TYPE de chaque valeur (comme Android). */
    private class TiroirMemoire : Tiroir {
        val m = HashMap<String, Any>()
        var ecritures = 0
        override fun contient(cle: String) = cle in m
        override fun texte(cle: String) = m[cle] as String?
        override fun entier(cle: String, defaut: Int) = m[cle] as Int? ?: defaut
        override fun long(cle: String, defaut: Long) = m[cle] as Long? ?: defaut
        override fun booleen(cle: String, defaut: Boolean) = m[cle] as Boolean? ?: defaut
        override fun ecrire(changements: Map<String, Any?>, immediat: Boolean) {
            ecritures++
            changements.forEach { (k, v) -> if (v == null) m.remove(k) else m[k] = v }
        }
    }

    /**
     * Fausse puce : un bloc chiffré ne se relit qu'avec la MÊME clé (alias) ; la clé « exigée »
     * est illisible téléphone verrouillé ; peut tomber en panne.
     */
    private class PuceMemoire : PuceSecurite {
        private val blocs = HashMap<String, Pair<String, ByteArray>>()
        private var n = 0
        var verrouille = false
        var enPanne = false
        val supprimees = ArrayList<String>()
        override fun chiffrer(alias: String, donnees: ByteArray): String {
            if (enPanne) throw IllegalStateException("puce en panne")
            return "bloc${++n}".also { blocs[it] = alias to donnees.copyOf() }
        }
        override fun dechiffrer(alias: String, texte: String): ByteArray {
            val (a, d) = blocs[texte] ?: throw IllegalStateException("bloc inconnu")
            if (a != alias) throw IllegalStateException("mauvaise clé")
            if (verrouille && alias != ALIAS_LIBRE && alias != ALIAS_V1) throw PuceVerrouillee()
            return d.copyOf()
        }
        fun aliasDe(texte: String) = blocs[texte]?.first
        override fun supprimer(alias: String) { supprimees += alias }
    }

    private var maintenant = 1_800_000_000_000L
    /** « Sans code après la sonnette » éteint ici ; ses tests l'allument. */
    private val tiroir = TiroirMemoire().apply { m["sansCodeSonnette"] = false }
    private val puce = PuceMemoire()
    private val coffre = Coffre(tiroir, puce, essaiPermis = true) { maintenant }

    private val CLE = ByteArray(32) { it.toByte() }
    private fun couplage() = Couplage("54:D2:72:00:00:01", 7, 9, CLE.copyOf())

    private fun erreur(f: () -> Unit): String {
        try { f(); fail("une erreur était attendue") } catch (e: CoffreErreur) { return e.message!! }
        error("")
    }

    // ---------------------------------------------------------------- couplage

    @Test fun couplageRangeEtRelu() {
        assertFalse(coffre.estCouplee)
        coffre.enregistrerCouplage(couplage())
        assertTrue(coffre.estCouplee)
        val c = coffre.lireCouplage()
        assertEquals("54:D2:72:00:00:01", c.adresse); assertEquals(7, c.authId); assertEquals(9, c.appId)
        assertArrayEquals(CLE, c.cle)
        assertFalse("la clé n'est jamais rangée en clair", tiroir.m.values.any { it == CLE.toString() })
    }

    @Test fun parDefautLaCleExigeLeDeverrouillage() {
        coffre.enregistrerCouplage(couplage())
        assertTrue(coffre.exigerDeverrouillage)
        assertEquals(ALIAS, puce.aliasDe(tiroir.texte("cle")!!))
        puce.verrouille = true
        assertEquals("déverrouille le téléphone, puis réessaie", erreur { coffre.lireCouplage() })
    }

    @Test fun aucuneSerrure() {
        assertEquals("aucune serrure couplée", erreur { coffre.lireCouplage() })
    }

    @Test fun cleIllisibleRefaireLeCouplage() {
        coffre.enregistrerCouplage(couplage())
        tiroir.m["cle"] = "bloc-perdu"                       // puce réinitialisée par Android
        assertTrue(erreur { coffre.lireCouplage() }.contains("refaire le couplage"))
    }

    @Test fun oublierLaSerrureEffaceToutCeQuiVaAvec() {
        coffre.enregistrerCouplage(couplage()); coffre.nomSerrure = "Nuki_Cabinet"; coffre.enregistrerPiles(40, false)
        coffre.dureeAppui = 1000L
        coffre.enregistrerCouplage(null)
        assertFalse(coffre.estCouplee); assertNull(coffre.nomSerrure); assertNull(coffre.pilesPourcent)
        assertFalse(tiroir.contient("aliasCle")); assertFalse(tiroir.contient("versionCle"))
        assertEquals("les réglages de tous les jours restent", 1000L, coffre.dureeAppui)
    }

    // ---------------------------------------------------------------- « Exiger le déverrouillage »

    @Test fun nePlusExigerRangeLaCleAvecLaProtectionLibre() {
        coffre.enregistrerCouplage(couplage())
        coffre.changerExigence(false)
        assertFalse(coffre.exigerDeverrouillage)
        assertEquals(ALIAS_LIBRE, tiroir.texte("aliasCle")); assertEquals(ALIAS_LIBRE, puce.aliasDe(tiroir.texte("cle")!!))
        puce.verrouille = true
        assertArrayEquals("lisible téléphone verrouillé", CLE, coffre.lireCouplage().cle)
    }

    @Test fun exigerDeNouveauRendLaCleIllisibleTelephoneVerrouille() {
        coffre.enregistrerCouplage(couplage())
        coffre.changerExigence(false); coffre.changerExigence(true)
        assertTrue(coffre.exigerDeverrouillage); assertEquals(ALIAS, tiroir.texte("aliasCle"))
        puce.verrouille = true
        assertEquals("déverrouille le téléphone, puis réessaie", erreur { coffre.lireCouplage() })
    }

    @Test fun siLaPuceEchoueLeReglageNeChangePas() {
        coffre.enregistrerCouplage(couplage())
        val avant = HashMap(tiroir.m)
        puce.enPanne = true
        try { coffre.changerExigence(false); fail() } catch (_: Exception) {}
        assertTrue("le réglage reste « exigé »", coffre.exigerDeverrouillage)
        assertEquals("rien n'a changé dans le tiroir", avant, tiroir.m)
        puce.enPanne = false
        assertArrayEquals(CLE, coffre.lireCouplage().cle)
    }

    @Test fun reglageEtProtectionChangentDansLaMemeEcriture() {
        coffre.enregistrerCouplage(couplage())
        val avant = tiroir.ecritures
        coffre.changerExigence(false)
        assertEquals(1, tiroir.ecritures - avant)
    }

    @Test fun sansSerrureSeulLeReglageChange() {
        coffre.changerExigence(false)
        assertFalse(coffre.exigerDeverrouillage); assertFalse(coffre.estCouplee)
    }

    @Test fun memeReglageRienAFaire() {
        coffre.enregistrerCouplage(couplage())
        val avant = tiroir.ecritures
        puce.verrouille = true
        coffre.changerExigence(true)
        assertEquals(avant, tiroir.ecritures)
    }

    @Test fun unNouveauCouplageSuitLeReglage() {
        coffre.changerExigence(false)
        coffre.enregistrerCouplage(couplage())
        assertEquals(ALIAS_LIBRE, puce.aliasDe(tiroir.texte("cle")!!))
    }

    // ---------------------------------------------------------------- sans code quand on vient de sonner

    @Test fun sansCodeParDefautCleLisibleVerrouille() {
        tiroir.m.remove("sansCodeSonnette")
        coffre.enregistrerCouplage(couplage())
        assertTrue(coffre.exigerDeverrouillage); assertTrue(coffre.sansCodeSonnette)
        puce.verrouille = true
        assertArrayEquals(CLE, coffre.lireCouplage().cle)
    }

    @Test fun ancienCouplageAligneUneFoisDeverrouille() {
        coffre.enregistrerCouplage(couplage()); tiroir.m.remove("sansCodeSonnette")
        assertFalse("pas avant que la clé suive", coffre.sansCodeSonnette)
        puce.verrouille = true
        runCatching { coffre.serrure.alignerProtection() }; assertFalse(coffre.sansCodeSonnette)
        puce.verrouille = false
        coffre.serrure.alignerProtection(); assertTrue(coffre.sansCodeSonnette)
        val avant = tiroir.ecritures; coffre.serrure.alignerProtection(); assertEquals(avant, tiroir.ecritures)
        assertArrayEquals(CLE, coffre.lireCouplage().cle)
    }

    @Test fun eteindreRendLaCleIllisibleVerrouille() {
        tiroir.m.remove("sansCodeSonnette"); coffre.enregistrerCouplage(couplage())
        coffre.serrure.changerSansCode(false)
        assertFalse(coffre.sansCodeSonnette); assertEquals(ALIAS, tiroir.texte("aliasCle"))
    }

    // ---------------------------------------------------------------- ancienne version

    @Test fun ancienneCleConvertieUneSeuleFois() {
        tiroir.m["adresse"] = "54:D2:72:00:00:01"; tiroir.m["authId"] = 7; tiroir.m["appId"] = 9
        tiroir.m["cle"] = puce.chiffrer(ALIAS_V1, CLE)       // pas de versionCle : version 1
        assertArrayEquals(CLE, coffre.lireCouplage().cle)
        assertEquals(2, tiroir.entier("versionCle", 1)); assertEquals(ALIAS, tiroir.texte("aliasCle"))
        assertEquals(ALIAS, puce.aliasDe(tiroir.texte("cle")!!))
        assertEquals(listOf(ALIAS_V1), puce.supprimees)
        assertArrayEquals(CLE, coffre.lireCouplage().cle)
        assertEquals("pas de 2e conversion", listOf(ALIAS_V1), puce.supprimees)
    }

    @Test fun ancienneCleSuitLeReglageLibre() {
        tiroir.m["adresse"] = "A"; tiroir.m["exigerDeverrouillage"] = false
        tiroir.m["cle"] = puce.chiffrer(ALIAS_V1, CLE)
        coffre.lireCouplage()
        assertEquals(ALIAS_LIBRE, tiroir.texte("aliasCle"))
    }

    @Test fun cleV2SansAliasNoteeLueAvecLaCleExigee() {
        // Clés rangées avant que l'alias soit noté : la protection « exigée » (seule existante alors).
        tiroir.m["adresse"] = "A"; tiroir.m["versionCle"] = 2
        tiroir.m["cle"] = puce.chiffrer(ALIAS, CLE)
        assertArrayEquals(CLE, coffre.lireCouplage().cle)
    }

    // ---------------------------------------------------------------- réglages d'origine

    @Test fun reglagesDOrigineNeTouchentNiAuCouplageNiAuxPiles() {
        coffre.enregistrerCouplage(couplage()); coffre.nomSerrure = "Nuki_Cabinet"
        coffre.enregistrerPiles(30, true); coffre.derniereOuverture = 123L
        coffre.changerExigence(false)
        coffre.dureeAppui = 1000L; coffre.tailleTexte = 2; coffre.ouvrirAvecPene = false
        coffre.ouvertureDirecteNotification = true; coffre.simulation = true

        coffre.reinitialiserConfort()

        assertEquals(500L, coffre.dureeAppui); assertEquals(0, coffre.tailleTexte); assertTrue(coffre.ouvrirAvecPene)
        assertFalse(coffre.ouvertureDirecteNotification); assertFalse(coffre.simulation)
        assertTrue("« Exiger le déverrouillage » rallumé", coffre.exigerDeverrouillage)
        assertEquals(ALIAS, puce.aliasDe(tiroir.texte("cle")!!))
        assertArrayEquals(CLE, coffre.lireCouplage().cle)
        assertEquals("Nuki_Cabinet", coffre.nomSerrure); assertEquals(30, coffre.pilesPourcent)
        assertTrue(coffre.pilesCritiques); assertEquals(123L, coffre.derniereOuverture)
    }

    // ---------------------------------------------------------------- réglages de tous les jours

    @Test fun modeEssaiSeCoupeSeulApres30Minutes() {
        coffre.simulation = true
        assertTrue(coffre.simulation); assertEquals(30, coffre.minutesEssaiRestantes)
        maintenant += 29 * 60_000L + 1
        assertEquals(1, coffre.minutesEssaiRestantes)
        maintenant += 60_000L
        assertFalse(coffre.simulation); assertNull(coffre.minutesEssaiRestantes)
    }

    @Test fun jamaisDeModeEssaiDansLaVraieVersion() {
        val vraie = Coffre(tiroir, puce, essaiPermis = false) { maintenant }
        vraie.simulation = true
        assertFalse(vraie.simulation); assertNull(vraie.minutesEssaiRestantes)
    }

    @Test fun valeursBornees() {
        coffre.dureeAppui = 700L; assertEquals(500L, coffre.dureeAppui)
        coffre.dureeAppui = 5000L; assertEquals(1000L, coffre.dureeAppui)
        coffre.tailleTexte = 9; assertEquals(2, coffre.tailleTexte)
        tiroir.m["tailleTexte"] = -3; assertEquals(0, coffre.tailleTexte)
        assertEquals(1f, Coffre(TiroirMemoire(), puce) { 0 }.facteurTexte)
    }

    @Test fun memesTypesQuAvantDansLeFichier() {
        // Android refuse de relire un réglage rangé avec un autre type : on garde ceux d'avant.
        coffre.enregistrerCouplage(couplage()); coffre.dureeAppui = 1000L; coffre.tailleTexte = 1
        coffre.enregistrerPiles(50, false); coffre.simulation = true; coffre.derniereOuverture = 5L
        val types = tiroir.m.mapValues { it.value::class.simpleName }
        assertEquals(mapOf(
            "adresse" to "String", "cle" to "String", "authId" to "Int", "appId" to "Int", "versionCle" to "Int",
            "sansCodeSonnette" to "Boolean", "aliasCle" to "String", "dureeAppui" to "Long", "tailleTexte" to "Int", "pilesPourcent" to "Int",
            "pilesCritiques" to "Boolean", "pilesQuand" to "Long", "essaiJusqua" to "Long", "derniereOuverture" to "Long",
        ), types)
    }
}
