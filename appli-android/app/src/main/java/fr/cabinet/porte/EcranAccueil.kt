// L'accueil : état de la serrure, qui attend, ce qui empêche les alertes, et le gros bouton « Ouvrir ».
@file:SuppressLint("MissingPermission", "SetTextI18n") // autorisations vérifiées avant chaque appel ; appli en français uniquement

package fr.cabinet.porte

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import fr.cabinet.porte.sonnette.SonSonnette
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun MainActivity.signature(): String = Alertes.liste(this).joinToString { it.id + it.ouverte + (fr.cabinet.porte.sonnette.PhotoSonnette.directe(it.id) != null) } +
    "|${coffre.simulation}|${coffre.estCouplee}|${coffre.pilesFaibles}|${coffre.minutesEssaiRestantes}|${problemes().joinToString { it.titre }}|${Alertes.silence(this)}"

/**
 * Mise à jour de l'accueil : jamais pendant un appui sur le bouton (ça l'interromprait) ni
 * pendant une ouverture ; reconstruit seulement si le contenu a changé, sinon seules les
 * heures sont mises à jour (le lecteur d'écran garde sa place).
 */
internal fun MainActivity.rafraichirAccueil() {
    if (ecran != Ecran.ACCUEIL || Porte.estOccupee()) return
    if (boutonOuvrir?.estAppuye == true) { main.postDelayed({ rafraichirAccueil() }, 1000); return }
    if (signature() != signatureAccueil) afficherAccueil()
    else textesHeure.forEach { (t, f) -> t.text = f() }
}

/**
 * Accueil, de haut en bas :
 *  1. carte d'état (serrure prête / mode essai, dernière ouverture, piles) ;
 *  2. QUI attend : avant le bouton, c'est l'information la plus importante ;
 *  3. les personnes déjà entrées ;
 *  4. en bas, toujours visible : le bouton « maintenir pour ouvrir » (une seule action pour tout le monde).
 */
internal fun MainActivity.afficherAccueil() {
    val p = ui.p
    signatureAccueil = signature()
    textesHeure.clear()
    val col = ui.colonne()
    enTete(col, "Ma porte", retour = false)
    col.addView(pucesEtat())
    GardePlantage.pendantUtilisation(this)?.let { col.addView(bandeauPlantage(it)) }

    if (!coffre.simulation && coffre.pilesFaibles) {
        val niveau = coffre.pilesPourcent?.let { " ($it %)" } ?: ""
        col.addView(ui.carte(p.orangeClair, bord = p.bordAttente).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(ui.px(16), ui.px(12), ui.px(16), ui.px(12))
            addView(ui.icone(R.drawable.ic_attention, p.texteOrange, 22).apply {
                (layoutParams as LinearLayout.LayoutParams).marginEnd = ui.px(12)
            })
            addView(ui.texte(
                if (coffre.pilesCritiques) "Piles presque vides$niveau : change-les dès que possible."
                else "Piles faibles$niveau : prévois de les changer.", 15f, true, p.texteOrange
            ), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        })
    }

    val alertes = Alertes.liste(this)
    // Les alertes de TEST ne comptent pas comme des visiteurs : le gros bouton de l'accueil ouvre
    // la vraie porte, un essai ne doit pas laisser croire que quelqu'un attend.
    val enAttente = alertes.filter { it.attendALaPorte }
    val essais = alertes.filter { !it.ouverte && it.essai }
    val entres = alertes.filter { it.ouverte }

    if (enAttente.isNotEmpty()) {
        Porte.preparerSonnette(this)        // la sonnette se relie d'avance : elle sonnera sans délai
        col.addView(ui.section(if (enAttente.size == 1) "Quelqu'un attend" else "${enAttente.size} personnes attendent"))
        enAttente.forEach { col.addView(carteAttente(it)) }
    }
    if (essais.isNotEmpty()) {
        col.addView(ui.section("Alerte de test reçue").apply { setTextColor(p.gris) })
        essais.forEach { col.addView(carteAttente(it)) }
    }
    // Un réglage manquant : en tête, sauf si quelqu'un attend (la personne d'abord).
    val manque = problemes()
    manque.firstOrNull()?.let {
        val c = carteProbleme(it, manque.size - 1)
        if (enAttente.isEmpty() && essais.isEmpty()) col.addView(c, 2) else col.addView(c)
    }
    // Personne : le texte se place au milieu de la place libre, au-dessus du bouton.
    if (enAttente.isEmpty() && essais.isEmpty()) {
        (col.layoutParams as LinearLayout.LayoutParams).weight = 1f
        col.setPadding(col.paddingLeft, col.paddingTop, col.paddingRight, ui.px(8))
        col.addView(personneNAttend(dessin = manque.isEmpty()),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    // En bas, sous le pouce, toujours visible. Plus petit si quelqu'un attend (la place va à la photo)
    // ou sur un écran bas, comme l'écran externe du Samsung Flip.
    val cote = when { resources.configuration.screenHeightDp < 560 -> 112; alertes.any { !it.ouverte } -> 148; else -> 188 }
    val bouton = BoutonMaintenu(this, p.ouvrir, cote, ui.echelle, coffre.dureeAppui).apply {
        surDebutAppui = { Porte.commencer(this@afficherAccueil, null) }
        surAbandon = { Porte.abandonner() }
        libelle = "Ouvrir"
        description = if (enAttente.isEmpty()) "Ouvrir la porte" else "Ouvrir la porte à la personne qui attend"
        surOuverture = { ouvrir(null, Source.APPLI) }
        surAppuiTropCourt = { direOuverture("Garde le doigt dessus jusqu'à ce que le contour soit rempli", ui.p.gris) }
    }
    boutonOuvrir = bouton
    val etat = ui.texte("", 16f, true).apply {
        gravity = Gravity.CENTER; setPadding(ui.px(8), ui.px(4), ui.px(8), ui.px(8)); visibility = View.GONE
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    etatOuverture = etat
    val annuler = ui.boutonDiscret("Annuler l'ouverture", icone = R.drawable.ic_fermer) { Porte.annuler() }.apply { visibility = View.GONE }
    boutonAnnuler = annuler

    if (entres.isNotEmpty() && Fonctions.dejaEntres(this)) {
        col.addView(ui.section("Déjà entrés"))
        val g = ui.groupe()
        entres.take(15).forEach { a ->
            ui.ajouter(g, ui.ligne(a.icone, a.nomAffiche, quand(a.heure)))
        }
        col.addView(g)
    }
    if (alertes.isNotEmpty()) col.addView(ui.lien("Effacer la liste", danger = true) { confirmerEffacement() })

    poser(col, listOf(etat, bouton, annuler))
    montrerEtatSurBouton(Porte.etat)
}

/** Petit texte au-dessus du bouton « Ouvrir » ; il ne prend aucune place quand il n'a rien à dire. */
internal fun MainActivity.direOuverture(t: String, couleur: Int) {
    val v = etatOuverture ?: return
    v.setTextColor(couleur); v.text = ui.signes(t); v.contentDescription = Ui.sansEmoji(t)
    v.visibility = View.VISIBLE
}

/**
 * Pastilles d'état en haut de l'accueil : la serrure (toucher = historique) et les alertes.
 * Côte à côte s'il y a la place, l'une sous l'autre en grand texte ou sur un écran étroit.
 */
private fun MainActivity.pucesEtat(): View {
    val p = ui.p
    val essai = coffre.simulation
    val sansSerrure = !essai && !coffre.estCouplee
    val empiles = ui.echelle > 1.05f || resources.configuration.screenWidthDp < 400
    val rang = LinearLayout(this).apply {
        orientation = if (empiles) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        setPadding(0, ui.px(4), 0, 0)
    }
    val serrure = when {
        sansSerrure -> ui.puce(R.drawable.ic_attention, "Aucune serrure couplée", p.orangeClair, p.texteOrange) { afficher(Ecran.REGLAGES) }
        essai -> ui.puce(R.drawable.ic_outil, "Mode essai" + (coffre.minutesEssaiRestantes?.let { " · $it min" } ?: ""),
            p.orangeClair, p.texteOrange) { afficher(Ecran.HISTORIQUE) }
        else -> ui.puce(R.drawable.ic_cadenas, "Serrure prête" + (coffre.pilesPourcent?.let { " · piles $it %" } ?: ""),
            p.vertClair, p.texteVert) { afficher(Ecran.HISTORIQUE) }
    }
    serrure.contentDescription = Ui.sansEmoji(serrure.text.toString()) + if (sansSerrure) ". Ouvrir les réglages" else ". Voir l'historique des ouvertures"
    rang.addView(serrure)
    // Alertes : vertes si tout va bien ; sinon la carte orange en dessous explique et corrige.
    if (problemes().isEmpty()) {
        // Vibreur ou silencieux : c'est le choix du praticien (en séance), mais l'accueil ne doit pas promettre une sonnerie.
        val silence = Alertes.silence(this)
        rang.addView(if (silence == null) ui.puce(R.drawable.ic_cloche, "Alertes actives", p.vertClair, p.texteVert)
            else ui.puce(R.drawable.ic_attention, "Pas de son : $silence", p.orangeClair, p.texteOrange) {
                startActivity(Intent(Settings.ACTION_SOUND_SETTINGS))
            })
    }
    val bloc = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    bloc.addView(rang)
    if (essai) bloc.addView(ui.texte("L'ouverture est simulée, la vraie porte ne bouge pas.", 14f, couleur = p.gris))
    if (sansSerrure) bloc.addView(ui.texte("La porte ne peut pas s'ouvrir depuis ce téléphone pour l'instant.", 14f, couleur = p.gris))
    return bloc
}

/** Accueil vide : grande tuile calme, et l'heure de la dernière ouverture. */
private fun MainActivity.personneNAttend(dessin: Boolean): View {
    val p = ui.p
    return LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
        setPadding(0, ui.px(20), 0, ui.px(4))
        if (dessin) addView(FrameLayout(this@personneNAttend).apply {
            background = ui.fond(p.tonal, rayon = 32)
            addView(ui.icone(R.drawable.ic_porte, p.accent, 44).apply {
                layoutParams = FrameLayout.LayoutParams(ui.px(44), ui.px(44), Gravity.CENTER)
            })
            layoutParams = LinearLayout.LayoutParams(ui.px(96), ui.px(96))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
        addView(ui.texte("Personne n'attend", 22f, true).apply { gravity = Gravity.CENTER; setPadding(0, ui.px(14), 0, 0) })
        val sous = coffre.derniereOuverture.takeIf { it > 0 && !coffre.simulation }?.let { "Dernière ouverture " + quand(it) }
            ?: "Le téléphone te prévient dès que quelqu'un arrive."
        val t = ui.texte(sous, 15f, couleur = p.gris).apply { gravity = Gravity.CENTER }
        if (coffre.derniereOuverture > 0 && !coffre.simulation) textesHeure += t to { "Dernière ouverture " + quand(coffre.derniereOuverture) }
        addView(t)
    }
}

/** Plantage pendant l'utilisation : petit bandeau, l'accueil reste utilisable. */
private fun MainActivity.bandeauPlantage(rapport: String): View = ui.carte().apply {
    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        .apply { topMargin = ui.px(10) }
    addView(ui.texte("L'appli s'est fermée par erreur (${rapport.substringAfter("PLANTAGE ").take(11)}). " +
        "Copie le rapport et envoie-le à la personne qui a installé l'appli : il ne contient aucun nom de visiteur.", 14f, couleur = ui.p.gris))
    addView(ui.boutonDiscret("Copier le rapport", icone = R.drawable.ic_copier) {
        GardePlantage.copier(this@bandeauPlantage, rapport); GardePlantage.oublier(this@bandeauPlantage)
        toast("✅ Copié : colle-le dans un message"); afficherAccueil()
    })
    addView(ui.lien("Ignorer") { GardePlantage.oublier(this@bandeauPlantage); afficherAccueil() })
}

/** Un réglage qui empêche les alertes (ou l'ouverture) de marcher, avec LE bouton qui le corrige. */
private class Probleme(val titre: String, val conseil: String, val bouton: String, val corriger: () -> Unit)

/** Ce qu'il reste à régler, du plus grave au moins grave ; vide = tout est prêt. L'accueil les montre un par un. */
private fun MainActivity.problemes(): List<Probleme> {
    val nm = getSystemService(android.app.NotificationManager::class.java)
    val coupe = { canal: String -> nm.getNotificationChannel(canal)?.importance == android.app.NotificationManager.IMPORTANCE_NONE }
    val pm = getSystemService(android.os.PowerManager::class.java)
    val ad = try { (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter } catch (_: Exception) { null }
    val l = ArrayList<Probleme>()
    if (!Serveur.estRelie(this)) l += Probleme(
        if (Serveur.liaisonPerdue(this)) "Alertes coupées : plus relié au serveur" else "Pas relié au serveur des alertes",
        "Les arrivées des visiteurs n'arrivent pas sur ce téléphone. Appelle la personne qui a installé l'appli : elle te dictera le code.",
        "Relier au serveur") { demanderLiaison() }
    if (!nm.areNotificationsEnabled() || coupe(Alertes.CANAL) || coupe(SonSonnette.canalAppel(this))) l += Probleme(
        "Alertes coupées : notifications désactivées",
        "Le téléphone ne sonnera pas quand un visiteur arrive.",
        "Activer les notifications") { ouvrirReglagesAlertes() }
    if (!pleinEcranAutorise()) l += Probleme(
        "Écran « Quelqu'un attend » désactivé",
        "Téléphone en veille, l'écran resterait NOIR quand on sonne.",
        "Activer l'écran plein") {
        startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:$packageName")))
    }
    if (!pm.isIgnoringBatteryOptimizations(packageName)) l += Probleme(
        "Économie de batterie active",
        "Le téléphone pourrait endormir l'appli et retarder les alertes.",
        "Ne jamais endormir l'appli") {
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
    }
    if (!coffre.simulation && coffre.estCouplee) {
        if (Build.VERSION.SDK_INT >= 31 && !aBluetooth()) l += Probleme(
            "« Appareils à proximité » refusé",
            "Sans cette autorisation, l'appli ne peut pas parler à la serrure : la porte ne s'ouvrira pas.",
            "Autoriser") { demanderAutorisations(parUnAppui = true) }
        else if (ad != null && !ad.isEnabled) l += Probleme(
            "Bluetooth éteint",
            "La porte ne pourra pas s'ouvrir depuis ce téléphone.",
            "Allumer le Bluetooth") { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
    }
    if (Serveur.estRelie(this) && !Settings.canDrawOverlays(this)) l += Probleme(
        "Carte « On sonne » pas encore autorisée",
        "Quand tu te sers déjà du téléphone, elle montre la photo et le bouton « Ouvrir ». Dans la liste, choisis Portier de poche et active-la.",
        "Autoriser la carte") { ouvrirReglageCarte() }
    fr.cabinet.porte.sonnette.SanteSonnette.souci(this)?.let { s -> l += Probleme(s.titre, s.conseil, s.bouton) { reparerSonnette(s) } }
    return l
}

private fun MainActivity.ouvrirReglageCarte() {
    runCatching { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
}

/** Comme un vrai appui, sans appuyer. L'ouverture qui suit est simulée : la vraie porte ne bouge pas. */
internal fun MainActivity.essaiComplet() {
    val appli = applicationContext
    val conseil = Alertes.freins(this).let { if (it.isEmpty()) "" else "\n⚠️ " + it.joinToString(", ") }
    Serveur.imou(this, "essai") { r, msg ->
        if (r != null) toast("Verrouille le téléphone : il va sonner dans ${r.optInt("secondes", 10)} secondes$conseil")
        else {
            // Serveur ancien ou injoignable : on vérifie au moins le son et l'écran, sur place.
            toast("⚠️ ${if (msg == "action inconnue") "Serveur pas à jour" else msg} : essai du téléphone seul, dans 6 secondes$conseil")
            main.postDelayed({ Alertes.fausseSonnerie(appli) }, 6_000)
        }
    }
}

/** Bouton du bandeau « sonnette » : rebrancher par le serveur, ou ouvrir Imou Life (Wi-Fi, batterie). */
private fun MainActivity.reparerSonnette(s: fr.cabinet.porte.sonnette.SanteSonnette.Souci) {
    if (!s.rebranchable) {
        if (!fr.cabinet.porte.sonnette.PhotoSonnette.ouvrirImou(this)) toast("L'appli Imou Life n'est pas installée")
        return
    }
    toast("Rebranchement en cours : réponse dans 2 minutes")
    val appli = applicationContext
    Serveur.imou(this, "activer") { r, msg ->
        if (r == null) toast("❌ $msg")
        // Le serveur branche, puis contrôle dans la minute qui suit.
        else main.postDelayed({ fr.cabinet.porte.sonnette.SanteSonnette.rafraichir(appli, toutDeSuite = true) { rafraichirAccueil() } }, 110_000)
    }
}

/** Accueil : le problème qui empêche les alertes (ou l'ouverture) de marcher, et le bouton qui le règle. */
private fun MainActivity.carteProbleme(pb: Probleme, autres: Int): View {
    val p = ui.p
    return ui.carte(p.orangeClair, bord = p.bordAttente).apply {
        val haut = LinearLayout(this@carteProbleme).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        haut.addView(ui.icone(R.drawable.ic_attention, p.texteOrange, 24).apply {
            (layoutParams as LinearLayout.LayoutParams).marginEnd = ui.px(12)
        })
        haut.addView(ui.texte(pb.titre, 17f, true, p.texteOrange), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(haut)
        addView(ui.texte(pb.conseil, 15f, couleur = p.texteOrange).apply { setPadding(0, ui.px(6), 0, ui.px(2)) })
        addView(ui.bouton(pb.bouton) { pb.corriger() }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = ui.px(10) }
        })
        if (autres > 0) addView(ui.texte(if (autres == 1) "Puis il restera 1 réglage." else "Puis il restera $autres réglages.", 14f, couleur = p.texteOrange).apply {
            gravity = Gravity.CENTER; setPadding(0, ui.px(8), 0, 0)
        })
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
}

/**
 * Une personne qui attend : pictogramme, nom en grand, motif et heure, bouton pour l'appeler
 * (si elle a laissé son numéro), boutons « J'arrive » (réglable) et « Déjà entré ».
 */
private fun MainActivity.carteAttente(a: Alerte): LinearLayout {
    val p = ui.p
    val k = ui.carte(p.attente, bord = p.bordAttente).apply { setPadding(ui.px(16), ui.px(16), ui.px(16), ui.px(8)) }
    val haut = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    haut.addView(ui.pastilleIcone(a.icone, p.carte, p.texteOrange, 48))
    val textes = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    textes.addView(ui.texte(a.nomAffiche, 22f, true))
    val details = {
        listOfNotNull(a.motifTexte.takeIf { a.motif != "facteur" }, quand(a.heure),
            a.langue.takeIf { it.isNotBlank() && it != "fr" }?.let { "parle $it" }).joinToString(" · ")
    }
    val texteDetails = ui.texte(details(), 15f, couleur = p.gris)
    textesHeure += texteDetails to details
    textes.addView(texteDetails)
    if (a.essai) textes.addView(ui.texte("Fausse arrivée (essai)", 13f, true, p.texteOrange))
    haut.addView(textes, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    if (a.tel.isNotBlank()) haut.addView(ui.boutonIcone(R.drawable.ic_telephone, "Appeler ${a.tel}", p.surAccent, p.accent) {
        startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + a.tel)))
    }.apply { (layoutParams as LinearLayout.LayoutParams).marginStart = ui.px(8) })
    k.addView(haut)

    // Sonnette : la dernière photo reste visible ici, même après l'appel.
    if (a.motif == "sonnette") fr.cabinet.porte.sonnette.PhotoSonnette.directe(a.id)?.let { photo ->
        k.addView(android.widget.ImageView(this).apply {
            setImageBitmap(photo); scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            background = ui.fond(p.tonal, rayon = 24); clipToOutline = true
            contentDescription = "Photo de la personne devant la porte"
        }, LinearLayout.LayoutParams(ui.px(240), ui.px(240)).apply { topMargin = ui.px(12); gravity = Gravity.CENTER_HORIZONTAL })
    }
    // Sonnette : pas de page du visiteur, donc pas de « J'arrive » ; un appui ouvre la vidéo Imou.
    if (a.motif == "sonnette") k.addView(ui.lien("Parler via Imou") {
        if (fr.cabinet.porte.sonnette.PhotoSonnette.ouvrirImou(this)) fr.cabinet.porte.sonnette.BulleSonnette.montrerSurVideo(this, a.id, enHaut = true)
        else toast("L'appli Imou Life n'est pas installée")
    }.apply {
        setCompoundDrawablesRelative(ui.dessin(R.drawable.ic_micro, p.accent, 18), null, null, null); compoundDrawablePadding = ui.px(6)
        contentDescription = "Parler à la personne, dans l'appli Imou Life"
        (layoutParams as LinearLayout.LayoutParams).apply { topMargin = ui.px(6); gravity = Gravity.START; marginStart = -ui.px(8) } })
    if (Serveur.estRelie(this) && !a.essai && Fonctions.jArrive(this) && a.motif != "sonnette") {
        // Côte à côte s'il y a la place ; l'un sous l'autre en grand texte ou sur un écran étroit (Flip fermé).
        val empiles = ui.echelle > 1.05f || resources.configuration.screenWidthDp < 400
        val ligne = LinearLayout(this).apply {
            orientation = if (empiles) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL; setPadding(0, ui.px(12), 0, 0)
        }
        val boutons = mutableListOf<Button>()
        listOf(2, 5).forEachIndexed { i, min ->
            ligne.addView(Button(this).apply {
                text = "J'arrive · $min min"; isAllCaps = false; textSize = 15f * ui.echelle; stateListAnimator = null
                typeface = ui.moyenne
                setTextColor(p.texte); background = ui.toucher(ui.fond(p.carte, rayon = 100), rayon = 100); minHeight = ui.px(52)
                setPadding(ui.px(12), ui.px(6), ui.px(12), ui.px(6))
                contentDescription = "Répondre au visiteur : j'arrive dans $min minutes"
                layoutParams = (if (empiles) LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    else LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    .apply { if (i == 0 && !empiles) marginEnd = ui.px(8); bottomMargin = ui.px(if (empiles) 8 else 0) }
                setOnClickListener { b ->
                    // Un seul envoi : boutons désactivés pendant l'envoi, puis « Envoyé ».
                    boutons.forEach { it.isEnabled = false }
                    (b as Button).text = "Envoi…"
                    Serveur.repondre(this@carteAttente, a.id, min) { ok, msg ->
                        if (ok) { b.text = "✓ Envoyé · $min min"; toast("✅ Le visiteur voit « J'arrive dans $min min »") }
                        else { boutons.forEach { it.isEnabled = true }; b.text = "J'arrive · $min min"; toast("❌ $msg") }
                    }
                }
            }.also { boutons += it })
        }
        k.addView(ligne)
    }
    k.addView(ui.lien("Déjà entré, sans ouvrir") { Serveur.signalerOuverture(this, Alertes.marquerEntree(this, a.id)); afficherAccueil() }.apply {
        setCompoundDrawablesRelative(ui.dessin(R.drawable.ic_coche, p.accent, 18), null, null, null); compoundDrawablePadding = ui.px(6)
        (layoutParams as LinearLayout.LayoutParams).apply { topMargin = ui.px(4); gravity = Gravity.START; marginStart = -ui.px(8) }
        contentDescription = "Marquer ${a.nomAffiche} comme entré, sans ouvrir la porte"
    })
    k.contentDescription = "${a.nomAffiche}, ${a.motifTexte}, ${quand(a.heure)}"
    return k
}

internal fun MainActivity.quand(t: Long): String {
    val minutes = ((System.currentTimeMillis() - t) / 60_000).toInt()
    return when {
        minutes < 1 -> "à l'instant"
        minutes < 60 -> "il y a $minutes min"
        else -> "à " + SimpleDateFormat("HH:mm", Locale.FRANCE).format(Date(t))
    }
}

private fun MainActivity.confirmerEffacement() {
    android.app.AlertDialog.Builder(this)
        .setMessage("Effacer toute la liste des arrivées ?")
        .setPositiveButton("Effacer") { _, _ -> Alertes.effacer(this); afficherAccueil() }
        .setNegativeButton("Annuler", null)
        .show()
}
