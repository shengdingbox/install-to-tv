package com.tv.adbinstall

import java.net.InetSocketAddress
import java.net.Socket
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 局域网探测：/24 网段扫端口、探测单端口、配对后自动发现调试端口。
 * 逻辑与界面无关，便于单元测试。
 */
object LanScanner {

    /** 端口开放回调（工作线程里调用）。 */
    interface PortListener {
        fun onFound(host: String, port: Int)

        /** done 为已完成数量，found 为已发现数量。 */
        fun onProgress(done: Int, found: Int)
    }

    /** 本机 IPv4 → 网段前缀，例如 "192.168.1.5" → "192.168.1."；无法识别返回 null。 */
    @JvmStatic
    fun subnetPrefix(ipv4: String?): String? {
        if (ipv4 == null) return null
        val lastDot = ipv4.lastIndexOf('.')
        if (lastDot <= 0) return null
        return ipv4.substring(0, lastDot + 1)
    }

    /** 单个端口是否可连。 */
    @JvmStatic
    fun probe(host: String, port: Int, timeoutMs: Int): Boolean {
        val socket = Socket()
        return try {
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            true
        } catch (e: Exception) {
            false
        } finally {
            try {
                socket.close()
            } catch (ignored: Exception) {
            }
        }
    }

    /**
     * 扫描 prefix 下 1-254 的端口。
     *
     * @param running 外部取消标记；置 false 后剩余任务直接跳过
     * @param listener 发现/进度回调，可为 null
     * @return 发现的 host:port 列表（按发现顺序）
     */
    @JvmStatic
    fun scanSubnet(
        prefix: String,
        port: Int,
        running: AtomicBoolean?,
        threads: Int,
        listener: PortListener?
    ): List<String> {
        val found = Collections.synchronizedList(ArrayList<String>())
        val done = AtomicInteger()
        val pool = Executors.newFixedThreadPool(threads)
        for (i in 1..254) {
            val host = prefix + i
            pool.execute {
                if (running != null && !running.get()) return@execute
                if (probe(host, port, 400)) {
                    found.add("$host:$port")
                    listener?.onFound(host, port)
                }
                val finished = done.incrementAndGet()
                if (listener != null && finished % 20 == 0) {
                    listener.onProgress(finished, found.size)
                }
            }
        }
        pool.shutdown()
        try {
            pool.awaitTermination(120L, TimeUnit.SECONDS)
        } catch (ignored: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        return ArrayList(found)
    }

    /**
     * Android 11+ 无线调试配对之后，连接端口是随机的高位端口。
     * 在给定区间内探测哪些端口是开的，再由调用方逐个 adb connect。
     */
    @JvmStatic
    fun findPairConnectPorts(host: String, firstPort: Int, lastPort: Int, threads: Int, timeoutMs: Int): List<Int> {
        val open = Collections.synchronizedList(ArrayList<Int>())
        val pool = Executors.newFixedThreadPool(threads)
        for (port in firstPort..lastPort) {
            pool.execute {
                if (probe(host, port, timeoutMs)) {
                    open.add(port)
                }
            }
        }
        pool.shutdown()
        try {
            pool.awaitTermination(90L, TimeUnit.SECONDS)
        } catch (ignored: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        return ArrayList(open)
    }
}
