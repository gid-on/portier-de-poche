package fr.cabinet.porte

import android.app.Activity
import android.os.Bundle

/** Version de TEST seulement (absente de l'appli du praticien) : crée une fausse sonnerie, puis se ferme. */
class FausseSonnerieActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val permis = getSystemService(android.app.NotificationManager::class.java).canUseFullScreenIntent()
        android.util.Log.i("EssaiSonnette", "fausse sonnerie, écran plein permis = $permis")
        Alertes.fausseSonnerie(this)
        finish()
    }
}
