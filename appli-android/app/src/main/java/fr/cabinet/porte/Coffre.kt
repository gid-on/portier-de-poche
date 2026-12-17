package fr.cabinet.porte

import fr.cabinet.porte.nuki.Couplage

/*
 * Le coffre du téléphone, en trois parties :
 *  - [CoffreSerrure] : la clé secrète de la serrure (et ce qui vit avec le Couplage : nom, piles) ;
 *  - [Reglages] : les réglages de tous les jours (taille du texte, durée d'appui, mode essai…) ;
 *  - [Coffre] : les deux réunis, tels que les écrans et le moteur de la porte les voient.
 * Uniquement des règles : branché sur deux prises, le tiroir (fichier de réglages) et la puce de
 * sécurité. Dans l'appli, ce sont les vraies pièces Android (CoffreAndroid.kt) ; dans les tests,
 * de fausses pièces en mémoire.
 */

/** Problème de lecture de la clé de la serrure (message prêt à afficher). */
class CoffreErreur(message: String) : Exception(message)

/** Le fichier de réglages du téléphone. Valeur null = effacer. */
interface Tiroir {
    fun contient(cle: String): Boolean
    fun texte(cle: String): String?
    fun entier(cle: String, defaut: Int): Int
    fun long(cle: String, defaut: Long): Long
    fun booleen(cle: String, defaut: Boolean): Boolean
    /** Écrit tout d'un coup ; [immediat] = écrit sur le disque avant de rendre la main. */
    fun ecrire(changements: Map<String, Any?>, immediat: Boolean = false)
}

/**
 * La puce de sécurité du téléphone (Android Keystore) : chiffre avec une clé qu'on ne peut pas
 * extraire du téléphone. Chaque [alias] est une clé différente.
 */
interface PuceSecurite {
    fun chiffrer(alias: String, donnees: ByteArray): String
    /** Lève [PuceVerrouillee] si la clé exige un téléphone déverrouillé. */
    fun dechiffrer(alias: String, texte: String): ByteArray
    fun supprimer(alias: String)
}

/** La clé de la puce exige un téléphone déverrouillé. */
class PuceVerrouillee : Exception()

/**
 * La clé de la serrure. Rangée chiffrée par la puce de sécurité, avec la protection qui suit le
 * réglage « Exiger le déverrouillage » :
 *  - exigé (par défaut) : clé [ALIAS], illisible tant que le téléphone est verrouillé, donc la porte
 *    ne peut pas s'ouvrir téléphone verrouillé, quoi qu'il arrive ;
 *  - pas exigé, ou « sans code quand on vient de sonner » : clé [ALIAS_LIBRE]. Dans ce 2e cas, c'est le
 *    moteur de la porte qui refuse toute ouverture téléphone verrouillé hors des minutes qui suivent la sonnette.
 * Le réglage et la protection de la clé changent ENSEMBLE, ou pas du tout.
 */
class CoffreSerrure(private val tiroir: Tiroir, private val puce: PuceSecurite, private val maintenant: () -> Long) {

    /** Une serrure est-elle couplée ? (sans déchiffrer la clé : rapide, appelable à chaque affichage) */
    val estCouplee: Boolean get() = tiroir.contient("cle") && tiroir.contient("adresse")

    val exigerDeverrouillage: Boolean get() = tiroir.booleen("exigerDeverrouillage", true)

    private val sansCodeVoulu: Boolean get() = tiroir.booleen("sansCodeSonnette", true)

    /**
     * Juste après un appui sur la sonnette, la porte s'ouvre depuis l'écran d'appel sans empreinte ni code
     * (réglable). Faux tant que la clé n'a pas la protection qui va avec.
     */
    val sansCodeSonnette: Boolean get() = sansCodeVoulu && (!estCouplee || tiroir.texte("aliasCle") == ALIAS_LIBRE)

    /** Serrure couplée avant ce réglage : met la clé sous la bonne protection. Téléphone déverrouillé seulement. */
    fun alignerProtection() {
        if (estCouplee && tiroir.texte("aliasCle") != aliasPour(exigerDeverrouillage, sansCodeVoulu)) ranger(exigerDeverrouillage, sansCodeVoulu)
    }

    fun changerSansCode(v: Boolean) = ranger(exigerDeverrouillage, v)

    /**
     * Lit le couplage pour ouvrir la porte. Lève une erreur claire si la clé est illisible
     * (téléphone verrouillé, ou coffre réinitialisé : il faut alors refaire le couplage).
     */
    fun lireCouplage(): Couplage {
        val adresse = tiroir.texte("adresse") ?: throw CoffreErreur(AUCUNE)
        val cle = tiroir.texte("cle") ?: throw CoffreErreur(AUCUNE)
        val octets = try {
            if (tiroir.entier("versionCle", 1) < 2) convertirAncienneCle(cle)
            else puce.dechiffrer(tiroir.texte("aliasCle") ?: ALIAS, cle)
        } catch (_: PuceVerrouillee) {
            throw CoffreErreur(VERROUILLE)
        } catch (_: Exception) {
            throw CoffreErreur(ILLISIBLE)
        }
        return Couplage(adresse, tiroir.entier("authId", 0), tiroir.entier("appId", 0), octets)
    }

    /** Clé de l'ancienne version (utilisable téléphone verrouillé) → protection actuelle, une seule fois. */
    private fun convertirAncienneCle(texte: String): ByteArray {
        val octets = puce.dechiffrer(ALIAS_V1, texte)
        val alias = aliasPour(exigerDeverrouillage, sansCodeVoulu)
        tiroir.ecrire(mapOf("cle" to puce.chiffrer(alias, octets), "versionCle" to 2, "aliasCle" to alias), immediat = true)
        runCatching { puce.supprimer(ALIAS_V1) }
        return octets
    }

    /** Enregistre (ou efface, si null) le couplage, avec la protection du réglage actuel. */
    fun enregistrerCouplage(c: Couplage?) {
        if (c == null) {
            tiroir.ecrire(OUBLI.associateWith { null }, immediat = true)
            return
        }
        val alias = aliasPour(exigerDeverrouillage, sansCodeVoulu)
        tiroir.ecrire(mapOf("adresse" to c.adresse, "authId" to c.authId, "appId" to c.appId,
            "cle" to puce.chiffrer(alias, c.cle), "versionCle" to 2, "aliasCle" to alias), immediat = true)
    }

    /**
     * Change « Exiger le déverrouillage ». La clé est relue (le téléphone est déverrouillé, puisqu'on
     * est dans les Réglages), rechiffrée avec la nouvelle protection, et SEULEMENT ALORS le réglage
     * change, dans la même écriture. En cas d'échec : rien ne change et l'erreur remonte.
     */
    fun changerExigence(exiger: Boolean) {
        if (exiger != exigerDeverrouillage) ranger(exiger, sansCodeVoulu)
    }

    private fun ranger(exiger: Boolean, sansCode: Boolean) {
        val choix = mapOf("exigerDeverrouillage" to exiger, "sansCodeSonnette" to sansCode)
        if (!estCouplee) { tiroir.ecrire(choix, immediat = true); return }
        val c = lireCouplage()
        try {
            val alias = aliasPour(exiger, sansCode)
            val bloc = puce.chiffrer(alias, c.cle)
            tiroir.ecrire(mapOf("cle" to bloc, "versionCle" to 2, "aliasCle" to alias) + choix, immediat = true)
        } finally { c.cle.fill(0) }
    }

    var nomSerrure: String?
        get() = tiroir.texte("nomSerrure")
        set(v) = tiroir.ecrire(mapOf("nomSerrure" to v))

    /** Heure de la dernière vraie ouverture (0 = jamais). */
    var derniereOuverture: Long
        get() = tiroir.long("derniereOuverture", 0L)
        set(v) = tiroir.ecrire(mapOf("derniereOuverture" to v))

    fun enregistrerPiles(pourcent: Int?, critiques: Boolean) {
        tiroir.ecrire(mapOf("pilesPourcent" to (pourcent ?: -1), "pilesCritiques" to critiques, "pilesQuand" to maintenant()))
    }

    /** Niveau des piles au dernier contact (null si jamais lu ou non indiqué). */
    val pilesPourcent: Int? get() = tiroir.entier("pilesPourcent", -1).takeIf { it >= 0 }
    val pilesCritiques: Boolean get() = tiroir.booleen("pilesCritiques", false)
    val pilesQuand: Long get() = tiroir.long("pilesQuand", 0L)

    companion object {
        internal const val ALIAS_V1 = "cle-serrure-cabinet"
        internal const val ALIAS = "cle-serrure-cabinet-v2"
        /** Clé sans exigence de déverrouillage (réglage choisi par le praticien). */
        internal const val ALIAS_LIBRE = "cle-serrure-cabinet-libre"

        fun aliasPour(exiger: Boolean, sansCode: Boolean) = if (exiger && !sansCode) ALIAS else ALIAS_LIBRE

        internal const val AUCUNE = "aucune serrure couplée"
        internal const val VERROUILLE = "déverrouille le téléphone, puis réessaie"
        internal const val ILLISIBLE = "clé de la serrure illisible : refaire le couplage (Réglages avancés)"

        /** Ce qui disparaît quand on oublie la serrure. */
        private val OUBLI = listOf("adresse", "cle", "authId", "appId", "nomSerrure",
            "pilesPourcent", "pilesCritiques", "pilesQuand", "versionCle", "aliasCle")
    }
}

/** Les réglages de tous les jours (aucun ne touche à la clé de la serrure). */
class Reglages(private val tiroir: Tiroir, private val essaiPermis: Boolean, private val maintenant: () -> Long) {

    /**
     * Mode essai : l'ouverture est simulée, RIEN de réel ne se passe (la vraie porte ne bouge pas,
     * les vrais visiteurs restent en attente). Il ne s'active que si on l'allume dans les Réglages
     * avancés de la version de test, et se coupe tout seul après [DUREE_ESSAI] : un oubli ne peut
     * jamais laisser croire que la porte s'ouvre.
     */
    var simulation: Boolean
        get() = essaiPermis && maintenant() < tiroir.long("essaiJusqua", 0L)
        set(v) = tiroir.ecrire(mapOf("essaiJusqua" to if (v) maintenant() + DUREE_ESSAI else 0L))

    /** Minutes restantes du mode essai (null s'il n'est pas actif). */
    val minutesEssaiRestantes: Int?
        get() {
            if (!essaiPermis) return null
            val reste = tiroir.long("essaiJusqua", 0L) - maintenant()
            return if (reste > 0) ((reste + 59_999) / 60_000).toInt() else null
        }

    /**
     * Le bouton « Ouvrir la porte » de la notification ouvre directement, sans maintien. Désactivé
     * par défaut. Même activé, l'ouverture directe n'a lieu que téléphone déverrouillé et si la
     * personne attend encore (voir AlerteActivity).
     */
    var ouvertureDirecteNotification: Boolean
        get() = tiroir.booleen("ouvertureDirecte", false)
        set(v) = tiroir.ecrire(mapOf("ouvertureDirecte" to v))

    /** Durée du maintien du bouton : 500 ms (« Rapide », par défaut) ou 1000 ms (« Normale »). */
    var dureeAppui: Long
        get() = if (tiroir.long("dureeAppui", 500L) >= 1000L) 1000L else 500L
        set(v) = tiroir.ecrire(mapOf("dureeAppui" to if (v >= 1000L) 1000L else 500L))

    /** true = ouvrir la porte (déverrouille + tire le pêne) ; false = déverrouiller seulement. */
    var ouvrirAvecPene: Boolean
        get() = tiroir.booleen("pene", true)
        set(v) = tiroir.ecrire(mapOf("pene" to v))

    /** Taille du texte dans l'appli, en plus du réglage du téléphone : 0 normal, 1 grand, 2 très grand. */
    var tailleTexte: Int
        get() = tiroir.entier("tailleTexte", 0).coerceIn(0, 2)
        set(v) = tiroir.ecrire(mapOf("tailleTexte" to v.coerceIn(0, 2)))

    val facteurTexte: Float get() = FACTEURS_TEXTE[tailleTexte]

    /** Efface les réglages de tous les jours (et eux seulement). */
    fun reinitialiser() = tiroir.ecrire(listOf("pene", "tailleTexte", "essaiJusqua", "ouvertureDirecte", "dureeAppui").associateWith { null })

    companion object {
        const val DUREE_ESSAI = 30 * 60_000L
        val FACTEURS_TEXTE = floatArrayOf(1f, 1.2f, 1.4f)
        val NOMS_TAILLE = arrayOf("Normal", "Grand", "Très grand")
    }
}

/**
 * Le coffre tel que les écrans et le moteur de la porte le voient. Construit dans l'appli par
 * `Coffre(context)` (CoffreAndroid.kt), dans les tests avec de fausses pièces.
 */
class Coffre(tiroir: Tiroir, puce: PuceSecurite, essaiPermis: Boolean = BuildConfig.ESSAI,
             maintenant: () -> Long = System::currentTimeMillis) : CoffrePorte {

    val serrure = CoffreSerrure(tiroir, puce, maintenant)
    val reglages = Reglages(tiroir, essaiPermis, maintenant)

    // ---------------------------------------------------------------- serrure
    override val estCouplee get() = serrure.estCouplee
    override val exigerDeverrouillage get() = serrure.exigerDeverrouillage
    override fun lireCouplage() = serrure.lireCouplage()
    override fun enregistrerCouplage(c: Couplage?) = serrure.enregistrerCouplage(c)
    override val sansCodeSonnette get() = serrure.sansCodeSonnette
    fun changerExigence(exiger: Boolean) = serrure.changerExigence(exiger)
    override var nomSerrure by serrure::nomSerrure
    override var derniereOuverture by serrure::derniereOuverture
    override fun enregistrerPiles(pourcent: Int?, critiques: Boolean) = serrure.enregistrerPiles(pourcent, critiques)
    val pilesPourcent get() = serrure.pilesPourcent
    val pilesCritiques get() = serrure.pilesCritiques
    val pilesQuand get() = serrure.pilesQuand
    val pilesFaibles: Boolean get() = fr.cabinet.porte.nuki.NukiProtocole.pilesFaibles(pilesPourcent, pilesCritiques)

    // ---------------------------------------------------------------- réglages
    override var simulation by reglages::simulation
    val minutesEssaiRestantes get() = reglages.minutesEssaiRestantes
    var ouvertureDirecteNotification by reglages::ouvertureDirecteNotification
    var dureeAppui by reglages::dureeAppui
    override var ouvrirAvecPene by reglages::ouvrirAvecPene
    var tailleTexte by reglages::tailleTexte
    val facteurTexte get() = reglages.facteurTexte

    /**
     * « Remettre les réglages d'origine » : les réglages de tous les jours ET « Exiger le
     * déverrouillage » rallumé (le plus sûr). Ne touche jamais au couplage, aux piles ni aux arrivées.
     */
    fun reinitialiserConfort() {
        reglages.reinitialiser()
        if (!exigerDeverrouillage) changerExigence(true)
    }

    companion object {
        const val DUREE_ESSAI = Reglages.DUREE_ESSAI
        val FACTEURS_TEXTE = Reglages.FACTEURS_TEXTE
        val NOMS_TAILLE = Reglages.NOMS_TAILLE
    }
}
