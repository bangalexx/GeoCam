package com.banklexx.geocam // harus sama dengan nama package proyekmu

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan

/**
 * Mengambil potongan peta persegi (512x512 px) yang berpusat tepat di koordinat.
 *
 * Cara kerja:
 * 1. Ubah lintang/bujur menjadi posisi piksel di "peta dunia" pada zoom tertentu.
 * 2. Unduh 3x3 tile (tiap tile 256 px) di sekitar titik itu.
 * 3. Tempel jadi satu gambar 768x768, lalu potong 512x512 dengan titik di tengah.
 *
 * PENTING: kebijakan tile OpenStreetMap mewajibkan User-Agent yang jelas, melarang
 * pemakaian berlebihan, dan meminta atribusi (sudah digambar di Overlay).
 * Untuk aplikasi yang dirilis luas, pakai penyedia tile berbayar atau server sendiri.
 */
object PetaOsm {
    private const val TILE = 256
    private const val SISI_POTONGAN = 512
    // GANTI dengan nama aplikasi dan kontakmu sendiri
    private const val USER_AGENT = "GeoCam/1.0 (kontak: banklexx.dev@gmail.com)"

    private val cache = LruCache<String, Bitmap>(40)

    /**
     * Kembalikan potongan peta, atau null jika tidak ada satu pun tile yang berhasil diunduh.
     * zoom: 14 = area luas, 17 = satu blok jalan, 18 = sangat detail.
     */
    suspend fun ambil(latitude: Double, longitude: Double, zoom: Int = 17): Bitmap? =
        withContext(Dispatchers.IO) {
            try {
                val z = zoom.coerceIn(10, 19)
                val lat = latitude.coerceIn(-85.0511, 85.0511)
                val n = (1 shl z).toDouble()

                // Posisi titik di "peta dunia", dalam satuan tile (pecahan)
                val x = (longitude + 180.0) / 360.0 * n
                val latRad = Math.toRadians(lat)
                val y = (1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0 * n

                val tx = floor(x).toInt()
                val ty = floor(y).toInt()

                val gabungan = Bitmap.createBitmap(3 * TILE, 3 * TILE, Bitmap.Config.ARGB_8888)
                val kanvas = Canvas(gabungan)
                kanvas.drawColor(Color.LTGRAY) // warna cadangan jika ada tile yang gagal

                // Unduh 9 tile secara paralel
                val hasil = coroutineScope {
                    (-1..1).flatMap { dy ->
                        (-1..1).map { dx ->
                            async { Triple(dx, dy, tile(z, tx + dx, ty + dy)) }
                        }
                    }.awaitAll()
                }

                var berhasil = 0
                for ((dx, dy, bmp) in hasil) {
                    if (bmp != null) {
                        kanvas.drawBitmap(bmp, (dx + 1) * TILE.toFloat(), (dy + 1) * TILE.toFloat(), null)
                        berhasil++
                    }
                }
                if (berhasil == 0) return@withContext null

                // Posisi titik di dalam gambar 768x768
                val px = ((x - (tx - 1)) * TILE).toInt()
                val py = ((y - (ty - 1)) * TILE).toInt()

                // Titik selalu berada di tile tengah, jadi potongan ini tidak pernah keluar batas
                Bitmap.createBitmap(
                    gabungan,
                    px - SISI_POTONGAN / 2,
                    py - SISI_POTONGAN / 2,
                    SISI_POTONGAN,
                    SISI_POTONGAN,
                )
            } catch (e: Exception) {
                null
            }
        }

    private fun tile(zoom: Int, x: Int, y: Int): Bitmap? {
        val kunci = "$zoom/$x/$y"
        cache.get(kunci)?.let { return it }
        return try {
            val conn = URL("https://tile.openstreetmap.org/$zoom/$x/$y.png")
                .openConnection() as HttpURLConnection
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            val bmp = conn.inputStream.use { BitmapFactory.decodeStream(it) }
            conn.disconnect()
            if (bmp != null) cache.put(kunci, bmp)
            bmp
        } catch (e: Exception) {
            null
        }
    }
}