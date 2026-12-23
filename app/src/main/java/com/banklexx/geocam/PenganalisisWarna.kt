package com.banklexx.geocam


import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy

/**
 * Membuat pratinjau berefek warna secara langsung.
 *
 * Setiap frame kamera (resolusi kecil, sekitar 960 x 720) diubah warnanya lewat tabel 64 x 64 x 64,
 * dicampur dengan warna asli sesuai [kekuatan], diputar agar tegak, lalu dikirim ke layar lewat [kirim].
 * Hasilnya dipakai untuk "mengintip" tampilan efek sebelum memotret; foto akhir diproses terpisah
 * dengan kualitas penuh.
 *
 * [kirim] dipanggil di thread analisis. Penerima harus memindahkan ke thread utama sendiri,
 * dan boleh memakai bitmap itu sampai pemanggilan berikutnya.
 *
 * [kekuatan] (0 sampai 100 persen) boleh diubah kapan saja dan berlaku mulai frame berikutnya.
 */
class PenganalisWarna(
    private val tabel: IntArray,
    private val cermin: Boolean,
    kekuatanAwal: Int,
    private val kirim: (Bitmap) -> Unit,
) : ImageAnalysis.Analyzer {

    @Volatile
    var kekuatan: Int = kekuatanAwal.coerceIn(0, 100)

    private var asal = IntArray(0)
    private var tujuan = IntArray(0)
    private val bitmapKeluar = arrayOfNulls<Bitmap>(2)
    private var giliran = 0
    private var terakhirMs = 0L

    override fun analyze(image: ImageProxy) {
        try {
            // Batasi sekitar 20 frame per detik agar hemat baterai
            val sekarang = SystemClock.elapsedRealtime()
            if (sekarang - terakhirMs < 50) return
            terakhirMs = sekarang

            val sumber = image.toBitmap()
            val w = sumber.width
            val h = sumber.height
            if (asal.size != w * h) {
                asal = IntArray(w * h)
                tujuan = IntArray(w * h)
            }
            sumber.getPixels(asal, 0, w, 0, 0, w, h)
            sumber.recycle()

            val rotasi = image.imageInfo.rotationDegrees
            val miring = rotasi == 90 || rotasi == 270
            val dw = if (miring) h else w
            val dh = if (miring) w else h

            val k256 = kekuatan * 256 / 100
            petakan(w, h, rotasi, k256)
            if (cermin) balikHorizontal(dw, dh)

            val keluar: Bitmap = bitmapKeluar[giliran]
                ?.takeIf { it.width == dw && it.height == dh }
                ?: Bitmap.createBitmap(dw, dh, Bitmap.Config.ARGB_8888).also { bitmapKeluar[giliran] = it }
            keluar.setPixels(tujuan, 0, dw, 0, 0, dw, dh)
            giliran = 1 - giliran
            kirim(keluar)
        } catch (e: Exception) {
            Log.w("GeoCam", "Pratinjau efek warna gagal: ${e.message}")
        } finally {
            image.close()
        }
    }

    /** Ubah warna tiap piksel sambil memutarnya ke posisi tegak. */
    private fun petakan(w: Int, h: Int, rotasi: Int, k256: Int) {
        when (rotasi) {
            90 -> for (y in 0 until h) {
                val baris = y * w
                for (x in 0 until w) {
                    tujuan[x * h + (h - 1 - y)] = warna(asal[baris + x], k256)
                }
            }
            180 -> for (i in 0 until w * h) {
                tujuan[w * h - 1 - i] = warna(asal[i], k256)
            }
            270 -> for (y in 0 until h) {
                val baris = y * w
                for (x in 0 until w) {
                    tujuan[(w - 1 - x) * h + y] = warna(asal[baris + x], k256)
                }
            }
            else -> for (i in 0 until w * h) {
                tujuan[i] = warna(asal[i], k256)
            }
        }
    }

    /** Pratinjau kamera depan dicerminkan, jadi gambar ini ikut dicerminkan agar sama. */
    private fun balikHorizontal(dw: Int, dh: Int) {
        for (y in 0 until dh) {
            var kiri = y * dw
            var kanan = kiri + dw - 1
            while (kiri < kanan) {
                val sementara = tujuan[kiri]
                tujuan[kiri] = tujuan[kanan]
                tujuan[kanan] = sementara
                kiri++
                kanan--
            }
        }
    }

    /**
     * Warna ARGB -> warna berefek (dicampur dengan warna asli sesuai [k256], 0 sampai 256).
     * Masukan untuk pencarian dikurangi jadi 6 bit per kanal agar cepat.
     */
    private fun warna(c: Int, k256: Int): Int {
        val r = (c shr 18) and 0x3F
        val g = (c shr 10) and 0x3F
        val b = (c shr 2) and 0x3F
        val efek = tabel[(r shl 12) or (g shl 6) or b]
        val akhir = if (k256 >= 256) efek else campurWarna(c, efek, k256)
        return ALPHA or akhir
    }

    private companion object {
        val ALPHA = 0xFF000000.toInt()
    }
}