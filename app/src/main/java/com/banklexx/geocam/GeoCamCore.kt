package com.banklexx.geocam // ganti sesuai nama paket proyekmu


import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.location.Geocoder
import android.location.Location
import android.net.Uri
import android.provider.MediaStore
import android.text.StaticLayout
import android.text.TextPaint
import androidx.camera.core.ImageProxy
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/** Semua data yang akan dicetak di atas foto/video dan ditanam di EXIF. */
data class StampInfo(
    val note: String,
    val address: String,
    val latitude: Double,
    val longitude: Double,
    val weather: String,
    val time: String,
    val map: Bitmap? = null,       // potongan peta; null jika belum/tidak berhasil diunduh
    val accuracy: Float? = null,   // akurasi GPS dalam meter
    val altitude: Double? = null,  // ketinggian dalam meter (kurang akurat dibanding koordinat)
    val heading: Float? = null,    // arah dari utara sebenarnya
    val mock: Boolean = false,     // true jika lokasi berasal dari aplikasi pemalsu GPS
    val nomor: String = "",        // mis. "Titik 007"
    val lokasiAda: Boolean = true, // false jika GPS belum memberi lokasi (koordinat di bawah tidak berarti)
)

/** Data pengganti saat lokasi belum tersedia: foto dan video tetap bisa diambil tanpa data lokasi. */
val INFO_TANPA_LOKASI = StampInfo(
    note = "",
    address = "",
    latitude = 0.0,
    longitude = 0.0,
    weather = "",
    time = "",
    lokasiAda = false,
)

/** Pilihan tampilan overlay (diisi dari layar Pengaturan). */
data class OpsiOverlay(
    val nomor: Boolean = true,
    val catatan: Boolean = true,
    val alamat: Boolean = true,
    val koordinat: Boolean = true,
    val akurasi: Boolean = true,
    val ketinggian: Boolean = true,
    val arah: Boolean = true,
    val cuaca: Boolean = true,
    val waktu: Boolean = true,
    val peta: Boolean = true,
    val panelDiAtas: Boolean = false,
    val ukuranTeks: Float = 0.035f, // sebagai pecahan dari lebar gambar
    val alphaPanel: Int = 140,      // 0 (transparan) sampai 255 (pekat)
    val warnaTeks: Int = Color.WHITE,
    val logo: Bitmap? = null,
)

/** "-6.123456, 106.123456 (±8 m)" */
fun formatKoordinat(lat: Double, lon: Double, akurasi: Float?): String {
    val dasar = "%.6f, %.6f".format(Locale.US, lat, lon)
    return if (akurasi != null) "$dasar (±${"%.0f".format(Locale.US, akurasi)} m)" else dasar
}

/** Ubah derajat menjadi nama arah mata angin dalam bahasa Indonesia. */
fun namaArah(derajat: Float): String {
    val nama = listOf(
        "Utara", "Timur Laut", "Timur", "Tenggara",
        "Selatan", "Barat Daya", "Barat", "Barat Laut",
    )
    return nama[((derajat + 22.5f) / 45f).toInt() % 8]
}

/** Mengambil data tambahan dari koordinat. Semua fungsi aman dipanggil dari coroutine. */
object InfoRepository {

    /** Nama jalan/alamat. Geocoder bawaan butuh layanan Google di HP; jika gagal, kembalikan teks cadangan. */
    suspend fun address(context: Context, loc: Location): String = withContext(Dispatchers.IO) {
        try {
            @Suppress("DEPRECATION")
            val hasil = Geocoder(context, Locale("id", "ID"))
                .getFromLocation(loc.latitude, loc.longitude, 1)
            hasil?.firstOrNull()?.getAddressLine(0) ?: "Alamat tidak ditemukan"
        } catch (e: Exception) {
            "Alamat tidak tersedia"
        }
    }

    /** Cuaca saat ini dari Open-Meteo (tanpa kunci API). */
    suspend fun weather(loc: Location): String = withContext(Dispatchers.IO) {
        try {
            val url = URL(
                "https://api.open-meteo.com/v1/forecast" +
                        "?latitude=${loc.latitude}&longitude=${loc.longitude}" +
                        "&current=temperature_2m,weather_code"
            )
            val conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            val json = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()

            val now = JSONObject(json).getJSONObject("current")
            val suhu = now.getDouble("temperature_2m")
            "${namaCuaca(now.getInt("weather_code"))}, ${"%.0f".format(Locale.US, suhu)}°C"
        } catch (e: Exception) {
            "Cuaca tidak tersedia"
        }
    }

    // Kode cuaca WMO dari Open-Meteo
    private fun namaCuaca(kode: Int): String = when (kode) {
        0 -> "Cerah"
        1, 2, 3 -> "Berawan"
        45, 48 -> "Berkabut"
        in 51..57 -> "Gerimis"
        in 61..67 -> "Hujan"
        in 71..77 -> "Salju"
        in 80..82 -> "Hujan lebat"
        in 95..99 -> "Badai petir"
        else -> "Cuaca tidak diketahui"
    }

    fun waktuSekarang(): String =
        SimpleDateFormat("dd MMM yyyy HH:mm:ss", Locale("id", "ID")).format(Date())
}

/**
 * Menggambar panel info (peta di kiri, teks di kanan) dan logo.
 * Fungsi gambarPanel dipakai bersama oleh foto, tampilan langsung di layar, dan frame video,
 * sehingga ketiganya selalu tampil sama.
 */
object Overlay {

    /** Cetak panel di atas salinan foto. */
    fun draw(sumber: Bitmap, info: StampInfo, opsi: OpsiOverlay = OpsiOverlay()): Bitmap {
        val bmp = sumber.copy(Bitmap.Config.ARGB_8888, true)
        gambarPanel(Canvas(bmp), bmp.width.toFloat(), bmp.height.toFloat(), info, opsi)
        return bmp
    }

    /** Gambar panel, peta, dan logo ke kanvas berukuran lebar x tinggi. Semua ukuran proporsional terhadap lebar. */
    fun gambarPanel(canvas: Canvas, lebar: Float, tinggi: Float, info: StampInfo, opsi: OpsiOverlay) {
        val pad = lebar * 0.03f

        val peta = if (opsi.peta) info.map else null
        val ukuranPeta = if (peta != null) lebar * 0.24f else 0f
        val jarak = if (peta != null) pad else 0f

        val barisKoordinat = if (opsi.koordinat && info.lokasiAda) {
            formatKoordinat(
                info.latitude, info.longitude,
                if (opsi.akurasi) info.accuracy else null,
            )
        } else ""

        // Jika GPS belum memberi lokasi, tulis keterangan sebagai pengganti alamat dan koordinat
        val barisTanpaLokasi =
            if (!info.lokasiAda && (opsi.koordinat || opsi.alamat)) "Lokasi tidak tersedia" else ""

        val barisSensor = listOfNotNull(
            if (opsi.ketinggian && info.lokasiAda) info.altitude?.let { "Alt ${"%.0f".format(Locale.US, it)} m" } else null,
            if (opsi.arah) info.heading?.let { "Arah ${"%.0f".format(Locale.US, it)}° ${namaArah(it)}" } else null,
        ).joinToString(" | ")

        // Urutan baris = urutan tampil (atas ke bawah). Pindahkan barisnya untuk mengubah urutan.
        val teks = listOf(
            if (opsi.waktu) info.time else "",
            if (opsi.nomor) info.nomor else "",
            if (opsi.catatan) info.note else "",
            if (opsi.alamat) info.address else "",
            barisTanpaLokasi,
            barisKoordinat,
            barisSensor,
            if (opsi.cuaca) info.weather else "",
        ).filter { it.isNotBlank() }.joinToString("\n")

        val layout = if (teks.isNotBlank()) {
            val cat = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = opsi.warnaTeks
                textSize = lebar * opsi.ukuranTeks
            }
            val lebarTeks = (lebar - 2 * pad - ukuranPeta - jarak).toInt()
            StaticLayout.Builder.obtain(teks, 0, teks.length, cat, lebarTeks).build()
        } else null

        if (layout != null || peta != null) {
            val tinggiTeks = layout?.height?.toFloat() ?: 0f
            val tinggiPanel = max(tinggiTeks, ukuranPeta) + 2 * pad
            val atas = if (opsi.panelDiAtas) 0f else tinggi - tinggiPanel

            // Teks gelap (mis. hitam) memakai panel putih agar tetap terbaca
            val panelTerang = Color.luminance(opsi.warnaTeks) < 0.4f
            val warnaPanel = if (panelTerang) {
                Color.argb(opsi.alphaPanel, 255, 255, 255)
            } else {
                Color.argb(opsi.alphaPanel, 0, 0, 0)
            }
            canvas.drawRect(
                0f, atas, lebar, atas + tinggiPanel,
                Paint().apply { color = warnaPanel },
            )
            if (peta != null) gambarPeta(canvas, peta, pad, atas + pad, ukuranPeta)
            if (layout != null) {
                canvas.save()
                canvas.translate(pad + ukuranPeta + jarak, atas + pad)
                layout.draw(canvas)
                canvas.restore()
            }
        }

        // Logo di pojok kanan, di sisi yang berlawanan dengan panel
        opsi.logo?.let { gambarLogo(canvas, it, lebar, tinggi, pad, logoDiAtas = !opsi.panelDiAtas) }
    }

    private fun gambarLogo(
        canvas: Canvas, logo: Bitmap, lebar: Float, tinggi: Float, pad: Float, logoDiAtas: Boolean,
    ) {
        val maks = lebar * 0.18f
        val skala = min(maks / logo.width, maks / logo.height)
        val w = logo.width * skala
        val h = logo.height * skala
        val kiri = lebar - pad - w
        val atas = if (logoDiAtas) pad else tinggi - pad - h
        canvas.drawBitmap(
            logo, null, RectF(kiri, atas, kiri + w, atas + h),
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG),
        )
    }

    private fun gambarPeta(canvas: Canvas, peta: Bitmap, kiri: Float, atas: Float, ukuran: Float) {
        val tujuan = RectF(kiri, atas, kiri + ukuran, atas + ukuran)
        canvas.drawBitmap(
            peta, null, tujuan,
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG),
        )

        // Bingkai putih
        canvas.drawRect(
            tujuan,
            Paint().apply {
                style = Paint.Style.STROKE
                color = Color.WHITE
                strokeWidth = ukuran * 0.012f
            },
        )

        // Penanda lokasi di tengah peta
        val r = ukuran * 0.04f
        canvas.drawCircle(
            tujuan.centerX(), tujuan.centerY(), r * 1.4f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE },
        )
        canvas.drawCircle(
            tujuan.centerX(), tujuan.centerY(), r,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.RED },
        )

        // Atribusi yang diwajibkan OpenStreetMap
        val tulisan = "© OpenStreetMap contributors"
        val catAtribusi = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = ukuran * 0.05f
            textAlign = Paint.Align.RIGHT
        }
        val lebarTulisan = catAtribusi.measureText(tulisan)
        canvas.drawRect(
            tujuan.right - lebarTulisan - ukuran * 0.03f,
            tujuan.bottom - ukuran * 0.085f,
            tujuan.right,
            tujuan.bottom,
            Paint().apply { color = Color.argb(190, 255, 255, 255) },
        )
        canvas.drawText(
            tulisan, tujuan.right - ukuran * 0.015f, tujuan.bottom - ukuran * 0.025f,
            catAtribusi,
        )
    }
}

/** Ubah hasil CameraX menjadi Bitmap yang sudah tegak. Butuh CameraX 1.3 atau lebih baru. */
fun ImageProxy.toUprightBitmap(): Bitmap {
    val asli = toBitmap()
    val m = Matrix().apply { postRotate(imageInfo.rotationDegrees.toFloat()) }
    return Bitmap.createBitmap(asli, 0, 0, asli.width, asli.height, m, true)
}

/**
 * Simpan ke galeri (folder Pictures/GeoCam). Butuh minSdk 29 karena RELATIVE_PATH.
 * Mengembalikan Uri foto, atau null jika gagal. Jika info diberikan, koordinat,
 * ketinggian, arah, waktu, dan catatan ikut ditanam di EXIF.
 */
fun simpanKeGaleri(context: Context, bmp: Bitmap, info: StampInfo? = null): Uri? {
    val nama = "GeoCam_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.jpg"
    val nilai = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, nama)
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/GeoCam")
    }
    val uri = context.contentResolver
        .insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, nilai) ?: return null

    val tersimpan = context.contentResolver.openOutputStream(uri)?.use {
        bmp.compress(Bitmap.CompressFormat.JPEG, 92, it)
    } ?: false
    if (!tersimpan) return null

    if (info != null) tulisExif(context, uri, info)
    return uri
}

private fun tulisExif(context: Context, uri: Uri, info: StampInfo) {
    try {
        context.contentResolver.openFileDescriptor(uri, "rw")?.use { pfd ->
            val exif = ExifInterface(pfd.fileDescriptor)
            if (info.lokasiAda) {
                exif.setLatLong(info.latitude, info.longitude)
                info.altitude?.let { exif.setAltitude(it) }
            }
            info.heading?.let {
                exif.setAttribute(ExifInterface.TAG_GPS_IMG_DIRECTION, "${(it * 100).toInt()}/100")
                exif.setAttribute(ExifInterface.TAG_GPS_IMG_DIRECTION_REF, "T") // T = utara sebenarnya
            }
            exif.setAttribute(
                ExifInterface.TAG_DATETIME_ORIGINAL,
                SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(Date()),
            )
            val keterangan = listOf(info.nomor, info.note).filter { it.isNotBlank() }.joinToString(" - ")
            if (keterangan.isNotBlank()) exif.setAttribute(ExifInterface.TAG_USER_COMMENT, keterangan)
            exif.saveAttributes()
        }
    } catch (e: Exception) {
        // Foto tetap tersimpan walau EXIF gagal ditulis
    }
}