package fr.cabinet.porte

import android.app.Activity
import android.media.RingtoneManager
import android.net.Uri
import android.os.Bundle
import android.util.Log
import fr.cabinet.porte.sonnette.SonSonnette
import java.io.File

/** Version de TEST seulement : change le son comme dans les Réglages, puis fait une fausse sonnerie. --es son musique|telephone (rien = ding-dong) */
class SonActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val son = intent.getStringExtra("son")
        val souci = when (son) {
            "musique" -> {
                val f = File(cacheDir, "ma musique.wav")
                resources.openRawResource(R.raw.ding_dong).use { i -> f.outputStream().use { i.copyTo(it) } }
                SonSonnette.importer(this, Uri.fromFile(f))
            }
            "telephone" -> RingtoneManager(this).run {
                setType(RingtoneManager.TYPE_RINGTONE); cursor.moveToPosition(1)
                val u = getRingtoneUri(1); if (SonSonnette.choisir(this@SonActivity, u)) null else "refusé $u"
            }
            else -> { SonSonnette.choisir(this, null); null }
        }
        Log.i("EssaiSonnette", "son $son : ${souci ?: "ok"} ${SonSonnette.nom(this)} ${SonSonnette.uri(this)}")
        Alertes.fausseSonnerie(this)
        finish()
    }
}
