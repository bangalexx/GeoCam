package com.banklexx.geocam // harus sama dengan nama package proyekmu

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.location.Location
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraEffect
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ZoomState
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.effects.Frame
import androidx.camera.effects.OverlayEffect
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.banklexx.geocam.databinding.ActivityMainBinding
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var stampView: StampView
    private lateinit var cameraExecutor: ExecutorService
    private val executorAnalisis: ExecutorService = Executors.newSingleThreadExecutor()

    private var provider: ProcessCameraProvider? = null
    private var kamera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var rekaman: Recording? = null

    private val pengaturan by lazy { Pengaturan(this) }
    private val kompas by lazy { Kompas(this) }
    private val penstabil by lazy { Penstabil(this) }
    private val fusedClient by lazy { LocationServices.getFusedLocationProviderClient(this) }

    // Data lokasi terakhir. Null selama GPS belum memberi lokasi; panel dan pemotretan tetap jalan.
    private var infoDasar: StampInfo? = null
    private var logoBmp: Bitmap? = null

    // Data overlay untuk video. Dibaca dari thread efek, ditulis dari thread utama.
    @Volatile private var infoVideo: StampInfo? = null
    @Volatile private var opsiVideo: OpsiOverlay = OpsiOverlay()
    @Volatile private var versiVideo = 0
    private var efekVideo: OverlayEffect? = null
    private var threadOverlay: HandlerThread? = null

    // Mode dan kamera
    private var modeVideo = false
    private var lensa = CameraSelector.LENS_FACING_BACK

    // Flash (foto: Mati/Auto/Nyala, video: senter Mati/Nyala) dan timer
    private var modeFlash = ImageCapture.FLASH_MODE_OFF
    private val pilihanTimer = listOf(0, 3, 5, 10)
    private var jobTimer: Job? = null

    // Efek "daun lebih hijau": 0 = mati, 40 = lembut, 70 = sedang, 100 = kuat
    private val tingkatDaun = listOf(0, 40, 70, 100)
    private var tabelDaun: TabelWarna? = null
    private var daunTerpasang = 0
    private var jobDaun: Job? = null
    private var penganalis: PenganalisWarna? = null
    private var sudahBeritahuEfekVideo = false

    // Pengaturan yang dipakai saat kamera terakhir dipasang (untuk memasang ulang jika berubah)
    private var kualitasTerpasang = true
    private var stabilTerpasang = true

    // Zoom
    private lateinit var detektorSkala: ScaleGestureDetector
    private lateinit var detektorTap: GestureDetector
    private var zoomLive: LiveData<ZoomState>? = null
    private val pengamatZoom = Observer<ZoomState> { perbaruiChipZoom(it.zoomRatio) }
    private var daftarPreset: List<Float> = emptyList()
    private val chipZoom = mutableListOf<TextView>()

    // Hasil terakhir untuk thumbnail di kiri bawah
    private var uriTerakhir: Uri? = null
    private var terakhirVideo = false

    private val izinLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (izinKameraOk()) {
            mulaiKamera()
        } else {
            Toast.makeText(this, "Izin kamera diperlukan untuk memakai aplikasi ini", Toast.LENGTH_LONG).show()
        }
        lifecycleScope.launch { perbaruiInfo() }
    }

    // Mikrofon diminta saat pertama kali merekam video. Jika ditolak, video tanpa suara.
    private val izinMikrofonLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { mulaiRekam() }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        cameraExecutor = Executors.newSingleThreadExecutor()

        // StampView: panel info langsung, ditaruh di atas PreviewView dan ivEfek (urutan ke-2)
        stampView = StampView(this)
        binding.areaPratinjau.addView(
            stampView, 2,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        // Bingkai pratinjau mengikuti rasio foto/video dan ukuran area yang tersedia
        binding.areaPratinjau.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> aturBingkai() }

        // Beri jarak agar tampilan tidak tertutup status bar, tombol navigasi, atau keyboard
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val sisi = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()
            )
            v.setPadding(sisi.left, sisi.top, sisi.right, sisi.bottom)
            insets
        }

        siapkanGestur()

        binding.btnShutter.setOnClickListener { klikRana() }
        binding.btnFlash.setOnClickListener { gantiFlash() }
        binding.btnTimer.setOnClickListener { gantiTimer() }
        binding.btnDaun.setOnClickListener { gantiDaun() }
        binding.btnBalik.setOnClickListener { balikKamera() }
        binding.tabFoto.setOnClickListener { setMode(video = false) }
        binding.tabVideo.setOnClickListener { setMode(video = true) }
        binding.ivGaleri.setOnClickListener { bukaHasilTerakhir() }
        binding.btnPengaturan.setOnClickListener {
            startActivity(Intent(this, PengaturanActivity::class.java))
        }

        labelTimer()
        labelDaun()
        perbaruiTampilan()
        muatTerakhir()
        segarkanStamp() // teks langsung tampil, tanpa menunggu lokasi

        // Minta izin yang belum diberikan
        val perlu = listOf(
            Manifest.permission.CAMERA,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        ).filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (perlu.isEmpty()) mulaiKamera() else izinLauncher.launch(perlu.toTypedArray())

        // Selama layar terlihat: lokasi diperbarui tiap 15 detik, teks langsung (jam, arah) tiap detik.
        // Saat kembali dari layar Pengaturan, keduanya mulai lagi dan langsung memperbarui.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    while (true) {
                        perbaruiInfo()
                        delay(15_000)
                    }
                }
                launch {
                    while (true) {
                        segarkanStamp()
                        delay(1000)
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        kompas.mulai()
        penstabil.mulai()
        logoBmp = if (pengaturan.tampilLogo) Logo.muat(this) else null
        perbaruiTampilan()
        labelDaun()
        segarkanStamp()

        // Jika pengaturan kualitas/stabilisasi diubah di layar Pengaturan, pasang ulang kamera agar berlaku
        if (provider != null && rekaman == null) {
            val perluPasang = if (modeVideo) {
                pengaturan.stabilVideo != stabilTerpasang
            } else {
                pengaturan.kualitasMaks != kualitasTerpasang
            }
            if (perluPasang) pasangKamera()
        }
    }

    override fun onPause() {
        super.onPause()
        kompas.berhenti()
        penstabil.berhenti()
        jobTimer?.cancel()
        rekaman?.stop() // hentikan rekaman agar file video tidak rusak
    }

    override fun onDestroy() {
        super.onDestroy()
        // Urutan penting: lepas kamera dulu, baru tutup efek, baru hentikan thread-nya
        provider?.unbindAll()
        efekVideo?.close()
        efekVideo = null
        threadOverlay?.quitSafely()
        executorAnalisis.shutdown()
        cameraExecutor.shutdown()
    }

    // ---------- Izin ----------
    private fun izinKameraOk() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED

    private fun izinMikrofonOk() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED

    private fun izinLokasiOk() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED

    // ---------- Bingkai pratinjau ----------
    /**
     * Buat PreviewView, ivEfek, dan StampView berukuran sama dengan bingkai hasil (foto 3:4, video 9:16),
     * dibesarkan sampai mentok di area yang tersedia, dan ditaruh di tengah.
     * Dengan begitu panel info di layar berada di posisi yang sama dengan yang tercetak.
     */
    private fun aturBingkai() {
        val area = binding.areaPratinjau
        val w = area.width
        val h = area.height
        if (w <= 0 || h <= 0) return

        val rasio = if (modeVideo) 9f / 16f else 3f / 4f // lebar / tinggi
        var lw = w
        var lh = (w / rasio).toInt()
        if (lh > h) {
            lh = h
            lw = (h * rasio).toInt()
        }
        for (v in listOf<View>(binding.previewView, binding.ivEfek, stampView)) {
            val lp = v.layoutParams as FrameLayout.LayoutParams
            if (lp.width != lw || lp.height != lh) {
                lp.width = lw
                lp.height = lh
                lp.gravity = Gravity.CENTER
                v.layoutParams = lp
            }
        }
    }

    // ---------- Zoom dan fokus ----------
    /** Cubit dua jari = zoom. Ketuk satu jari = fokus dan ukur cahaya di titik itu. */
    @SuppressLint("ClickableViewAccessibility")
    private fun siapkanGestur() {
        detektorSkala = ScaleGestureDetector(
            this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val k = kamera ?: return false
                    val z = k.cameraInfo.zoomState.value ?: return false
                    val baru = (z.zoomRatio * detector.scaleFactor)
                        .coerceIn(z.minZoomRatio, z.maxZoomRatio)
                    k.cameraControl.setZoomRatio(baru)
                    return true
                }
            },
        )
        detektorTap = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onSingleTapUp(e: MotionEvent): Boolean {
                    fokusDi(e.x, e.y)
                    return true
                }
            },
        )
        binding.areaPratinjau.setOnTouchListener { _, event ->
            detektorSkala.onTouchEvent(event)
            if (!detektorSkala.isInProgress) detektorTap.onTouchEvent(event)
            true
        }
    }

    private fun fokusDi(x: Float, y: Float) {
        val k = kamera ?: return
        val pv = binding.previewView
        // Koordinat sentuh relatif terhadap area; ubah menjadi relatif terhadap PreviewView
        val px = x - pv.left
        val py = y - pv.top
        if (px < 0f || py < 0f || px > pv.width || py > pv.height) return

        val titik = pv.meteringPointFactory.createPoint(px, py)
        val aksi = FocusMeteringAction.Builder(
            titik, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE,
        )
            .setAutoCancelDuration(3, TimeUnit.SECONDS)
            .build()
        try {
            k.cameraControl.startFocusAndMetering(aksi)
        } catch (e: Exception) {
            Log.w("GeoCam", "Gagal memfokus: ${e.message}")
        }
        tampilkanCincinFokus(x, y)
    }

    private fun tampilkanCincinFokus(x: Float, y: Float) {
        val cincin = binding.ringFokus
        val setengah = 32f * resources.displayMetrics.density // ukuran cincin 64dp
        cincin.animate().cancel()
        cincin.translationX = x - setengah
        cincin.translationY = y - setengah
        cincin.alpha = 1f
        cincin.visibility = View.VISIBLE
        cincin.animate()
            .alpha(0f)
            .setStartDelay(800)
            .setDuration(400)
            .withEndAction { cincin.visibility = View.GONE }
            .start()
    }

    /** Buat tombol zoom cepat sesuai rentang zoom kamera yang sedang aktif. */
    private fun siapkanZoom() {
        zoomLive?.removeObservers(this)
        val k = kamera ?: return
        val info = k.cameraInfo
        val z = info.zoomState.value
        val minZ = z?.minZoomRatio ?: 1f
        val maxZ = z?.maxZoomRatio ?: 1f

        daftarPreset = listOf(0.5f, 1f, 2f, 3f, 5f, 10f)
            .filter { it >= minZ - 0.01f && it <= maxZ + 0.01f }
            .take(5)
        if (daftarPreset.isEmpty()) daftarPreset = listOf(1f)

        binding.layoutZoom.removeAllViews()
        chipZoom.clear()
        val d = resources.displayMetrics.density
        for (p in daftarPreset) {
            val chip = TextView(this).apply {
                textSize = 13f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding((14 * d).toInt(), (8 * d).toInt(), (14 * d).toInt(), (8 * d).toInt())
                setOnClickListener { kamera?.cameraControl?.setZoomRatio(p) }
            }
            binding.layoutZoom.addView(chip)
            chipZoom.add(chip)
        }

        zoomLive = info.zoomState
        info.zoomState.observe(this, pengamatZoom)
        perbaruiChipZoom(z?.zoomRatio ?: 1f)
    }

    /** Sorot tombol zoom terdekat; jika zoom ada di antara dua tombol, tampilkan angka sebenarnya. */
    private fun perbaruiChipZoom(rasio: Float) {
        if (chipZoom.isEmpty() || chipZoom.size != daftarPreset.size) return
        var terdekat = 0
        var selisih = Float.MAX_VALUE
        daftarPreset.forEachIndexed { i, p ->
            val s = abs(p - rasio)
            if (s < selisih) {
                selisih = s
                terdekat = i
            }
        }
        chipZoom.forEachIndexed { i, chip ->
            val p = daftarPreset[i]
            if (i == terdekat) {
                chip.setTextColor(Color.parseColor("#FFD54F"))
                chip.text = if (abs(rasio - p) < 0.05f) labelZoom(p) else "%.1fx".format(Locale.US, rasio)
            } else {
                chip.setTextColor(Color.WHITE)
                chip.text = labelZoom(p)
            }
        }
    }

    private fun labelZoom(p: Float): String =
        if (p == p.toInt().toFloat()) "${p.toInt()}x" else "%.1fx".format(Locale.US, p)

    // ---------- Efek "daun lebih hijau" ----------
    /** Tombol 🌿 berputar: Mati -> Lembut -> Sedang -> Kuat -> Mati. */
    private fun gantiDaun() {
        if (rekaman != null) return // jangan ubah kamera saat merekam
        val sekarang = pengaturan.daunKekuatan
        val berikut = tingkatDaun[(tingkatDaun.indexOf(sekarang) + 1) % tingkatDaun.size]
        pengaturan.daunKekuatan = berikut
        labelDaun()
        if ((berikut > 0) != (daunTerpasang > 0)) {
            terapkanDaunBaru() // efek dihidupkan atau dimatikan: kamera dipasang ulang
        } else {
            // Hanya kekuatannya yang berubah: langsung berlaku tanpa memasang ulang kamera
            daunTerpasang = berikut
            penganalis?.kekuatan = berikut
        }
    }

    private fun labelDaun() {
        binding.btnDaun.text = when (pengaturan.daunKekuatan) {
            0 -> "🌿 Mati"
            40 -> "🌿 Lembut"
            70 -> "🌿 Sedang"
            else -> "🌿 Kuat"
        }
    }

    /** Siapkan tabel efek (di thread latar), lalu pasang ulang kamera. */
    private fun terapkanDaunBaru() {
        jobDaun?.cancel()
        val level = pengaturan.daunKekuatan
        if (level <= 0) {
            tabelDaun = null
            daunTerpasang = 0
            pasangKamera()
            return
        }
        jobDaun = lifecycleScope.launch {
            val tabel = withContext(Dispatchers.Default) {
                EfekDaun.tabel.also { it.siapkan() }
            }
            tabelDaun = tabel
            daunTerpasang = level
            pasangKamera()
        }
    }

    /** Use case yang mengubah frame kamera dengan efek lalu menampilkannya di ivEfek. */
    private fun buatAnalisisEfek(tabel: TabelWarna): ImageAnalysis {
        val ukuran = if (modeVideo) Size(960, 540) else Size(960, 720)
        val rasio = if (modeVideo) {
            AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
        } else {
            AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
        }
        val rs = ResolutionSelector.Builder()
            .setAspectRatioStrategy(rasio)
            .setResolutionStrategy(
                ResolutionStrategy(ukuran, ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)
            )
            .build()
        val analisis = ImageAnalysis.Builder()
            .setResolutionSelector(rs)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
        val pengolah = PenganalisWarna(
            tabel.tabelCepat,
            lensa == CameraSelector.LENS_FACING_FRONT,
            pengaturan.daunKekuatan,
        ) { bmp -> runOnUiThread { tampilkanEfek(bmp) } }
        penganalis = pengolah
        analisis.setAnalyzer(executorAnalisis, pengolah)
        return analisis
    }

    private fun tampilkanEfek(bmp: Bitmap) {
        if (tabelDaun == null) return
        binding.ivEfek.setImageBitmap(bmp)
        if (binding.ivEfek.visibility != View.VISIBLE) binding.ivEfek.visibility = View.VISIBLE
    }

    // ---------- Kamera ----------
    private fun mulaiKamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            provider = future.get()
            terapkanDaunBaru() // menyiapkan efek (jika menyala), lalu memasang kamera
        }, ContextCompat.getMainExecutor(this))
    }

    /**
     * Pasang ulang kamera sesuai mode (foto/video), lensa (belakang/depan), dan efek daun.
     * Jika stabilisasi video gagal dipasang, dicoba lagi tanpa stabilisasi.
     * Jika kombinasi dengan efek tidak didukung HP ini, efek dimatikan otomatis.
     */
    private fun pasangKamera(tanpaStabil: Boolean = false) {
        val p = provider ?: return
        val pilih = CameraSelector.Builder().requireLensFacing(lensa).build()

        // Rasio gambar disamakan dengan bingkai pratinjau
        val rs43 = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .build()
        val rs169 = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
            .build()

        val stab = pengaturan.stabilVideo && !tanpaStabil
        val mutuMaks = pengaturan.kualitasMaks
        val tabel = tabelDaun

        // Sembunyikan gambar efek lama; akan muncul lagi saat frame pertama tiba
        penganalis = null
        binding.ivEfek.visibility = View.GONE
        binding.ivEfek.setImageDrawable(null)

        try {
            p.unbindAll()
            efekVideo?.close() // tutup efek lama setelah kamera dilepas
            efekVideo = null

            kamera = if (modeVideo) {
                val preview = Preview.Builder().setResolutionSelector(rs169).build().also {
                    it.setSurfaceProvider(binding.previewView.surfaceProvider)
                }
                val recorder = Recorder.Builder()
                    .setQualitySelector(
                        QualitySelector.from(
                            Quality.FHD,
                            FallbackStrategy.lowerQualityOrHigherThan(Quality.FHD),
                        )
                    )
                    .build()
                val vc = VideoCapture.Builder(recorder)
                    .setVideoStabilizationEnabled(stab)
                    .build()
                videoCapture = vc
                imageCapture = null

                // Efek yang mencetak teks ke setiap frame video
                val efek = buatEfekVideo()
                efekVideo = efek
                val grup = UseCaseGroup.Builder()
                    .addUseCase(preview)
                    .addUseCase(vc)
                    .addEffect(efek)
                if (tabel != null) grup.addUseCase(buatAnalisisEfek(tabel))
                p.bindToLifecycle(this, pilih, grup.build())
            } else {
                val preview = Preview.Builder().setResolutionSelector(rs43).build().also {
                    it.setSurfaceProvider(binding.previewView.surfaceProvider)
                }
                val ic = ImageCapture.Builder()
                    .setCaptureMode(
                        if (mutuMaks) ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
                        else ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
                    )
                    .setResolutionSelector(rs43)
                    .setFlashMode(modeFlash)
                    .build()
                imageCapture = ic
                videoCapture = null
                val grup = UseCaseGroup.Builder()
                    .addUseCase(preview)
                    .addUseCase(ic)
                if (tabel != null) grup.addUseCase(buatAnalisisEfek(tabel))
                p.bindToLifecycle(this, pilih, grup.build())
            }
            kualitasTerpasang = mutuMaks
            stabilTerpasang = pengaturan.stabilVideo

            // Tombol flash hanya muncul jika kamera punya lampu (kamera depan biasanya tidak)
            binding.btnFlash.visibility =
                if (kamera?.cameraInfo?.hasFlashUnit() == true) View.VISIBLE else View.GONE
            // Senter menyala hanya di mode video
            kamera?.cameraControl?.enableTorch(modeVideo && modeFlash == ImageCapture.FLASH_MODE_ON)

            // Tombol tukar kamera hanya muncul jika HP punya kamera depan dan belakang
            val adaDua = try {
                p.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) &&
                        p.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)
            } catch (e: Exception) {
                false
            }
            binding.btnBalik.visibility = if (adaDua) View.VISIBLE else View.INVISIBLE

            siapkanZoom()
        } catch (e: Exception) {
            if (modeVideo && stab) {
                // Stabilisasi mungkin tidak didukung HP ini: coba lagi tanpa stabilisasi
                pasangKamera(tanpaStabil = true)
                return
            }
            if (tabelDaun != null) {
                // Kombinasi kamera + pratinjau efek mungkin tidak didukung HP ini: matikan efek
                Toast.makeText(
                    this, "HP ini tidak mendukung pratinjau efek pada mode ini. Efek dimatikan.",
                    Toast.LENGTH_LONG,
                ).show()
                pengaturan.daunKekuatan = 0
                tabelDaun = null
                daunTerpasang = 0
                labelDaun()
                pasangKamera(tanpaStabil)
                return
            }
            Toast.makeText(this, "Gagal membuka kamera: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun balikKamera() {
        if (rekaman != null) return // tidak bisa tukar kamera saat merekam
        lensa = if (lensa == CameraSelector.LENS_FACING_BACK) {
            CameraSelector.LENS_FACING_FRONT
        } else {
            CameraSelector.LENS_FACING_BACK
        }
        pasangKamera()
    }

    private fun setMode(video: Boolean) {
        if (rekaman != null || video == modeVideo) return
        modeVideo = video
        // Mode video tidak punya "Auto": senter hanya mati atau nyala
        if (video && modeFlash == ImageCapture.FLASH_MODE_AUTO) modeFlash = ImageCapture.FLASH_MODE_OFF
        perbaruiTampilan()
        aturBingkai()
        pasangKamera()
    }

    /** Sesuaikan warna tab, bentuk tombol rana, dan label flash. */
    private fun perbaruiTampilan() {
        val aktif = Color.parseColor("#FFD54F")
        val pasif = Color.parseColor("#B3FFFFFF")
        binding.tabFoto.setTextColor(if (modeVideo) pasif else aktif)
        binding.tabVideo.setTextColor(if (modeVideo) aktif else pasif)

        binding.btnShutter.setBackgroundResource(
            when {
                rekaman != null -> R.drawable.bg_shutter_rec
                modeVideo -> R.drawable.bg_shutter_video
                else -> R.drawable.bg_shutter
            }
        )
        labelFlash()
    }

    private fun gantiFlash() {
        modeFlash = if (modeVideo) {
            if (modeFlash == ImageCapture.FLASH_MODE_ON) {
                ImageCapture.FLASH_MODE_OFF
            } else {
                ImageCapture.FLASH_MODE_ON
            }
        } else {
            when (modeFlash) {
                ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_AUTO
                ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
                else -> ImageCapture.FLASH_MODE_OFF
            }
        }
        imageCapture?.flashMode = modeFlash
        kamera?.cameraControl?.enableTorch(modeVideo && modeFlash == ImageCapture.FLASH_MODE_ON)
        labelFlash()
    }

    private fun labelFlash() {
        binding.btnFlash.text = when {
            modeVideo && modeFlash == ImageCapture.FLASH_MODE_ON -> "🔦 Nyala"
            modeVideo -> "🔦 Mati"
            modeFlash == ImageCapture.FLASH_MODE_AUTO -> "⚡ Auto"
            modeFlash == ImageCapture.FLASH_MODE_ON -> "⚡ Nyala"
            else -> "⚡ Mati"
        }
    }

    private fun gantiTimer() {
        val urutan = pilihanTimer.indexOf(pengaturan.timerDetik)
        pengaturan.timerDetik = pilihanTimer[(urutan + 1) % pilihanTimer.size]
        labelTimer()
    }

    private fun labelTimer() {
        val detik = pengaturan.timerDetik
        binding.btnTimer.text = if (detik == 0) "⏱ Mati" else "⏱ $detik dtk"
    }

    // ---------- Teks langsung di layar ----------
    /** Susun data lengkap (jam, arah, nomor, catatan) dari data lokasi terakhir. */
    private fun bangunInfo(dasar: StampInfo): StampInfo {
        val depan = lensa == CameraSelector.LENS_FACING_FRONT
        // Arah kompas butuh lokasi (untuk koreksi utara sebenarnya). Tanpa lokasi, baris arah dilewati.
        val arah = if (!dasar.lokasiAda) {
            null
        } else {
            // Kamera depan menghadap ke arah yang berlawanan dengan belakang HP
            kompas.arahSebenarnya(dasar.latitude, dasar.longitude, dasar.altitude ?: 0.0)
                ?.let { if (depan) (it + 180f) % 360f else it }
        }
        return dasar.copy(
            note = pengaturan.catatan,
            time = InfoRepository.waktuSekarang(),
            heading = arah,
            nomor = pengaturan.teksNomor(),
        )
    }

    /**
     * Perbarui panel di layar dan data untuk video. Dipanggil tiap detik.
     * Jika lokasi belum ada, panel tetap tampil (jam, nomor, catatan, "Lokasi tidak tersedia").
     */
    private fun segarkanStamp() {
        val dasar = infoDasar ?: INFO_TANPA_LOKASI
        val opsi = pengaturan.opsiOverlay().copy(logo = logoBmp)
        val info = bangunInfo(dasar)
        stampView.opsi = opsi
        stampView.info = info
        opsiVideo = opsi
        infoVideo = info
        versiVideo += 1
    }

    // ---------- Teks di dalam video ----------
    private fun handlerOverlay(): Handler {
        val t = threadOverlay ?: HandlerThread("GeoCamOverlay").also {
            it.start()
            threadOverlay = it
        }
        return Handler(t.looper)
    }

    /**
     * Efek CameraX yang menggambar panel info pada setiap frame video.
     * Hanya untuk VIDEO_CAPTURE; pratinjau di layar memakai StampView.
     */
    private fun buatEfekVideo(): OverlayEffect {
        val pelukis = PelukisVideo()
        val efek = OverlayEffect(CameraEffect.VIDEO_CAPTURE, 0, handlerOverlay()) { e ->
            Log.e("GeoCam", "Efek teks video gagal", e)
        }
        efek.setOnDrawListener { frame -> pelukis.gambar(frame) }
        return efek
    }

    /**
     * Menempelkan panel ke frame video. Gambar dari kamera berada dalam orientasi sensor
     * (biasanya mendatar), lalu diputar dan dipotong oleh CameraX. Karena itu panel dibuat
     * dalam ukuran "tegak" lalu diputar balik ke orientasi frame sesuai frame.rotationDegrees.
     * Urutan operasi CameraX: potong, putar, lalu cermin.
     */
    private inner class PelukisVideo {
        private var bmp: Bitmap? = null
        private var versiTergambar = -1

        fun gambar(frame: Frame): Boolean {
            val kanvas = frame.overlayCanvas
            kanvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)

            val versi = versiVideo
            val info = infoVideo ?: return true // frame tetap dirender tanpa panel
            val opsi = opsiVideo

            val crop = frame.cropRect
            val cw = crop.width()
            val ch = crop.height()
            val r = frame.rotationDegrees
            val tegakW = if (r == 90 || r == 270) ch else cw
            val tegakH = if (r == 90 || r == 270) cw else ch

            // Gambar panel hanya saat ukuran berubah atau data baru (sekitar sekali per detik)
            val stamp: Bitmap = bmp?.takeIf { it.width == tegakW && it.height == tegakH }
                ?: Bitmap.createBitmap(tegakW, tegakH, Bitmap.Config.ARGB_8888).also {
                    bmp = it
                    versiTergambar = -1
                }
            if (versi != versiTergambar) {
                stamp.eraseColor(Color.TRANSPARENT)
                Overlay.gambarPanel(Canvas(stamp), tegakW.toFloat(), tegakH.toFloat(), info, opsi)
                versiTergambar = versi
            }

            kanvas.save()
            kanvas.translate(crop.left.toFloat(), crop.top.toFloat())
            kanvas.clipRect(0f, 0f, cw.toFloat(), ch.toFloat())
            // Putar balik: dari ruang "tegak" ke ruang frame
            when (r) {
                90 -> {
                    kanvas.translate(0f, ch.toFloat())
                    kanvas.rotate(-90f)
                }
                180 -> {
                    kanvas.translate(cw.toFloat(), ch.toFloat())
                    kanvas.rotate(180f)
                }
                270 -> {
                    kanvas.translate(cw.toFloat(), 0f)
                    kanvas.rotate(90f)
                }
            }
            // Jika pipeline akan mencerminkan frame, gambar panel terbalik dulu agar hasil akhirnya benar
            if (frame.isMirroring) {
                kanvas.translate(tegakW.toFloat(), 0f)
                kanvas.scale(-1f, 1f)
            }
            kanvas.drawBitmap(stamp, 0f, 0f, null)
            kanvas.restore()
            return true
        }
    }

    // ---------- Tombol rana ----------
    /** Foto: memotret. Video: mulai/berhenti merekam. Timer berlaku sebelum memotret atau mulai merekam. */
    private fun klikRana() {
        if (jobTimer?.isActive == true) {
            jobTimer?.cancel() // tekan lagi saat hitung mundur = batal
            return
        }
        if (rekaman != null) {
            rekaman?.stop()
            return
        }
        val detik = pengaturan.timerDetik
        if (detik <= 0) {
            aksiUtama()
            return
        }
        jobTimer = lifecycleScope.launch {
            binding.tvCountdown.visibility = View.VISIBLE
            try {
                for (i in detik downTo 1) {
                    binding.tvCountdown.text = i.toString()
                    delay(1000)
                }
            } finally {
                binding.tvCountdown.visibility = View.GONE
            }
            aksiUtama()
        }
    }

    private fun aksiUtama() {
        if (!modeVideo) {
            ambilFoto()
        } else if (izinMikrofonOk()) {
            mulaiRekam()
        } else {
            izinMikrofonLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    /**
     * Data yang dipakai untuk memotret atau merekam. Jika lokasi belum tersedia, tetap lanjut
     * tanpa data lokasi. Hanya lokasi palsu yang diblokir (dan hanya jika deteksinya dinyalakan).
     */
    private fun infoLayak(): StampInfo? {
        val dasar = infoDasar ?: return INFO_TANPA_LOKASI
        if (dasar.mock) {
            Toast.makeText(
                this, "Lokasi palsu terdeteksi. Matikan aplikasi pemalsu GPS.", Toast.LENGTH_LONG,
            ).show()
            return null
        }
        return dasar
    }

    // ---------- Foto ----------
    private fun ambilFoto() {
        val capture = imageCapture ?: return
        val dasar = infoLayak() ?: return

        binding.btnShutter.isEnabled = false

        lifecycleScope.launch {
            // Anti buram: tunggu sampai HP berhenti bergoyang (maksimal 1,5 detik)
            if (pengaturan.tungguStabil && penstabil.tersedia) {
                binding.tvTahan.visibility = View.VISIBLE
                try {
                    penstabil.tungguStabil(1500)
                } finally {
                    binding.tvTahan.visibility = View.GONE
                }
            }

            // Jam, arah, dan lainnya diambil setelah menunggu, agar sesuai saat foto diambil
            val info = bangunInfo(infoDasar ?: dasar)
            val opsi = pengaturan.opsiOverlay().copy(logo = logoBmp)
            val tabelFoto = tabelDaun // efek yang sedang tampil di pratinjau
            val kekuatanFoto = pengaturan.daunKekuatan

            // Pekerjaan berat (decode, efek warna, gambar overlay, simpan) berjalan di thread terpisah
            capture.takePicture(cameraExecutor, object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    try {
                        val foto = try {
                            image.toUprightBitmap()
                        } finally {
                            image.close()
                        }
                        // Warna diubah lebih dulu; teks dicetak sesudahnya agar warnanya tidak berubah
                        val berwarna = if (tabelFoto != null && kekuatanFoto > 0) {
                            tabelFoto.terapkan(foto, kekuatanFoto)
                        } else {
                            foto
                        }
                        val hasil = Overlay.draw(berwarna, info, opsi)

                        val uri = simpanKeGaleri(this@MainActivity, hasil, info)
                        val kecil = kecilkan(hasil, 256)
                        runOnUiThread {
                            binding.btnShutter.isEnabled = true
                            if (uri == null) {
                                Toast.makeText(this@MainActivity, "Gagal menyimpan foto", Toast.LENGTH_SHORT).show()
                            } else {
                                // Nomor baru terpakai hanya jika foto benar-benar disimpan
                                if (pengaturan.tampilNomor) {
                                    pengaturan.nomorBerikutnya = pengaturan.nomorBerikutnya + 1
                                }
                                uriTerakhir = uri
                                terakhirVideo = false
                                binding.ivGaleri.setImageBitmap(kecil)
                                Toast.makeText(
                                    this@MainActivity, "Foto tersimpan di Pictures/GeoCam", Toast.LENGTH_SHORT,
                                ).show()
                            }
                        }
                    } catch (e: Exception) {
                        runOnUiThread {
                            binding.btnShutter.isEnabled = true
                            Toast.makeText(
                                this@MainActivity, "Gagal memproses foto: ${e.message}", Toast.LENGTH_LONG,
                            ).show()
                        }
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    runOnUiThread {
                        binding.btnShutter.isEnabled = true
                        Toast.makeText(
                            this@MainActivity,
                            "Gagal mengambil foto: ${exception.message}",
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            })
        }
    }

    // ---------- Video ----------
    /** Merekam video ke Movies/GeoCam. Panel info dicetak di setiap frame; koordinat juga ada di metadata. */
    @SuppressLint("MissingPermission") // mikrofon sudah dicek lewat izinMikrofonOk()
    private fun mulaiRekam() {
        val vc = videoCapture ?: return
        if (rekaman != null) return
        val dasar = infoLayak() ?: return

        // Pemberitahuan sekali per sesi: efek warna hanya mengubah pratinjau, bukan file video
        if (tabelDaun != null && !sudahBeritahuEfekVideo) {
            sudahBeritahuEfekVideo = true
            Toast.makeText(
                this, "Efek daun hanya tampil di pratinjau. Video direkam tanpa efek.", Toast.LENGTH_LONG,
            ).show()
        }

        segarkanStamp() // pastikan data overlay video terbaru sebelum frame pertama

        // Koordinat di metadata video hanya jika lokasi tersedia
        val lokasi = if (!dasar.lokasiAda) null else Location("gps").apply {
            latitude = dasar.latitude
            longitude = dasar.longitude
        }
        val nama = "GeoCam_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.mp4"
        val nilai = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, nama)
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/GeoCam")
        }
        val keluaran = MediaStoreOutputOptions.Builder(
            contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
        )
            .setContentValues(nilai)
            .setLocation(lokasi)
            .build()

        var siap = vc.output.prepareRecording(this, keluaran)
        if (izinMikrofonOk()) siap = siap.withAudioEnabled()

        rekaman = siap.start(ContextCompat.getMainExecutor(this)) { event ->
            tanganiEventVideo(event)
        }
        perbaruiTampilan() // tombol rana berubah jadi kotak merah
    }

    private fun tanganiEventVideo(event: VideoRecordEvent) {
        when (event) {
            is VideoRecordEvent.Start -> {
                binding.tvRekam.visibility = View.VISIBLE
                binding.tvRekam.text = "● 00:00"
            }
            is VideoRecordEvent.Status -> {
                val detik = event.recordingStats.recordedDurationNanos / 1_000_000_000L
                binding.tvRekam.text = "● %02d:%02d".format(Locale.US, detik / 60, detik % 60)
            }
            is VideoRecordEvent.Finalize -> {
                binding.tvRekam.visibility = View.GONE
                rekaman = null
                perbaruiTampilan()
                if (!event.hasError()) {
                    tampilkanThumbnail(event.outputResults.outputUri, video = true)
                    Toast.makeText(this, "Video tersimpan di Movies/GeoCam", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Gagal merekam video (kode ${event.error})", Toast.LENGTH_LONG).show()
                }
            }
            else -> {}
        }
    }

    // ---------- Thumbnail hasil terakhir ----------
    private fun tampilkanThumbnail(uri: Uri, video: Boolean) {
        uriTerakhir = uri
        terakhirVideo = video
        cameraExecutor.execute {
            val bmp = try {
                contentResolver.loadThumbnail(uri, Size(256, 256), null)
            } catch (e: Exception) {
                null
            }
            runOnUiThread { if (bmp != null) binding.ivGaleri.setImageBitmap(bmp) }
        }
    }

    private fun bukaHasilTerakhir() {
        val uri = uriTerakhir ?: return
        val buka = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, if (terakhirVideo) "video/*" else "image/*")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(buka)
        } catch (e: Exception) {
            Toast.makeText(this, "Tidak ada aplikasi untuk membuka file ini", Toast.LENGTH_SHORT).show()
        }
    }

    /** Saat aplikasi dibuka, tampilkan foto atau video GeoCam yang paling baru (jika ada). */
    private fun muatTerakhir() {
        cameraExecutor.execute {
            val terbaru = listOfNotNull(
                cariTerakhir(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "Pictures/GeoCam/")
                    ?.let { Triple(it.first, it.second, false) },
                cariTerakhir(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "Movies/GeoCam/")
                    ?.let { Triple(it.first, it.second, true) },
            ).maxByOrNull { it.second } ?: return@execute
            runOnUiThread { tampilkanThumbnail(terbaru.first, terbaru.third) }
        }
    }

    private fun cariTerakhir(koleksi: Uri, folder: String): Pair<Uri, Long>? = try {
        val kolom = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATE_ADDED)
        contentResolver.query(
            koleksi,
            kolom,
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
            arrayOf("$folder%"),
            "${MediaStore.MediaColumns.DATE_ADDED} DESC",
        )?.use { c ->
            if (c.moveToFirst()) {
                ContentUris.withAppendedId(koleksi, c.getLong(0)) to c.getLong(1)
            } else null
        }
    } catch (e: Exception) {
        null
    }

    private fun kecilkan(sumber: Bitmap, maks: Int): Bitmap {
        val skala = maks.toFloat() / max(sumber.width, sumber.height)
        if (skala >= 1f) return sumber
        return Bitmap.createScaledBitmap(
            sumber, (sumber.width * skala).toInt(), (sumber.height * skala).toInt(), true,
        )
    }

    // ---------- Lokasi dan info ----------
    @SuppressLint("MissingPermission") // sudah dicek lewat izinLokasiOk()
    private suspend fun ambilLokasi(): Location? {
        if (!izinLokasiOk()) return null
        return try {
            fusedClient
                .getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, CancellationTokenSource().token)
                .await()
                ?: fusedClient.lastLocation.await()
        } catch (e: Exception) {
            null
        }
    }

    /** True jika lokasi berasal dari aplikasi pemalsu GPS (dan deteksinya dinyalakan di Pengaturan). */
    @Suppress("DEPRECATION")
    private fun apakahPalsu(lokasi: Location): Boolean {
        if (!pengaturan.deteksiPalsu) return false
        return if (Build.VERSION.SDK_INT >= 31) lokasi.isMock else lokasi.isFromMockProvider
    }

    private fun tampilStatus(teks: String?) {
        binding.tvStatus.visibility = if (teks == null) View.GONE else View.VISIBLE
        if (teks != null) binding.tvStatus.text = teks
    }

    private suspend fun perbaruiInfo() {
        val lokasi = ambilLokasi()
        if (lokasi == null) {
            // Tidak menghalangi pemotretan: foto tetap bisa diambil tanpa data lokasi
            tampilStatus(
                if (izinLokasiOk()) "Menunggu sinyal GPS... (foto tetap bisa diambil)"
                else "Izin lokasi belum diberikan (foto tetap bisa diambil)"
            )
            return
        }
        val akurasi = if (lokasi.hasAccuracy()) lokasi.accuracy else null
        val ketinggian = if (lokasi.hasAltitude()) lokasi.altitude else null
        val palsu = apakahPalsu(lokasi)

        // Koordinat langsung disimpan agar memoto tidak menunggu alamat dan cuaca dari internet.
        // Alamat, cuaca, dan peta lama dipertahankan sementara sampai yang baru tiba.
        val sebelumnya = infoDasar
        infoDasar = StampInfo(
            note = "",
            address = sebelumnya?.address ?: "",
            latitude = lokasi.latitude,
            longitude = lokasi.longitude,
            weather = sebelumnya?.weather ?: "",
            time = "",
            map = sebelumnya?.map,
            accuracy = akurasi,
            altitude = ketinggian,
            mock = palsu,
        )

        tampilStatus(
            when {
                palsu -> "⚠ LOKASI PALSU TERDETEKSI - foto dan video diblokir"
                akurasi != null && akurasi > 50f -> "⚠ Akurasi GPS rendah, tunggu sebentar"
                else -> null
            }
        )
        segarkanStamp()

        // Alamat dan cuaca butuh internet, jadi diambil sesudahnya
        val alamat = InfoRepository.address(this, lokasi)
        val cuaca = InfoRepository.weather(lokasi)
        infoDasar = infoDasar?.copy(address = alamat, weather = cuaca)
        segarkanStamp()

        // Tile peta disimpan di cache, jadi cepat jika posisi tidak berpindah jauh
        val peta = PetaOsm.ambil(lokasi.latitude, lokasi.longitude, pengaturan.zoomPeta)
        if (peta != null) {
            infoDasar = infoDasar?.copy(map = peta)
            segarkanStamp()
        }
    }
}