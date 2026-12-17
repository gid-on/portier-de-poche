package fr.cabinet.porte

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Version de TEST seulement : fausse sonnerie reçue SANS écran, appli fermée, comme un message Firebase
 * (même attente de 6 s, puis Android reprend la main). Une ligne par seconde dans le journal : un trou
 * prouve qu'Android a gelé l'appli pendant la sonnerie.
 */
class FausseReception : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        // « --es etat hors-ligne » : souci de sonnette signalé par le serveur (faux serveur : aucune adresse réelle).
        i.getStringExtra("etat")?.let { code ->
            c.getSharedPreferences("serveur", Context.MODE_PRIVATE).edit().putString("adresse", "https://essai.invalid").putString("jeton", "faux").apply()
            fr.cabinet.porte.sonnette.SanteSonnette.recue(c, if (code == "ok") "" else code)
            Log.i("EssaiSonnette", "état = $code, souci = ${fr.cabinet.porte.sonnette.SanteSonnette.souci(c)}")
            return
        }
        val fin = goAsync()
        val appli = c.applicationContext
        Log.i("EssaiSonnette", "reçue sans écran")
        fr.cabinet.porte.sonnette.PhotoSonnette.ecouter { Log.i("EssaiSonnette", "photo") }
        Thread { for (n in 1..45) { Log.i("EssaiSonnette", "vivante $n s"); Thread.sleep(1_000) } }.start()
        Thread { Alertes.fausseSonnerie(appli); Thread.sleep(6_000); Log.i("EssaiSonnette", "réception finie"); fin.finish() }.start()
    }
}
