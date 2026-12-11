package com.tv.adbinstall

import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * 应用内更新检查：走本仓库的 GitHub Releases API（经 gh-proxy 加速），
 * 失败时回退到仓库里的 version.json（三个镜像按优先级尝试）。
 * 网络与解析逻辑独立出来，便于单元测试。
 */
class UpdateChecker(private val logger: Logger) {

    fun interface Logger {
        fun log(message: String)
    }

    /** 一次检查得到的结果。 */
    class UpdateInfo(versionName: String?, apkUrl: String?, @JvmField val versionCode: Int) {
        @JvmField
        val versionName: String = versionName ?: ""

        @JvmField
        val apkUrl: String = apkUrl ?: ""

        fun hasDownload(): Boolean = apkUrl.isNotEmpty()

        fun hasVersion(): Boolean = versionName.isNotEmpty()
    }

    /** 下载进度回调（percent 0-100，未知总量时为 -1；received/total 单位字节）。 */
    fun interface Progress {
        fun onProgress(percent: Int, received: Long, total: Long)
    }

    /**
     * 查最新版本：GitHub API 优先，拿不到再依次试 version.json 镜像。
     *
     * @return 结果，全部失败返回 null
     */
    fun findLatest(): UpdateInfo? {
        var info: UpdateInfo? = null
        try {
            info = parseGithubApi(httpGet(UPDATE_API_URL))
            if (info.hasVersion()) {
                logger.log("版本信息来自 GitHub API（经 gh-proxy）：v" + info.versionName)
            }
        } catch (e: Exception) {
            logger.log("GitHub API 不可用: " + Util.describe(e))
        }

        if (info == null || !info.hasDownload() || !info.hasVersion()) {
            var best: UpdateInfo? = null
            var bestCode = -1
            for (url in UPDATE_JSON_URLS) {
                try {
                    val candidate = parseVersionJson(httpGet(url))
                    if (candidate.versionCode > bestCode && candidate.hasDownload()) {
                        best = candidate
                        bestCode = candidate.versionCode
                        logger.log("版本信息来自 " + Util.hostOf(url) + "：v" + candidate.versionName)
                    }
                } catch (e: Exception) {
                    logger.log("从 " + Util.hostOf(url) + " 取版本信息失败: " + Util.describe(e))
                }
            }
            if (best != null) {
                info = best
            }
        }
        if (info == null || !info.hasDownload()) return null
        return info
    }

    /**
     * 下载 APK。GitHub 直链会自动改走 gh-proxy，两个地址依次尝试。
     *
     * @param destination 目标文件（存在会先删除）
     */
    @Throws(IOException::class)
    fun download(url: String, destination: File, progress: Progress?): File {
        val candidates = if (url.startsWith(GITHUB_PREFIX)) {
            arrayOf(GH_PROXY_PREFIX + url, url)
        } else {
            arrayOf(url)
        }

        var lastError: IOException? = null
        for (candidate in candidates) {
            var connection: HttpURLConnection? = null
            try {
                if (destination.exists() && !destination.delete()) {
                    throw IOException("无法删除旧的安装包缓存")
                }
                connection = URL(candidate).openConnection() as HttpURLConnection
                connection.connectTimeout = DOWNLOAD_CONNECT_TIMEOUT_MS
                connection.readTimeout = DOWNLOAD_READ_TIMEOUT_MS
                connection.instanceFollowRedirects = true
                connection.setRequestProperty("User-Agent", USER_AGENT)
                val code = connection.responseCode
                if (code != 200) {
                    throw IOException("HTTP $code")
                }
                val total = connection.contentLength.toLong()
                var received = 0L
                BufferedInputStream(connection.inputStream, 65536).use { input ->
                    FileOutputStream(destination).use { output ->
                        val buffer = ByteArray(65536)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            received += read
                            progress?.onProgress(if (total > 0) (received * 100 / total).toInt() else -1, received, total)
                        }
                        output.flush()
                    }
                }
                if (destination.length() == 0L) {
                    throw IOException("下载内容为空")
                }
                return destination
            } catch (e: IOException) {
                lastError = e
                logger.log("下载失败（" + Util.hostOf(candidate) + "）: " + Util.describe(e))
            } finally {
                connection?.disconnect()
            }
        }
        throw lastError ?: IOException("下载失败")
    }

    companion object {
        /** 项目仓库（本仓库）：更新检查只认这里。 */
        const val REPO = "shengdingbox/install-to-tv"

        const val GITHUB_PREFIX = "https://github.com/"

        /** GitHub 加速代理（国内网络常用），可换成你自己的反代。 */
        const val GH_PROXY_PREFIX = "https://gh-proxy.org/"

        /** GitHub Releases 最新版本查询（经加速代理）。 */
        @JvmField
        val UPDATE_API_URL: String = GH_PROXY_PREFIX + "https://api.github.com/repos/" + REPO + "/releases/latest"

        /** 依次尝试的 version.json 镜像（cdn.jsdelivr → gh-proxy → raw）。 */
        @JvmField
        val UPDATE_JSON_URLS: Array<String> = arrayOf(
            "https://cdn.jsdelivr.net/gh/" + REPO + "@main/version.json",
            GH_PROXY_PREFIX + "https://raw.githubusercontent.com/" + REPO + "/main/version.json",
            "https://raw.githubusercontent.com/" + REPO + "/main/version.json"
        )

        private const val USER_AGENT = "install-to-tv"
        private const val CONNECT_TIMEOUT_MS = 15000
        private const val READ_TIMEOUT_MS = 15000
        private const val DOWNLOAD_CONNECT_TIMEOUT_MS = 20000
        private const val DOWNLOAD_READ_TIMEOUT_MS = 30000

        /** 解析 GitHub releases/latest 的 JSON。 */
        @JvmStatic
        fun parseGithubApi(json: String): UpdateInfo {
            val obj = JSONObject(json)
            var tag = obj.optString("tag_name", "")
            if (tag.startsWith("v")) {
                tag = tag.substring(1)
            }
            var apkUrl = ""
            val assets = obj.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val url = assets.getJSONObject(i).optString("browser_download_url", "")
                    if (url.endsWith(".apk")) {
                        apkUrl = url
                        break
                    }
                }
            }
            return UpdateInfo(tag, apkUrl, 0)
        }

        /** 解析仓库里的 version.json：{"versionCode":18,"versionName":"1.17","apk":"https://..."} */
        @JvmStatic
        fun parseVersionJson(json: String): UpdateInfo {
            val obj = JSONObject(json)
            return UpdateInfo(
                obj.optString("versionName", ""),
                obj.optString("apk", ""),
                obj.optInt("versionCode", 0)
            )
        }

        /** 简单 GET，返回 UTF-8 文本。 */
        @JvmStatic
        @Throws(IOException::class)
        fun httpGet(url: String): String {
            var connection: HttpURLConnection? = null
            try {
                connection = URL(url).openConnection() as HttpURLConnection
                connection.connectTimeout = CONNECT_TIMEOUT_MS
                connection.readTimeout = READ_TIMEOUT_MS
                connection.instanceFollowRedirects = true
                connection.setRequestProperty("User-Agent", USER_AGENT)
                val code = connection.responseCode
                if (code != 200) {
                    throw IOException("HTTP $code")
                }
                BufferedInputStream(connection.inputStream, 16384).use { input ->
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                    }
                    return String(out.toByteArray(), Charsets.UTF_8)
                }
            } finally {
                connection?.disconnect()
            }
        }
    }
}
