package fr.cabinet.porte

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager

/**
 * Le téléphone est-il dans une poche (capteur du haut de l'écran couvert) ? L'écran d'appel s'allume tout seul :
 * un frottement ne doit pas pouvoir ouvrir la porte sans code. Sans capteur : considéré comme sorti.
 */
class Poche(c: Context) : SensorEventListener {
    private val capteurs = c.getSystemService(SensorManager::class.java)
    private val capteur = capteurs?.getDefaultSensor(Sensor.TYPE_PROXIMITY)
    val existe get() = capteur != null
    @Volatile var couvert = false
        private set

    fun surveiller() { capteur?.let { capteurs.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) } }
    fun arreter() { capteurs?.unregisterListener(this); couvert = false }

    override fun onSensorChanged(e: SensorEvent) { couvert = e.values[0] < minOf(e.sensor.maximumRange, 5f) }
    override fun onAccuracyChanged(s: Sensor?, precision: Int) {}
}
