package fr.cabinet.porte

import android.annotation.SuppressLint
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.os.Build
import android.os.Handler

/**
 * Un appareil Bluetooth entendu pendant une recherche (ce qu'il annonce de lui-même).
 * Fabriqué par [EcouteBluetooth] dans l'appli, ou directement par les tests.
 */
class Annonce(
    val adresse: String,
    val nom: String?,
    /** Services annoncés, en minuscules. */
    val services: List<String>,
    val signal: Int,
    /** Données de service annoncées (clé : service en minuscules). */
    val donneesService: Map<String, ByteArray> = emptyMap(),
    /** Type d'adresse Bluetooth (Android 15+), -1 si inconnu. */
    val typeAdresse: Int = -1,
)

/**
 * Recherche de LA serrure du cabinet au moment du Couplage (règles de sécurité, testées) :
 *  - seules les serrures Nuki comptent ;
 *  - si certaines annoncent le mode couplage, seules celles-là comptent ;
 *  - plusieurs serrures possibles → refus (risque de se tromper de serrure, ou d'envoyer le code
 *    à un appareil qui se fait passer pour une Nuki) ; jamais de Couplage sans confirmation ;
 *  - dès qu'une serrure en mode couplage est vue, on conclut [delaiApresCouplageMs] plus tard
 *    (pour s'assurer qu'il n'y en a pas une 2e) : le mode couplage ne dure que 30 s environ.
 */
class RechercheSerrure(
    private val debut: Long,
    private val dureeMs: Long = 12_000,
    private val delaiApresCouplageMs: Long = 1_500,
) {
    /** Une serrure entendue. */
    class Candidat(val adresse: String, var nom: String, var signal: Int, var annonceCouplage: Boolean)

    sealed class Decision {
        class Cherche(val resteMs: Long) : Decision()
        object Introuvable : Decision()
        class Plusieurs(val nombre: Int) : Decision()
        class Une(val serrure: Candidat) : Decision()
    }

    private val candidats = LinkedHashMap<String, Candidat>()
    /** Moment où une serrure EN MODE COUPLAGE a été vue pour la 1re fois (null = pas encore). */
    private var vueEnCouplage: Long? = null

    fun vue(a: Annonce, instant: Long) {
        if (!estUneNuki(a)) return
        val c = candidats.getOrPut(a.adresse) { Candidat(a.adresse, a.nom ?: "Nuki", a.signal, false) }
        c.signal = maxOf(c.signal, a.signal)
        if (a.nom != null) c.nom = a.nom
        if (annonceCouplage(a)) {
            c.annonceCouplage = true
            if (vueEnCouplage == null) vueEnCouplage = instant
        }
    }

    fun decision(instant: Long): Decision {
        val vue = vueEnCouplage
        val fini = (vue != null && instant - vue >= delaiApresCouplageMs) || instant - debut >= dureeMs
        if (!fini) return Decision.Cherche(debut + dureeMs - instant)
        val enCouplage = candidats.values.filter { it.annonceCouplage }
        val retenues = enCouplage.ifEmpty { candidats.values.toList() }
        return when (retenues.size) {
            0 -> Decision.Introuvable
            1 -> Decision.Une(retenues[0])
            else -> Decision.Plusieurs(retenues.size)
        }
    }

    companion object {
        fun estUneNuki(a: Annonce) = a.nom?.startsWith("nuki", ignoreCase = true) == true || a.services.any { it.startsWith("a92ee") }

        /** Service de couplage annoncé : 5e génération (a92ee300) ou anciens modèles (a92ee100). */
        fun annonceCouplage(a: Annonce) = a.services.any { it.startsWith("a92ee300") || it.startsWith("a92ee100") }
    }
}

/**
 * Recherche du SwitchBot Bot du voyant : on garde chaque Bot entendu avec son meilleur signal ;
 * l'utilisateur choisit dans la liste, du plus proche au plus loin.
 */
class RechercheSwitchBot {
    class Bot(val adresse: String, val nom: String, val signal: Int, val typeAdresse: Int)

    private val bots = LinkedHashMap<String, Bot>()

    fun vue(a: Annonce) {
        if (!fr.cabinet.porte.voyant.SwitchBotProtocole.estUnBot(a.donneesService, a.nom, a.services)) return
        val avant = bots[a.adresse]
        bots[a.adresse] = Bot(a.adresse, a.nom ?: avant?.nom ?: "SwitchBot Bot", maxOf(avant?.signal ?: -999, a.signal),
            if (a.typeAdresse >= 0) a.typeAdresse else avant?.typeAdresse ?: -1)
    }

    val nombre get() = bots.size

    /** Du plus proche au plus loin. */
    fun liste(): List<Bot> = bots.values.sortedByDescending { it.signal }

    companion object {
        fun distance(signal: Int) = when { signal >= -60 -> "tout près"; signal >= -80 -> "proche"; else -> "loin" }
    }
}

/**
 * L'écoute Bluetooth réelle (adaptateur Android) : transforme ce qu'entend le téléphone en
 * [Annonce], livrées sur le fil de l'écran. Une seule écoute à la fois par objet.
 * L'autorisation Bluetooth est vérifiée par l'écran AVANT de créer l'écoute (MainActivity.scannerPret) ;
 * si Android la retire entre-temps, [demarrer] le signale comme un échec au lieu de planter.
 */
@SuppressLint("MissingPermission")
class EcouteBluetooth(
    private val scanner: BluetoothLeScanner,
    private val principal: Handler,
    private val surAnnonce: (Annonce) -> Unit,
    private val surEchec: (Int) -> Unit,
) {
    @Volatile private var active = false

    private val rappel = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, r: ScanResult) {
            val rec = r.scanRecord
            val nom = rec?.deviceName ?: try { r.device.name } catch (_: SecurityException) { null }
            val a = Annonce(
                adresse = r.device.address,
                nom = nom,
                services = rec?.serviceUuids?.map { it.uuid.toString().lowercase() } ?: emptyList(),
                signal = r.rssi,
                donneesService = rec?.serviceData?.mapKeys { it.key.uuid.toString().lowercase() } ?: emptyMap(),
                typeAdresse = if (Build.VERSION.SDK_INT >= 35) r.device.addressType else -1,
            )
            principal.post { if (active) surAnnonce(a) }
        }
        override fun onScanFailed(errorCode: Int) {
            // code 1 = recherche déjà en cours : ce n'est pas une panne
            if (errorCode != SCAN_FAILED_ALREADY_STARTED) principal.post { if (active) surEchec(errorCode) }
        }
    }

    fun demarrer() {
        active = true
        try {
            scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), rappel)
        } catch (e: SecurityException) {
            principal.post { if (active) surEchec(-1) }       // autorisation retirée entre-temps
        }
    }

    fun arreter() {
        if (!active) return
        active = false
        try { scanner.stopScan(rappel) } catch (_: Exception) { }
    }
}
