package com.tv.adbinstall

import android.content.Context
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

/**
 * 内置 adb 的释放与命令执行。
 *
 * 要点：
 *  - assets/adb 是 32 位 ARM 静态二进制，释放到 filesDir/adb 并 chmod +x
 *  - 用 [ADB_SERVER_PORT]（5039）当独立 adb server 端口，避免和系统 adb 抢 5037
 *  - HOME / TMPDIR / ANDROID_SDK_HOME 都指到应用私有目录，保证 adbkey 落在应用内
 *  - 每个命令 600 秒看门狗，超时 destroy
 *  - 版本号写进 SharedPreferences，内置 adb 升级后重新释放
 */
class AdbRunner(private val context: Context, private val host: Host) {

    /** 让 AdbRunner 能写日志、取资源字符串（由 Activity 实现）。 */
    interface Host {
        fun log(message: String)

        fun string(resId: Int): String
    }

    /** 一次 adb 命令的执行结果。 */
    class Result(@JvmField val code: Int, output: String?) {
        @JvmField
        val output: String = output ?: ""
    }

    private var adb: File? = null

    fun adbBinary(): File? = adb

    /** 把 assets/adb 释放到私有目录并确保可执行。 */
    @Throws(IOException::class)
    fun ensureAdb(): File {
        val target = File(context.filesDir, "adb")
        val prefs = context.getSharedPreferences(PREF, 0)
        val needExtract = !target.exists() ||
            !isElf(target) ||
            target.length() < 1000000 ||
            ADB_VERSION != prefs.getString(KEY_ADB_VERSION, "")
        if (needExtract) {
            host.log("正在释放内置 adb ...")
            context.assets.open("adb").use { input -> copyStream(input, target) }
            prefs.edit().putString(KEY_ADB_VERSION, ADB_VERSION).apply()
        }
        target.setReadable(true, false)
        if (!target.setExecutable(true, false) || !target.canExecute()) {
            throw IOException("无法执行内置 adb（设备可能不支持 32 位 ARM 程序）")
        }
        val sdkHome = File(context.filesDir, ".android")
        if (!sdkHome.exists()) {
            sdkHome.mkdirs()
        }
        adb = target
        return target
    }

    /** 执行 adb 子命令（自动带 "-P 5039" 前缀）。 */
    fun run(vararg args: String): Result {
        val binary = adb
        if (binary == null || !binary.exists()) {
            return Result(-1, "adb 不存在")
        }
        return execInternal(binary, null, *args)
    }

    /** 执行 adb 子命令，并把 input 写进 stdin（配对码用）。 */
    fun runWithInput(input: String, vararg args: String): Result {
        val binary = adb
        if (binary == null || !binary.exists()) {
            return Result(-1, "adb 不存在")
        }
        return execInternal(binary, input, *args)
    }

    /** adb devices 的原始输出。 */
    fun devices(): Result = run("devices")

    /** 用 adb devices 判断目标是否就绪；失败时写和原版一样的日志。 */
    fun checkDeviceReady(target: String): Boolean {
        val output = devices().output
        if (output.contains("unauthorized")) {
            host.log(host.string(R.string.unauthorized))
            return false
        }
        if (isReady(output, target)) {
            return true
        }
        if (output.contains("offline")) {
            host.log(host.string(R.string.offline))
            return false
        }
        host.log("未连接目标设备：请确认已开启「开发者选项 → USB 调试 / 网络调试」，再点“获取 ADB 权限”，或到「搜索设备」里扫描连接。")
        return false
    }

    /** 连接并确认授权，失败时按 断开重连 → 重启 server 逐轮重试。 */
    fun ensureAdbConnection(target: String): Boolean {
        val binary = adb
        if (binary == null || !binary.exists()) {
            try {
                ensureAdb()
            } catch (e: IOException) {
                host.log("释放内置 adb 失败: " + Util.describe(e))
                return false
            }
        }
        host.log("启动 adb 服务 ...")
        run("start-server")
        host.log("连接 $target ...")
        run("connect", target)
        if (checkDeviceReady(target)) {
            return true
        }
        host.log("重新握手 ADB 授权（断开后重连）...")
        run("disconnect", target)
        run("connect", target)
        if (checkDeviceReady(target)) {
            return true
        }
        host.log("重启 adb 服务后再次握手 ...")
        run("kill-server")
        run("start-server")
        run("connect", target)
        return checkDeviceReady(target)
    }

    private fun execInternal(executable: File, input: String?, vararg args: String): Result {
        val output = StringBuilder()
        var process: Process? = null
        try {
            val builder = ProcessBuilder(commandLine(executable.absolutePath, *args))
            val env = builder.environment()
            env["HOME"] = context.filesDir.absolutePath
            env["TMPDIR"] = context.cacheDir.absolutePath
            env["ANDROID_SDK_HOME"] = context.filesDir.absolutePath
            builder.redirectErrorStream(true)
            builder.directory(context.filesDir)
            val started = builder.start()
            process = started
            startWatchdog(started)

            if (input != null) {
                try {
                    started.outputStream.use { stdin ->
                        stdin.write(input.toByteArray(Charsets.UTF_8))
                        stdin.flush()
                    }
                } catch (e: Exception) {
                    host.log("写入配对码失败: " + Util.describe(e))
                }
            }

            BufferedReader(InputStreamReader(started.inputStream, Charsets.UTF_8)).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    output.append(line).append('\n')
                    host.log(line)
                }
            }
            return Result(started.waitFor(), output.toString())
        } catch (e: Exception) {
            output.append(Util.describe(e))
            host.log("adb 命令出错: " + Util.describe(e))
            return Result(-1, output.toString())
        } finally {
            try {
                process?.destroy()
            } catch (ignored: Exception) {
            }
        }
    }

    companion object {
        const val ADB_SERVER_PORT = 5039
        const val ADB_VERSION = "29.0.6-didjdk"
        const val PREF = "settings"
        const val KEY_ADB_VERSION = "adb_version"

        /** adb 命令的完整命令行；单测会直接校验这个列表。 */
        @JvmStatic
        fun commandLine(adbPath: String, vararg args: String): List<String> {
            val command = ArrayList<String>(args.size + 3)
            command.add(adbPath)
            command.add("-P")
            command.add(ADB_SERVER_PORT.toString())
            command.addAll(args)
            return command
        }

        /** 在 devices 输出里判断 "target\tdevice" / "target device"。 */
        @JvmStatic
        fun isReady(devicesOutput: String?, target: String?): Boolean {
            if (devicesOutput == null || target == null) return false
            return devicesOutput.contains("$target\tdevice") || devicesOutput.contains("$target device")
        }

        @JvmStatic
        fun isElf(file: File): Boolean = try {
            FileInputStream(file).use { input ->
                val magic = ByteArray(4)
                input.read(magic) == 4 && magic[0] == 127.toByte() && magic[1] == 'E'.code.toByte() &&
                    magic[2] == 'L'.code.toByte() && magic[3] == 'F'.code.toByte()
            }
        } catch (e: Exception) {
            false
        }

        @JvmStatic
        @Throws(IOException::class)
        fun copyStream(input: InputStream, target: File) {
            FileOutputStream(target).use { output ->
                val buffer = ByteArray(131072)
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    output.write(buffer, 0, read)
                }
                output.flush()
            }
        }

        /** 600 秒看门狗：adb 卡住时杀掉，避免界面永远 busy。 */
        private fun startWatchdog(process: Process) {
            Thread {
                try {
                    TimeUnit.MILLISECONDS.sleep(600000L)
                    if (process.isAlive) {
                        process.destroy()
                    }
                } catch (ignored: InterruptedException) {
                }
            }.apply { isDaemon = true }.start()
        }
    }
}
