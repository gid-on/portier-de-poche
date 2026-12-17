package fr.cabinet.porte

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper

/**
 * Service « au premier plan » pendant une opération Bluetooth (ouverture, couplage, suppression) :
 * si le praticien quitte l'appli au milieu, Android ne la met pas en pause, l'échange avec la serrure
 * va jusqu'au bout. Une notification discrète « Ouverture de la porte… » s'affiche le temps de
 * l'opération (quelques secondes).
 *
 * Le service s'arrête TOUT SEUL quand Porte n'est plus occupée (jamais arrêté de l'extérieur avant
 * d'avoir démarré : c'est ce qui provoquerait une erreur d'Android).
 */
class ServiceOperation : Service() {

    private val principal = Handler(Looper.getMainLooper())
    private val surPorte: (Porte.Etat) -> Unit = { e -> if (e !is Porte.Etat.EnCours) arreter() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        creerCanal(this)
        val n = Notification.Builder(this, CANAL)
            .setSmallIcon(R.drawable.ic_tuile)
            .setContentTitle(intent?.getStringExtra(EXTRA_TITRE) ?: "Ouverture de la porte…")
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .build()
        try {
            startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } catch (e: Exception) {
            Porte.log("Service de premier plan refusé : ${e.message}")
            stopSelf(); return START_NOT_STICKY
        }
        principal.post {
            Porte.ecouter(surPorte)
            if (!Porte.estOccupee()) arreter()          // opération déjà finie : on s'arrête aussitôt
        }
        return START_NOT_STICKY
    }

    private fun arreter() {
        Porte.arreterEcoute(surPorte)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        Porte.arreterEcoute(surPorte)
        super.onDestroy()
    }

    companion object {
        internal const val CANAL = "operations-porte"
        private const val ID = 2_000_042 // hors de la plage des arrivées (1001 à 1 000 000)
        private const val EXTRA_TITRE = "titre"

        internal fun creerCanal(c: Context) {
            val nm = c.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CANAL) != null) return
            nm.createNotificationChannel(NotificationChannel(CANAL, "Opération en cours", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Affichée pendant l'ouverture de la porte ou la sonnerie"
                setShowBadge(false)
            })
        }

        /** Démarre le service pour l'opération en cours (appelé depuis l'écran, appli au premier plan). */
        fun demarrer(c: Context, titre: String) {
            // Android 14+ exige l'autorisation Bluetooth pour ce type de service : sans elle, on ne le
            // démarre pas (sinon Android pourrait arrêter l'appli). L'opération échouera proprement.
            if (Build.VERSION.SDK_INT >= 31 &&
                c.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
            try {
                c.startForegroundService(Intent(c, ServiceOperation::class.java).putExtra(EXTRA_TITRE, titre))
            } catch (e: Exception) {
                // Démarrage refusé (appli en arrière-plan) : l'opération continue sans cette protection.
                Porte.log("Service de premier plan non démarré : ${e.message}")
            }
        }
    }
}
