package fr.cabinet.porte.nuki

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
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Le TRANSPORT des octets entre le téléphone et la serrure.
 *  - en vrai : [LiaisonBle] (Bluetooth) ;
 *  - dans les tests automatiques : une serrure simulée qui répond comme une vraie Nuki.
 * Toute la logique (couplage, ouverture, chiffrement) est dans [NukiSession], qui ne sait pas
 * lequel des deux elle utilise : c'est ce qui permet de la tester sans serrure.
 */
interface Liaison {
    /**
     * Se connecte à la serrure et s'abonne au premier canal disponible parmi [canaux]
     * (paires service / caractéristique). Renvoie le service retenu.
     */
    fun ouvrir(adresse: String, canaux: List<Pair<UUID, UUID>>): UUID

    /** Envoie un message complet (découpé si besoin par le Bluetooth). */
    fun ecrire(donnees: ByteArray)

    /** Prochain morceau reçu, ou null si rien n'arrive dans [ms]. Lève [NukiErreur] si la connexion est perdue. */
    fun recevoir(ms: Long): ByteArray?

    fun fermer()
}

/** Transport réel : Bluetooth basse consommation (GATT). Fonctions BLOQUANTES. */
@SuppressLint("MissingPermission")
class LiaisonBle(private val context: Context, private val journal: (String) -> Unit) : Liaison {

    private sealed class Evt {
        class Etat(val connecte: Boolean, val statut: Int) : Evt()
        class Services(val statut: Int) : Evt()
        class Ecrit(val statut: Int) : Evt()
        class Descripteur(val statut: Int) : Evt()
        class Mtu(val mtu: Int) : Evt()
    }

    private val evenements = LinkedBlockingQueue<Evt>()
    private val recus = LinkedBlockingQueue<ByteArray>()
    private var gatt: BluetoothGatt? = null
    private var canal: BluetoothGattCharacteristic? = null

    private val rappel = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            evenements.add(Evt.Etat(newState == BluetoothProfile.STATE_CONNECTED, status))
        }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { evenements.add(Evt.Services(status)) }
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) { evenements.add(Evt.Ecrit(status)) }
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) { evenements.add(Evt.Descripteur(status)) }
        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) { mtuRecu = true; evenements.add(Evt.Mtu(mtu)) }

        // Android 13 et plus
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            recus.add(value.copyOf())
        }
        // Android 12 et moins
        @Deprecated("Android 12 et moins")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) @Suppress("DEPRECATION") recus.add(c.value.copyOf())
        }
    }

    @Volatile private var fermee = false
    /** Taille des paquets déjà négociée (l'évènement peut arriver pendant la lecture des services). */
    @Volatile private var mtuRecu = false

    /** Horloge qui ne recule jamais (insensible aux changements d'heure du téléphone), en ms. */
    private fun maintenant() = android.os.SystemClock.elapsedRealtime()

    private inline fun <reified T : Evt> attendre(ms: Long, quoi: String): T {
        val fin = maintenant() + ms
        while (true) {
            if (fermee) throw NukiErreur("annulé", NukiErreur.Type.ANNULE)
            val reste = fin - maintenant()
            if (reste <= 0) throw NukiErreur("pas de réponse de la serrure ($quoi)")
            val e = evenements.poll(minOf(reste, 250), TimeUnit.MILLISECONDS) ?: continue
            if (e is Evt.Etat && !e.connecte) throw NukiErreur("connexion perdue (code ${e.statut})")
            if (e is T) return e
        }
    }

    override fun ouvrir(adresse: String, canaux: List<Pair<UUID, UUID>>): UUID {
        val adaptateur = (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
            ?: throw NukiErreur("pas de Bluetooth sur ce téléphone")
        if (!adaptateur.isEnabled) throw NukiErreur("le Bluetooth est éteint")
        evenements.clear(); recus.clear(); fermee = false; mtuRecu = false
        val appareil: BluetoothDevice = adaptateur.getRemoteDevice(adresse)
        val t0 = maintenant()
        val g = appareil.connectGatt(context, false, rappel, BluetoothDevice.TRANSPORT_LE)
            ?: throw NukiErreur("connexion impossible")
        gatt = g
        // Annulé pendant connectGatt : fermer() n'avait pas encore la connexion à fermer.
        if (fermee) { fermer(); throw NukiErreur("annulé", NukiErreur.Type.ANNULE) }
        attendre<Evt.Etat>(10_000, "connexion")
        g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
        if (!g.discoverServices()) throw NukiErreur("lecture des services impossible")
        val s = attendre<Evt.Services>(6_000, "services")
        if (s.statut != BluetoothGatt.GATT_SUCCESS) throw NukiErreur("lecture des services en échec (${s.statut})")
        // Android 14+ négocie tout seul la taille des paquets juste après la connexion ; écrire
        // pendant cette négociation peut être refusé (« occupé »). On l'attend un court instant,
        // sauf si elle est déjà faite (cas le plus courant : 400 ms gagnées).
        if (Build.VERSION.SDK_INT >= 34 && !mtuRecu) try { attendre<Evt.Mtu>(400, "taille des paquets") } catch (e: NukiErreur) {
            if (e.type == NukiErreur.Type.ANNULE) throw e
        }
        journal("Connecté en ${maintenant() - t0} ms")

        val (service, carac) = canaux.firstOrNull { (sv, _) -> g.getService(sv) != null }
            ?: throw NukiErreur("service absent (ce n'est pas une serrure Nuki ?)", NukiErreur.Type.REFUS)
        val c = g.getService(service).getCharacteristic(carac) ?: throw NukiErreur("canal absent")
        canal = c
        activerIndications(g, c)
        return service
    }

    private fun activerIndications(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
        if (!g.setCharacteristicNotification(c, true)) throw NukiErreur("abonnement impossible")
        val d = c.getDescriptor(NukiProtocole.CCCD) ?: throw NukiErreur("descripteur manquant")
        val valeur = BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        val accepte = if (Build.VERSION.SDK_INT >= 33) {
            g.writeDescriptor(d, valeur) == android.bluetooth.BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION") run { d.value = valeur; g.writeDescriptor(d) }
        }
        if (!accepte) throw NukiErreur("abonnement refusé par le téléphone")
        val r = attendre<Evt.Descripteur>(5_000, "abonnement")
        if (r.statut != BluetoothGatt.GATT_SUCCESS) throw NukiErreur("abonnement refusé (${r.statut})")
    }

    override fun ecrire(donnees: ByteArray) {
        val g = gatt ?: throw NukiErreur("pas connecté")
        val c = canal ?: throw NukiErreur("pas de canal")
        val accepte = if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(c, donnees, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == android.bluetooth.BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION") run {
                c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                c.value = donnees
                g.writeCharacteristic(c)
            }
        }
        if (!accepte) throw NukiErreur("envoi refusé par le téléphone")
        val r = attendre<Evt.Ecrit>(5_000, "envoi")
        if (r.statut != BluetoothGatt.GATT_SUCCESS) throw NukiErreur("envoi refusé (${r.statut})")
    }

    override fun recevoir(ms: Long): ByteArray? {
        if (fermee) throw NukiErreur("annulé", NukiErreur.Type.ANNULE)
        val morceau = recus.poll(ms, TimeUnit.MILLISECONDS)
        if (morceau == null) {
            val e = evenements.poll()
            if (e is Evt.Etat && !e.connecte) throw NukiErreur("connexion perdue (code ${e.statut})")
        }
        return morceau
    }

    /**
     * Ferme la connexion. Peut être appelé depuis un autre fil (bouton Annuler) : on lève d'abord
     * l'indicateur « fermée », que vérifient toutes les attentes, puis on libère le Bluetooth.
     */
    override fun fermer() {
        fermee = true
        gatt?.let {
            try { it.disconnect() } catch (_: Exception) { }
            try { it.close() } catch (_: Exception) { }
        }
        gatt = null; canal = null
    }
}
