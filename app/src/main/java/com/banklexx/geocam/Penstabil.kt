package com.banklexx.geocam // harus sama dengan nama package proyekmu

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import kotlinx.coroutines.delay
import kotlin.math.sqrt

/**
 * Membaca kecepatan goyangan HP lewat giroskop, lalu menunggu sampai HP cukup diam.
 * Dipakai sebelum memotret supaya foto tidak buram karena tangan bergoyang.
 * Panggil mulai() di onResume dan berhenti() di onPause.
 */
class Penstabil(context: Context) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val giroskop: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    // Kecepatan putar rata-rata (radian per detik), sudah dihaluskan
    @Volatile
    private var kecepatan = 0f

    /** False jika HP tidak punya giroskop; fitur tunggu-stabil dilewati. */
    val tersedia: Boolean get() = giroskop != null

    fun mulai() {
        giroskop?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    }

    fun berhenti() {
        sensorManager.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        val x = event.values[0]
        val y = event.values[1]
        val z = event.values[2]
        val besar = sqrt(x * x + y * y + z * z)
        kecepatan = 0.7f * kecepatan + 0.3f * besar
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    /**
     * Tunggu sampai goyangan di bawah [BATAS] selama sebentar, maksimal [batasMs] milidetik.
     * Mengembalikan true jika HP sempat stabil, false jika waktu habis (foto tetap boleh diambil).
     */
    suspend fun tungguStabil(batasMs: Long = 1500): Boolean {
        if (giroskop == null) return true
        val mulai = SystemClock.elapsedRealtime()
        var stabilSejak = -1L
        while (SystemClock.elapsedRealtime() - mulai < batasMs) {
            val sekarang = SystemClock.elapsedRealtime()
            if (kecepatan < BATAS) {
                if (stabilSejak < 0) stabilSejak = sekarang
                if (sekarang - stabilSejak >= LAMA_STABIL_MS) return true
            } else {
                stabilSejak = -1L
            }
            delay(30)
        }
        return false
    }

    companion object {
        /** Ambang goyangan (rad/s). Makin kecil makin ketat. Sekitar 0,15 = 8,6 derajat per detik. */
        const val BATAS = 0.15f

        /** HP harus di bawah ambang selama sekian milidetik berturut-turut. */
        const val LAMA_STABIL_MS = 120L
    }
}