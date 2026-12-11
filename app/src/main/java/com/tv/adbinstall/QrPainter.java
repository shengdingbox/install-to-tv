package com.tv.adbinstall;

import io.nayuki.qrcodegen.QrCode;

/**
 * 把文本画成二维码像素（原版算法：4 模块白边，整数倍放大到接近 targetSize）。
 * 与 Bitmap 解耦，方便在 JVM 上验证码图内容。
 */
final class QrPainter {

    /** 二维码像素图：width × width，argb 为颜色值。 */
    static final class Pattern {
        final int width;
        final int[] argb;

        Pattern(int width, int[] argb) {
            this.width = width;
            this.argb = argb;
        }

        boolean isDark(int x, int y) {
            return argb[y * width + x] == 0xFF000000;
        }
    }

    private QrPainter() {
    }

    static Pattern create(String text, int targetSize) {
        QrCode qr = QrCode.encodeText(text, QrCode.Ecc.MEDIUM);
        int modules = qr.size;
        int withMargin = modules + 8;
        int scale = Math.max(1, targetSize / withMargin);
        int pixels = withMargin * scale;
        int[] argb = new int[pixels * pixels];
        for (int y = 0; y < pixels; y++) {
            for (int x = 0; x < pixels; x++) {
                int moduleX = (x / scale) - 4;
                int moduleY = (y / scale) - 4;
                boolean dark = moduleX >= 0 && moduleY >= 0 && moduleX < modules && moduleY < modules
                        && qr.getModule(moduleX, moduleY);
                argb[y * pixels + x] = dark ? 0xFF000000 : 0xFFFFFFFF;
            }
        }
        return new Pattern(pixels, argb);
    }
}
