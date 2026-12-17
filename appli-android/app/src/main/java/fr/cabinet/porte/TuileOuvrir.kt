package fr.cabinet.porte

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * Bouton « Ouvrir la porte » dans le menu rapide (en tirant le haut de l'écran).
 *
 * Sécurité : si le téléphone est verrouillé, Android demande d'abord de le déverrouiller.
 * Le bouton ouvre ensuite le panneau où il faut MAINTENIR le bouton bleu : un toucher accidentel
 * en déroulant le menu n'ouvre jamais la porte.
 */
class TuileOuvrir : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            label = "Ouvrir la porte"
            subtitle = "Portier de poche"
            state = Tile.STATE_INACTIVE
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        // Déverrouillage exigé (réglage par défaut) : Android demande d'abord l'empreinte ou le code.
        if (isLocked && Coffre(this).exigerDeverrouillage) unlockAndRun { lancer() } else lancer()
    }

    /** Ouvre le panneau « maintenir pour ouvrir » (jamais d'ouverture directe depuis le menu). */
    @SuppressLint("StartActivityAndCollapseDeprecated") // ancienne méthode utilisée seulement avant Android 14
    private fun lancer() {
        val i = OuvrirRapideActivity.intent(this, Source.MENU_RAPIDE)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 7, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } else {
            @Suppress("DEPRECATION") startActivityAndCollapse(i)
        }
    }
}
