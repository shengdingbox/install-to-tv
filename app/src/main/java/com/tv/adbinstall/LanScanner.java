package com.tv.adbinstall;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 局域网探测：/24 网段扫端口、探测单端口、配对后自动发现调试端口。
 * 逻辑与界面无关，便于单元测试。
 */
public final class LanScanner {

    /** 端口开放回调（工作线程里调用）。 */
    public interface PortListener {
        void onFound(String host, int port);

        /** done 为已完成数量，found 为已发现数量。 */
        void onProgress(int done, int found);
    }

    private LanScanner() {
    }

    /**
     * 本机 IPv4 → 网段前缀，例如 "192.168.1.5" → "192.168.1."；无法识别返回 null。
     */
    public static String subnetPrefix(String ipv4) {
        if (ipv4 == null) {
            return null;
        }
        int lastDot = ipv4.lastIndexOf('.');
        if (lastDot <= 0) {
            return null;
        }
        return ipv4.substring(0, lastDot + 1);
    }

    /** 单个端口是否可连（400ms 超时由调用方传入）。 */
    public static boolean probe(String host, int port, int timeoutMs) {
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(host, port), timeoutMs);
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            try {
                socket.close();
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * 扫描 prefix 下 1-254 的端口。
     *
     * @param prefix   网段前缀，如 "192.168.1."
     * @param port     端口
     * @param running  外部取消标记；置 false 后剩余任务直接跳过
     * @param threads  并发线程数（原版 32）
     * @param listener 发现/进度回调，可为 null
     * @return 发现的 host:port 列表（按发现顺序）
     */
    public static List<String> scanSubnet(final String prefix, final int port, final AtomicBoolean running,
                                          int threads, final PortListener listener) {
        final List<String> found = Collections.synchronizedList(new ArrayList<>());
        final AtomicInteger done = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        for (int i = 1; i <= 254; i++) {
            final String host = prefix + i;
            pool.execute(new Runnable() {
                @Override
                public void run() {
                    if (running != null && !running.get()) {
                        return;
                    }
                    if (probe(host, port, 400)) {
                        found.add(host + ":" + port);
                        if (listener != null) {
                            listener.onFound(host, port);
                        }
                    }
                    int finished = done.incrementAndGet();
                    if (listener != null && finished % 20 == 0) {
                        listener.onProgress(finished, found.size());
                    }
                }
            });
        }
        pool.shutdown();
        try {
            pool.awaitTermination(120L, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        return new ArrayList<>(found);
    }

    /**
     * Android 11+ 无线调试配对之后，连接端口是随机的高位端口。
     * 原版在 30000-45999 之间用 96 线程、220ms 超时探测，再逐个 adb connect。
     */
    public static List<Integer> findPairConnectPorts(String host, int firstPort, int lastPort, int threads,
                                                     int timeoutMs) {
        final List<Integer> open = Collections.synchronizedList(new ArrayList<Integer>());
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        for (int port = firstPort; port <= lastPort; port++) {
            final int candidate = port;
            pool.execute(new Runnable() {
                @Override
                public void run() {
                    if (probe(host, candidate, timeoutMs)) {
                        open.add(candidate);
                    }
                }
            });
        }
        pool.shutdown();
        try {
            pool.awaitTermination(90L, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        return new ArrayList<>(open);
    }
}
