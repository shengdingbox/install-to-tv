package com.tv.adbinstall

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PushbackInputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.Locale

/**
 * 手机 → 电视 的传文件服务（HTTP）。
 *
 * 电视上跑一个极简 HTTP 服务：浏览器/手机扫码打开上传页，multipart POST 上传，
 * 文件落到上传目录，之后在「文件目录」里就能直接安装。
 *
 * 端口从 basePort 起最多尝试 PORT_TRIES+1 个；GET /files 返回 JSON 列表；
 * 其它 GET 返回上传页；POST 走 multipart/form-data。
 */
class HttpFileServer(private val dir: File, private val basePort: Int, private val listener: Listener?) {

    fun interface Listener {
        fun onServerLog(message: String)
    }

    @Volatile
    private var currentPort: Int = basePort

    val port: Int
        get() = currentPort

    @Volatile
    private var running = false

    val isRunning: Boolean
        get() = running

    private var server: ServerSocket? = null

    @Synchronized
    fun start() {
        if (running) return
        try {
            if (!dir.exists() && !dir.mkdirs()) {
                log("创建目录失败：" + dir.absolutePath)
            }
        } catch (e: Exception) {
            log("创建目录失败：" + e.message)
        }
        var lastError: IOException? = null
        for (i in 0..PORT_TRIES) {
            val candidate = basePort + i
            try {
                val socket = ServerSocket(candidate)
                server = socket
                currentPort = candidate
                running = true
                Thread({ acceptLoop(socket) }, "push-server").apply { isDaemon = true }.start()
                if (i == 0) {
                    log("传输服务已启动：端口 $candidate")
                } else {
                    log("端口 $basePort 被占用，已改用端口 $candidate")
                }
                return
            } catch (e: IOException) {
                lastError = e
            }
        }
        running = false
        currentPort = basePort
        log(
            "启动传输服务失败：$basePort-${basePort + PORT_TRIES} 端口都被占用" +
                (if (lastError == null) "" else "（" + lastError.message + "）")
        )
    }

    @Synchronized
    fun stop() {
        running = false
        server?.let {
            try {
                it.close()
            } catch (ignored: IOException) {
            }
        }
        server = null
    }

    private fun acceptLoop(serverSocket: ServerSocket) {
        while (running) {
            try {
                val socket = serverSocket.accept()
                Thread { handle(socket) }.apply { isDaemon = true }.start()
            } catch (e: IOException) {
                if (!running) return
                log("accept 失败：" + e.message)
            }
        }
    }

    private fun handle(socket: Socket) {
        try {
            socket.soTimeout = 120000
            try {
                socket.receiveBufferSize = 262144
            } catch (ignored: Exception) {
            }

            val input = BufferedInputStream(socket.getInputStream(), 131072)
            val requestLine = readLine(input)
            if (requestLine.isNullOrEmpty()) return
            val parts = requestLine.split(" ")
            val method = if (parts.isNotEmpty()) parts[0] else ""
            val path = if (parts.size > 1) parts[1] else "/"

            val headers = HashMap<String, String>()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase(Locale.US)] = line.substring(colon + 1).trim()
                }
            }

            val remote = socket.inetAddress?.hostAddress ?: "?"

            if (method == "POST") {
                val boundary = extractBoundary(headers["content-type"])
                if (boundary == null) {
                    sendJson(socket, "{\"ok\":false,\"error\":\"需要 multipart/form-data\"}")
                    return
                }
                if (!dir.exists()) dir.mkdirs()
                val received = ArrayList<File>()
                receiveMultipart(PushbackInputStream(input, 98304), boundary, received)

                val json = StringBuilder()
                json.append("{\"ok\":").append(received.isNotEmpty()).append(",\"files\":[")
                for (i in received.indices) {
                    val file = received[i]
                    if (i > 0) json.append(',')
                    json.append("{\"name\":\"").append(jsonEscape(file.name))
                        .append("\",\"size\":").append(file.length()).append('}')
                }
                json.append("]}")
                sendJson(socket, json.toString())
                for (file in received) {
                    log("已接收 $remote 发来的 " + file.name + "（" + humanSize(file.length()) + "）")
                }
                return
            }

            if (method != "GET" && method != "HEAD") {
                sendJson(socket, "{\"ok\":false,\"error\":\"method not allowed\"}")
                return
            }

            if (path.startsWith("/files")) {
                sendJson(socket, listJson())
            } else {
                sendHtml(socket, uploadPage())
            }
        } catch (e: Exception) {
            log("处理请求出错：" + e.message)
        } finally {
            try {
                socket.close()
            } catch (ignored: IOException) {
            }
        }
    }

    // ------------------------------------------------------------- multipart

    @Throws(IOException::class)
    private fun receiveMultipart(input: PushbackInputStream, boundary: String, files: MutableList<File>) {
        val marker = "\r\n--$boundary".toByteArray(Charsets.ISO_8859_1)
        if (readLine(input) == null) return
        while (true) {
            var filename: String? = null
            var line: String?
            while (true) {
                line = readLine(input)
                if (line == null || line.isEmpty()) break
                val lower = line.lowercase(Locale.US)
                if (lower.startsWith("content-disposition:") && lower.contains("filename")) {
                    filename = extractFilename(line)
                }
            }
            if (line == null) return

            var file: File? = null
            var fileOut: FileOutputStream? = null
            var out: BufferedOutputStream? = null
            if (!filename.isNullOrEmpty()) {
                file = uniqueFile(sanitize(filename))
                fileOut = FileOutputStream(file)
                out = BufferedOutputStream(fileOut, 262144)
            }
            try {
                val finished = copyUntilBoundary(input, out, marker)
                if (out != null) {
                    try {
                        out.flush()
                        out.close()
                    } catch (ignored: IOException) {
                    }
                } else if (fileOut != null) {
                    fileOut.close()
                }
                if (!finished) {
                    if (file == null || file.length() != 0L) return
                    file.delete()
                    return
                }
                if (file != null) {
                    if (file.length() == 0L) {
                        file.delete()
                    } else {
                        files.add(file)
                    }
                }
                val first = input.read()
                val second = input.read()
                if ((first == '-'.code && second == '-'.code) || first != '\r'.code) {
                    return
                }
                if (second != '\n'.code) {
                    return
                }
            } catch (t: Throwable) {
                if (out != null) {
                    try {
                        out.flush()
                        out.close()
                    } catch (ignored: IOException) {
                    }
                } else if (fileOut != null) {
                    fileOut.close()
                }
                throw t
            }
        }
    }

    /** 把数据写到 boundary 为止；找不到 boundary 返回 false。 */
    @Throws(IOException::class)
    private fun copyUntilBoundary(input: PushbackInputStream, out: OutputStream?, marker: ByteArray): Boolean {
        val markerLength = marker.size
        val buffer = ByteArray(markerLength + 65536)
        var keep = 0
        while (true) {
            val read = input.read(buffer, keep, 65536)
            if (read < 0) return false
            val total = keep + read
            val index = indexOf(buffer, total, marker)
            if (index >= 0) {
                if (out != null && index > 0) {
                    out.write(buffer, 0, index)
                }
                val afterMarker = index + markerLength
                if (total > afterMarker) {
                    input.unread(buffer, afterMarker, total - afterMarker)
                }
                return true
            }
            val keepCount = minOf(markerLength - 1, total)
            val flushCount = total - keepCount
            if (out != null && flushCount > 0) {
                out.write(buffer, 0, flushCount)
            }
            if (keepCount > 0) {
                System.arraycopy(buffer, flushCount, buffer, 0, keepCount)
            }
            keep = keepCount
        }
    }

    private fun indexOf(data: ByteArray, length: Int, pattern: ByteArray): Int {
        val patternLength = pattern.size
        val max = length - patternLength
        if (max < 0) return -1
        val first = pattern[0]
        for (i in 0..max) {
            if (data[i] != first) continue
            var j = 1
            while (j < patternLength && data[i + j] == pattern[j]) {
                j++
            }
            if (j == patternLength) return i
        }
        return -1
    }

    private fun extractBoundary(contentType: String?): String? {
        if (contentType == null) return null
        val index = contentType.lowercase(Locale.US).indexOf("boundary=")
        if (index < 0) return null
        var value = contentType.substring(index + 9).trim()
        val semicolon = value.indexOf(';')
        if (semicolon >= 0) {
            value = value.substring(0, semicolon).trim()
        }
        if (value.length > 1 && value.startsWith("\"") && value.endsWith("\"")) {
            value = value.substring(1, value.length - 1)
        }
        return if (value.isEmpty()) null else value
    }

    private fun extractFilename(line: String): String? {
        val index = line.lowercase(Locale.US).indexOf("filename")
        if (index < 0) return null
        val equals = line.indexOf('=', index)
        if (equals <= 0) return null
        var value = line.substring(equals + 1).trim()
        value = if (value.startsWith("\"")) {
            val end = value.indexOf('"', 1)
            if (end > 0) value.substring(1, end) else value.substring(1)
        } else {
            val semicolon = value.indexOf(';')
            if (semicolon >= 0) value.substring(0, semicolon) else value
        }
        return value.trim()
    }

    private fun uniqueFile(name: String): File {
        val file = File(dir, name)
        if (!file.exists()) return file
        var base = name
        var extension = ""
        val dot = name.lastIndexOf('.')
        if (dot > 0) {
            base = name.substring(0, dot)
            extension = name.substring(dot)
        }
        for (i in 1 until 1000) {
            val candidate = File(dir, "$base-$i$extension")
            if (!candidate.exists()) return candidate
        }
        return File(dir, "$base-${System.currentTimeMillis()}$extension")
    }

    // --------------------------------------------------------------- 响应

    @Throws(IOException::class)
    private fun sendHtml(socket: Socket, html: String) {
        val body = html.toByteArray(Charsets.UTF_8)
        val header = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: " +
            body.size + "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
        val out = socket.getOutputStream()
        out.write(header.toByteArray(Charsets.ISO_8859_1))
        out.write(body)
        out.flush()
    }

    @Throws(IOException::class)
    private fun sendJson(socket: Socket, json: String) {
        val body = json.toByteArray(Charsets.UTF_8)
        val header = "HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: " +
            body.size + "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
        val out = socket.getOutputStream()
        out.write(header.toByteArray(Charsets.ISO_8859_1))
        out.write(body)
        out.flush()
    }

    private fun listJson(): String {
        val json = StringBuilder("{\"dir\":\"")
        json.append(jsonEscape(dir.absolutePath)).append("\",\"files\":[")
        val files = dir.listFiles()
        if (files != null) {
            var first = true
            for (file in files) {
                if (!file.isFile) continue
                if (!first) json.append(',')
                json.append("{\"name\":\"").append(jsonEscape(file.name))
                    .append("\",\"size\":").append(file.length()).append('}')
                first = false
            }
        }
        json.append("]}")
        return json.toString()
    }

    private fun uploadPage(): String = UploadPage.HEAD + dir.absolutePath + UploadPage.TAIL

    private fun log(message: String) {
        listener?.onServerLog(message)
    }

    companion object {
        private const val MAX_NAME_LEN = 120
        private const val PORT_TRIES = 20

        @Throws(IOException::class)
        private fun readLine(input: InputStream): String? {
            val out = ByteArrayOutputStream(128)
            var sawAnything = false
            while (true) {
                val value = input.read()
                if (value == -1) break
                if (value == '\n'.code) {
                    sawAnything = true
                    break
                }
                if (value != '\r'.code) out.write(value)
                sawAnything = true
            }
            return if (sawAnything) String(out.toByteArray(), Charsets.ISO_8859_1) else null
        }

        /** 文件名去路径、去控制字符、限长，空名给个默认值。 */
        @JvmStatic
        fun sanitize(name: String): String {
            var value = name.replace('\\', '/')
            val slash = value.lastIndexOf('/')
            if (slash >= 0) {
                value = value.substring(slash + 1)
            }
            value = value.replace(Regex("[\\p{Cntrl}]"), "").trim()
            if (value.isEmpty() || value == "." || value == "..") {
                value = "upload_" + System.currentTimeMillis()
            }
            if (value.length <= MAX_NAME_LEN) return value
            var extension = ""
            val dot = value.lastIndexOf('.')
            if (dot > 0 && value.length - dot <= 12) {
                extension = value.substring(dot)
            }
            return value.substring(0, MAX_NAME_LEN - extension.length) + extension
        }

        @JvmStatic
        fun jsonEscape(value: String): String {
            val out = StringBuilder(value.length + 8)
            for (c in value) {
                when (c) {
                    '\t' -> out.append("\\t")
                    '\n' -> out.append("\\n")
                    '\r' -> out.append("\\r")
                    '"' -> out.append("\\\"")
                    '\\' -> out.append("\\\\")
                    else -> if (c < ' ') {
                        out.append(String.format(Locale.US, "\\u%04x", c.code))
                    } else {
                        out.append(c)
                    }
                }
            }
            return out.toString()
        }

        /** 本机局域网 IPv4：优先 192.168/10./172.16-31，找不到就用第一个。 */
        @JvmStatic
        fun localIpv4(): String? {
            val addresses = ArrayList<String>()
            try {
                val interfaces = NetworkInterface.getNetworkInterfaces()
                while (interfaces != null && interfaces.hasMoreElements()) {
                    val nif = interfaces.nextElement()
                    if (!nif.isUp || nif.isLoopback) continue
                    val inetAddresses = nif.inetAddresses
                    while (inetAddresses.hasMoreElements()) {
                        val address = inetAddresses.nextElement()
                        if (address is Inet4Address && !address.isLoopbackAddress) {
                            val host = address.hostAddress
                            if (host != null && !host.startsWith("169.254.")) {
                                addresses.add(host)
                            }
                        }
                    }
                }
            } catch (ignored: Exception) {
            }
            for (address in addresses) {
                if (address.startsWith("192.168.") || address.startsWith("10.") || isPrivate172(address)) {
                    return address
                }
            }
            return addresses.firstOrNull()
        }

        private fun isPrivate172(address: String): Boolean {
            if (!address.startsWith("172.")) return false
            val firstDot = address.indexOf('.')
            if (firstDot < 0) return false
            val start = firstDot + 1
            val secondDot = address.indexOf('.', start)
            if (secondDot < 0) return false
            return try {
                val second = address.substring(start, secondDot).toInt()
                second in 16..31
            } catch (e: NumberFormatException) {
                false
            }
        }

        @JvmStatic
        fun humanSize(size: Long): String = when {
            size < 1024 -> "$size B"
            size < 1048576 -> String.format(Locale.US, "%.1f KB", size / 1024.0)
            size < 1073741824 -> String.format(Locale.US, "%.1f MB", size / 1048576.0)
            else -> String.format(Locale.US, "%.2f GB", size / 1073741824.0)
        }
    }
}
