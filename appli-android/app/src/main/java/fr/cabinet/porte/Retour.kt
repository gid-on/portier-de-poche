package fr.cabinet.porte

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * Retour par vibration, différent selon le résultat (on peut le reconnaître sans regarder) :
 *  - réussi : deux petites ;
 *  - essai (version de test) : une seule petite, la porte n'a pas bougé ;
 *  - incertain (commande partie sans confirmation) : une moyenne, une petite ;
 *  - échec : trois longues.
 */
object Retour {
    private val REUSSI = longArrayOf(0, 80, 90, 80)
    private val ESSAI = longArrayOf(0, 60)
    private val INCERTAIN = longArrayOf(0, 250, 150, 80)
    private val ECHEC = longArrayOf(0, 350, 150, 350, 150, 350)

    fun vibrer(context: Context, issue: Porte.Issue) {
        try {
            val v: Vibrator = if (Build.VERSION.SDK_INT >= 31)
                context.getSystemService(VibratorManager::class.java).defaultVibrator
            else @Suppress("DEPRECATION") context.getSystemService(Vibrator::class.java)
            if (!v.hasVibrator()) return
            // « Vibration à l'ouverture » éteinte : seulement pour les réussites (un échec vibre toujours).
            if (!Fonctions.vibration(context) && (issue == Porte.Issue.REUSSIE || issue == Porte.Issue.ESSAI)) return
            val motif = when (issue) {
                Porte.Issue.REUSSIE -> REUSSI; Porte.Issue.ESSAI -> ESSAI
                Porte.Issue.INCERTAIN -> INCERTAIN; Porte.Issue.ECHEC -> ECHEC
                Porte.Issue.ANNULEE -> return          // le praticien vient d'annuler lui-même : pas de vibration
            }
            v.vibrate(VibrationEffect.createWaveform(motif, -1))
        } catch (_: Exception) { /* pas de vibreur : sans importance */ }
    }
}
