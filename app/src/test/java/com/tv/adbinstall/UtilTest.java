package com.tv.adbinstall;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** 纯函数逻辑：版本号比较、目标地址规范化、体积格式化。 */
public class UtilTest {

    @Test
    public void humanSizeMatchesOriginalBuckets() {
        assertEquals("512 B", Util.humanSize(512));
        assertEquals("1.0 KB", Util.humanSize(1024));
        assertEquals("1.5 KB", Util.humanSize(1536));
        assertEquals("1.0 MB", Util.humanSize(1048576));
        assertEquals("1.00 GB", Util.humanSize(1073741824L));
    }

    @Test
    public void normalizeTargetAcceptsIpPort() {
        assertEquals("192.168.1.5:5555", Util.normalizeTarget(" 192.168.1.5:5555 "));
        assertEquals("10.0.0.2:38943", Util.normalizeTarget("adb://10.0.0.2:38943"));
        assertEquals("1.2.3.4:5", Util.normalizeTarget("1.2.3.4 : 5"));
    }

    @Test
    public void normalizeTargetRejectsInvalid() {
        assertNull(Util.normalizeTarget(null));
        assertNull(Util.normalizeTarget(""));
        assertNull(Util.normalizeTarget("   "));
        assertNull(Util.normalizeTarget("192.168.1.5"));
    }

    @Test
    public void versionComparison() {
        assertTrue(Util.isNewer("1.17", "1.16"));
        assertTrue(Util.isNewer("2.0", "1.99"));
        assertTrue(Util.isNewer("1.16.1", "1.16"));
        assertFalse(Util.isNewer("1.16", "1.16"));
        assertFalse(Util.isNewer("1.15", "1.16"));
        assertFalse(Util.isNewer(null, "1.16"));
        assertFalse(Util.isNewer("", "1.16"));
        // 非数字片段按 0 处理，不至于抛异常
        assertEquals(0, Util.versionParts("1.a.3")[1]);
        assertFalse(Util.isNewer("1.a", "1.0"));
    }

    @Test
    public void hostOfHandlesBadUrls() {
        assertEquals("github.com", Util.hostOf("https://github.com/shengdingbox/install-to-tv"));
        assertEquals("not a url", Util.hostOf("not a url"));
    }

    @Test
    public void describeIncludesExceptionType() {
        assertEquals("IllegalStateException: boom", Util.describe(new IllegalStateException("boom")));
        assertEquals("NullPointerException", Util.describe(new NullPointerException()));
        assertEquals("未知错误", Util.describe(null));
    }
}
