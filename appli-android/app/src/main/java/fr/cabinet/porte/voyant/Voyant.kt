package fr.cabinet.porte.voyant

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class VoyantErreur(message: String) : Exception(message)

/** Transport des octets vers le Bot (Bluetooth en vrai, simulé dans les tests). */
interface LiaisonBot {
    fun connecter(adresse: String)
    fun ecrire(donnees: ByteArray)
    /** Prochaine réponse du Bot, ou null si rien dans [ms]. */
    fun recevoir(ms: Long): ByteArray?
    fun fermer()
    /** Toujours connectée ? (pour une connexion préparée à l'avance) */
    val estConnectee: Boolean get() = false
    /** [f] est appelé si une connexion PRÊTE se coupe d'elle-même (Bot éloigné, Bot qui raccroche). */
    fun quandPerdue(f: () -> Unit) {}
}

/** Ce que le Bot a répondu. */
class ResultatBot(val ok: Boolean, val message: String, val conseil: String? = null, val piles: Int? = null)

/**
 * Logique d'un appui (pure, testée) : connexion, « appuyer », lecture des piles.
 * Un 2e essai seulement si le Bot répond « occupé » ou si la connexion rate AVANT l'envoi :
 * jamais deux appuis pour une seule ouverture.
 */
object LogiqueBot {

    /** [surAppui] : appelé dès que l'ordre « appuyer » est parti (la sonnette sonne), avant la réponse du Bot. */
    fun appuyer(nouvelleLiaison: () -> LiaisonBot, adresse: String, attente: (Long) -> Unit = { Thread.sleep(it) },
                preparee: LiaisonBot? = null, surAppui: () -> Unit = {}): ResultatBot {
        var derniere: ResultatBot? = null
        // Connexion préparée pendant l'appui sur « Ouvrir » : utilisée seulement si elle tient
        // encore ; sinon elle est fermée et on se connecte normalement (le voyant arrive un peu plus tard).
        val dejaPrete = preparee?.estConnectee == true
        if (preparee != null && !dejaPrete) preparee.fermer()
        for (essai in 1..2) {
            val utiliserPreparee = essai == 1 && dejaPrete
            val l = if (utiliserPreparee) preparee!! else nouvelleLiaison()
            var envoye = false
            try {
                if (!utiliserPreparee) l.connecter(adresse)
                envoye = true                      // dès la tentative : on ne risque jamais un 2e appui
                l.ecrire(SwitchBotProtocole.APPUYER)
                surAppui()
                val s = SwitchBotProtocole.statut(l.recevoir(5_000))
                    ?: return ResultatBot(false, "pas de réponse du SwitchBot après l'appui", "Vérifie que le voyant s'est allumé.")
                if (s == SwitchBotProtocole.Statut.OCCUPE && essai == 1) {
                    derniere = ResultatBot(false, s.texte); l.fermer(); attente(600); continue
                }
                if (s != SwitchBotProtocole.Statut.OK && s != SwitchBotProtocole.Statut.PILES_FAIBLES)
                    return ResultatBot(false, s.texte, SwitchBotProtocole.conseil(s))
                // Piles : simple information, une erreur ici ne change rien à l'appui réussi.
                val piles = try {
                    l.ecrire(SwitchBotProtocole.INFOS); SwitchBotProtocole.piles(l.recevoir(2_000))
                } catch (_: Exception) { null }
                val faibles = s == SwitchBotProtocole.Statut.PILES_FAIBLES || (piles != null && piles <= 15)
                return ResultatBot(true, "Voyant allumé" + if (faibles) " (pile du SwitchBot faible)" else "",
                    if (faibles) SwitchBotProtocole.conseil(SwitchBotProtocole.Statut.PILES_FAIBLES) else null, piles)
            } catch (e: Exception) {
                if (envoye) return ResultatBot(false, "SwitchBot : ${e.message}", "Vérifie que le voyant s'est allumé.")
                derniere = ResultatBot(false, "SwitchBot injoignable (${e.message})",
                    "Vérifie que le SwitchBot est à moins de 10 m et que sa pile n'est pas vide.")
                if (essai == 1) attente(400)
            } finally {
                l.fermer()
            }
        }
        return derniere ?: ResultatBot(false, "SwitchBot injoignable")
    }
}

/**
 * Connexion au Bot ouverte À L'AVANCE (logique pure, testée) : dès que quelqu'un attend, et au plus
 * tard quand le doigt touche « Ouvrir ». Au moment d'ouvrir, la sonnette part sans attendre la
 * connexion (environ 1,3 s gagnée). Gardée [dureeMs] au plus ; si elle se coupe, elle est refaite
 * [RECONNEXIONS] fois au plus. Le Bot n'appuie JAMAIS pendant ce temps : il est seulement relié.
 *
 * Tout ce qui touche la liaison se fait sur [executer] (un seul fil, le même que l'appui).
 */
class SonnettePrete(
    private val adresse: String,
    private val nouvelleLiaison: () -> LiaisonBot,
    private val executer: (() -> Unit) -> Unit,
    /** Lance une action plus tard (délai en ms). */
    private val plusTard: (Long, () -> Unit) -> Unit,
    private val horloge: () -> Long,
    private val journal: (String) -> Unit,
    private val dureeMs: Long = DUREE_MS,
) {
    @Volatile var finie = false
        private set
    private var liaison: LiaisonBot? = null
    private var depuis = 0L
    private var reconnexions = 0

    fun demarrer() {
        executer { connecter() }
        plusTard(dureeMs) { if (!finie) { journal("SwitchBot : connexion d'avance arrêtée (${dureeMs / 60_000} min)"); abandonner() } }
    }

    private fun connecter() {
        if (finie) return
        val l = nouvelleLiaison()
        val t0 = horloge()
        try {
            l.connecter(adresse)
            if (finie) { l.fermer(); return }
            l.quandPerdue { executer { perdue(l) } }
            liaison = l; depuis = horloge()
            journal("SwitchBot prêt d'avance (${horloge() - t0} ms)")
        } catch (e: Exception) {
            l.fermer()
            if (finie) return
            if (reconnexions < RECONNEXIONS) {
                reconnexions++
                journal("SwitchBot pas joignable d'avance (${e.message}) : nouvel essai $reconnexions/$RECONNEXIONS")
                plusTard(PAUSE_MS) { executer { connecter() } }
            } else journal("SwitchBot pas joignable d'avance (${e.message}) : connexion au moment de sonner")
        }
    }

    private fun perdue(l: LiaisonBot) {
        if (finie || liaison !== l) return           // déjà prise pour sonner, ou abandonnée
        liaison = null
        l.fermer()
        if (reconnexions < RECONNEXIONS) {
            reconnexions++
            journal("SwitchBot déconnecté : nouvelle connexion $reconnexions/$RECONNEXIONS")
            connecter()
        } else journal("SwitchBot déconnecté : connexion au moment de sonner")
    }

    /**
     * À appeler SUR [executer], au moment de sonner : rend la connexion si elle tient encore
     * (sinon null : l'appui se connectera lui-même). Ensuite plus rien n'est gardé.
     */
    fun prendre(): LiaisonBot? {
        finie = true
        val l = liaison ?: run { journal("Sonnette : pas de connexion d'avance"); return null }
        liaison = null
        if (!l.estConnectee) { l.fermer(); journal("Sonnette : connexion d'avance perdue"); return null }
        journal("Sonnette : connexion prête depuis ${(horloge() - depuis) / 1000} s")
        return l
    }

    /** Plus personne n'attend (ou délai passé) : connexion coupée sans appuyer. */
    fun abandonner() {
        if (finie) return
        finie = true
        executer { liaison?.fermer(); liaison = null }
    }

    companion object {
        const val DUREE_MS = 120_000L
        const val RECONNEXIONS = 3
        const val PAUSE_MS = 1_000L
    }
}

/**
 * Voyant extérieur : un SwitchBot Bot appuie sur le bouton d'une sonnette sans fil dont le
 * récepteur, dehors, sonne et s'allume. Facultatif, réglé dans les Réglages.
 *
 * La sonnette sonne AVANT la poignée : appui dès la fin du maintien sur « Ouvrir » (la porte attend
 * l'appui au plus 1 s), avec une connexion ouverte d'avance ([SonnettePrete]) ; jamais en mode essai.
 */
object Voyant {

    private val fil = Executors.newSingleThreadExecutor()
    private val principal = Handler(Looper.getMainLooper())

    private fun prefs(c: Context) = c.getSharedPreferences("voyant", Context.MODE_PRIVATE)

    fun adresse(c: Context): String? = prefs(c).getString("adresse", null)
    fun nom(c: Context): String = prefs(c).getString("nom", null) ?: "SwitchBot"
    fun estChoisi(c: Context) = adresse(c) != null
    fun actif(c: Context) = estChoisi(c) && prefs(c).getBoolean("actif", true)
    fun activer(c: Context, v: Boolean) = prefs(c).edit().putBoolean("actif", v).apply()
    fun piles(c: Context): Int? = prefs(c).getInt("piles", -1).takeIf { it >= 0 }
    /** Dernier appui : (heure, réussi, message), ou null. */
    fun dernier(c: Context): Triple<Long, Boolean, String>? {
        val p = prefs(c)
        val t = p.getLong("dernierQuand", 0L).takeIf { it > 0 } ?: return null
        return Triple(t, p.getBoolean("dernierOk", false), p.getString("dernierMessage", "") ?: "")
    }

    /** Type d'adresse Bluetooth vu à la recherche (public / aléatoire), ou -1 si inconnu. */
    fun typeAdresse(c: Context): Int = prefs(c).getInt("typeAdresse", -1)

    fun choisir(c: Context, adresse: String, nom: String?, typeAdresse: Int = -1) {
        abandonner()
        prefs(c).edit().clear().putString("adresse", adresse).putString("nom", nom ?: "SwitchBot")
            .putInt("typeAdresse", typeAdresse).putBoolean("actif", true).apply()
    }
    fun oublier(c: Context) { abandonner(); prefs(c).edit().clear().apply() }

    @Volatile private var prete: SonnettePrete? = null

    private fun permis(c: Context) = Build.VERSION.SDK_INT < 31 ||
        c.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == android.content.pm.PackageManager.PERMISSION_GRANTED

    /**
     * Quelqu'un attend, ou le doigt touche « Ouvrir » : on se relie au Bot SANS appuyer, pour que
     * la sonnette parte tout de suite au moment d'ouvrir. Une connexion déjà en cours est gardée.
     */
    fun preparer(c: Context, journal: (String) -> Unit) {
        val ctx = c.applicationContext
        if (!actif(ctx) || !permis(ctx)) return
        val adresse = adresse(ctx) ?: return
        val actuelle = prete
        if (actuelle != null && !actuelle.finie) return
        val s = SonnettePrete(adresse, { BotBle(ctx, typeAdresse(ctx)) }, { f -> fil.execute(f) },
            { ms, f -> principal.postDelayed(f, ms) }, SystemClock::elapsedRealtime, journal)
        prete = s
        s.demarrer()
    }

    /** Connexion d'avance coupée sans appuyer (Bot changé ou oublié). */
    fun abandonner() { prete?.abandonner(); prete = null }

    /**
     * Fin du maintien sur « Ouvrir » : la sonnette sonne. Ne bloque pas. [appuyee] est appelé UNE
     * fois : dès que le Bot a reçu l'ordre d'appuyer, ou tout de suite s'il n'y a pas de sonnette
     * (ou si elle est injoignable) : la porte ne l'attend jamais pour rien.
     * [depuis] = fin de l'appui sur « Ouvrir » (pour mesurer le délai dans le rapport).
     */
    fun sonner(c: Context, journal: (String) -> Unit, depuis: Long, appuyee: () -> Unit) {
        val ctx = c.applicationContext
        val une = java.util.concurrent.atomic.AtomicBoolean(false)
        val liberer = { if (une.compareAndSet(false, true)) appuyee() }
        if (!actif(ctx) || adresse(ctx) == null) { liberer(); return }
        val s = prete.also { prete = null }
        val demande = System.currentTimeMillis()
        fun ms() = System.currentTimeMillis() - depuis
        actionner(ctx, { m -> journal("$m (${ms()} ms après la fin de l'appui)") }, null, s,
            trop = { System.currentTimeMillis() - demande > TROP_TARD_MS },
            surAppui = { journal("🔔 Sonnette appuyée (${ms()} ms après la fin de l'appui)"); liberer() },
            fin = liberer)
    }

    /** Au-delà, sonner ne sert plus à rien : la porte est déjà refermée. */
    private const val TROP_TARD_MS = 8_000L

    /** Bouton « Tester le voyant » des Réglages. */
    fun tester(c: Context, journal: (String) -> Unit, fini: (ResultatBot) -> Unit) {
        if (!estChoisi(c)) { fini(ResultatBot(false, "Aucun SwitchBot choisi")); return }
        actionner(c.applicationContext, journal, fini)
    }

    private fun actionner(ctx: Context, journal: (String) -> Unit, fini: ((ResultatBot) -> Unit)?, p: SonnettePrete? = null,
                          trop: () -> Boolean = { false }, surAppui: () -> Unit = {}, fin: () -> Unit = {}) {
        val adresse = adresse(ctx) ?: run { fin(); return }
        fil.execute {
            try {
                val liaison = p?.prendre()
                if (trop()) {
                    liaison?.fermer()
                    journal("⚠️ Sonnette pas appuyée : trop tard, la porte est déjà refermée")
                    return@execute
                }
                val r = if (!permis(ctx)) ResultatBot(false, "autorisation Bluetooth manquante", "Ouvre l'appli et autorise le Bluetooth.")
                    else LogiqueBot.appuyer({ BotBle(ctx, typeAdresse(ctx)) }, adresse, preparee = liaison, surAppui = surAppui)
                journal((if (r.ok) "💡 " else "⚠️ Voyant : ") + r.message)
                prefs(ctx).edit().apply {
                    putLong("dernierQuand", System.currentTimeMillis()); putBoolean("dernierOk", r.ok); putString("dernierMessage", r.message)
                    r.piles?.let { putInt("piles", it) }
                }.apply()
                fini?.let { principal.post { it(r) } }
            } finally { fin() }
        }
    }
}

/** Transport réel vers le Bot : Bluetooth basse consommation (GATT). Fonctions BLOQUANTES. */
@SuppressLint("MissingPermission")
class BotBle(private val context: Context, private val typeAdresse: Int = -1) : LiaisonBot {

    private val evenements = LinkedBlockingQueue<Any>()
    private val recus = LinkedBlockingQueue<ByteArray>()
    private var gatt: BluetoothGatt? = null
    private var ecriture: BluetoothGattCharacteristic? = null

    private class Etat(val connecte: Boolean, val statut: Int)
    private class Services(val statut: Int)
    private class Ecrit(val statut: Int)
    private class Descripteur(val statut: Int)
    private class Mtu(val mtu: Int)
    @Volatile private var mtuRecu = false

    @Volatile private var connectee = false
    @Volatile private var prete = false
    override val estConnectee: Boolean get() = connectee && prete && gatt != null
    @Volatile private var perte: (() -> Unit)? = null
    override fun quandPerdue(f: () -> Unit) { perte = f }

    private val rappel = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            connectee = newState == BluetoothProfile.STATE_CONNECTED
            if (!connectee && prete) perte?.invoke()
            evenements.add(Etat(newState == BluetoothProfile.STATE_CONNECTED, status))
        }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { evenements.add(Services(status)) }
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) { evenements.add(Ecrit(status)) }
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) { evenements.add(Descripteur(status)) }
        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) { mtuRecu = true; evenements.add(Mtu(mtu)) }
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            recus.add(value.copyOf())
        }
        @Deprecated("Android 12 et moins")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) @Suppress("DEPRECATION") recus.add(c.value.copyOf())
        }
    }

    private inline fun <reified T> attendre(ms: Long, quoi: String): T {
        val fin = SystemClock.elapsedRealtime() + ms
        while (true) {
            val reste = fin - SystemClock.elapsedRealtime()
            if (reste <= 0) throw VoyantErreur("pas de réponse ($quoi)")
            val e = evenements.poll(minOf(reste, 250), TimeUnit.MILLISECONDS) ?: continue
            if (e is Etat && !e.connecte) throw VoyantErreur("connexion perdue (code ${e.statut})")
            if (e is T) return e
        }
    }

    override fun connecter(adresse: String) {
        val ad = (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
            ?: throw VoyantErreur("pas de Bluetooth")
        if (!ad.isEnabled) throw VoyantErreur("Bluetooth éteint")
        // Le Bot a une adresse « aléatoire » : sans ce type (noté à la recherche), Android peut ne
        // plus savoir le joindre après un redémarrage du téléphone.
        val appareil = when {
            Build.VERSION.SDK_INT < 33 -> ad.getRemoteDevice(adresse)
            typeAdresse == BluetoothDevice.ADDRESS_TYPE_RANDOM -> ad.getRemoteLeDevice(adresse, BluetoothDevice.ADDRESS_TYPE_RANDOM)
            typeAdresse == BluetoothDevice.ADDRESS_TYPE_PUBLIC -> ad.getRemoteLeDevice(adresse, BluetoothDevice.ADDRESS_TYPE_PUBLIC)
            else -> ad.getRemoteDevice(adresse)
        }
        val g = appareil.connectGatt(context, false, rappel, BluetoothDevice.TRANSPORT_LE)
            ?: throw VoyantErreur("connexion impossible")
        gatt = g
        attendre<Etat>(8_000, "connexion")
        if (!g.discoverServices()) throw VoyantErreur("lecture des services impossible")
        if (attendre<Services>(6_000, "services").statut != BluetoothGatt.GATT_SUCCESS) throw VoyantErreur("services illisibles")
        // Android 14+ négocie la taille des paquets juste après la connexion : écrire pendant ce temps
        // peut être refusé (« occupé »). Même précaution que pour la serrure.
        if (Build.VERSION.SDK_INT >= 34 && !mtuRecu) try { attendre<Mtu>(400, "taille des paquets") } catch (_: VoyantErreur) { }
        val s = g.getService(SwitchBotProtocole.SERVICE) ?: throw VoyantErreur("ce n'est pas un SwitchBot Bot")
        ecriture = s.getCharacteristic(SwitchBotProtocole.ECRITURE) ?: throw VoyantErreur("canal d'envoi absent")
        // Réponses : par notification (ou indication si c'est tout ce que le Bot propose).
        val rep = s.getCharacteristic(SwitchBotProtocole.REPONSE) ?: throw VoyantErreur("canal de réponse absent")
        if (!g.setCharacteristicNotification(rep, true)) throw VoyantErreur("abonnement impossible")
        val d = rep.getDescriptor(SwitchBotProtocole.CCCD) ?: throw VoyantErreur("descripteur absent")
        val valeur = if (rep.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0)
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        val accepte = if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(d, valeur) == android.bluetooth.BluetoothStatusCodes.SUCCESS
            else @Suppress("DEPRECATION") run { d.value = valeur; g.writeDescriptor(d) }
        if (!accepte) throw VoyantErreur("abonnement refusé")
        if (attendre<Descripteur>(4_000, "abonnement").statut != BluetoothGatt.GATT_SUCCESS) throw VoyantErreur("abonnement refusé")
        prete = true
    }

    override fun ecrire(donnees: ByteArray) {
        val g = gatt ?: throw VoyantErreur("pas connecté")
        val c = ecriture ?: throw VoyantErreur("pas connecté")
        val avecAccuse = c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0
        val type = if (avecAccuse) BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        val accepte = if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(c, donnees, type) == android.bluetooth.BluetoothStatusCodes.SUCCESS
            else @Suppress("DEPRECATION") run { c.writeType = type; c.value = donnees; g.writeCharacteristic(c) }
        if (!accepte) throw VoyantErreur("envoi refusé par le téléphone")
        if (avecAccuse && attendre<Ecrit>(4_000, "envoi").statut != BluetoothGatt.GATT_SUCCESS) throw VoyantErreur("envoi refusé")
    }

    override fun recevoir(ms: Long): ByteArray? = recus.poll(ms, TimeUnit.MILLISECONDS)

    override fun fermer() {
        gatt?.let {
            try { it.disconnect() } catch (_: Exception) { }
            try { it.close() } catch (_: Exception) { }
        }
        perte = null
        gatt = null; ecriture = null; prete = false; connectee = false
    }
}
