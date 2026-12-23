package com.banklexx.geocam


import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Tabel warna 3D berukuran N x N x N: untuk setiap warna masukan (r, g, b) ada warna keluaran.
 *
 * data[((b * N + g) * N + r) * 3 + 0..2] = warna keluaran (r, g, b) bernilai 0..1.
 * Dipakai untuk mengubah warna foto penuh dan pratinjau langsung dengan hasil yang seragam.
 */
class TabelWarna(val ukuran: Int, private val data: FloatArray) {

    /**
     * Tabel 64 x 64 x 64 untuk pratinjau langsung.
     * Indeks = (r6 shl 12) or (g6 shl 6) or b6, nilai = 0xRRGGBB. Dibuat sekali lalu dipakai ulang.
     */
    val tabelCepat: IntArray by lazy { bangunTabelCepat() }

    /** Paksa tabel cepat dibuat sekarang (panggil dari thread latar, bukan thread utama). */
    fun siapkan() {
        check(tabelCepat.isNotEmpty())
    }

    private fun bangunTabelCepat(): IntArray {
        val level = 64
        val hasil = IntArray(level * level * level)
        val k = (ukuran - 1) / 63f
        for (r in 0 until level) {
            for (g in 0 until level) {
                for (b in 0 until level) {
                    hasil[(r shl 12) or (g shl 6) or b] = sampelPacked(r * k, g * k, b * k)
                }
            }
        }
        return hasil
    }

    /**
     * Terapkan efek ke seluruh foto dengan interpolasi trilinear. Mengembalikan salinan baru.
     * [kekuatan] 0 sampai 100 persen: 100 = efek penuh, di bawahnya dicampur dengan warna asli.
     */
    fun terapkan(sumber: Bitmap, kekuatan: Int = 100): Bitmap {
        val k256 = kekuatan.coerceIn(0, 100) * 256 / 100
        val hasil = sumber.copy(Bitmap.Config.ARGB_8888, true)
        val w = hasil.width
        val h = hasil.height
        val k = (ukuran - 1) / 255f
        val tinggiStrip = 128
        val baris = IntArray(w * tinggiStrip)

        var y = 0
        while (y < h) {
            val t = min(tinggiStrip, h - y)
            hasil.getPixels(baris, 0, w, 0, y, w, t)
            for (i in 0 until w * t) {
                val c = baris[i]
                val p = sampelPacked(
                    ((c shr 16) and 0xFF) * k,
                    ((c shr 8) and 0xFF) * k,
                    (c and 0xFF) * k,
                )
                val akhir = if (k256 >= 256) p else campurWarna(c, p, k256)
                baris[i] = (c and ALPHA) or akhir
            }
            hasil.setPixels(baris, 0, w, 0, y, w, t)
            y += t
        }
        return hasil
    }

    /**
     * Interpolasi trilinear. Masukan sudah dalam satuan indeks tabel (0 sampai N-1).
     * Hasil dikemas sebagai 0xRRGGBB.
     */
    private fun sampelPacked(r: Float, g: Float, b: Float): Int {
        val n = ukuran
        val maks = (n - 1).toFloat()
        val rf = r.coerceIn(0f, maks)
        val gf = g.coerceIn(0f, maks)
        val bf = b.coerceIn(0f, maks)
        val r0 = min(rf.toInt(), n - 2)
        val g0 = min(gf.toInt(), n - 2)
        val b0 = min(bf.toInt(), n - 2)
        val dr = rf - r0
        val dg = gf - g0
        val db = bf - b0

        var sr = 0f
        var sg = 0f
        var sb = 0f
        for (k in 0..7) {
            val ir = r0 + (k and 1)
            val ig = g0 + ((k shr 1) and 1)
            val ib = b0 + ((k shr 2) and 1)
            val bobot = (if ((k and 1) == 1) dr else 1f - dr) *
                    (if (((k shr 1) and 1) == 1) dg else 1f - dg) *
                    (if (((k shr 2) and 1) == 1) db else 1f - db)
            val i = ((ib * n + ig) * n + ir) * 3
            sr += data[i] * bobot
            sg += data[i + 1] * bobot
            sb += data[i + 2] * bobot
        }
        return (ke255(sr) shl 16) or (ke255(sg) shl 8) or ke255(sb)
    }

    private fun ke255(v: Float): Int {
        val i = (v * 255f + 0.5f).toInt()
        return if (i < 0) 0 else if (i > 255) 255 else i
    }

    private companion object {
        val ALPHA = 0xFF000000.toInt()
    }
}

/**
 * Campur warna asli dengan warna hasil efek. [k256] 0 sampai 256: 0 = warna asli, 256 = efek penuh.
 * Keduanya bernilai 0xRRGGBB (alfa diabaikan). Hasilnya 0xRRGGBB.
 */
internal fun campurWarna(asli: Int, efek: Int, k256: Int): Int {
    val r0 = (asli shr 16) and 0xFF
    val g0 = (asli shr 8) and 0xFF
    val b0 = asli and 0xFF
    val r = r0 + ((((efek shr 16) and 0xFF) - r0) * k256 shr 8)
    val g = g0 + ((((efek shr 8) and 0xFF) - g0) * k256 shr 8)
    val b = b0 + (((efek and 0xFF) - b0) * k256 shr 8)
    return (r shl 16) or (g shl 8) or b
}

/**
 * Efek bawaan "Daun lebih hijau".
 *
 * Hanya warna di rentang hijau (daun, rumput) yang diubah: ronanya ditarik ke hijau murni,
 * lalu kejenuhannya dinaikkan sedikit. Warna kulit, langit, abu-abu, putih, dan area gelap
 * hampir tidak berubah karena bobotnya mengecil mulus di luar rentang hijau.
 */
object EfekDaun {
    private const val UKURAN = 33
    private const val PUSAT_JENDELA = 110f // rona tengah rentang yang diubah (derajat)
    private const val RONA_HIJAU = 120f    // rona tujuan: hijau murni

    /** Dibuat sekali lalu dipakai ulang. Panggil dari thread latar. */
    val tabel: TabelWarna by lazy { bangun() }

    private fun bangun(): TabelWarna {
        val n = UKURAN
        val data = FloatArray(n * n * n * 3)
        val hasil = FloatArray(3)
        var i = 0
        for (b in 0 until n) {
            for (g in 0 until n) {
                for (r in 0 until n) {
                    ubah(r / (n - 1f), g / (n - 1f), b / (n - 1f), hasil)
                    data[i++] = hasil[0]
                    data[i++] = hasil[1]
                    data[i++] = hasil[2]
                }
            }
        }
        return TabelWarna(n, data)
    }

    /** Ubah satu warna (r, g, b dalam 0..1). Hasil disimpan di [keluar]. */
    private fun ubah(r: Float, g: Float, b: Float, keluar: FloatArray) {
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        val d = mx - mn
        val v = mx
        val s = if (mx <= 0f) 0f else d / mx

        // Rona (hue) 0..360 derajat
        var h = 0f
        if (d > 1e-6f) {
            h = when (mx) {
                r -> 60f * (((g - b) / d) % 6f)
                g -> 60f * (((b - r) / d) + 2f)
                else -> 60f * (((r - g) / d) + 4f)
            }
            if (h < 0f) h += 360f
        }

        // Bobot: besar jika rona hijau, cukup jenuh, dan tidak terlalu gelap
        val jarak = abs(h - PUSAT_JENDELA)
        val bobotRona = 1f - langkah(40f, 70f, jarak)
        val bobotJenuh = langkah(0.10f, 0.30f, s)
        val bobotTerang = langkah(0.08f, 0.25f, v)
        val w = bobotRona * bobotJenuh * bobotTerang
        if (w <= 0f) {
            keluar[0] = r
            keluar[1] = g
            keluar[2] = b
            return
        }

        val h2 = h + (RONA_HIJAU - h) * 0.45f * w
        val s2 = min(1f, s * (1f + 0.45f * w))
        val v2 = min(1f, v * (1f + 0.04f * w))
        hsvKeRgb(h2, s2, v2, keluar)
    }

    private fun hsvKeRgb(h: Float, s: Float, v: Float, keluar: FloatArray) {
        val c = v * s
        val hh = (h % 360f) / 60f
        val x = c * (1f - abs(hh % 2f - 1f))
        val m = v - c
        val r1: Float
        val g1: Float
        val b1: Float
        when (hh.toInt()) {
            0 -> { r1 = c; g1 = x; b1 = 0f }
            1 -> { r1 = x; g1 = c; b1 = 0f }
            2 -> { r1 = 0f; g1 = c; b1 = x }
            3 -> { r1 = 0f; g1 = x; b1 = c }
            4 -> { r1 = x; g1 = 0f; b1 = c }
            else -> { r1 = c; g1 = 0f; b1 = x }
        }
        keluar[0] = r1 + m
        keluar[1] = g1 + m
        keluar[2] = b1 + m
    }

    /** Smoothstep: 0 di bawah a, 1 di atas b, halus di antaranya. */
    private fun langkah(a: Float, b: Float, x: Float): Float {
        if (x <= a) return 0f
        if (x >= b) return 1f
        val t = (x - a) / (b - a)
        return t * t * (3f - 2f * t)
    }
}