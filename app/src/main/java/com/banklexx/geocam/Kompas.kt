package com.banklexx.geocam // harus sama dengan nama package proyekmu

import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager

/**
 * Membaca arah yang dituju kamera belakang (HP dipegang tegak, seperti saat memotret).
 * Panggil mulai() di onResume dan berhenti() di onPause.
 *
 * Catatan: arah kurang akurat jika HP dihadapkan ke bawah/atas atau dekat benda logam/magnet.
 * Gerakkan HP membentuk angka 8 untuk kalibrasi jika arahnya terasa meleset.
 */
class Kompas(context: Context) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val sensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

    private val rotasi = FloatArray(9)
    private val rotasiBaru = FloatArray(9)
    private val orientasi = FloatArray(3)

    @Volatile
    private var azimutMagnetik: Float? = null

    fun mulai() {
        sensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
    }

    fun berhenti() {
        sensorManager.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(rotasi, event.values)
        // Sumbu disesuaikan agar yang dihitung adalah arah kamera, bukan arah atas HP
        SensorManager.remapCoordinateSystem(
            rotasi, SensorManager.AXIS_X, SensorManager.AXIS_Z, rotasiBaru,
        )
        SensorManager.getOrientation(rotasiBaru, orientasi)
        var derajat = Math.toDegrees(orientasi[0].toDouble()).toFloat()
        if (derajat < 0f) derajat += 360f
        azimutMagnetik = derajat
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    /** Arah (0-360 derajat) terhadap utara sebenarnya, atau null jika sensor tidak tersedia. */
    fun arahSebenarnya(latitude: Double, longitude: Double, ketinggian: Double): Float? {
        val magnetik = azimutMagnetik ?: return null
        val deklinasi = GeomagneticField(
            latitude.toFloat(), longitude.toFloat(), ketinggian.toFloat(),
            System.currentTimeMillis(),
        ).declination
        return (magnetik + deklinasi + 360f) % 360f
    }
}