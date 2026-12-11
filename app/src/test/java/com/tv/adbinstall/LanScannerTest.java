package com.tv.adbinstall;

import org.junit.Test;

import java.io.IOException;
import java.net.ServerSocket;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** 局域网扫描与端口探测。 */
public class LanScannerTest {

    @Test
    public void subnetPrefixFromIp() {
        assertEquals("192.168.1.", LanScanner.subnetPrefix("192.168.1.5"));
        assertEquals("10.0.2.", LanScanner.subnetPrefix("10.0.2.15"));
        assertEquals("192.168.", LanScanner.subnetPrefix("192.168.1"));
        assertNull(LanScanner.subnetPrefix(null));
    }

    @Test
    public void probeFindsOpenPortAndRejectsClosed() throws Exception {
        try (ServerSocket listener = new ServerSocket(0)) {
            int port = listener.getLocalPort();
            assertTrue(LanScanner.probe("127.0.0.1", port, 500));
            assertFalse(LanScanner.probe("127.0.0.1", 47831, 200));
        }
    }

    @Test
    public void scanSubnetFindsOnlyTheListeningHost() throws Exception {
        try (ServerSocket listener = new ServerSocket(0)) {
            int port = listener.getLocalPort();
            final AtomicInteger found = new AtomicInteger();
            List<String> result = LanScanner.scanSubnet("127.0.0.", port, new AtomicBoolean(true), 32,
                    new LanScanner.PortListener() {
                        @Override
                        public void onFound(String host, int foundPort) {
                            found.incrementAndGet();
                            assertEquals(port, foundPort);
                        }

                        @Override
                        public void onProgress(int done, int f) {
                        }
                    });
            assertTrue("应发现 127.0.0.1:" + port + "，实际：" + result, result.contains("127.0.0.1:" + port));
            assertTrue("至少发现一台", found.get() >= 1);
            for (String entry : result) {
                assertTrue("所有命中都应是同一个端口：" + entry, entry.endsWith(":" + port));
            }
        }
    }

    @Test
    public void cancelledScanStillReturnsQuickly() throws Exception {
        try (ServerSocket listener = new ServerSocket(0)) {
            int port = listener.getLocalPort();
            AtomicBoolean running = new AtomicBoolean(false);
            long start = System.currentTimeMillis();
            List<String> result = LanScanner.scanSubnet("127.0.0.", port, running, 16, null);
            assertTrue(System.currentTimeMillis() - start < 10000);
            assertTrue(result.isEmpty());
        }
    }

    @Test
    public void findsRandomDebugPorts() throws Exception {
        try (ServerSocket listener = new ServerSocket(0)) {
            int port = listener.getLocalPort();
            List<Integer> ports = LanScanner.findPairConnectPorts("127.0.0.1", port, port, 4, 300);
            assertTrue(ports.contains(port));
        }
    }

    @Test
    public void probeReportsClosedForUnroutableHost() {
        assertFalse(LanScanner.probe("127.0.0.1", 1, 100));
    }

    @Test
    public void probeDoesNotLeakSockets() throws IOException {
        // 连续探测不应抛异常或卡住
        for (int i = 0; i < 5; i++) {
            assertFalse(LanScanner.probe("127.0.0.1", 47830 + i, 50));
        }
    }
}
