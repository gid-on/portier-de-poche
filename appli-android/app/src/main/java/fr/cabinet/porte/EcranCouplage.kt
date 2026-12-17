// Le couplage avec la serrure Nuki.
@file:SuppressLint("MissingPermission", "SetTextI18n") // autorisations vérifiées avant chaque appel ; appli en français uniquement

package fr.cabinet.porte

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.location.LocationManager
import android.os.SystemClock
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout

/** Arrête la recherche ; true si elle tournait (pour ne conclure qu'une fois). */
internal fun MainActivity.arreterRecherche(): Boolean {
    if (recherche == null) return false
    recherche = null
    main.removeCallbacks(compteARebours)
    ecoute?.arreter(); ecoute = null
    return true
}

/**
 * Vérifications communes avant d'écouter le Bluetooth (serrure ou SwitchBot) : Bluetooth allumé,
 * autorisations, Localisation. Renvoie l'écouteur Bluetooth, ou null (après avoir dit quoi faire).
 */
internal fun MainActivity.scannerPret(pourQuoi: String, parUnAppui: Boolean): android.bluetooth.le.BluetoothLeScanner? {
    val ad = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
    if (ad == null || !ad.isEnabled) { toast("Allume le Bluetooth"); return null }
    if (!aBluetooth(pourRecherche = true)) { demanderAutorisations(pourRecherche = true, parUnAppui = parUnAppui); return null }
    val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
    if (!lm.isLocationEnabled) { toast("Allume la Localisation (menu du haut), seulement le temps $pourQuoi"); return null }
    return ad.bluetoothLeScanner ?: run { toast("Recherche Bluetooth indisponible"); null }
}

internal fun MainActivity.texteEchecRecherche(code: Int) =
    if (code == -1) "Autorisation Bluetooth retirée : autorise « Appareils à proximité » puis réessaie."
    else "Recherche impossible (code $code)"

/** Bouton « Coupler » : vérifie le code, cherche la serrure, puis demande confirmation. */
private fun MainActivity.chercherEtCoupler() {
    if (enRecherche) return          // le compte à rebours est déjà affiché
    if (Porte.estOccupee()) {
        // Jamais d'appui « sans effet » : on dit pourquoi la recherche ne démarre pas.
        infoRecherche?.setTextColor(ui.p.texteRouge)
        infoRecherche?.text = "L'appli parle déjà à la serrure (${operationEnCours()}). " +
            "Attends qu'elle ait fini (moins d'une minute), puis appuie de nouveau sur « Coupler »."
        Porte.log("Coupler : refusé, opération déjà en cours")
        return
    }
    if (pinSaisi.length != 6) { toast("Tape d'abord le code à 6 chiffres (étape 1)"); return }
    val scanner = scannerPret("du couplage", parUnAppui = true) ?: return
    currentFocus?.let { (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(it.windowToken, 0) }
    resultatCouplage?.text = ""; resultatCouplageTexte = null
    val r = RechercheSerrure(SystemClock.elapsedRealtime())
    recherche = r
    ecoute = EcouteBluetooth(scanner, main, { a -> r.vue(a, SystemClock.elapsedRealtime()) }) { code ->
        if (arreterRecherche()) {
            infoRecherche?.setTextColor(ui.p.texteRouge); infoRecherche?.text = texteEchecRecherche(code)
        }
    }.also { it.demarrer() }
    compteARebours.run()
}

/** Une seule serrure possible, jamais sans confirmation (règles : [RechercheSerrure]). */
internal fun MainActivity.conclureRecherche(d: RechercheSerrure.Decision) {
    val info = infoRecherche ?: return
    when (d) {
        is RechercheSerrure.Decision.Introuvable -> {
            info.setTextColor(ui.p.texteRouge)
            info.text = "Serrure non trouvée. Vérifie que son anneau lumineux est allumé (étape 2), " +
                "rapproche-toi, ferme l'appli Nuki, puis appuie de nouveau sur « Coupler »."
        }
        is RechercheSerrure.Decision.Plusieurs -> {
            info.setTextColor(ui.p.texteRouge)
            info.text = "${d.nombre} serrures Nuki sont à portée. Pour éviter toute erreur, le couplage est refusé.\n" +
                "Mets SEULEMENT ta serrure en mode couplage (étape 2), puis appuie sur « Coupler » tout près d'elle."
            Porte.log("Couplage refusé : ${d.nombre} serrures candidates")
        }
        is RechercheSerrure.Decision.Une -> {
            info.setTextColor(ui.p.texte)
            info.text = "Serrure trouvée : ${d.serrure.nom}"
            confirmerSerrure(d.serrure)
        }
        is RechercheSerrure.Decision.Cherche -> {}
    }
}

private fun MainActivity.confirmerSerrure(c: RechercheSerrure.Candidat) {
    android.app.AlertDialog.Builder(this)
        .setTitle("C'est bien ta serrure ?")
        .setMessage("${c.nom}\n${c.adresse}" +
            (if (c.annonceCouplage) "\n(en mode couplage)"
            else "\n\n⚠️ Elle ne semble pas en mode couplage. Son anneau lumineux doit rester allumé ; sinon, dans l'appli Nuki : " +
                "Réglages → Fonctionnalités et configuration → Bouton et LED → Couplage Bluetooth.") +
            "\n\nSon nom est écrit dans l'appli Nuki. Le code de la serrure lui sera envoyé.")
        .setPositiveButton("Oui, coupler") { _, _ -> Porte.log("Serrure choisie : ${c.nom} ${c.adresse}"); lancerCouplage(c) }
        .setNegativeButton("Non", null)
        .show()
}

private fun MainActivity.lancerCouplage(c: RechercheSerrure.Candidat) {
    val pin = pinSaisi
    if (pin.length != 6) { toast("Le code doit avoir 6 chiffres"); return }
    if (!aBluetooth()) { demanderAutorisations(parUnAppui = true); return }
    pinSaisi = ""; champPin?.text?.clear()
    if (Porte.coupler(this, c.adresse, c.nom, pin.toInt())) {
        resultatCouplage?.setTextColor(ui.p.accent)
        resultatCouplage?.text = "Couplage en cours… (jusqu'à 30 s)"
    } else toast("Une opération est déjà en cours")
}

private fun MainActivity.operationEnCours() = when ((Porte.etat as? Porte.Etat.EnCours)?.operation) {
    Porte.Operation.OUVERTURE -> "ouverture de la porte"
    Porte.Operation.COUPLAGE -> "couplage"
    Porte.Operation.SUPPRESSION -> "suppression de l'autorisation"
    null -> "opération"
}

/**
 * La serrure a été remise à zéro (réinitialisée) : toutes ses autorisations ont été effacées
 * par la serrure elle-même. L'ancienne clé ne sert plus à rien : on l'efface du téléphone,
 * sans essayer de joindre la serrure (ce qui ferait perdre les 30 s du mode couplage).
 */
private fun MainActivity.serrureRemiseAZero() {
    android.app.AlertDialog.Builder(this)
        .setTitle("La serrure a été remise à zéro ?")
        .setMessage("Seulement si la serrure a été réinitialisée (par exemple après un code oublié). " +
            "L'ancien couplage ne marche plus : il sera effacé de ce téléphone. Ensuite, refais le couplage avec le nouveau code.")
        .setPositiveButton("Oui, effacer l'ancien couplage") { _, _ ->
            Porte.oublierSurCeTelephone(this)
            Porte.log("Serrure remise à zéro : ancien couplage effacé du téléphone")
            toast("Ancien couplage effacé. Tu peux coupler la serrure.")
            afficher(Ecran.COUPLAGE)
        }
        .setNegativeButton("Annuler", null)
        .show()
}

internal fun MainActivity.afficherCouplage() {
    val col = ui.colonne()
    enTete(col, "Coupler la serrure", retour = true)
    col.addView(ui.texte("À faire sur place, à moins de 2 mètres de la porte. Le couplage se fait une seule fois. Ferme l'appli Nuki avant de commencer."))

    if (coffre.estCouplee) {
        val e0 = ui.carte()
        e0.addView(ui.titre("La serrure a été remise à zéro ?"))
        e0.addView(ui.texte("Ce téléphone garde l'ancien couplage (${coffre.nomSerrure ?: "Nuki"}). " +
            "Si la serrure a été réinitialisée, efface-le d'abord, puis fais les étapes 1 à 3 avec le nouveau code.", 15f, couleur = ui.p.gris))
        e0.addView(ui.boutonDiscret("Serrure remise à zéro : effacer l'ancien couplage") { serrureRemiseAZero() })
        col.addView(e0)
    }

    val e1 = ui.carte()
    e1.addView(etape(1, "Code de la serrure"))
    e1.addView(ui.texte("Le code à 6 chiffres de la serrure (choisi dans l'appli Nuki). Il sert uniquement à ce couplage : il n'est ni enregistré, ni envoyé ailleurs qu'à la serrure.", 15f, couleur = ui.p.gris))
    val champ = EditText(this).apply {
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        hint = "••••••"; textSize = 26f * ui.echelle; gravity = Gravity.CENTER; setTextColor(ui.p.texte); setHintTextColor(ui.p.gris)
        background = ui.fond(ui.p.tonal, rayon = 18); minHeight = ui.px(64)
        letterSpacing = 0.3f
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.px(12) }
        filters = arrayOf(InputFilter.LengthFilter(6))
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        contentDescription = "Code de la serrure, 6 chiffres"
        setText(pinSaisi)
        addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: android.text.Editable?) {
                pinSaisi = e?.toString() ?: ""
                // Code complet : on range le clavier, place à l'étape 2.
                if (pinSaisi.length == 6) (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(windowToken, 0)
            }
        })
    }
    champPin = champ
    e1.addView(champ)
    col.addView(e1)

    val e2 = ui.carte()
    e2.addView(etape(2, "Mettre la serrure en mode couplage"))
    e2.addView(ui.texte("Sur la serrure, appuie sur son bouton pendant 5 secondes, jusqu'à ce que l'anneau lumineux reste allumé. Ensuite, enchaîne tout de suite avec l'étape 3 (environ 30 secondes)."))
    col.addView(e2)

    val e3 = ui.carte()
    e3.addView(etape(3, "Coupler"))
    e3.addView(ui.texte("L'appli trouve la serrure toute seule, te demande de confirmer, puis se couple.", 15f, couleur = ui.p.gris))
    e3.addView(ui.bouton("Coupler", ui.p.ouvrir, hauteurMin = 64, taille = 20f) { chercherEtCoupler() })
    infoRecherche = ui.texte("", 16f, true).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    e3.addView(infoRecherche)
    resultatCouplage = ui.texte("", 17f, true).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        val e = Porte.etat
        when {
            e is Porte.Etat.EnCours && e.operation == Porte.Operation.COUPLAGE -> { setTextColor(ui.p.accent); text = "Couplage en cours… (jusqu'à 30 s)" }
            resultatCouplageTexte != null -> resultatCouplageTexte!!.let { (t, ok) -> setTextColor(if (ok) ui.p.texteVert else ui.p.texteRouge); text = ui.signes(t) }
        }
    }
    e3.addView(resultatCouplage)
    col.addView(e3)

    poser(col)
}

/** Titre d'étape avec son numéro dans une pastille ronde. */
private fun MainActivity.etape(n: Int, titre: String) = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
    setPadding(0, 0, 0, ui.px(8))
    addView(ui.texte(n.toString(), 16f, true, ui.p.surAccent).apply {
        gravity = Gravity.CENTER; setPadding(0, 0, 0, 0)
        background = ui.fond(ui.p.accent, rayon = 16)
        minWidth = ui.px(32); minHeight = ui.px(32)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = ui.px(12) }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    })
    addView(ui.texte(titre, 19f, true).apply { contentDescription = "Étape $n : $titre"; isAccessibilityHeading = true },
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
}
