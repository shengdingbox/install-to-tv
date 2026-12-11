package com.tv.adbinstall

import io.nayuki.qrcodegen.QrCode

/**
 * 把文本画成二维码像素（4 模块白边，整数倍放大到接近 targetSize）。
 * 与 Bitmap 解耦，方便在 JVM 上验证码图内容。
 */
object QrPainter {

    /** 二维码像素图：width × width，argb 为颜色值。 */
    class Pattern(@JvmField val width: Int, @JvmField val argb: IntArray) {
        fun isDark(x: Int, y: Int): Boolean = argb[y * width + x] == 0xFF000000.toInt()
    }

    @JvmStatic
    fun create(text: String, targetSize: Int): Pattern {
        val qr = QrCode.encodeText(text, QrCode.Ecc.MEDIUM)
        val modules = qr.size
        val withMargin = modules + 8
        val scale = maxOf(1, targetSize / withMargin)
        val pixels = withMargin * scale
        val argb = IntArray(pixels * pixels)
        for (y in 0 until pixels) {
            for (x in 0 until pixels) {
                val moduleX = (x / scale) - 4
                val moduleY = (y / scale) - 4
                val dark = moduleX >= 0 && moduleY >= 0 && moduleX < modules && moduleY < modules &&
                    qr.getModule(moduleX, moduleY)
                argb[y * pixels + x] = if (dark) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
            }
        }
        return Pattern(pixels, argb)
    }
}
