// Les réglages de la sonnette : son, volume, durée, vibration, et le branchement Imou.
@file:SuppressLint("MissingPermission", "SetTextI18n") // autorisations vérifiées avant chaque appel ; appli en français uniquement

package fr.cabinet.porte

import android.annotation.SuppressLint
import android.content.Intent
import android.provider.Settings
import android.view.View
import fr.cabinet.porte.sonnette.SonSonnette
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Serveur attendu par cette version de l'appli (VERSION dans cloudflare-worker.js). */
private const val VERSION_SERVEUR = 41

/**
 * Sonnette Imou par le cloud : brancher (le serveur demande à Imou de le prévenir à chaque appui),
 * puis voir les derniers messages reçus d'Imou, avec le délai entre l'appui et l'arrivée au serveur.
 */
internal fun MainActivity.carteSonnetteCloud(): View {
    val p = ui.p
    val k = ui.carte()
    k.addView(ui.titre("Sonnette Imou"))
    k.addView(ui.texte("Quand on sonne, Imou prévient le serveur, qui prévient ce téléphone (« On sonne à la porte »).", 15f, couleur = p.gris))
    k.addView(ui.texte("Il faut d'abord ranger IMOU_APP_ID et IMOU_APP_SECRET dans Cloudflare.", 13f, couleur = p.gris))
    k.addView(ui.bouton("Brancher la sonnette Imou") {
        toast("Branchement en cours…")
        Serveur.imou(this, "activer") { r, msg ->
            if (r != null) toast("Branchement demandé à Imou : regarde « Voir les dernières sonneries » dans 1 minute.")
            else toast("❌ $msg")
        }
    })
    // Tout le trajet d'un vrai appui, sans appuyer : serveur, Firebase, son, écran d'appel, vraie photo.
    k.addView(ui.boutonDiscret("Essai complet, sans appuyer") { essaiComplet() })
    k.addView(ui.boutonDiscret("Voir les dernières sonneries") {
        Serveur.imou(this, "etat") { r, msg ->
            if (r == null) { toast("❌ $msg"); return@imou }
            val heure = SimpleDateFormat("dd/MM HH:mm:ss", Locale.FRANCE)
            val lignes = mutableListOf<String>()
            lignes += when (r.opt("branchee")) {
                true -> "✅ Branchée"
                false -> "❌ Pas branchée : touche « Brancher la sonnette Imou »"
                else -> "⚠️ Imou ne répond pas : ${r.optString("erreur")}"
            }
            if (r.optInt("version") < VERSION_SERVEUR) lignes += "⚠️ Serveur pas à jour : recolle-le dans Cloudflare, puis Deploy"
            lignes += fr.cabinet.porte.sonnette.SanteSonnette.resume(r.optJSONObject("sante"))
            Alertes.freins(this).forEach { lignes += "⚠️ Ce téléphone : $it" }
            lignes += "\nSUR CE TÉLÉPHONE"
            lignes += fr.cabinet.porte.sonnette.JournalSonnette.lignes(this).ifEmpty { listOf("Aucune sonnerie reçue pour l'instant.") }
            lignes += "\nAU SERVEUR"
            val liste = r.optJSONArray("sonneries")
            if (liste == null || liste.length() == 0) lignes += "\nAucun message d'Imou pour l'instant."
            else for (i in 0 until liste.length()) {
                val l = liste.getJSONObject(i)
                val t = l.optLong("t")
                val delai = l.optLong("timou").takeIf { it > 0 }?.let { " · reçu en ${(t - it) / 1000} s" } ?: ""
                val type = when (l.optString("type")) {
                    "call.session.called", "callBellEvent", "callEvent" -> "appui"
                    else -> l.optString("type")
                }
                lignes += "\n${heure.format(Date(t))} · $type · ${if (l.optInt("photo") == 1) "photo ✓" else "sans photo"} · ${l.optString("issue")}$delai"
            }
            // Sonner dès que la sonnette se réveille = immédiat, mais un simple passage peut aussi faire sonner.
            val reveil = r.optBoolean("reveil", true)
            lignes.add(1, if (reveil) "✅ Sonne dès le réveil de la sonnette (immédiat)" else "⚠️ Sonne seulement à la fin de l'appel (30 s après)")
            android.app.AlertDialog.Builder(this).setTitle("Sonnette Imou").setMessage(ui.signes(lignes.joinToString("\n")))
                .setPositiveButton("OK", null)
                .setNeutralButton(if (reveil) "Fausses alertes ? Ralentir" else "Sonner tout de suite") { _, _ ->
                    Serveur.imou(this, if (reveil) "reveil-non" else "reveil-oui") { rep, m ->
                        toast(if (rep == null) "❌ $m" else if (reveil) "Sonnera 30 s après l'appui, sans fausse alerte" else "Sonnera dès le réveil de la sonnette")
                    }
                }.show()
        }
    })
    return k
}

/** Tout ce qui règle la sonnette, au même endroit. Chaque changement se fait entendre tout de suite. */
internal fun MainActivity.afficherSonnette() {
    val p = ui.p
    val col = ui.colonne()
    enTete(col, "Sonnette", retour = true)
    fun titre(t: String) = col.addView(ui.texte(t, 15f, true).apply { setPadding(ui.px(8), ui.px(20), 0, 0) })
    fun note(t: String) = col.addView(ui.texte(t, 13f, couleur = p.gris).apply { setPadding(ui.px(8), ui.px(6), 0, 0) })

    Alertes.freins(this).takeIf { it.isNotEmpty() }?.let { note("⚠️ " + it.joinToString(", ")) }
    col.addView(ui.espace(8))
    col.addView(ui.groupe().also { g ->
        ui.ajouter(g, ui.ligne(R.drawable.ic_cloche, "Son", SonSonnette.nom(this)) { choisirSonnerie() })
        ui.ajouter(g, ui.ligne(R.drawable.ic_telephone, "Essayer la sonnette", "La vraie porte ne bouge pas") {
            if (Serveur.estRelie(this)) essaiComplet() else Alertes.fausseSonnerie(this)
        })
    })

    titre("Volume")
    col.addView(ui.segments(listOf("Doux", "Moyen", "Fort", "Maximum"), SonSonnette.niveau(this), "Volume") { i ->
        if (SonSonnette.reglerNiveau(this, i)) { Porte.log("Réglage : volume de la sonnette = ${i + 1}/4"); SonSonnette.ecouter(this) }
        else toast("Enlève d'abord le mode vibreur ou silencieux du téléphone")
        afficher(Ecran.SONNETTE)
    })
    note("Ce volume vaut aussi pour les autres notifications du téléphone.")

    titre("Durée, si tu ne réponds pas")
    col.addView(ui.segments(SonSonnette.DUREES.map { it.second }, SonSonnette.rangDuree(this), "Durée") { i ->
        SonSonnette.reglerDuree(this, i); Porte.log("Réglage : durée de la sonnette = ${SonSonnette.DUREES[i].second}")
        afficher(Ecran.SONNETTE)
    })

    col.addView(ui.espace(20))
    col.addView(ui.groupe().also { g ->
        ui.ajouter(g, ui.ligneInterrupteur(R.drawable.ic_vibreur, "Vibrer aussi", "À garder si le téléphone est parfois en vibreur", SonSonnette.vibre(this)) { v ->
            SonSonnette.reglerVibration(this, v); Porte.log("Réglage : vibration de la sonnette = $v")
        })
        ui.ajouter(g, ui.ligneInterrupteur(R.drawable.ic_ecran, "Bannière en plus de l'appel", "Une notification descend aussi du haut de l'écran", Fonctions.banniere(this)) { v ->
            Fonctions.regler(this, "banniere", v); Porte.log("Réglage : bannière en plus de l'appel = $v")
        })
        ui.ajouter(g, ui.ligneInterrupteur(R.drawable.ic_rappel, "Sonner une deuxième fois", "2 min sans réponse, ou 3 min après « Rappel »", Fonctions.rappel(this)) { v ->
            Fonctions.regler(this, "rappel", v); Porte.log("Réglage : rappel = $v")
        })
        ui.ajouter(g, ui.ligne(R.drawable.ic_fermer, "Couper la sonnette", "Pour les vacances : Android s'ouvre, éteins « Autoriser »") {
            ouvrirReglagesAlertes(SonSonnette.canalAppel(this))
        })
    })
    poser(col)
}

/** Le son de la sonnette : un seul choix, valable téléphone verrouillé ou en main. */
private fun MainActivity.choisirSonnerie() {
    val musique = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("audio/*")
    val sonneries = Intent(android.media.RingtoneManager.ACTION_RINGTONE_PICKER)
        .putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_TYPE, android.media.RingtoneManager.TYPE_RINGTONE)
        .putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_TITLE, "Sonnerie de la sonnette")
        .putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
        .putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, false)
        .putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, SonSonnette.choisi(this))
    android.app.AlertDialog.Builder(this).setTitle("Quand on sonne à la porte")
        .setItems(arrayOf("Écouter : ${SonSonnette.nom(this)}", SonSonnette.NOM_DEFAUT, "Une sonnerie du téléphone", "Ma musique (fichier audio)")) { _, i ->
            try {
                when (i) {
                    0 -> SonSonnette.ecouter(this)
                    1 -> { SonSonnette.choisir(this, null); sonnerieChoisie(null) }
                    2 -> startActivityForResult(sonneries, demandeSonnerie)
                    3 -> startActivityForResult(musique, demandeMusique)
                }
            } catch (_: android.content.ActivityNotFoundException) { sonnerieChoisie("Ce téléphone ne propose pas ce choix") }
        }
        .setNegativeButton("Annuler", null).show()
}

internal fun MainActivity.sonnerieChoisie(souci: String?) {
    android.widget.Toast.makeText(this, souci ?: "La sonnette fera : ${SonSonnette.nom(this)}", android.widget.Toast.LENGTH_LONG).show()
    if (souci != null) return
    SonSonnette.ecouter(this)
    if (ecran == Ecran.SONNETTE) afficher(Ecran.SONNETTE)
}

internal fun MainActivity.ouvrirReglagesAlertes(canal: String = Alertes.CANAL) {
    Alertes.creerCanal(this)
    try {
        startActivity(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, canal))
    } catch (_: Exception) {
        startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
    }
}
