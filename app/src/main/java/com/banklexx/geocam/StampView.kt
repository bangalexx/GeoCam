package com.banklexx.geocam // harus sama dengan nama package proyekmu

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.view.View

/**
 * Menampilkan panel info (teks, peta, logo) langsung di atas pratinjau kamera,
 * dengan cara menggambar yang sama persis seperti saat dicetak ke foto dan video.
 * Ukuran view ini dibuat sama dengan bingkai pratinjau, jadi yang terlihat = yang terekam.
 */
class StampView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    var info: StampInfo? = null
        set(nilai) {
            field = nilai
            invalidate()
        }

    var opsi: OpsiOverlay = OpsiOverlay()
        set(nilai) {
            field = nilai
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        val data = info ?: return
        if (width == 0 || height == 0) return
        Overlay.gambarPanel(canvas, width.toFloat(), height.toFloat(), data, opsi)
    }
}