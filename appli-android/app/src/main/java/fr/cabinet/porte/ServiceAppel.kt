package fr.cabinet.porte

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager

/**
 * Garde l'appli éveillée pendant la sonnerie d'appel, quand aucun de ses écrans n'est affiché.
 *
 * Sans lui, Android peut GELER l'appli quelques secondes après la réception du message : plus de photo, et
 * personne pour arrêter la sonnerie puis laisser l'alerte affichée. Android l'autorise parce que le message
 * Firebase est « haute priorité ». Il s'arrête tout seul ; s'il est refusé, la sonnerie part quand même.
 */
class ServiceAppel : Service() {

    private val principal = Handler(Looper.getMainLooper())
    private val fin = Runnable { arreter() }
    private var eveil: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ServiceOperation.creerCanal(this)
        val n = Notification.Builder(this, ServiceOperation.CANAL)
            .setSmallIcon(R.drawable.ic_tuile)
            .setContentTitle("Sonnette : photo en cours…")
            .setOngoing(true)
            .build()
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
            else startForeground(ID, n)
        } catch (e: Exception) {
            Porte.log("Sonnerie : service refusé (${e.javaClass.simpleName})")
            stopSelf(); return START_NOT_STICKY
        }
        if (eveil == null) eveil = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "porte:sonnerie").apply { setReferenceCounted(false) }
        eveil?.acquire(duree(this))
        // Nouvelle sonnerie pendant la précédente : on repart pour une durée entière.
        principal.removeCallbacks(fin)
        principal.postDelayed(fin, duree(this))
        return START_NOT_STICKY
    }

    /** Android 14+ : durée maximale atteinte (3 min, jamais en pratique) ; il faut s'arrêter tout de suite. */
    override fun onTimeout(startId: Int) = arreter()

    private fun arreter() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        principal.removeCallbacks(fin)
        eveil?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    companion object {
        private const val ID = 2_000_043
        /** Un peu plus que la sonnerie (2 min 15 au plus, Android en permet 3) et que la série de photos (40 s). */
        private fun duree(c: Context) = maxOf(45_000L, fr.cabinet.porte.sonnette.SonSonnette.duree(c) + 15_000L)

        fun demarrer(c: Context) {
            try {
                c.startForegroundService(Intent(c, ServiceAppel::class.java))
            } catch (e: Exception) {
                Porte.log("Sonnerie : service non démarré (${e.javaClass.simpleName})")
            }
        }
    }
}
