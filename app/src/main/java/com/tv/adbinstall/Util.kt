package com.tv.adbinstall

import java.net.URL
import java.util.Locale

/** 与界面无关的小工具，方便单元测试。 */
object Util {

    /** 把字节数格式化成人看的字符串。 */
    @JvmStatic
    fun humanSize(size: Long): String = when {
        size < 1024 -> "$size B"
        size < 1048576 -> String.format(Locale.US, "%.1f KB", size / 1024.0)
        size < 1073741824 -> String.format(Locale.US, "%.1f MB", size / 1048576.0)
        else -> String.format(Locale.US, "%.2f GB", size / 1073741824.0)
    }

    /** 异常 → “类名: 信息”，日志里用。 */
    @JvmStatic
    fun describe(e: Exception?): String {
        if (e == null) return "未知错误"
        val message = e.message
        return e.javaClass.simpleName + if (message == null) "" else ": $message"
    }

    /**
     * 目标地址规范化：去掉 adb:// 前缀和空格，必须带冒号（IP:端口）。
     * 返回 null 表示无效。
     */
    @JvmStatic
    fun normalizeTarget(target: String?): String? {
        var value = target?.trim() ?: return null
        if (value.isEmpty()) return null
        if (value.startsWith("adb://")) {
            value = value.substring(6)
        }
        value = value.replace(" ", "")
        if (!value.contains(':')) return null
        return value
    }

    /** 提取 URL 的 host，失败时返回原字符串。 */
    @JvmStatic
    fun hostOf(url: String): String = try {
        URL(url).host
    } catch (e: Exception) {
        url
    }

    /** "1.16" → [1,16]；非数字片段按 0 处理。 */
    @JvmStatic
    fun versionParts(version: String): IntArray {
        val parts = version.split(".")
        return IntArray(parts.size) { index ->
            parts[index].replace(Regex("[^0-9]"), "").toIntOrNull() ?: 0
        }
    }

    /** 远端版本是否比当前版本新（按点分数字比较）。 */
    @JvmStatic
    fun isNewer(remote: String?, current: String): Boolean {
        if (remote.isNullOrEmpty()) return false
        val remoteParts = versionParts(remote)
        val currentParts = versionParts(current)
        val max = maxOf(remoteParts.size, currentParts.size)
        for (i in 0 until max) {
            val left = if (i < remoteParts.size) remoteParts[i] else 0
            val right = if (i < currentParts.size) currentParts[i] else 0
            if (left != right) return left > right
        }
        return false
    }
}
