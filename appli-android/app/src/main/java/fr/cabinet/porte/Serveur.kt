package fr.cabinet.porte

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import com.google.firebase.messaging.FirebaseMessaging
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Lien avec le serveur Cloudflare (page des visiteurs).
 *
 *  - Relier le téléphone : une seule fois, avec le CODE D'INSCRIPTION choisi par toi dans
 *    Cloudflare. Le téléphone envoie son adresse Firebase et sa clé PUBLIQUE ; le serveur répond
 *    par un jeton secret propre à ce téléphone. Personne d'autre ne peut se faire passer pour lui.
 *  - Recevoir : les alertes arrivent chiffrées par Firebase (voir ServiceAlertes, CryptoAlertes).
 *  - Envoyer : « porte ouverte » (écran vert chez le visiteur) et « J'arrive ».
 * Uniquement en HTTPS. Les secrets (clé privée, jeton) sont chiffrés par le coffre Android.
 */
object Serveur {

    private val fil = Executors.newSingleThreadExecutor()
    private val principal = Handler(Looper.getMainLooper())
    private const val CLE_LOCALE = "serveur-alertes"

    private fun prefs(c: Context) = c.getSharedPreferences("serveur", Context.MODE_PRIVATE)

    fun estRelie(c: Context) = prefs(c).contains("jeton") && prefs(c).contains("adresse")
    /** Le serveur a refusé le jeton (téléphone délié ou base effacée) : il faut relier de nouveau. */
    fun liaisonPerdue(c: Context) = !estRelie(c) && prefs(c).getBoolean("perdu", false)
    fun adresse(c: Context): String? = prefs(c).getString("adresse", null)
    /** Pour pré-remplir « Relier » : l'adresse actuelle, ou celle d'avant une liaison perdue. */
    fun adresseConnue(c: Context): String? = adresse(c) ?: prefs(c).getString("derniereAdresse", null)

    private fun secret(c: Context, nom: String): String? =
        prefs(c).getString(nom, null)?.let { runCatching { Securite.dechiffrer(CLE_LOCALE, it) }.getOrNull() }

    private fun garderSecret(c: Context, nom: String, valeur: String) =
        prefs(c).edit().putString(nom, Securite.chiffrer(CLE_LOCALE, valeur)).apply()

    // ---------------------------------------------------------------- clés du téléphone

    /**
     * Paire de clés du téléphone (créée en reliant ; la clé privée ne quitte jamais le téléphone).
     * Si elle devient illisible plus tard, on n'en recrée PAS une en silence (le serveur garderait
     * l'ancienne clé publique et toutes les alertes seraient illisibles) : le téléphone se déclare
     * « plus relié » et l'accueil le dit.
     */
    private fun paire(c: Context, creer: Boolean = false): CryptoAlertes.Paire {
        val sk = secret(c, "clePrivee")?.let { Base64.decode(it, Base64.NO_WRAP) }
        val pk = prefs(c).getString("clePublique", null)?.let { Base64.decode(it, Base64.NO_WRAP) }
        if (sk != null && pk != null) return CryptoAlertes.Paire(sk, pk)
        if (!creer) {
            if (estRelie(c)) {
                prefs(c).edit().putString("derniereAdresse", adresse(c)).remove("jeton").remove("adresse").putBoolean("perdu", true).apply()
                Porte.log("Clé du téléphone illisible : à relier de nouveau")
            }
            throw IllegalStateException("clé du téléphone illisible")
        }
        val p = CryptoAlertes.genererPaire()
        garderSecret(c, "clePrivee", Base64.encodeToString(p.privee, Base64.NO_WRAP))
        prefs(c).edit().putString("clePublique", Base64.encodeToString(p.publique, Base64.NO_WRAP)).apply()
        return p
    }

    /**
     * Déchiffre un message Firebase { v, type, e, n, c }. Renvoie le contenu JSON, ou null si le
     * message est mal formé, altéré, ou chiffré pour un autre téléphone.
     */
    fun dechiffrer(c: Context, d: Map<String, String>): JSONObject? = try {
        val type = d["type"] ?: ""
        require(d["v"] == "1")
        val p = paire(c)
        val clair = try {
            CryptoAlertes.dechiffrer(p.privee, p.publique,
                Base64.decode(d["e"], Base64.NO_WRAP), Base64.decode(d["n"], Base64.NO_WRAP),
                Base64.decode(d["c"], Base64.NO_WRAP), "v1|$type")
        } finally { p.privee.fill(0) }
        JSONObject(String(clair, Charsets.UTF_8))
    } catch (e: Exception) {
        Porte.log("Message du serveur refusé (${e.javaClass.simpleName})")
        null
    }

    // ---------------------------------------------------------------- appels au serveur

    private class Reponse(val code: Int, val corps: JSONObject?)

    private fun appel(c: Context, chemin: String, corps: JSONObject, avecJeton: Boolean = true, adresseImposee: String? = null): Reponse {
        val base = (adresseImposee ?: adresse(c) ?: throw IllegalStateException("téléphone pas relié au serveur")).trimEnd('/')
        require(base.startsWith("https://")) { "adresse du serveur non sécurisée (https:// obligatoire)" }
        val cx = URL(base + chemin).openConnection() as HttpURLConnection
        try {
            cx.requestMethod = "POST"
            cx.connectTimeout = 10_000; cx.readTimeout = 10_000
            cx.doOutput = true
            cx.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            if (avecJeton) cx.setRequestProperty("Authorization", "Bearer " + (secret(c, "jeton") ?: throw IllegalStateException("jeton absent")))
            cx.outputStream.use { it.write(corps.toString().toByteArray(Charsets.UTF_8)) }
            val code = cx.responseCode
            if (code == 401 && avecJeton) {
                // Le serveur ne reconnaît plus ce téléphone : on l'oublie, l'accueil affichera « Plus relié ».
                prefs(c).edit().remove("jeton").remove("adresse").remove(CLE_OUVERTS).remove(CLE_RATEES).putBoolean("perdu", true)
                    .putString("derniereAdresse", adresse(c)).apply()
                throw IllegalStateException("le serveur ne reconnaît plus ce téléphone : relie-le de nouveau")
            }
            val texte = (if (code in 200..299) cx.inputStream else cx.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            return Reponse(code, runCatching { JSONObject(texte) }.getOrNull())
        } finally { cx.disconnect() }
    }

    /** Exécute un appel hors de l'écran ; un message null = rien à dire (pas de ligne dans le journal). */
    private fun enFond(f: () -> String?, fini: ((Boolean, String) -> Unit)?) {
        fil.execute {
            val (ok, message) = try { true to f() } catch (e: Exception) { false to messageErreurReseau(e) }
            if (message != null) Porte.log((if (ok) "Serveur : " else "Serveur, échec : ") + message)
            fini?.let { principal.post { it(ok, message ?: "") } }
        }
    }

    /** Relie ce téléphone au serveur (une fois), avec le code d'inscription choisi dans Cloudflare. */
    fun relier(c: Context, adresseServeur: String, code: String, fini: (Boolean, String) -> Unit) {
        val ctx = c.applicationContext
        val base = adresseServeur.trim().trimEnd('/').let { if (it.startsWith("http")) it else "https://$it" }
        FirebaseMessaging.getInstance().token.addOnCompleteListener { t ->
            if (!t.isSuccessful) { fini(false, "Firebase indisponible : ${t.exception?.message}"); return@addOnCompleteListener }
            val jetonFirebase = t.result
            enFond({
                val p = paire(ctx, creer = true)
                p.privee.fill(0)
                val r = appel(ctx, "/api/appareil/inscrire", JSONObject()
                    .put("code", code).put("token", jetonFirebase)
                    .put("cle", Base64.encodeToString(p.publique, Base64.NO_WRAP))
                    .put("nom", android.os.Build.MODEL), avecJeton = false, adresseImposee = base)
                val jeton = r.corps?.optString("jeton").orEmpty()
                if (r.code != 200 || jeton.length < 20) throw IllegalStateException(
                    when (r.code) {
                        403 -> "code d'inscription refusé"
                        429 -> "trop d'essais : réessaie dans 15 minutes"
                        409 -> "trop de téléphones déjà reliés (délie-en un d'abord)"
                        else -> "le serveur a répondu ${r.code}"
                    })
                prefs(ctx).edit().putString("adresse", base).remove("perdu")
                    .putLong("vu", System.currentTimeMillis()).putBoolean("tokenAEnvoyer", false).apply()
                garderSecret(ctx, "jeton", jeton)
                "téléphone relié au serveur"
            }, fini)
        }
    }

    /** Firebase a changé l'adresse de ce téléphone : on prévient le serveur (et on réessaiera si ça échoue). */
    fun majToken(c: Context, token: String) {
        if (estRelie(c)) envoyerToken(c.applicationContext, token)
    }

    private const val SIGNE_DE_VIE_MS = 6 * 3_600_000L
    private const val CLE_OUVERTS = "ouvertsAEnvoyer"
    private const val CLE_RATEES = "rateesAEnvoyer"
    private val ID_SERVEUR = Regex("[0-9a-f]{32}")

    /**
     * À chaque retour dans l'appli et à chaque alerte reçue : renvoie ce qui n'a pas pu partir
     * (écran vert du visiteur, nouvelle adresse Firebase) et, toutes les 6 heures, envoie l'adresse
     * Firebase comme signe de vie. Si le serveur ne reconnaît plus le téléphone, l'accueil le dira
     * au lieu de rester silencieux.
     */
    fun signeDeVie(c: Context) {
        val ctx = c.applicationContext
        if (!estRelie(ctx)) return
        envoyerOuvertures(ctx)
        envoyerRatees(ctx)
        val p = prefs(ctx)
        if (!p.getBoolean("tokenAEnvoyer", false) && System.currentTimeMillis() - p.getLong("vu", 0) < SIGNE_DE_VIE_MS) return
        FirebaseMessaging.getInstance().token.addOnSuccessListener { envoyerToken(ctx, it) }
    }

    private fun envoyerToken(c: Context, token: String) {
        prefs(c).edit().putBoolean("tokenAEnvoyer", true).apply()
        enFond({
            val r = appel(c, "/api/appareil/token", JSONObject().put("token", token))
            if (r.code != 200) throw IllegalStateException("adresse Firebase non envoyée (${r.code}), nouvel essai plus tard")
            prefs(c).edit().putBoolean("tokenAEnvoyer", false).putLong("vu", System.currentTimeMillis()).apply()
            "adresse Firebase à jour"
        }, null)
    }

    /** La porte s'est ouverte (ou la personne est entrée) : leur page passe au vert. Gardé jusqu'à réussite. */
    fun signalerOuverture(c: Context, ids: List<String>) {
        val valides = ids.filter { ID_SERVEUR.matches(it) } // les alertes d'essai locales n'existent pas côté serveur
        if (valides.isEmpty() || !estRelie(c)) return
        val ctx = c.applicationContext
        synchronized(this) {
            val l = (ouvertsAEnvoyer(ctx) + valides).distinct().takeLast(40)
            // Une correction « porte pas ouverte » encore en attente pour eux n'a plus lieu d'être.
            prefs(ctx).edit().putString(CLE_OUVERTS, JSONArray(l).toString())
                .putString(CLE_RATEES, JSONArray(lire(ctx, CLE_RATEES) - valides.toSet()).toString()).apply()
        }
        envoyerOuvertures(ctx)
    }

    /**
     * Correction : la page de ces personnes est passée au vert dès que la serrure a accepté l'ordre,
     * mais la serrure n'a pas confirmé l'ouverture. Leur page affiche aussitôt « Si la porte s'est
     * refermée, merci de sonner » et le serveur les remet en attente (deuxième sonnerie comprise).
     * Envoyé APRÈS l'écran vert (un seul fil d'envoi) ; un écran vert pas encore parti est retiré.
     */
    fun signalerRatee(c: Context, ids: List<String>) {
        val valides = ids.filter { ID_SERVEUR.matches(it) }
        if (valides.isEmpty() || !estRelie(c)) return
        val ctx = c.applicationContext
        synchronized(this) {
            prefs(ctx).edit().putString(CLE_OUVERTS, JSONArray(ouvertsAEnvoyer(ctx) - valides.toSet()).toString())
                .putString(CLE_RATEES, JSONArray((lire(ctx, CLE_RATEES) + valides).distinct().takeLast(40)).toString()).apply()
        }
        envoyerRatees(ctx)
    }

    private fun envoyerRatees(c: Context) {
        enFond({
            val ids = synchronized(this) { lire(c, CLE_RATEES) }.take(20)
            if (ids.isEmpty()) return@enFond null
            val r = appel(c, "/api/app/ratee", JSONObject().put("ids", JSONArray(ids)))
            // 404 : serveur pas encore recollé (ancienne version) ; 400 : refusés pour de bon.
            if (r.code != 200 && r.code != 400 && r.code != 404) throw IllegalStateException("correction « porte pas ouverte » non envoyée (${r.code}), nouvel essai plus tard")
            synchronized(this) {
                prefs(c).edit().putString(CLE_RATEES, JSONArray(lire(c, CLE_RATEES) - ids.toSet()).toString()).apply()
            }
            "page du visiteur corrigée : porte pas ouverte (${ids.size})"
        }, null)
    }

    private fun ouvertsAEnvoyer(c: Context): List<String> = lire(c, CLE_OUVERTS)

    private fun lire(c: Context, cle: String): List<String> = runCatching {
        val a = JSONArray(prefs(c).getString(cle, "[]")); List(a.length()) { a.getString(it) }
    }.getOrDefault(emptyList())

    private fun envoyerOuvertures(c: Context) {
        enFond({
            val ids = synchronized(this) { ouvertsAEnvoyer(c) }.take(20)
            if (ids.isEmpty()) return@enFond null
            val r = appel(c, "/api/app/ouvert", JSONObject().put("ids", JSONArray(ids)))
            // 400 = identifiants refusés pour de bon : inutile de réessayer indéfiniment.
            if (r.code != 200 && r.code != 400) throw IllegalStateException("écran vert non envoyé (${r.code}), nouvel essai plus tard")
            synchronized(this) {
                prefs(c).edit().putString(CLE_OUVERTS, JSONArray(ouvertsAEnvoyer(c) - ids.toSet()).toString()).apply()
            }
            "écran vert envoyé (${ids.size})"
        }, null)
    }

    /** L'alerte est bien arrivée sur ce téléphone : la page du visiteur affiche « Message bien reçu ». */
    fun accuserReception(c: Context, id: String) {
        if (!ID_SERVEUR.matches(id) || !estRelie(c)) return
        val ctx = c.applicationContext
        enFond({
            val r = appel(ctx, "/api/app/recu", JSONObject().put("id", id))
            if (r.code != 200) throw IllegalStateException("accusé de réception non envoyé (${r.code})")
            null
        }, null)
    }

    /** « Plus tard » : la page du visiteur affiche « Merci de patienter : le praticien est en consultation ». */
    fun enConsultation(c: Context, id: String) {
        enFond({
            val r = appel(c, "/api/app/consultation", JSONObject().put("id", id))
            if (r.code != 200) throw IllegalStateException("« en consultation » non envoyé (${r.code})")
            null
        }, null)
    }

    /** « J'arrive dans N minutes » : affiché sur la page du visiteur. */
    fun repondre(c: Context, id: String, minutes: Int, fini: (Boolean, String) -> Unit) {
        enFond({
            val r = appel(c, "/api/app/reponse", JSONObject().put("id", id).put("minutes", minutes))
            if (r.code != 200) throw IllegalStateException("le serveur a répondu ${r.code}")
            "réponse envoyée"
        }, fini)
    }

    /** Demande au serveur une alerte de TEST (chiffrée, par Firebase) : vérifie toute la chaîne. */
    fun tester(c: Context, fini: (Boolean, String) -> Unit) {
        enFond({
            val r = appel(c, "/api/app/test", JSONObject())
            if (r.code != 200) throw IllegalStateException("le serveur a répondu ${r.code}")
            "alerte de test demandée : elle doit arriver dans quelques secondes"
        }, fini)
    }

    /**
     * Sonnette Imou par le cloud : [action] « activer » (le serveur demande à Imou de le prévenir à chaque
     * appui) ou « etat » (branchée ? + les derniers messages reçus d'Imou). Réponse du serveur, ou message d'erreur.
     */
    fun imou(c: Context, action: String, fini: (JSONObject?, String) -> Unit) {
        val ctx = c.applicationContext
        fil.execute {
            val (rep, msg) = try {
                val r = appel(ctx, "/api/app/imou", JSONObject().put("action", action))
                if (r.code == 200 && r.corps != null) r.corps to ""
                else null to (r.corps?.optString("erreur")?.takeIf { it.isNotBlank() } ?: "le serveur a répondu ${r.code}")
            } catch (e: Exception) { null to messageErreurReseau(e) }
            Porte.log("Sonnette Imou ($action) : " + (if (rep != null) "ok" else "échec, $msg"))
            principal.post { fini(rep, msg) }
        }
    }

    /**
     * Adresses https temporaires de la vidéo ouverte pour la sonnerie en cours (l'appli en tire UNE photo, voir
     * ImageVideo). À appeler hors de l'écran, sur un fil à part : l'ordre « porte ouverte » envoyé au serveur ne
     * doit jamais attendre derrière une photo.
     */
    @androidx.annotation.WorkerThread
    fun videoSonnette(c: Context): fr.cabinet.porte.sonnette.ImageVideo.Adresses {
        val r = appel(c.applicationContext, "/api/app/imou", JSONObject().put("action", "photo").put("video", true))
        fun lue(nom: String) = Alerte.adresseSure(r.corps?.optString(nom).orEmpty())
        val a = fr.cabinet.porte.sonnette.ImageVideo.Adresses(petite = lue("video"), hd = lue("hd"))
        if (a.petite.isEmpty() && a.hd.isEmpty())
            error(r.corps?.optString("erreur")?.takeIf { it.isNotBlank() } ?: "le serveur a répondu ${r.code}")
        return a
    }


    /** Délie ce téléphone (le serveur l'oublie aussi). */
    fun delier(c: Context, fini: (Boolean, String) -> Unit) {
        val ctx = c.applicationContext
        enFond({
            val su = runCatching { appel(ctx, "/api/appareil/supprimer", JSONObject()).code == 200 }.getOrDefault(false) || liaisonPerdue(ctx) // déjà inconnu du serveur
            prefs(ctx).edit().clear().apply() // la clé est effacée : même prévenu, ce téléphone ne peut plus rien lire
            if (su) "téléphone délié du serveur"
            else "téléphone délié, mais le serveur n'a pas pu être prévenu : retire-le aussi dans Cloudflare (base D1, table « appareils »)"
        }, fini)
    }
}

/** Erreurs réseau d'Android (en anglais) traduites en phrases simples ; les nôtres sont déjà en français. */
internal fun messageErreurReseau(e: Exception): String = when (e) {
    is java.net.UnknownHostException -> "adresse du serveur introuvable : vérifie l'adresse, ou le réseau (Wi-Fi, données)"
    is java.net.SocketTimeoutException -> "le serveur ne répond pas : réessaie dans un instant"
    is java.net.ConnectException, is java.net.NoRouteToHostException -> "pas de connexion au serveur : vérifie le Wi-Fi ou les données"
    is javax.net.ssl.SSLException -> "connexion sécurisée impossible : vérifie l'adresse du serveur"
    is java.io.IOException -> "problème de réseau : réessaie dans un instant"
    else -> e.message ?: e.javaClass.simpleName
}

