package fr.cabinet.porte

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import fr.cabinet.porte.nuki.NukiBle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Porte d'entrée des écrans vers le [MoteurPorte] : Ouverture, Couplage, oubli de la serrure.
 * Les écrans appellent toujours `Porte.…` ; tout le travail est fait par le moteur, branché ici
 * sur le vrai téléphone (Bluetooth, puce de sécurité, notifications, serveur, voyant).
 *
 * Ouverture RAPIDE en deux temps :
 *  1. [commencer] dès que le doigt touche le bouton : Préparation (connexion) en arrière-plan ;
 *  2. [ouvrir] quand le maintien est terminé : il ne reste qu'à envoyer l'ordre.
 *  Si le doigt est relâché trop tôt, [abandonner] coupe la connexion : rien n'est commandé.
 *
 * L'état est gardé ici (et non dans l'écran) : un écran reconstruit (pliage, rotation…) le retrouve.
 */
// Seul le contexte de l'APPLICATION est gardé (il vit autant que l'appli) : pas de fuite d'écran.
@SuppressLint("StaticFieldLeak")
object Porte {

    enum class Operation { OUVERTURE, COUPLAGE, SUPPRESSION }

    /**
     * Issue d'une opération :
     *  - REUSSIE : la serrure a confirmé (Ouverture confirmée) ;
     *  - INCERTAIN : la commande est partie mais on ne sait pas si la porte s'est ouverte → vérifier ;
     *  - ECHEC : rien n'a été fait ;
     *  - ESSAI : simulée (version de test), la porte n'a pas bougé ;
     *  - ANNULEE : annulée avant l'envoi de l'ordre, la porte n'a pas bougé (jamais montrée comme un échec).
     */
    enum class Issue { REUSSIE, INCERTAIN, ECHEC, ESSAI, ANNULEE }

    sealed class Etat {
        object Libre : Etat()
        /** [commandeEnvoyee] : l'ordre est parti, on ne peut plus annuler. */
        class EnCours(val operation: Operation, val commandeEnvoyee: Boolean = false) : Etat()
        class Fini(
            val operation: Operation,
            val issue: Issue,
            val message: String,
            /** Conseil adapté à l'erreur (null = rien à ajouter). */
            val conseil: String? = null,
            val quand: Long = System.currentTimeMillis(),
        ) : Etat() {
            val ok: Boolean get() = issue == Issue.REUSSIE || issue == Issue.ESSAI
        }
    }

    // ---------------------------------------------------------------- journal (pour le rapport)

    private val journal = ArrayList<String>()

    fun log(t: String) {
        synchronized(journal) {
            journal += SimpleDateFormat("HH:mm:ss", Locale.FRANCE).format(Date()) + " " + t
            if (journal.size > 200) journal.removeAt(0)
        }
    }

    fun journalTexte(): String = synchronized(journal) { journal.joinToString("\n") }

    // ---------------------------------------------------------------- branchement sur le téléphone

    /** Contexte de l'APPLICATION (jamais un écran) : donné par chaque appel qui démarre une opération. */
    @SuppressLint("StaticFieldLeak")
    @Volatile private lateinit var appli: Context
    private fun lier(c: Context) { appli = c.applicationContext }

    private val telephone = object : TelephonePorte {
        override fun bluetoothPermis() = android.os.Build.VERSION.SDK_INT < 31 ||
            appli.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == android.content.pm.PackageManager.PERMISSION_GRANTED
        override fun estVerrouille() = appli.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        override fun estSecurise() = appli.getSystemService(KeyguardManager::class.java).isDeviceSecure
        override fun vientDeSonner(alerteId: String?) = Alertes.vientDeSonner(appli, alerteId)
        override fun estArriveeDEssai(alerteId: String?) = Alertes.estArriveeDEssai(appli, alerteId)
        override fun faireEntrer(debut: Long, seulementEssais: Boolean) = Alertes.faireEntrer(appli, debut, seulementEssais)
        override fun signalerEntrees(ids: List<String>) = Serveur.signalerOuverture(appli, ids)
        override fun quiAttend(debut: Long) = Alertes.quiAttend(appli, debut)
        override fun signalerRatee(ids: List<String>) = Serveur.signalerRatee(appli, ids)
        override fun sonner(depuis: Long, appuyee: () -> Unit) = fr.cabinet.porte.voyant.Voyant.sonner(appli, ::log, depuis, appuyee)
        override fun preparerVoyant() = fr.cabinet.porte.voyant.Voyant.preparer(appli, ::log)
        override fun noterHistorique(o: Ouverture) = Historique.noter(appli, o)
        override fun remplacerHistorique(o: Ouverture) = Historique.remplacer(appli, o)
        override fun operationCommencee(titre: String) = ServiceOperation.demarrer(appli, titre)
        override fun operationTerminee(issue: Issue) {
            Retour.vibrer(appli, issue)
            Widgets.mettreAJour(appli)
        }
    }

    private val fil = Executors.newSingleThreadExecutor()
    private val principal = Handler(Looper.getMainLooper())

    private val moteur = MoteurPorte(
        nouvelleSession = { NukiBle.session(appli, ::log) },
        coffre = { Coffre(appli) },
        telephone = telephone,
        fil = { f -> fil.execute(f) },
        principal = { f -> principal.post(f) },
        log = ::log,
    )

    // ---------------------------------------------------------------- ce que les écrans utilisent

    /** Lu uniquement sur le fil principal (celui de l'écran). */
    val etat: Etat get() = moteur.etat
    fun ecouter(f: (Etat) -> Unit) = moteur.ecouter(f)
    fun arreterEcoute(f: (Etat) -> Unit) = moteur.arreterEcoute(f)
    fun estOccupee() = moteur.estOccupee()
    fun commandeEnvoyee() = moteur.commandeEnvoyee()

    /**
     * Quelqu'un attend vraiment à la porte : la sonnette se relie d'avance (sans appuyer), pour
     * sonner sans délai à l'ouverture. Jamais en mode essai. Sans effet si c'est déjà fait.
     */
    fun preparerSonnette(context: Context) {
        if (Coffre(context).simulation) return
        fr.cabinet.porte.voyant.Voyant.preparer(context, ::log)
    }

    fun commencer(context: Context, alerteId: String?) { lier(context); moteur.commencer(alerteId) }
    fun abandonner() = moteur.abandonner()
    fun annuler() = moteur.annuler()
    fun ouvrir(context: Context, alerteId: String?, source: Source): Boolean {
        lier(context)
        Alertes.taire(appli)   // il a répondu, d'où que vienne l'ordre
        return moteur.ouvrir(alerteId, source)
    }
    fun coupler(context: Context, adresse: String, nomSerrure: String?, pin: Int): Boolean { lier(context); return moteur.coupler(adresse, nomSerrure, pin) }
    fun oublier(context: Context, pin: Int): Boolean { lier(context); return moteur.oublier(pin) }
    fun oublierSurCeTelephone(context: Context) { lier(context); moteur.oublierSurCeTelephone() }
}
