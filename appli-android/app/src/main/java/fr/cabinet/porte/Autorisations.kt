// Les autorisations Android dont l'appli a besoin.
@file:SuppressLint("MissingPermission", "SetTextI18n") // autorisations vérifiées avant chaque appel ; appli en français uniquement

package fr.cabinet.porte

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings

private fun MainActivity.permissionsBluetooth(pourRecherche: Boolean): List<String> =
    if (Build.VERSION.SDK_INT >= 31) {
        listOf(Manifest.permission.BLUETOOTH_CONNECT) +
            if (pourRecherche) listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION) else emptyList()
    } else listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

internal fun MainActivity.aBluetooth(pourRecherche: Boolean = false) =
    permissionsBluetooth(pourRecherche).all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

/**
 * Demande les autorisations manquantes. Après deux refus, Android ne repose plus la question :
 * si c'est un appui de l'utilisateur ([parUnAppui]), on ouvre alors directement la page
 * « Autorisations » de l'appli au lieu de répéter un message sans issue.
 */
internal fun MainActivity.demanderAutorisations(pourRecherche: Boolean = false, parUnAppui: Boolean = false) {
    val l = permissionsBluetooth(pourRecherche).toMutableList()
    if (Build.VERSION.SDK_INT >= 33) l += Manifest.permission.POST_NOTIFICATIONS
    val manquantes = l.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
    if (manquantes.isEmpty()) return
    val dejaDemandees = getSharedPreferences("autorisations", Context.MODE_PRIVATE)
    val bloquees = manquantes.filter { dejaDemandees.getBoolean(it, false) && !shouldShowRequestPermissionRationale(it) }
    if (parUnAppui && bloquees.isNotEmpty()) {
        toast("Android ne repose plus la question : dans « Autorisations », autorise « Appareils à proximité » (et « Position » pour le couplage).")
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        return
    }
    dejaDemandees.edit().apply { manquantes.forEach { putBoolean(it, true) } }.apply()
    requestPermissions(manquantes.toTypedArray(), 1)
}
