package com.banklexx.geocam // harus sama dengan nama package proyekmu


import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat

class PengaturanActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_pengaturan)

        // Beri jarak agar tidak tertutup status bar dan tombol navigasi
        val akar = findViewById<android.view.View>(R.id.rootPengaturan)
        ViewCompat.setOnApplyWindowInsetsListener(akar) { v, insets ->
            val sisi = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(sisi.left, sisi.top, sisi.right, sisi.bottom)
            insets
        }

        findViewById<android.view.View>(R.id.btnKembali).setOnClickListener { finish() }

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.wadahPengaturan, PengaturanFragment())
                .commit()
        }
    }
}

class PengaturanFragment : PreferenceFragmentCompat() {

    private val pilihLogo = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val ok = Logo.simpan(requireContext(), uri)
            Toast.makeText(
                requireContext(),
                if (ok) "Logo disimpan" else "Gambar itu tidak bisa dipakai",
                Toast.LENGTH_SHORT,
            ).show()
            perbaruiRingkasan()
        }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.preferences, rootKey)

        findPreference<ListPreference>("posisi_panel")?.apply {
            entries = arrayOf("Bawah", "Atas")
            entryValues = arrayOf("bawah", "atas")
        }

        findPreference<ListPreference>("warna_teks")?.apply {
            entries = arrayOf("Putih", "Kuning", "Hijau", "Cyan", "Oranye", "Hitam")
            entryValues = arrayOf("putih", "kuning", "hijau", "cyan", "oranye", "hitam")
        }

        findPreference<EditTextPreference>("nomor_awalan")?.setOnPreferenceChangeListener { _, _ ->
            // Ringkasan diperbarui setelah nilai baru tersimpan
            view?.post { perbaruiRingkasan() }
            true
        }

        findPreference<Preference>("pilih_logo")?.setOnPreferenceClickListener {
            pilihLogo.launch("image/*")
            true
        }

        findPreference<Preference>("hapus_logo")?.setOnPreferenceClickListener {
            Logo.hapus(requireContext())
            perbaruiRingkasan()
            Toast.makeText(requireContext(), "Logo dihapus", Toast.LENGTH_SHORT).show()
            true
        }

        findPreference<Preference>("reset_nomor")?.setOnPreferenceClickListener {
            AlertDialog.Builder(requireContext())
                .setTitle("Atur ulang nomor?")
                .setMessage("Nomor urut akan kembali ke 001.")
                .setPositiveButton("Atur ulang") { _, _ ->
                    Pengaturan(requireContext()).nomorBerikutnya = 1
                    perbaruiRingkasan()
                }
                .setNegativeButton("Batal", null)
                .show()
            true
        }

        perbaruiRingkasan()
    }

    private fun perbaruiRingkasan() {
        val konteks = context ?: return
        findPreference<Preference>("pilih_logo")?.summary =
            if (Logo.ada(konteks)) "Logo terpasang. Ketuk untuk mengganti." else "Belum ada logo."
        findPreference<Preference>("reset_nomor")?.summary =
            "Nomor berikutnya: ${Pengaturan(konteks).teksNomor()}"
    }
}