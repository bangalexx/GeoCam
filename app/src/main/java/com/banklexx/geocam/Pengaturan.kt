package com.banklexx.geocam // harus sama dengan nama package proyekmu

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.preference.PreferenceManager
import java.io.File
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Membaca pengaturan yang diubah lewat layar Pengaturan.
 * Kunci harus sama dengan yang ada di res/xml/preferences.xml.
 */
class Pengaturan(context: Context) {

    private val sp: SharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)

    private fun aktif(kunci: String) = sp.getBoolean(kunci, true)

    val tampilLogo get() = aktif("tampil_logo")
    val tampilNomor get() = aktif("tampil_nomor")
    val tungguStabil get() = aktif("tunggu_stabil")
    val kualitasMaks get() = aktif("kualitas_maks")
    val stabilVideo get() = aktif("stabil_video")
    val deteksiPalsu get() = aktif("deteksi_palsu")
    val tampilCatatan get() = aktif("tampil_catatan")
    val catatan get() = sp.getString("catatan_teks", "") ?: ""
    val zoomPeta get() = sp.getInt("zoom_peta", 17)
    val awalanNomor get() = sp.getString("nomor_awalan", "Titik") ?: "Titik"

    var nomorBerikutnya: Int
        get() = sp.getInt("nomor_berikutnya", 1)
        set(nilai) = sp.edit().putInt("nomor_berikutnya", nilai).apply()

    /** Tingkat efek "daun lebih hijau" dalam persen: 0 = mati, 40 = lembut, 70 = sedang, 100 = kuat. */
    var daunKekuatan: Int
        get() = sp.getInt("daun_kekuatan", 0)
        set(nilai) = sp.edit().putInt("daun_kekuatan", nilai).apply()

    var timerDetik: Int
        get() = sp.getInt("timer_detik", 0)
        set(nilai) = sp.edit().putInt("timer_detik", nilai).apply()

    /** Contoh: "Titik 007". Jika awalan dikosongkan, hanya "007". */
    fun teksNomor(): String {
        val angka = "%03d".format(Locale.US, nomorBerikutnya)
        val awalan = awalanNomor.trim()
        return if (awalan.isEmpty()) angka else "$awalan $angka"
    }

    private fun warnaDari(nama: String?): Int = when (nama) {
        "kuning" -> Color.parseColor("#FFEB3B")
        "hijau" -> Color.parseColor("#69F0AE")
        "cyan" -> Color.parseColor("#18FFFF")
        "oranye" -> Color.parseColor("#FFAB40")
        "hitam" -> Color.BLACK
        else -> Color.WHITE
    }

    fun opsiOverlay(): OpsiOverlay = OpsiOverlay(
        nomor = aktif("tampil_nomor"),
        catatan = aktif("tampil_catatan"),
        alamat = aktif("tampil_alamat"),
        koordinat = aktif("tampil_koordinat"),
        akurasi = aktif("tampil_akurasi"),
        ketinggian = aktif("tampil_ketinggian"),
        arah = aktif("tampil_arah"),
        cuaca = aktif("tampil_cuaca"),
        waktu = aktif("tampil_waktu"),
        peta = aktif("tampil_peta"),
        panelDiAtas = sp.getString("posisi_panel", "bawah") == "atas",
        ukuranTeks = sp.getInt("ukuran_teks", 35) / 1000f,
        warnaTeks = warnaDari(sp.getString("warna_teks", "putih")),
        // Pengaturan "transparansi" 0-90%: makin besar makin tembus pandang
        alphaPanel = ((100 - sp.getInt("transparansi", 45)) * 255 / 100).coerceIn(0, 255),
    )
}

/** Menyimpan logo pilihan pengguna di penyimpanan internal aplikasi. */
object Logo {
    private fun berkas(context: Context) = File(context.filesDir, "logo.png")

    fun ada(context: Context) = berkas(context).exists()

    fun muat(context: Context): Bitmap? =
        if (ada(context)) BitmapFactory.decodeFile(berkas(context).path) else null

    fun hapus(context: Context) {
        berkas(context).delete()
    }

    /** Salin gambar pilihan ke penyimpanan aplikasi, diperkecil maksimal 512 px. */
    fun simpan(context: Context, uri: Uri): Boolean = try {
        // Baca ukuran dulu agar tidak memuat gambar raksasa ke memori
        val batas = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, batas)
        }
        var sample = 1
        while (max(batas.outWidth, batas.outHeight) / sample > 1024) sample *= 2

        val opsi = BitmapFactory.Options().apply { inSampleSize = sample }
        val asli = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opsi)
        }

        if (asli == null) {
            false
        } else {
            val skala = min(1f, 512f / max(asli.width, asli.height))
            val kecil = if (skala < 1f) {
                Bitmap.createScaledBitmap(
                    asli,
                    (asli.width * skala).toInt().coerceAtLeast(1),
                    (asli.height * skala).toInt().coerceAtLeast(1),
                    true,
                )
            } else asli
            berkas(context).outputStream().use { kecil.compress(Bitmap.CompressFormat.PNG, 100, it) }
            true
        }
    } catch (e: Exception) {
        false
    }
}