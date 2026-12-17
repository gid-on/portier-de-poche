// Les réglages avancés (installation et dépannage) : serveur, essais, rapport.
@file:SuppressLint("MissingPermission", "SetTextI18n") // autorisations vérifiées avant chaque appel ; appli en français uniquement

package fr.cabinet.porte

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import java.util.UUID

internal fun MainActivity.afficherAvance() {
    val p = ui.p
    val col = ui.colonne()
    enTete(col, "Réglages avancés", retour = true)
    col.addView(ui.texte("À régler une fois, avec la personne qui a installé l'appli.", 15f, couleur = p.gris))
    ajouterFonctions(col)
    ajouterOuverture(col)
    col.addView(ui.section("Accessoires"))
    col.addView(carteVoyant())
    col.addView(ui.section("Maintenance"))

    // Mode essai et fausses arrivées : seulement dans la version de TEST (absents de la vraie appli).
    if (BuildConfig.ESSAI) {
    val m = ui.carte()
    m.addView(ui.titre("Mode essai"))
    m.addView(interrupteur("Simuler l'ouverture (la vraie porte ne bouge pas)", coffre.simulation) { v, _ ->
        coffre.simulation = v
        Porte.log("Réglage : mode essai = $v")
        Widgets.mettreAJour(this)
        afficher(Ecran.AVANCE)
    })
    m.addView(ui.texte(coffre.minutesEssaiRestantes?.let { "Actif encore $it min, puis il se coupe tout seul." }
        ?: "Se coupe tout seul 30 minutes après l'avoir activé. Seules les fausses arrivées sont concernées.", 14f, couleur = p.gris))
    m.addView(ui.boutonDiscret("Créer une fausse arrivée de visiteur") { fausseArrivee() })
    m.addView(ui.boutonDiscret("Créer une fausse sonnerie (sonnette Imou)") {
        Alertes.fausseSonnerie(this)
        toast("Fausse sonnerie créée : regarde la notification")
    })
    m.addView(ui.texte("Une fausse arrivée n'ouvre JAMAIS la vraie porte, même mode essai éteint.", 13f, couleur = p.gris))
    col.addView(m)
    }

    val s = ui.carte()
    s.addView(ui.titre("Serrure"))
    s.addView(ui.texte(if (coffre.estCouplee) "✅ Couplée : ${coffre.nomSerrure ?: "Nuki"}" else "Aucune serrure couplée"))
    if (coffre.estCouplee) s.addView(ui.texte(textePiles(), 15f, couleur = p.gris))
    s.addView(ui.bouton(if (coffre.estCouplee) "Refaire le couplage" else "Coupler la serrure") { afficher(Ecran.COUPLAGE) })
    if (coffre.estCouplee) s.addView(ui.boutonDiscret("Oublier cette serrure") { demanderOubli() })
    col.addView(s)

    val sv = ui.carte()
    sv.addView(ui.titre("Serveur des alertes"))
    if (Serveur.estRelie(this)) {
        sv.addView(ui.texte("✅ Relié à ${Serveur.adresse(this)}", 15f))
        sv.addView(ui.boutonDiscret("Envoyer une alerte de test (vérifie toute la chaîne)") {
            Serveur.tester(this) { ok, msg -> toast((if (ok) "✅ " else "❌ ") + msg) }
        })
        sv.addView(ui.boutonDiscret("Délier ce téléphone") {
            android.app.AlertDialog.Builder(this).setMessage("Délier ce téléphone ? Il ne recevra plus les alertes des visiteurs.")
                .setPositiveButton("Délier") { _, _ -> Serveur.delier(this) { ok, msg -> toast((if (ok) "✅ " else "❌ ") + msg); afficher(Ecran.AVANCE) } }
                .setNegativeButton("Annuler", null).show()
        })
    } else {
        sv.addView(ui.texte("Pas encore relié : ce téléphone ne reçoit pas les alertes des visiteurs.", 15f, couleur = p.texteOrange))
        sv.addView(ui.bouton("Relier au serveur") { demanderLiaison() })
    }
    col.addView(sv)
    if (Serveur.estRelie(this)) col.addView(carteSonnetteCloud())

    val a = ui.carte()
    a.addView(ui.titre("Téléphone"))
    a.addView(ui.texte(etatTelephone(), 15f))
    a.addView(ui.boutonDiscret("Autoriser Bluetooth et notifications") { demanderAutorisations() })
    a.addView(ui.boutonDiscret("Copier le rapport") { copierRapport() })
    a.addView(ui.boutonDiscret("Effacer l'historique des ouvertures") {
        android.app.AlertDialog.Builder(this).setMessage("Effacer tout l'historique des ouvertures ?")
            .setPositiveButton("Effacer") { _, _ -> Historique.effacer(this); Porte.log("Historique effacé"); toast("Historique effacé") }
            .setNegativeButton("Annuler", null).show()
    })
    col.addView(a)

    ajouterRetourOrigine(col)
    poser(col)
}

/** Relier le téléphone au serveur : adresse du serveur + code d'inscription (secret Cloudflare). */
internal fun MainActivity.demanderLiaison() {
    val boite = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.px(20), ui.px(8), ui.px(20), 0) }
    val adresse = EditText(this).apply {
        hint = "https://portier-de-poche.….workers.dev"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        setText(Serveur.adresseConnue(this@demanderLiaison) ?: "https://")
    }
    val code = EditText(this).apply {
        hint = "Code d'inscription"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
    }
    boite.addView(adresse); boite.addView(code)
    android.app.AlertDialog.Builder(this)
        .setTitle("Relier au serveur")
        .setMessage("L'adresse du serveur et le code d'inscription, donnés par la personne qui a installé l'appli.")
        .setView(boite)
        .setPositiveButton("Relier") { _, _ ->
            toast("Liaison en cours…")
            Serveur.relier(this, adresse.text.toString(), code.text.toString()) { ok, msg ->
                toast((if (ok) "✅ " else "❌ ") + msg)
                if (ecran == Ecran.AVANCE) afficher(Ecran.AVANCE)
            }
        }
        .setNegativeButton("Annuler", null)
        .show()
}

/** « Oublier la serrure » : demande le code PIN pour supprimer aussi l'autorisation dans la serrure. */
private fun MainActivity.demanderOubli() {
    val champ = EditText(this).apply {
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        hint = "Code de la serrure (6 chiffres)"; gravity = Gravity.CENTER
        filters = arrayOf(InputFilter.LengthFilter(6))
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
    }
    android.app.AlertDialog.Builder(this)
        .setTitle("Oublier la serrure ?")
        .setMessage("À faire près de la porte. L'autorisation « Portier de poche » sera supprimée de la serrure, puis de ce téléphone. Il faudra refaire le couplage pour ouvrir avec ce téléphone.")
        .setView(champ)
        .setPositiveButton("Oublier") { _, _ ->
            val pin = champ.text.toString()
            if (pin.length != 6) { toast("Le code doit avoir 6 chiffres"); return@setPositiveButton }
            if (!Porte.oublier(this, pin.toInt())) toast("Une opération est déjà en cours")
            else toast("Suppression de l'autorisation dans la serrure…")
        }
        .setNegativeButton("Annuler", null)
        .show()
}

/** La serrure n'a pas pu être jointe : proposer d'oublier seulement sur ce téléphone. */
internal fun MainActivity.proposerOubliLocal(message: String) {
    android.app.AlertDialog.Builder(this)
        .setTitle("La serrure n'a pas répondu")
        .setMessage("$message\n\nOublier quand même sur ce téléphone ? Il faudra alors supprimer « Portier de poche » dans l'appli Nuki (Utilisateurs).")
        .setPositiveButton("Oublier sur ce téléphone") { _, _ ->
            Porte.oublierSurCeTelephone(this)
            afficher(Ecran.AVANCE)
        }
        .setNegativeButton("Annuler", null)
        .show()
}

internal fun MainActivity.interrupteur(t: String, valeur: Boolean, f: (Boolean, Switch) -> Unit) = ui.interrupteur(valeur, t) { }.apply {
    text = t; textSize = 16f * ui.echelle; setTextColor(ui.p.texte); contentDescription = null
    minHeight = ui.px(56)
    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    setOnCheckedChangeListener { sw, v -> f(v, sw as Switch) }
}

private fun MainActivity.fausseArrivee() {
    val noms = listOf("Marie Dupont", "Jean Martin", "Amina Benali", "")
    val motifs = listOf("rdv", "rdv", "demande", "facteur")
    val i = (System.currentTimeMillis() / 1000 % 4).toInt()
    Alertes.ajouter(this, Alerte(UUID.randomUUID().toString(), motifs[i], noms[i],
        if (motifs[i] == "demande") "0601020304" else "", if (i == 2) "arabe" else "fr", System.currentTimeMillis(), essai = true))
    toast("Fausse arrivée créée : regarde la notification")
}

internal fun MainActivity.versionAppli() = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (_: Exception) { "?" }

private fun MainActivity.etatTelephone(): String {
    val ad = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
    val l = ArrayList<String>()
    l += "Android ${Build.VERSION.RELEASE} — ${Build.MANUFACTURER} ${Build.MODEL}"
    l += if (ad?.isEnabled == true) "✅ Bluetooth allumé" else "❌ Bluetooth éteint"
    l += if (aBluetooth()) "✅ Autorisation Bluetooth" else "❌ Autorisation Bluetooth manquante"
    if (Build.VERSION.SDK_INT >= 33) l += if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
        "✅ Notifications autorisées" else "❌ Notifications refusées"
    l += if (pleinEcranAutorise()) "✅ Écran plein « Quelqu'un attend »" else "❌ Écran plein refusé (voir l'accueil)"
    l += if (Settings.canDrawOverlays(this)) "✅ Carte par-dessus les applis" else "❌ Carte par-dessus les applis refusée"
    l += if (getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)) "✅ Jamais endormie" else "❌ Économie de batterie active"
    l += "Code demandé : ${if (coffre.exigerDeverrouillage) "oui" else "non"} · sauf 5 min après la sonnette : ${if (coffre.sansCodeSonnette) "oui" else "non"} · capteur de poche : ${if (Poche(this).existe) "oui" else "non"}"
    l += if (Serveur.estRelie(this)) "✅ Relié au serveur des alertes" else "❌ Pas relié au serveur des alertes"
    return l.joinToString("\n")
}

private fun MainActivity.copierRapport() {
    val r = "RAPPORT PORTIER DE POCHE ${versionAppli()}\n" + etatTelephone() +
        "\nSimulation : ${coffre.simulation} · Couplée : ${coffre.estCouplee} · Texte ×${coffre.facteurTexte} · Pêne : ${coffre.ouvrirAvecPene}" +
        " · Voyant : ${if (fr.cabinet.porte.voyant.Voyant.estChoisi(this)) (if (fr.cabinet.porte.voyant.Voyant.actif(this)) "actif" else "coupé") else "aucun"}" +
        " · Écran : ${resources.configuration.screenWidthDp}dp, police ×${resources.configuration.fontScale}\n" +
        "Sonnette, dernières sonneries : ${fr.cabinet.porte.sonnette.JournalSonnette.lignes(this).joinToString(" / ").ifEmpty { "aucune" }}" +
        "\nFreins : ${Alertes.freins(this).joinToString(", ").ifEmpty { "aucun" }}\n---\n" +
        Porte.journalTexte()
    val clip = ClipData.newPlainText("rapport", r)
    if (Build.VERSION.SDK_INT >= 33) clip.description.extras = android.os.PersistableBundle().apply {
        putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
    }
    (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
    toast("Rapport copié : colle-le dans un message")
}
