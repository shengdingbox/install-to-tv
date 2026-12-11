package com.tv.adbinstall;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.LuminanceSource;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.Result;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.common.HybridBinarizer;

import org.junit.Test;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** 二维码：生成的像素必须能被标准解码器还原出原文，且四周有白边。 */
public class QrPainterTest {

    private static String decode(QrPainter.Pattern pattern) throws Exception {
        BitMatrix matrix = new BitMatrix(pattern.width, pattern.width);
        for (int y = 0; y < pattern.width; y++) {
            for (int x = 0; x < pattern.width; x++) {
                if (pattern.isDark(x, y)) {
                    matrix.set(x, y);
                }
            }
        }
        LuminanceSource source = new LuminanceSource(pattern.width, pattern.width) {
            @Override
            public byte[] getRow(int y, byte[] row) {
                byte[] target = (row == null || row.length < pattern.width) ? new byte[pattern.width] : row;
                for (int x = 0; x < pattern.width; x++) {
                    target[x] = (byte) (pattern.isDark(x, y) ? 0 : 255);
                }
                return target;
            }

            @Override
            public byte[] getMatrix() {
                byte[] bytes = new byte[pattern.width * pattern.width];
                for (int y = 0; y < pattern.width; y++) {
                    for (int x = 0; x < pattern.width; x++) {
                        bytes[y * pattern.width + x] = (byte) (pattern.isDark(x, y) ? 0 : 255);
                    }
                }
                return bytes;
            }
        };
        Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
        hints.put(DecodeHintType.POSSIBLE_FORMATS, Collections.singletonList(BarcodeFormat.QR_CODE));
        Result result = new MultiFormatReader().decode(new BinaryBitmap(new HybridBinarizer(source)), hints);
        return result.getText();
    }

    @Test
    public void encodesPushUrlAndDecodesBack() throws Exception {
        String url = "http://192.168.1.10:56789";
        QrPainter.Pattern pattern = QrPainter.create(url, 512);
        assertEquals(url, decode(pattern));
    }

    @Test
    public void keepsIntegerScaleAndWhiteMargin() {
        QrPainter.Pattern pattern = QrPainter.create("http://10.0.2.15:56789", 512);

        // 尺寸不能超过目标太多（整数倍放大）
        assertTrue("width=" + pattern.width, pattern.width >= 100 && pattern.width <= 528);

        // 四条边上没有黑像素 → 白边存在
        for (int i = 0; i < pattern.width; i++) {
            assertFalse("上边有黑点", pattern.isDark(i, 0));
            assertFalse("左边有黑点", pattern.isDark(0, i));
            assertFalse("右边有黑点", pattern.isDark(pattern.width - 1, i));
            assertFalse("下边有黑点", pattern.isDark(i, pattern.width - 1));
        }

        // 第一个黑像素的位置就是 4 个模块 × 放大倍数
        int firstDarkX = -1;
        outer:
        for (int y = 0; y < pattern.width; y++) {
            for (int x = 0; x < pattern.width; x++) {
                if (pattern.isDark(x, y)) {
                    firstDarkX = x;
                    break outer;
                }
            }
        }
        assertTrue("应当找到二维码本体", firstDarkX > 0);
        int scale = pattern.width / (pattern.width / (firstDarkX / 4));
        assertTrue(firstDarkX >= 4);
        assertEquals("白边应为 4 个模块", 0, firstDarkX % 4);
        assertTrue(scale >= 1);
    }

    @Test
    public void handlesLongerUrls() throws Exception {
        String url = "http://192.168.100.200:56789";
        QrPainter.Pattern pattern = QrPainter.create(url, 1024);
        assertTrue(pattern.width <= 1040);
        assertEquals(url, decode(pattern));
    }
}
