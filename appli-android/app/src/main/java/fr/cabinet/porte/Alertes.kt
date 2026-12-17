package fr.cabinet.porte

import fr.cabinet.porte.sonnette.SonSonnette
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import org.json.JSONArray
import org.json.JSONObject

/** Une personne qui attend à la porte. */
data class Alerte(
    val id: String,
    val motif: String,          // "rdv", "demande", "facteur", "sonnette" (appui sur la sonnette Imou)
    val nom: String,
    val tel: String,
    val langue: String,
    /** Heure d'ARRIVÉE SUR CE TÉLÉPHONE (jamais l'heure d'un serveur : son horloge peut différer). */
    val heure: Long,
    val ouverte: Boolean = false,
    /** Fausse arrivée créée pour tester (Réglages avancés) : seule à pouvoir être « ouverte » en mode essai. */
    val essai: Boolean = false,
    /** Numéro de la notification Android (unique, attribué à l'ajout). */
    val notif: Int = 0,
) {
    /** Pas de nom à afficher : le facteur et la sonnette (Imou ne sait pas qui sonne). */
    val sansNom: Boolean get() = motif == "facteur" || motif == "sonnette"

    /**
     * Une vraie personne attend devant la porte (règle unique pour l'accueil, le widget et le
     * panneau rapide). Les alertes d'essai ne comptent jamais : sinon le bouton deviendrait
     * « quelqu'un attend » pour un simple test.
     */
    val attendALaPorte: Boolean get() = !ouverte && !essai

    /** Icône du motif : reconnaissable d'un coup d'œil, sans lire. */
    val icone: Int get() = when (motif) {
        "rdv" -> R.drawable.ic_agenda
        "demande" -> R.drawable.ic_telephone
        "facteur" -> R.drawable.ic_colis
        else -> R.drawable.ic_cloche   // sonnette
    }

    /** Nom tel qu'affiché dans l'appli déverrouillée (le facteur n'a pas de nom). */
    val nomAffiche: String get() = when (motif) {
        "facteur" -> "Facteur"
        "sonnette" -> "On sonne à la porte"
        else -> nom.ifBlank { "Quelqu'un attend" }
    }

    val motifTexte: String get() = when (motif) {
        "rdv" -> "Rendez-vous"
        "demande" -> "Demande de rendez-vous"
        "facteur" -> "Courrier ou colis"
        "sonnette" -> "Sonnette"
        else -> ""
    }

    /** Texte SANS NOM, pour tout ce qui peut être vu sans déverrouiller (notification, montre, écran externe). */
    val texteAnonyme: String get() = when (motif) {
        "facteur" -> "Le facteur attend à la porte"
        "sonnette" -> "On sonne à la porte"
        "demande" -> "Quelqu'un attend · Demande de rendez-vous"
        "rdv" -> "Un visiteur attend · Rendez-vous"
        else -> "Quelqu'un attend à la porte"
    }

    /** « A sonné il y a 8 min », ou null si c'est récent : le praticien sait que la personne est peut-être repartie. */
    fun retard(maintenant: Long = System.currentTimeMillis()): String? =
        (maintenant - heure).takeIf { it > RETARD }?.let { (if (motif == "sonnette") "A sonné" else "Arrivé") + " il y a ${it / 60_000} min" }

    fun json() = JSONObject().put("id", id).put("motif", motif).put("nom", nom).put("tel", tel)
        .put("langue", langue).put("heure", heure).put("ouverte", ouverte).put("essai", essai).put("notif", notif)

    companion object {
        fun deJson(o: JSONObject) = Alerte(
            o.getString("id"), o.optString("motif"), o.optString("nom"), telValide(o.optString("tel")),
            o.optString("langue"), o.optLong("heure"), o.optBoolean("ouverte"), o.optBoolean("essai"), o.optInt("notif"),
        )

        /** Langues proposées sur la page des visiteurs (le français, langue par défaut, n'est pas noté). */
        private val LANGUES = setOf("fr", "en", "ar", "hi", "ur", "ta", "ro")
        private const val MAX_DECALAGE = 30 * 60_000L
        /** Au-delà, l'alerte est « en retard » et le dit. */
        const val RETARD = 2 * 60_000L

        /** Identifiant d'une Arrivée fabriqué par le serveur : 32 caractères hexadécimaux. */
        private val ID_SERVEUR = Regex("^[0-9a-f]{32}$")

        /**
         * Nom du visiteur nettoyé EXACTEMENT comme le serveur (serveur/messages.json) : caractères de
         * contrôle et < > retirés, espaces en double réduits, 60 caractères au plus.
         */
        fun nomPropre(nom: String): String = nom
            .replace(Regex("[\\u0000-\\u001f\\u007f-\\u009f<>]"), "")
            .replace(ESPACES, " ")
            .trim()
            .take(60)

        /** Séparateurs retirés d'un numéro, comme le serveur : espaces (au sens de JavaScript), . - ( ). */
        private val SEPARATEURS_TEL = Regex("[\\t\\n\\u000b\\f\\r \\u00a0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000\\ufeff.\\-()]")

        /** Les espaces au sens de JavaScript (\\s), pour réduire les mêmes que le serveur. */
        private val ESPACES = Regex("[\\t\\n\\u000b\\f\\r \\u00a0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000\\ufeff]+")

        /**
         * Construit une alerte à partir d'un message du SERVEUR (règle pure, testée avec les
         * exemples communs de serveur/messages.json). Mêmes règles que le serveur : identifiant,
         * motif connu, nom nettoyé, numéro seulement pour une demande de rendez-vous, langue, fraîcheur.
         * Le message ne peut JAMAIS décider qu'une alerte est « entrée » ou « essai » : ces champs
         * sont fixés ici (seule l'alerte de test du serveur est marquée essai, et elle n'ouvre rien).
         * L'heure est celle de RÉCEPTION sur le téléphone, sauf message arrivé en retard (plus de réseau) : c'est alors
         * l'heure d'envoi. Sinon une sonnerie vieille de 10 min passerait pour toute fraîche, et ouvrirait sans code.
         */
        fun depuisServeur(id: String, motif: String, nom: String, tel: String, langue: String,
                          envoi: Long, maintenant: Long, test: Boolean = false): Alerte? {
            if (!ID_SERVEUR.matches(id)) return null
            if (motif !in setOf("rdv", "demande", "facteur", "sonnette")) return null
            if (kotlin.math.abs(maintenant - envoi) > MAX_DECALAGE) return null      // message trop vieux (rejeu)
            val sansNom = motif == "facteur" || motif == "sonnette"
            val n = if (sansNom) "" else nomPropre(nom)
            if (!sansNom && n.isEmpty()) return null
            val l = if (langue in LANGUES && langue != "fr") langue else ""
            val t = if (motif == "demande") telValide(tel) else ""
            val heure = if (maintenant - envoi > RETARD) envoi else maintenant
            return Alerte(id, motif, n, t, l, heure, ouverte = false, essai = test)
        }

        /** Photo de la sonnette : seulement une adresse https sans espace, 1500 caractères au plus (même règle que le serveur). */
        fun adresseSure(u: String): String =
            if (Regex("^https://[^\\s<>\"]+$").matches(u) && u.length <= 1500) u else ""

        /**
         * Numéro de téléphone accepté (règle pure, testée, IDENTIQUE à celle du serveur) : espaces,
         * points, tirets et parenthèses retirés, puis un « + » facultatif et 8 à 15 chiffres.
         * Sinon : vide (jamais de lien « tel: » douteux).
         */
        fun telValide(t: String): String {
            val propre = t.replace(SEPARATEURS_TEL, "")
            return if (Regex("^\\+?[0-9]{8,15}$").matches(propre)) propre else ""
        }
    }
}

/**
 * Porte d'entrée des écrans vers la [ListeAttente], branchée ici sur le vrai téléphone :
 * rangement chiffré, notifications Android, réveil d'effacement, widget.
 */
// Seul le contexte de l'APPLICATION est gardé (il vit autant que l'appli) : pas de fuite d'écran.
@SuppressLint("StaticFieldLeak")
object Alertes {

    const val CANAL = "alertes-porte"
    const val EXTRA_ID = "alerte"
    const val EXTRA_SOURCE = "source"
    /** Bouton « Ouvrir la porte » de la notification (ouverture directe si le réglage l'autorise). */
    const val EXTRA_DIRECT = "direct"
    const val DUREE = ListeAttente.DUREE
    /** Une notification d'arrivée disparaît d'elle-même après ce délai (le bouton n'agit plus). */
    const val EXPIRATION_NOTIF = 15 * 60_000L
    /** Sonnette : sonnerie d'appel, en continu. Canal à part, pour que le praticien puisse la régler seule. */
    const val CANAL_APPEL = "sonnette-carillon"
    /** Même carillon, sans bannière : la carte est déjà à l'écran. */
    const val CANAL_CARTE = "sonnette-carillon-carte"
    /** Sonnette à laquelle personne n'a répondu : reste affichée, sans bruit. */
    const val CANAL_CALME = "sonnette-manquee"
    private val ANCIENS_CANAUX = listOf("sonnette-appel", "sonnette-carte")
    /** Deux coups brefs puis un long : reconnaissable aussi en vibreur. */
    private val VIBRATION_SONNETTE = longArrayOf(0, 200, 150, 200, 150, 900, 1300)

    @Volatile private lateinit var appli: Context

    private val afficheur by lazy { AfficheurAndroid(appli) }
    private val liste: ListeAttente by lazy {
        ListeAttente(RangementChiffre(appli), afficheur, ReveilAndroid(appli), object : ReglagesAlertes {
            override fun pleinEcran() = Fonctions.pleinEcran(appli)
            override fun deuxiemeSonnerie() = Fonctions.rappel(appli)
            override fun exigerDeverrouillage() = Coffre(appli).exigerDeverrouillage
            override fun sansCodeSonnette() = Coffre(appli).sansCodeSonnette
        }, log = Porte::log).also { l -> l.ecouter { Widgets.mettreAJour(appli) } }
    }

    private fun l(c: Context): ListeAttente { appli = c.applicationContext; return liste }

    /** Appelé quand la liste change (l'écran se met à jour tout seul). */
    fun ecouter(c: Context, f: () -> Unit) = l(c).ecouter(f)

    /** Sonneries déjà montrées sur l'écran d'appel (ou renvoyées à « Plus tard ») : jamais remontrées d'office. */
    private val montrees = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    fun noterMontree(id: String) { montrees += id }
    /**
     * Le visiteur suivant, à montrer dès que l'écran est libre. Une minute : il a pu sonner pendant que la porte
     * s'ouvrait pour le précédent.
     */
    fun aMontrer(c: Context): Alerte? = l(c).liste().filter {
        it.motif == "sonnette" && !it.ouverte && it.id !in montrees && System.currentTimeMillis() - it.heure in 0..60_000
    }.maxByOrNull { it.heure }
    fun arreterEcoute(c: Context, f: () -> Unit) = l(c).arreterEcoute(f)

    fun liste(c: Context): List<Alerte> = l(c).liste()
    fun purger(c: Context) = l(c).purger()
    fun ajouter(c: Context, a: Alerte): Boolean = l(c).ajouter(a)
    fun rappeler(c: Context, id: String) = l(c).rappeler(id)
    fun faireEntrer(c: Context, debut: Long, seulementEssais: Boolean) = l(c).faireEntrer(debut, seulementEssais)
    fun marquerEntree(c: Context, id: String) = l(c).marquerEntree(id)
    fun quiAttend(c: Context, debut: Long) = l(c).quiAttend(debut)
    fun vientDeSonner(c: Context, id: String?) = l(c).vientDeSonner(id, System.currentTimeMillis())
    fun vientDArriver(c: Context) = l(c).vientDArriver(System.currentTimeMillis())
    fun enAttente(c: Context, id: String?) = l(c).enAttente(id)
    fun estArriveeDEssai(c: Context, id: String?) = l(c).estArriveeDEssai(id)
    fun effacer(c: Context) = l(c).effacer()

    /** Le praticien a répondu (« Plus tard », ouverture) : la sonnerie s'arrête, l'alerte reste affichée. true si ça sonnait. */
    fun calmer(c: Context, id: String?): Boolean { l(c); return id != null && afficheur.calmer(id) }

    /** Le praticien ouvre (écran d'appel, carte, cadenas, accueil…) : ça se tait tout de suite, partout. */
    fun taire(c: Context) { l(c); afficheur.taire() }

    /**
     * « Plus tard », le MÊME geste partout : ça se tait, l'écran d'appel et la carte s'en vont, la personne reste
     * dans la liste de l'accueil (et sa page lui dit d'attendre, jamais pour un essai).
     */
    fun plusTard(c: Context, id: String?) {
        // « Plus tard » pendant que la porte s'ouvre : on n'ouvre plus (sans effet si l'ordre est déjà parti).
        if ((Porte.etat as? Porte.Etat.EnCours)?.operation == Porte.Operation.OUVERTURE) Porte.annuler()
        calmer(c, id)
        if (id != null) noterMontree(id)
        fr.cabinet.porte.sonnette.BulleSonnette.ranger(c)
        if (id != null && !estArriveeDEssai(c, id)) Serveur.enConsultation(c, id)
    }

    /** Android 14+ : l'écran plein « Quelqu'un attend » peut être refusé par le téléphone. */
    fun pleinEcranAutorise(c: Context): Boolean = android.os.Build.VERSION.SDK_INT < 34 ||
        c.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()

    /** Réglage du téléphone qui coupe le son de la sonnette (null = elle sonnera). */
    fun silence(c: Context): String? {
        creerCanal(c)
        val nm = c.getSystemService(NotificationManager::class.java)
        return when (c.getSystemService(android.media.AudioManager::class.java).ringerMode) {
            android.media.AudioManager.RINGER_MODE_SILENT -> "téléphone en silencieux"
            android.media.AudioManager.RINGER_MODE_VIBRATE -> "téléphone en vibreur"
            else -> "Ne pas déranger allumé".takeIf {
                nm.currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL &&
                    nm.getNotificationChannel(SonSonnette.canalAppel(c))?.canBypassDnd() != true
            // Android récent joue la sonnette au volume des NOTIFICATIONS, pas à celui des appels.
            } ?: "volume des notifications à zéro".takeIf {
                c.getSystemService(android.media.AudioManager::class.java).getStreamVolume(android.media.AudioManager.STREAM_NOTIFICATION) == 0
            }
        }
    }

    /** Ce qui empêche la sonnette de sonner fort et de s'afficher, en clair (vide = tout est prêt). */
    fun freins(c: Context): List<String> {
        creerCanal(c)
        val nm = c.getSystemService(NotificationManager::class.java)
        val canal = nm.getNotificationChannel(SonSonnette.canalAppel(c))
        return listOfNotNull(
            "notifications coupées".takeIf { !nm.areNotificationsEnabled() || canal?.importance == NotificationManager.IMPORTANCE_NONE },
            "écran plein refusé".takeIf { !pleinEcranAutorise(c) || !Fonctions.pleinEcran(c) },
            silence(c),
            "son de la sonnette retiré".takeIf { canal != null && canal.importance != NotificationManager.IMPORTANCE_NONE &&
                (canal.sound == null || canal.importance < NotificationManager.IMPORTANCE_DEFAULT) },
        )
    }
    /** La photo vient d'arriver : elle s'ajoute à la notification déjà affichée, sans couper la sonnerie. */
    fun photoArrivee(c: Context, id: String) { l(c); afficheur.photoArrivee(id) }

    /** Fausse sonnerie complète (son, écran, photo) : n'ouvre jamais la vraie porte. */
    fun fausseSonnerie(c: Context) {
        val a = Alerte(java.util.UUID.randomUUID().toString(), "sonnette", "", "", "", System.currentTimeMillis(), essai = true)
        if (ajouter(c, a)) {
            fr.cabinet.porte.sonnette.BulleSonnette.surSonnerie(c, a.id)
            fr.cabinet.porte.sonnette.PhotoSonnette.suivre(c, a)
        }
    }

    /** Le son choisi ne doit JAMAIS empêcher une alerte de partir : s'il est refusé par Android, retour au son de l'appli. */
    @Synchronized
    fun creerCanal(c: Context) {
        try { creerCanaux(c) } catch (e: Exception) {
            Porte.log("Son de la sonnette refusé par Android (${e.javaClass.simpleName}) : retour au son de l'appli")
            SonSonnette.revenirAuSonDeLAppli(c)
            creerCanaux(c)
        }
    }

    @SuppressLint("WrongConstant") // force() rend toujours une des constantes d'Android
    private fun creerCanaux(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        // Android ne laisse pas changer le son d'un canal déjà créé : nouveaux canaux, et les anciens (sonnerie du téléphone) s'en vont.
        SonSonnette.verifier(c)
        // Un canal coupé par le praticien (vacances) le reste quand on change le son.
        val presents = nm.notificationChannels.map { it.id }
        val anciens = ANCIENS_CANAUX.filter { it in presents } + SonSonnette.anciens(c, presents)
        val coupee = anciens.any { nm.getNotificationChannel(it)?.importance == NotificationManager.IMPORTANCE_NONE }
        fun force(normale: Int) = if (coupee) NotificationManager.IMPORTANCE_NONE else normale
        anciens.forEach { runCatching { nm.deleteNotificationChannel(it) } }
        if (nm.getNotificationChannel(SonSonnette.canalAppel(c)) == null) {
            nm.createNotificationChannel(NotificationChannel(SonSonnette.canalAppel(c), "On sonne à la porte (appel)", force(NotificationManager.IMPORTANCE_HIGH)).apply {
                description = "Sonne quand on appuie sur la sonnette (le son se choisit dans l'appli, Réglages)"
                if (SonSonnette.vibre(c)) { enableVibration(true); vibrationPattern = VIBRATION_SONNETTE } else enableVibration(false)
                setSound(SonSonnette.uri(c), AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build())
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            })
            nm.createNotificationChannel(NotificationChannel(CANAL_CALME, "Sonnette : sans réponse", NotificationManager.IMPORTANCE_LOW).apply {
                description = "L'alerte reste affichée après la sonnerie, sans bruit"
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            })
        }
        if (nm.getNotificationChannel(SonSonnette.canalCarte(c)) == null) nm.createNotificationChannel(
            NotificationChannel(SonSonnette.canalCarte(c), "On sonne, téléphone en main", force(NotificationManager.IMPORTANCE_DEFAULT)).apply {
                description = "Même carillon, sans bannière : la carte avec la photo est déjà à l'écran"
                if (SonSonnette.vibre(c)) { enableVibration(true); vibrationPattern = VIBRATION_SONNETTE } else enableVibration(false)
                setSound(SonSonnette.uri(c), AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build())
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            })
        if (nm.getNotificationChannel(CANAL) != null) return
        val canal = NotificationChannel(CANAL, "Quelqu'un attend à la porte", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Alertes quand un visiteur arrive"
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 400, 200, 400)
            setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build()
            )
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }
        nm.createNotificationChannel(canal)
    }
}

/**
 * La liste rangée sur le téléphone, chiffrée. Une liste abîmée est remise à zéro au lieu de faire
 * planter l'appli ; l'ancienne version en clair est convertie à la première lecture.
 */
private class RangementChiffre(private val c: Context) : RangementArrivees {
    private val prefs get() = c.getSharedPreferences("alertes", Context.MODE_PRIVATE)

    override fun lire(): List<Alerte> {
        val enClair = prefs.contains("liste")
        val brut = try { lireBrut() } catch (_: Exception) { Porte.log("Liste des arrivées illisible : remise à zéro"); "[]" }
        val l = try {
            val t = JSONArray(brut)
            (0 until t.length()).mapNotNull { runCatching { Alerte.deJson(t.getJSONObject(it)) }.getOrNull() }
        } catch (_: Exception) {
            Porte.log("Liste des arrivées illisible : remise à zéro")
            emptyList()
        }
        if (enClair || brut.isBlank()) ecrire(l)
        return l
    }

    /** Texte JSON de la liste, déchiffré. */
    private fun lireBrut(): String {
        synchronized(Companion) { secours }?.let { return it }
        prefs.getString("listeChiffree", null)?.let { bloc ->
            // Cache en mémoire : on ne redéchiffre que si le bloc a changé (affichage rapide).
            synchronized(Companion) { if (bloc == cacheBloc) cacheTexte?.let { return it } }
            return Securite.dechiffrer(CLE_LOCALE, bloc).also { synchronized(Companion) { cacheBloc = bloc; cacheTexte = it } }
        }
        return prefs.getString("liste", "[]") ?: "[]"
    }

    override fun ecrire(l: List<Alerte>) {
        val t = JSONArray()
        l.forEach { t.put(it.json()) }
        val texte = t.toString()
        // Un raté du coffre-fort d'Android ne doit JAMAIS empêcher la sonnerie : clé neuve, sinon la liste reste en
        // mémoire (jamais en clair sur le téléphone) jusqu'à la prochaine écriture réussie.
        val bloc = chiffrerSansPlanter({ Securite.chiffrer(CLE_LOCALE, texte) }, { Securite.oublierCle(CLE_LOCALE) }, Porte::log)
            ?: run { synchronized(Companion) { secours = texte }; return }
        synchronized(Companion) { cacheBloc = bloc; cacheTexte = texte; secours = null }
        prefs.edit().putString("listeChiffree", bloc).remove("liste").apply()
    }

    override fun prochainNumero(): Int {
        val n = (prefs.getInt("compteurNotif", 1000) + 1).let { if (it > 1_000_000) 1001 else it }
        prefs.edit().putInt("compteurNotif", n).apply()
        return n
    }

    companion object {
        private const val CLE_LOCALE = "alertes-locales"
        private var cacheBloc: String? = null
        private var cacheTexte: String? = null
        /** La liste, quand le coffre-fort refuse de la chiffrer. */
        private var secours: String? = null
    }
}

/** Chiffre, au besoin avec une clé neuve. null = coffre-fort en panne : à garder en mémoire, jamais en clair. */
internal fun chiffrerSansPlanter(chiffrer: () -> String, cleNeuve: () -> Unit, log: (String) -> Unit): String? =
    try { chiffrer() } catch (e: Exception) {
        log("Liste des arrivées : coffre-fort en panne (${e.javaClass.simpleName}), clé neuve")
        try { cleNeuve(); chiffrer() } catch (e2: Exception) {
            log("Liste des arrivées : gardée en mémoire seulement (${e2.javaClass.simpleName})"); null
        }
    }

/** Le réveil Android (non exact, aucune autorisation spéciale : au plus tard quelques minutes après). */
private class ReveilAndroid(private val c: Context) : ReveilPurge {
    override fun programmer(instant: Long?) {
        val am = c.getSystemService(android.app.AlarmManager::class.java) ?: return
        val pi = PendingIntent.getBroadcast(c, 0, Intent(c, PurgeAlertes::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        if (instant == null) { am.cancel(pi); return }
        runCatching { am.setAndAllowWhileIdle(android.app.AlarmManager.RTC, instant, pi) }
    }
}

/**
 * Notifications Android d'arrivée, construites d'après [ContenuNotif]. Le bouton « Ouvrir la porte »
 * mène à l'écran « maintenir pour ouvrir » (ou ouvre directement si le praticien l'a choisi dans les
 * Réglages ET que le téléphone est déverrouillé).
 */
private class AfficheurAndroid(private val c: Context) : AfficheurArrivees {
    private val nm get() = c.getSystemService(NotificationManager::class.java)

    private val principal = android.os.Handler(android.os.Looper.getMainLooper())
    /** Dernière sonnerie d'appel posée, et si elle sonne encore. */
    private var appel: ContenuNotif? = null
    private var sonne = false
    /** L'alerte en cours se voit déjà (carte, ou un de nos écrans qui montre l'appel) : la bannière serait en double. */
    private var dejaVisible = false
    private val finSonnerie = Runnable { synchronized(this) { appel?.let { calmer(it.alerteId) } } }

    @Synchronized
    override fun retirer(numero: Int) {
        if (appel?.numero == numero) oublierAppel()
        runCatching { nm.cancel(numero) }
    }
    @Synchronized
    override fun retirerTout() { oublierAppel(); nm.cancelAll() }
    private fun oublierAppel() { appel = null; sonne = false; principal.removeCallbacks(finSonnerie) }

    /** Arrête la sonnerie : seule façon sûre, retirer la notification puis la reposer sur le canal silencieux. */
    @Synchronized
    fun calmer(id: String): Boolean {
        val n = appel?.takeIf { it.alerteId == id && sonne } ?: return false
        sonne = false
        principal.removeCallbacks(finSonnerie)
        val affichee = estAffichee(n.numero)
        runCatching { nm.cancel(n.numero) }
        if (affichee) poser(n, sansBruit = true)   // balayée par le praticien : on ne la remet pas
        return true
    }

    fun taire() { synchronized(this) { appel?.alerteId }?.let { calmer(it) } }

    @Synchronized
    fun photoArrivee(id: String) {
        val n = appel?.takeIf { it.alerteId == id } ?: return
        if (!estAffichee(n.numero)) return
        // Vérifié sur un vrai Samsung : modifier une notification qui sonne COUPE sa sonnerie.
        //  - écran d'appel visible : il montre déjà la photo, on ne touche à rien (elle s'ajoutera à la fin) ;
        //  - sinon : on repose l'alerte avec la photo en la faisant sonner de nouveau.
        if (sonne && (AlerteActivity.visible || dejaVisible)) return
        poser(n, sansBruit = !sonne, miseAJour = !sonne)
    }

    override fun estAffichee(numero: Int) = nm.activeNotifications.any { it.id == numero }

    @Synchronized
    override fun afficher(n: ContenuNotif) {
        if (!n.appel) { poser(n); return }
        // Second visiteur pendant que ça sonne encore pour le premier : l'alerte du premier reste, en silence.
        appel?.takeIf { it.numero != n.numero }?.let { calmer(it.alerteId) }
        appel = n; sonne = !n.sansSon
        principal.removeCallbacks(finSonnerie)
        poser(n, sansBruit = n.sansSon)
        if (sonne) {
            principal.postDelayed(finSonnerie, SonSonnette.duree(c))
            ServiceAppel.demarrer(c)   // sinon Android peut geler l'appli avant la photo et la fin de la sonnerie
        }
    }

    private fun poser(n: ContenuNotif, sansBruit: Boolean = false, miseAJour: Boolean = false) {
        Alertes.creerCanal(c)
        val enAppel = n.appel && !sansBruit
        if (enAppel) dejaVisible = (fr.cabinet.porte.sonnette.BulleSonnette.suffit(c) || MainActivity.visible || AlerteActivity.visible) &&
            // « Ne pas déranger » : seul le canal d'appel peut avoir reçu une exception du praticien.
            nm.currentInterruptionFilter <= NotificationManager.INTERRUPTION_FILTER_ALL &&
            (nm.getNotificationChannel(SonSonnette.canalCarte(c))?.importance ?: 0) >= NotificationManager.IMPORTANCE_DEFAULT &&
            // Sonnette coupée par le praticien (vacances) : elle l'est aussi téléphone en main.
            nm.getNotificationChannel(SonSonnette.canalAppel(c))?.importance != NotificationManager.IMPORTANCE_NONE
        val sansBanniere = dejaVisible && !Fonctions.banniere(c)
        val canal = if (!n.appel) Alertes.CANAL else if (sansBruit) Alertes.CANAL_CALME
            else if (sansBanniere) SonSonnette.canalCarte(c) else SonSonnette.canalAppel(c)
        val photo = if (n.appel) fr.cabinet.porte.sonnette.PhotoSonnette.pourNotification(n.alerteId) else null
        val drapeaux = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val ecranAlerte = PendingIntent.getActivity(c, n.numero * 4,
            AlerteActivity.intent(c, n.alerteId, Source.ECRAN_ALERTE, direct = false), drapeaux)
        val boutonOuvrir = PendingIntent.getActivity(c, n.numero * 4 + 1,
            AlerteActivity.intent(c, n.alerteId, Source.NOTIFICATION, direct = true), drapeaux)
        val appli = PendingIntent.getActivity(c, n.numero * 4 + 2,
            Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), drapeaux)
        val b = Notification.Builder(c, canal)
            .setSmallIcon(R.drawable.ic_tuile)
            .setContentTitle(n.titre)
            .setContentText(n.texte)
            .setCategory(if (enAppel) Notification.CATEGORY_CALL else Notification.CATEGORY_MESSAGE)
            .setWhen(n.heure).setShowWhen(true)
            .setAutoCancel(true)
            // Sonnerie d'appel : filet, si Android arrête l'appli avant [finSonnerie], le son s'arrête quand même.
            .setTimeoutAfter(if (enAppel) SonSonnette.duree(c) + 10_000 else Alertes.EXPIRATION_NOTIF)
            // Sonnette : toucher l'alerte ouvre l'écran d'appel avec la photo (pas l'accueil).
            .setContentIntent(if (n.appel) ecranAlerte else appli)
            // Pas de recopie sur une montre connectée : le bouton « Ouvrir » ne doit être touché que sur le téléphone.
            .setLocalOnly(true)
            .addAction(Notification.Action.Builder(null, "Ouvrir la porte", boutonOuvrir).apply {
                // Android 12+ : le bouton exige le déverrouillage du téléphone (si le réglage le demande).
                if (android.os.Build.VERSION.SDK_INT >= 31) setAuthenticationRequired(n.deverrouillageExige)
            }.build())
        val publique = Notification.Builder(c, canal)
            .setSmallIcon(R.drawable.ic_tuile)
            .setContentTitle(n.titrePublic)
            .setContentText(n.textePublic)
        if (photo != null) listOf(b, publique).forEach {
            it.setLargeIcon(photo).setStyle(Notification.BigPictureStyle().bigPicture(photo).bigLargeIcon(null as android.graphics.Bitmap?))
        }
        b.setPublicVersion(publique.build())
        if (n.pleinEcran && !(n.appel && (sansBruit || sansBanniere))) b.setFullScreenIntent(ecranAlerte, true)
        if (n.sansSon || miseAJour) b.setOnlyAlertOnce(true)
        try {
            nm.notify(n.numero, b.build().apply { if (enAppel) flags = flags or Notification.FLAG_INSISTENT })
        } catch (e: SecurityException) { Porte.log("Alerte : notification refusée par Android, visible seulement dans l'appli") }
    }
}

/** Réveil programmé par la [ListeAttente] : efface les arrivées de plus de 12 h, appli ouverte ou non. */
class PurgeAlertes : android.content.BroadcastReceiver() {
    // Aussi appelé au redémarrage du téléphone : Android efface alors les réveils programmés,
    // la purge efface ce qui a dépassé 12 h et reprogramme le prochain réveil.
    override fun onReceive(c: Context, i: android.content.Intent) {
        // Seulement notre réveil (sans action) ou le redémarrage du téléphone.
        if (i.action != null && i.action != android.content.Intent.ACTION_BOOT_COMPLETED) return
        Alertes.purger(c)
    }
}
