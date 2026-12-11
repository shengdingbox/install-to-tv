package com.tv.adbinstall

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * 「隔空装」主界面：4 个页签（设置 / 搜索设备 / 文件目录 / 推送文件）。
 *
 * 内置 adb 二进制，通过 adb install 把 APK 装到本机或同一局域网的另一台设备。
 * 本类只做界面与流程编排；adb 执行、局域网探测、更新检查、传文件服务分别由
 * [AdbRunner]、[LanScanner]、[UpdateChecker]、[HttpFileServer] 完成。
 */
class MainActivity : Activity(), AdbRunner.Host {

    private lateinit var btnTabSettings: Button
    private lateinit var btnTabScan: Button
    private lateinit var btnTabFiles: Button
    private lateinit var btnTabPush: Button
    private lateinit var btnScan: Button
    private lateinit var btnGetAdb: Button
    private lateinit var btnCheckUpdate: Button
    private lateinit var btnManualConnect: Button
    private lateinit var btnPair: Button
    private lateinit var editTarget: EditText
    private lateinit var editScanPort: EditText
    private lateinit var editManualTarget: EditText
    private lateinit var editPairTarget: EditText
    private lateinit var editPairCode: EditText
    private lateinit var textAdbState: TextView
    private lateinit var textScanState: TextView
    private lateinit var textPushUrl: TextView
    private lateinit var textPushState: TextView
    private lateinit var textUpdateState: TextView
    private lateinit var textPath: TextView
    private lateinit var textFilesHint: TextView
    private lateinit var textLog: TextView
    private lateinit var imgQr: ImageView
    private lateinit var listScan: LinearLayout
    private lateinit var listFiles: LinearLayout
    private lateinit var scrollScan: ScrollView
    private lateinit var scrollFiles: ScrollView
    private lateinit var scrollLog: ScrollView
    private lateinit var panelSettings: View
    private lateinit var panelScan: View
    private lateinit var panelFiles: View
    private lateinit var panelPush: View

    private val entries = ArrayList<File>()

    @Volatile
    private var targetAddress: String = DEFAULT_TARGET

    @Volatile
    private var adbReady = false

    @Volatile
    private var busy = false

    @Volatile
    private var scanning = false

    private var currentDir: File? = null
    private var pushDir: File? = null
    private var server: HttpFileServer? = null
    private lateinit var adbRunner: AdbRunner
    private lateinit var updateChecker: UpdateChecker
    private var pendingUri: Uri? = null
    private var currentTab = -1
    private val installSequence = AtomicInteger()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        setContentView(R.layout.activity_main)

        bindViews()
        adbRunner = AdbRunner(this, this)
        updateChecker = UpdateChecker { message -> log(message) }

        textUpdateState.text = getString(R.string.update_idle) + " v" + currentVersionName()
        wireNavigation()
        wireClicks()

        textLog.isFocusable = false
        targetAddress = Util.normalizeTarget(getSharedPreferences(PREF, 0).getString(KEY_TARGET, DEFAULT_TARGET))
            ?: DEFAULT_TARGET
        editTarget.setText(targetAddress)
        editTarget.clearFocus()

        log(getString(R.string.welcome))
        showTab(0)

        if (resources.configuration.screenWidthDp < 600) {
            btnTabScan.setText(R.string.tab_scan_short)
            btnTabFiles.setText(R.string.tab_files_short)
            btnTabPush.setText(R.string.tab_push_short)
            btnTabSettings.textSize = 17.0f
            btnTabScan.textSize = 17.0f
            btnTabFiles.textSize = 17.0f
            btnTabPush.textSize = 17.0f
        }

        hardenFocus()
        ensurePushDir()
        handleIntent(intent)
    }

    private fun bindViews() {
        btnTabSettings = findViewById(R.id.btnTabSettings)
        btnTabScan = findViewById(R.id.btnTabScan)
        btnTabFiles = findViewById(R.id.btnTabFiles)
        btnTabPush = findViewById(R.id.btnTabPush)
        btnScan = findViewById(R.id.btnScan)
        btnGetAdb = findViewById(R.id.btnGetAdb)
        btnCheckUpdate = findViewById(R.id.btnCheckUpdate)
        btnManualConnect = findViewById(R.id.btnManualConnect)
        btnPair = findViewById(R.id.btnPair)
        editTarget = findViewById(R.id.editTarget)
        editScanPort = findViewById(R.id.editScanPort)
        editManualTarget = findViewById(R.id.editManualTarget)
        editPairTarget = findViewById(R.id.editPairTarget)
        editPairCode = findViewById(R.id.editPairCode)
        textAdbState = findViewById(R.id.textAdbState)
        textScanState = findViewById(R.id.textScanState)
        textPushUrl = findViewById(R.id.textPushUrl)
        textPushState = findViewById(R.id.textPushState)
        textUpdateState = findViewById(R.id.textUpdateState)
        textPath = findViewById(R.id.textPath)
        textFilesHint = findViewById(R.id.textFilesHint)
        textLog = findViewById(R.id.textLog)
        imgQr = findViewById(R.id.imgQr)
        listScan = findViewById(R.id.listScan)
        listFiles = findViewById(R.id.listFiles)
        scrollScan = findViewById(R.id.scrollScan)
        scrollFiles = findViewById(R.id.scrollFiles)
        scrollLog = findViewById(R.id.scrollLog)
        panelSettings = findViewById(R.id.panelSettings)
        panelScan = findViewById(R.id.panelScan)
        panelFiles = findViewById(R.id.panelFiles)
        panelPush = findViewById(R.id.panelPush)
    }

    /** 遥控器上下键的焦点链。 */
    private fun wireNavigation() {
        navVertical(editTarget, btnTabSettings, btnGetAdb)
        navVertical(btnGetAdb, btnTabSettings, btnCheckUpdate)
        navVertical(btnCheckUpdate, btnTabSettings, null)
        navVertical(btnScan, btnTabScan, null)
        navVertical(editScanPort, btnTabScan, btnScan)
        navVertical(editManualTarget, btnTabScan, btnManualConnect)
        navVertical(btnManualConnect, btnTabScan, null)
        navVertical(editPairTarget, btnTabSettings, btnPair)
        navVertical(editPairCode, btnTabSettings, btnPair)
        navVertical(btnPair, btnTabSettings, null)

        btnGetAdb.post { btnGetAdb.requestFocus() }

        tabDownToPanel(btnTabSettings, 0)
        tabDownToPanel(btnTabScan, 1)
        tabDownToPanel(btnTabFiles, 2)
        tabDownToPanel(btnTabPush, 3)
    }

    private fun wireClicks() {
        btnTabSettings.setOnClickListener { showTab(0) }
        btnTabScan.setOnClickListener { showTab(1) }
        btnTabFiles.setOnClickListener { showTab(2) }
        btnTabPush.setOnClickListener { showTab(3) }
        btnCheckUpdate.setOnClickListener { checkUpdate() }
        btnManualConnect.setOnClickListener { manualConnect() }
        btnPair.setOnClickListener { pairWireless() }
        btnScan.setOnClickListener { startLanScan() }
        btnGetAdb.setOnClickListener { requestAdbPermission() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onPause() {
        super.onPause()
        saveTarget(editTarget.text.toString())
    }

    override fun onDestroy() {
        super.onDestroy()
        server?.stop()
    }

    // ------------------------------------------------------------------ 页签

    private fun showTab(tab: Int) {
        if (currentTab == tab && tab >= 0) return
        currentTab = tab
        panelSettings.visibility = if (tab == 0) View.VISIBLE else View.GONE
        panelScan.visibility = if (tab == 1) View.VISIBLE else View.GONE
        panelFiles.visibility = if (tab == 2) View.VISIBLE else View.GONE
        panelPush.visibility = if (tab == 3) View.VISIBLE else View.GONE
        btnTabSettings.isSelected = tab == 0
        btnTabScan.isSelected = tab == 1
        btnTabFiles.isSelected = tab == 2
        btnTabPush.isSelected = tab == 3

        when (tab) {
            0 -> btnGetAdb.requestFocus()
            1 -> btnScan.requestFocus()
            2 -> if (ensureStoragePermission()) {
                loadDir(currentDir ?: Environment.getExternalStorageDirectory())
            }
            else -> {
                startPushServer()
                btnTabPush.requestFocus()
            }
        }
    }

    private fun navVertical(view: View?, up: View?, down: View?) {
        if (view == null) return
        view.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) {
                false
            } else if (keyCode == KeyEvent.KEYCODE_DPAD_UP && up != null) {
                up.requestFocus()
                true
            } else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && down != null) {
                down.requestFocus()
                true
            } else {
                false
            }
        }
    }

    private fun upToTab(view: View?, tab: View?) {
        navVertical(view, tab, null)
    }

    private fun tabDownToPanel(view: View?, tab: Int) {
        if (view == null) return
        view.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && event.action == KeyEvent.ACTION_DOWN) {
                if (currentTab != tab) {
                    showTab(tab)
                    true
                } else {
                    val first = firstFocusInPanel(tab)
                    if (first != null) {
                        first.requestFocus()
                        true
                    } else {
                        false
                    }
                }
            } else {
                false
            }
        }
    }

    private fun firstFocusInPanel(tab: Int): View? = when {
        tab == 0 -> editTarget
        tab == 1 -> btnScan
        tab == 2 && listFiles.childCount > 0 -> listFiles.getChildAt(0)
        else -> null
    }

    private fun hardenFocus() {
        scrollLog.isFocusable = false
        scrollLog.isFocusableInTouchMode = false
        val containers = arrayOf(panelSettings, panelScan, panelFiles, panelPush, scrollScan, scrollFiles)
        for (view in containers) {
            view.isFocusable = false
            view.isFocusableInTouchMode = false
        }
        ensureInitialFocus()
    }

    private fun ensureInitialFocus() {
        btnGetAdb.post {
            val focus = currentFocus
            if (focus == null || focus === scrollLog) {
                btnGetAdb.requestFocus()
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            ensureInitialFocus()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && currentTab >= 0) {
            val focus = currentFocus
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (focus === editTarget || focus === btnGetAdb || focus === btnCheckUpdate ||
                        focus === btnScan || focus === scrollLog
                    ) {
                        val tab = tabAt(currentTab)
                        if (tab != null) {
                            tab.requestFocus()
                            return true
                        }
                    }
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (focus == null || focus === scrollLog) {
                        val first = firstFocusInPanel(currentTab)
                        if (first != null) {
                            first.requestFocus()
                            return true
                        }
                    }
                    if (focus === editTarget) {
                        btnGetAdb.requestFocus()
                        return true
                    }
                    if (focus === btnGetAdb) {
                        btnCheckUpdate.requestFocus()
                        return true
                    }
                    if (focus === btnCheckUpdate) {
                        editTarget.requestFocus()
                        return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun tabAt(tab: Int): View? = when (tab) {
        0 -> btnTabSettings
        1 -> btnTabScan
        2 -> btnTabFiles
        else -> btnTabPush
    }

    // ------------------------------------------------------------------ 更新

    private fun currentVersionCode(): Int = try {
        packageManager.getPackageInfo(packageName, 0).versionCode
    } catch (e: Exception) {
        0
    }

    private fun currentVersionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
    } catch (e: Exception) {
        "?"
    }

    private fun checkUpdate() {
        if (busy) return
        setBusy(true)
        setUpdateState(getString(R.string.update_checking), COLOR_GRAY)
        log("检查更新 ...")
        Thread {
            try {
                val info = updateChecker.findLatest()
                if (info == null || !info.hasDownload()) {
                    setUpdateState(getString(R.string.update_failed), COLOR_RED)
                    return@Thread
                }
                val current = currentVersionName()
                if (!Util.isNewer(info.versionName, current)) {
                    setUpdateState(getString(R.string.update_is_latest) + "（v" + current + "）", COLOR_GREEN)
                    log("已是最新版本 v" + current + "（远端 v" + info.versionName + "）。")
                    return@Thread
                }
                log("发现新版本 v" + info.versionName + "（当前 v" + current + "），开始下载 ...")
                setUpdateState(getString(R.string.update_found), COLOR_AMBER)

                var lastPercent = -1
                val apk = updateChecker.download(info.apkUrl, newInstallCacheFile("update")) { percent, received, _ ->
                    // 与原版一致：总长未知时显示“已下载 N KB”，可知时每 5% 刷新一次
                    if (percent == lastPercent) return@download
                    if (percent >= 0 && percent % 5 != 0) return@download
                    val text = if (percent >= 0) "下载中 $percent%" else "已下载 " + (received / 1024) + " KB"
                    setUpdateState(text, COLOR_AMBER)
                    lastPercent = percent
                }
                log("下载完成：" + (apk.length() / 1024) + " KB")
                if (verifyDownloadedApk(apk)) {
                    setUpdateState("下载完成，请在系统界面点「安装」（v" + info.versionName + "）", COLOR_GREEN)
                    launchInstaller(apk)
                } else {
                    apk.delete()
                    setUpdateState("下载的安装包校验未通过，已丢弃", COLOR_RED)
                }
            } catch (e: Exception) {
                setUpdateState(getString(R.string.update_failed), COLOR_RED)
                log("检查更新失败: " + Util.describe(e))
            } finally {
                setBusy(false)
            }
        }.start()
    }

    /** 只接受「包名一致 + 版本号更高」的安装包，防止被投毒。 */
    private fun verifyDownloadedApk(file: File): Boolean = try {
        val info = packageManager.getPackageArchiveInfo(file.absolutePath, 0)
        when {
            info == null -> {
                log("下载的包无法解析，已丢弃。")
                false
            }
            packageName != info.packageName -> {
                log("下载的包不属于本应用（" + info.packageName + "），已丢弃。")
                false
            }
            info.versionCode <= currentVersionCode() -> {
                log("下载的包不比当前版本新（" + info.versionCode + "），已丢弃。")
                false
            }
            else -> {
                log("已校验安装包：v" + info.versionName + "（code " + info.versionCode + "）")
                true
            }
        }
    } catch (e: Exception) {
        log("校验安装包失败: " + Util.describe(e))
        false
    }

    private fun launchInstaller(file: File) {
        runOnUiThread {
            toast("请在系统界面点「安装」")
            try {
                val intent = Intent(Intent.ACTION_VIEW)
                intent.setDataAndType(ApkProvider.uriFor(file), APK_MIME)
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                startActivity(intent)
            } catch (e: Exception) {
                log("无法打开系统安装器: " + Util.describe(e))
                setUpdateState("无法打开系统安装器，可手动安装 " + file.absolutePath, COLOR_RED)
            }
        }
    }

    private fun setUpdateState(text: String, color: Int) {
        runOnUiThread {
            textUpdateState.setTextColor(color)
            textUpdateState.text = text
        }
    }

    // ------------------------------------------------------------------ 扫描

    /** 扫描页端口输入框的值，非法时回落到 5555。 */
    fun scanPort(): Int {
        return try {
            val text = editScanPort.text.toString().trim()
            if (text.isEmpty()) return DEFAULT_PORT
            val port = text.toInt()
            if (port <= 0 || port >= 65536) DEFAULT_PORT else port
        } catch (e: Exception) {
            DEFAULT_PORT
        }
    }

    private fun startLanScan() {
        if (scanning) return
        val localIp = HttpFileServer.localIpv4()
        if (localIp == null) {
            textScanState.text = "本机未连接网络，无法扫描"
            return
        }
        val prefix = LanScanner.subnetPrefix(localIp)
        if (prefix == null) {
            textScanState.text = "无法识别网段：$localIp"
            return
        }
        val port = scanPort()
        scanning = true
        listScan.removeAllViews()
        btnScan.isEnabled = false
        textScanState.text = "正在扫描 " + prefix + "1-254 的 " + port + " 端口 …"
        log("开始扫描网段 " + prefix + "0/24 的 " + port + " 端口")

        Thread {
            LanScanner.scanSubnet(
                prefix, port, java.util.concurrent.atomic.AtomicBoolean(true), 32,
                object : LanScanner.PortListener {
                    override fun onFound(host: String, foundPort: Int) {
                        runOnUiThread { addScanRow(host, foundPort) }
                    }

                    override fun onProgress(done: Int, found: Int) {
                        runOnUiThread {
                            textScanState.text = "正在扫描 $port 端口 … $done/254，已发现 $found 台"
                        }
                    }
                }
            )

            scanning = false
            runOnUiThread {
                btnScan.isEnabled = true
                btnScan.text = "重新扫描"
                if (listScan.childCount == 0) {
                    textScanState.text = "没有发现设备。请确认目标已开「网络调试」，且与本机同一网段"
                    log("扫描完成，没有发现设备")
                    return@runOnUiThread
                }
                textScanState.text = "扫描完成，发现 " + listScan.childCount + " 台设备，选中后按确定即连接"
                log("扫描完成，发现 " + listScan.childCount + " 台设备")
            }
        }.start()
    }

    private fun addScanRow(host: String, port: Int) {
        val row = TextView(this)
        row.text = "$host:$port"
        row.textSize = 16.0f
        row.setTextColor(COLOR_TEXT)
        row.setBackgroundResource(R.drawable.btn_bg)
        val padding = dp(12)
        row.setPadding(padding, padding, padding, padding)
        val params = LinearLayout.LayoutParams(-1, -2)
        params.topMargin = dp(8)
        row.isFocusable = true
        row.isFocusableInTouchMode = true
        row.isClickable = true
        row.setOnClickListener { connectScanned(host, port) }
        row.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_UP) {
                false
            } else if (keyCode != KeyEvent.KEYCODE_DPAD_CENTER && keyCode != KeyEvent.KEYCODE_ENTER &&
                keyCode != KeyEvent.KEYCODE_NUMPAD_ENTER
            ) {
                false
            } else {
                connectScanned(host, port)
                true
            }
        }
        listScan.addView(row, params)
        if (listScan.childCount == 1) {
            upToTab(row, btnTabScan)
            row.requestFocus()
        }
    }

    private fun connectScanned(host: String, port: Int) {
        if (busy) return
        val target = "$host:$port"
        targetAddress = target
        editTarget.setText(target)
        saveTarget(target)
        setBusy(true)
        toast("正在连接 $target")
        log("连接 $target ...")
        Thread {
            try {
                val ready = adbRunner.ensureAdbConnection(target)
                adbReady = ready
                if (ready) {
                    setAdbState(getString(R.string.adb_state_ready) + "（" + target + "）", COLOR_GREEN)
                    log("已连接 $target，可以到「文件目录」选 APK 安装到这台设备。")
                    toast("已连接 $target")
                    runOnUiThread { showTab(2) }
                } else {
                    setAdbState(getString(R.string.adb_state_fail), COLOR_RED)
                    log("连接 $target 失败：需要在该设备上点“允许 USB 调试”。")
                    toast("连接失败，需在设备上允许调试")
                }
            } catch (e: Exception) {
                log("连接出错: " + Util.describe(e))
            } finally {
                setBusy(false)
            }
        }.start()
    }

    private fun manualConnect() {
        if (busy) return
        var text = editManualTarget.text.toString().trim()
        var port = scanPort()
        val lastColon = text.lastIndexOf(':')
        if (lastColon > 0) {
            try {
                port = text.substring(lastColon + 1).trim().toInt()
                text = text.substring(0, lastColon)
            } catch (e: Exception) {
                log("端口格式不对：$text")
                return
            }
        }
        val host = text.trim()
        if (host.isEmpty()) {
            toast("请先填写电视的 IP:端口")
        } else {
            connectScanned(host, port)
        }
    }

    // ------------------------------------------------------- 无线调试配对

    private fun pairWireless() {
        if (busy) return
        val pairTarget = editPairTarget.text.toString().trim()
        val pairCode = editPairCode.text.toString().trim()
        if (pairTarget.isEmpty() || pairCode.isEmpty()) {
            toast("请填写配对地址和 6 位配对码")
            return
        }
        setBusy(true)
        log("配对无线调试 $pairTarget ...")
        Thread {
            try {
                if (adbRunner.adbBinary()?.exists() != true) {
                    adbRunner.ensureAdb()
                }
                adbRunner.run("start-server")
                // Android 11+ 的 adb pair 从 stdin 读配对码；老版本可能只支持命令行参数
                var result = adbRunner.runWithInput("$pairCode\n", "pair", pairTarget)
                var output = result.output
                var lower = output.lowercase(Locale.US)
                if (!lower.contains("successfully paired") && lower.contains("usage")) {
                    log("该 adb 不接受 stdin 配对码，改用命令行参数重试 ...")
                    result = adbRunner.run("pair", pairTarget, pairCode)
                    output = result.output
                    lower = output.lowercase(Locale.US)
                }
                if (!lower.contains("successfully paired")) {
                    log("配对未成功：" + output.trim())
                    toast("配对失败，请确认配对码没过期")
                    return@Thread
                }

                val colon = pairTarget.lastIndexOf(':')
                val host = if (colon > 0) pairTarget.substring(0, colon) else pairTarget
                log("配对成功。开始在本机探测 $host 的 adb 连接端口 ...")
                val connectedPort = autoConnectAfterPair(host)
                if (connectedPort > 0) {
                    val connected = "$host:$connectedPort"
                    targetAddress = connected
                    runOnUiThread {
                        editTarget.setText(connected)
                        saveTarget(connected)
                        setAdbState(getString(R.string.adb_state_ready) + "（" + connected + "）", COLOR_GREEN)
                        showTab(2)
                    }
                    log("已自动连上 $connected，可以到「文件目录」选 APK 安装了。")
                    toast("已连接 $connected")
                } else {
                    log("没自动找到连接端口。请把「无线调试」界面上「IP 地址和端口」里的端口填到")
                    log("扫描页下面的输入框（例如 $host:33321）点「连接」。")
                    runOnUiThread {
                        editManualTarget.setText("$host:")
                        editManualTarget.requestFocus()
                        showTab(1)
                    }
                    toast("配对成功，但需手动填连接端口")
                }
            } catch (e: Exception) {
                log("配对出错: " + Util.describe(e))
            } finally {
                setBusy(false)
            }
        }.start()
    }

    /** 配对成功后，扫描 30000-45999 的开放端口并逐个 adb connect，返回成功的端口。 */
    private fun autoConnectAfterPair(host: String): Int {
        log("探测端口 30000-45999（约 10-30 秒）...")
        val ports = LanScanner.findPairConnectPorts(host, 30000, 45999, 96, 220)
        log("发现 " + ports.size + " 个开放端口，逐个尝试 adb connect ...")
        for (port in ports) {
            val target = "$host:$port"
            adbRunner.run("connect", target)
            if (adbRunner.checkDeviceReady(target)) {
                return port
            }
        }
        return -1
    }

    // -------------------------------------------------------------- 推送文件

    private fun pushDir(): File {
        pushDir?.let { return it }
        val external = Environment.getExternalStorageDirectory() ?: File("/sdcard")
        val dir = File(external, PUSH_DIR_NAME)
        pushDir = dir
        return dir
    }

    private fun ensurePushDir() {
        if (!ensureStoragePermission()) return
        val dir = pushDir()
        if (!dir.exists() && !dir.mkdirs()) {
            log("创建推送目录失败：" + dir.absolutePath)
        } else if (dir.exists()) {
            log("推送接收目录：" + dir.absolutePath)
        }
    }

    private fun startPushServer() {
        if (!ensureStoragePermission()) return
        var current = server
        if (current == null) {
            current = HttpFileServer(pushDir(), PUSH_PORT) { message -> log(message) }
            server = current
        }
        if (!current.isRunning) {
            current.start()
        }
        updatePushUi()
    }

    private fun updatePushUi() {
        val localIp = HttpFileServer.localIpv4()
        if (localIp == null) {
            textPushUrl.text = "未连接网络"
            textPushState.text = "请先让电视连上 WiFi / 网线"
            imgQr.setImageBitmap(null)
            return
        }
        val current = server
        val port = current?.port ?: PUSH_PORT
        val url = "http://$localIp:$port"
        textPushUrl.text = url
        if (current?.isRunning == true) {
            textPushState.text = if (port == PUSH_PORT) {
                getString(R.string.push_state_on)
            } else {
                getString(R.string.push_state_on) + "（端口 " + PUSH_PORT + " 被占用，已改用 " + port + "）"
            }
        } else {
            textPushState.setText(R.string.push_state_off)
        }
        qrBitmap(url, 512)?.let { imgQr.setImageBitmap(it) }
    }

    /** 生成带 4 模块白边的二维码位图。 */
    private fun qrBitmap(text: String, targetSize: Int): Bitmap? = try {
        val pattern = QrPainter.create(text, targetSize)
        Bitmap.createBitmap(pattern.width, pattern.width, Bitmap.Config.ARGB_8888).apply {
            setPixels(pattern.argb, 0, pattern.width, 0, 0, pattern.width, pattern.width)
        }
    } catch (e: Exception) {
        log("生成二维码失败：" + Util.describe(e))
        null
    }

    // -------------------------------------------------------------- ADB 权限

    private fun requestAdbPermission() {
        if (busy) return
        val target = Util.normalizeTarget(editTarget.text.toString())
        if (target == null) {
            log("目标地址无效，请填写例如 127.0.0.1:5555")
            return
        }
        targetAddress = target
        editTarget.setText(target)
        saveTarget(target)
        setBusy(true)
        setAdbState(getString(R.string.adb_state_none), COLOR_AMBER)
        Thread {
            try {
                adbRunner.ensureAdb()
                val ready = adbRunner.ensureAdbConnection(target)
                adbReady = ready
                if (ready) {
                    setAdbState(getString(R.string.adb_state_ready) + "（" + target + "）", COLOR_GREEN)
                    log("已连接 $target，ADB 权限已获取，可以到「文件目录」选 APK 安装了。")
                } else {
                    setAdbState(getString(R.string.adb_state_fail), COLOR_RED)
                    log("仍未拿到 $target 的 ADB 权限。请在目标设备弹出「允许 USB 调试吗」时勾选“始终允许”，然后再点一次这个按钮。")
                }
            } catch (e: Exception) {
                adbReady = false
                setAdbState(getString(R.string.adb_state_fail), COLOR_RED)
                log("获取 $target 的 ADB 权限失败: " + Util.describe(e))
            } finally {
                setBusy(false)
            }
        }.start()
    }

    private fun ensureStoragePermission(): Boolean {
        if (Build.VERSION.SDK_INT < 23) return true
        val missing = ArrayList<String>()
        if (checkSelfPermission("android.permission.READ_EXTERNAL_STORAGE") != 0) {
            missing.add("android.permission.READ_EXTERNAL_STORAGE")
        }
        if (checkSelfPermission("android.permission.WRITE_EXTERNAL_STORAGE") != 0) {
            missing.add("android.permission.WRITE_EXTERNAL_STORAGE")
        }
        if (missing.isEmpty()) return true
        requestPermissions(missing.toTypedArray(), REQ_PICK_PERM)
        return false
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_STORAGE) {
            val uri = pendingUri
            pendingUri = null
            if (grantResults.isNotEmpty() && grantResults[0] == 0 && uri != null) {
                copyAndInstall(uri)
            } else {
                log("没有存储权限，无法读取该文件。")
            }
            return
        }
        if (requestCode != REQ_PICK_PERM) return
        if (grantResults.isNotEmpty() && grantResults[0] == 0) {
            ensurePushDir()
            when (currentTab) {
                2 -> loadDir(currentDir ?: Environment.getExternalStorageDirectory())
                3 -> startPushServer()
            }
            return
        }
        log("没有存储权限，无法浏览/接收文件；请在系统设置里给本应用授予存储权限。")
    }

    // -------------------------------------------------------------- 文件目录

    fun loadDir(dir: File?) {
        if (dir == null) {
            log("找不到存储目录。")
            return
        }
        val files = dir.listFiles()
        if (files == null) {
            log("无法读取目录: " + dir.absolutePath + "（已跳过）")
            return
        }
        currentDir = dir
        entries.clear()

        val directories = ArrayList<File>()
        val apks = ArrayList<File>()
        for (file in files) {
            val name = file.name
            if (name.startsWith(".")) continue
            if (file.isDirectory) {
                directories.add(file)
            } else if (isInstallableName(name)) {
                apks.add(file)
            }
        }
        directories.sortWith(NAME_ORDER)
        apks.sortWith(NAME_ORDER)

        val parent = dir.parentFile
        if (parent != null) {
            entries.add(parent)
        }
        entries.addAll(directories)
        entries.addAll(apks)

        listFiles.removeAllViews()
        textPath.text = dir.absolutePath + "    （APK " + apks.size + " 个）"
        if (parent != null) {
            addRow("‹ 上级目录")
        }
        for (directory in directories) {
            addRow("[目录] " + directory.name)
        }
        for (apk in apks) {
            addRow(installableLabel(apk) + apk.name + "（" + Util.humanSize(apk.length()) + "）")
        }
        if (entries.isEmpty()) {
            addRow("（空目录）")
        }
        if (listFiles.childCount > 0) {
            listFiles.getChildAt(0).requestFocus()
        }
        scrollFiles.scrollTo(0, 0)
    }

    private fun addRow(text: String) {
        val index = listFiles.childCount
        val row = TextView(this)
        row.text = text
        row.textSize = 16.0f
        row.setTextColor(COLOR_TEXT)
        row.setBackgroundResource(R.drawable.btn_bg)
        val padding = dp(12)
        row.setPadding(padding, padding, padding, padding)
        val params = LinearLayout.LayoutParams(-1, -2)
        params.topMargin = dp(8)
        row.isFocusable = true
        row.isFocusableInTouchMode = true
        row.isClickable = true
        row.setOnClickListener { onRowClick(index) }
        row.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_UP) {
                false
            } else if (keyCode != KeyEvent.KEYCODE_DPAD_CENTER && keyCode != KeyEvent.KEYCODE_ENTER &&
                keyCode != KeyEvent.KEYCODE_NUMPAD_ENTER
            ) {
                false
            } else {
                onRowClick(index)
                true
            }
        }
        if (listFiles.childCount == 0) {
            upToTab(row, btnTabFiles)
        }
        listFiles.addView(row, params)
    }

    private fun onRowClick(index: Int) {
        if (busy || index < 0 || index >= entries.size) return
        val file = entries[index]
        if (file.isDirectory) {
            loadDir(file)
        } else {
            installFile(file)
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    // ------------------------------------------------------------------ 安装

    fun installFile(file: File?) {
        if (busy) return
        if (file == null || !file.isFile) {
            log("文件不存在：" + (file?.absolutePath ?: "null"))
            return
        }
        setBusy(true)
        log("准备安装: " + file.name + "（" + Util.humanSize(file.length()) + "）")
        toast("开始安装: " + file.name)
        Thread {
            try {
                var target = Util.normalizeTarget(editTarget.text.toString())
                if (target == null) {
                    target = targetAddress.ifEmpty { DEFAULT_TARGET }
                }
                if (!adbReady) {
                    if (!adbRunner.ensureAdbConnection(target)) {
                        adbReady = false
                        setAdbState(getString(R.string.adb_state_fail), COLOR_RED)
                        log("ADB 权限不足（adbd 未授权），改用系统安装器安装。")
                        installWithSystemInstaller(file)
                        return@Thread
                    }
                    adbReady = true
                    setAdbState(getString(R.string.adb_state_ready), COLOR_GREEN)
                }
                log("开始安装 " + file.name + " ...")
                val result = adbRunner.run("-s", target, "install", "-r", "-d", file.absolutePath)
                if (result.code == 0 && !result.output.contains("Failure")) {
                    log(getString(R.string.install_ok) + " " + file.name)
                    toast("安装完成: " + file.name)
                } else {
                    log(getString(R.string.install_fail, result.code))
                    toast("安装失败，请看下方日志")
                    explainInstallFailure(result.output)
                    val lower = result.output.lowercase(Locale.US)
                    if (lower.contains("unauthorized") || lower.contains("device offline") ||
                        lower.contains("no devices") || lower.contains("error: closed") ||
                        lower.contains("device not found")
                    ) {
                        log("ADB 通道不可用，改用系统安装器安装。")
                        installWithSystemInstaller(file)
                    }
                }
            } catch (e: Exception) {
                log("安装出错: " + Util.describe(e))
            } finally {
                setBusy(false)
            }
        }.start()
    }

    /** 把 adb install 的常见错误翻译成中文提示。 */
    private fun explainInstallFailure(output: String) {
        when {
            output.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE") ->
                log("签名不一致：请先在电视上卸载旧版本，或使用同签名的 APK。")
            output.contains("INSTALL_FAILED_INSUFFICIENT_STORAGE") -> log("电视存储空间不足。")
            output.contains("INSTALL_FAILED_OLDER_SDK") -> log("APK 要求更高的 Android 版本。")
            output.contains("INSTALL_PARSE_FAILED") -> log("APK 解析失败，文件可能不完整或已损坏。")
            output.contains("INSTALL_FAILED_TEST_ONLY") -> log("该 APK 标记为 test-only，需加 -t 参数才能安装。")
        }
    }

    /** ADB 通道不可用时的兜底：拷到缓存，用系统安装器安装。 */
    private fun installWithSystemInstaller(file: File) {
        Thread {
            // 每次都用新的缓存文件名：系统安装器会按路径缓存解析结果，
            // 一直写同一个 install.apk 会导致第二次点其它 APK 时仍显示上一个包。
            val target = newInstallCacheFile("install")
            cleanupOldCacheApks(target)
            try {
                FileInputStream(file).use { input -> AdbRunner.copyStream(input, target) }
            } catch (e: Exception) {
                log("复制 APK 到缓存失败: " + Util.describe(e))
                target.delete()
                return@Thread
            }
            log("改用系统安装器（无需 ADB）。若提示“安装未知应用”，请允许本应用安装应用。")
            runOnUiThread {
                toast("请在系统界面点“安装”")
                try {
                    val intent = Intent(Intent.ACTION_VIEW)
                    intent.setDataAndType(ApkProvider.uriFor(target), APK_MIME)
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    startActivity(intent)
                } catch (e: Exception) {
                    log("无法打开系统安装器: " + Util.describe(e))
                }
            }
        }.start()
    }

    // -------------------------------------------------------------- Intent

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        var data = intent.data
        if (data == null && Intent.ACTION_SEND == intent.action) {
            @Suppress("DEPRECATION")
            data = intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
        if (data == null) return
        if ("file" == data.scheme && Build.VERSION.SDK_INT >= 23 &&
            checkSelfPermission("android.permission.READ_EXTERNAL_STORAGE") != 0
        ) {
            pendingUri = data
            requestPermissions(arrayOf("android.permission.READ_EXTERNAL_STORAGE"), REQ_STORAGE)
        } else {
            copyAndInstall(data)
        }
    }

    /** 把外部传入的 APK（file:// 或 content://）拷到缓存再安装。 */
    private fun copyAndInstall(uri: Uri) {
        if (busy) return
        setBusy(true)
        log("正在读取 APK ...")
        Thread {
            val target = newInstallCacheFile("install")
            cleanupOldCacheApks(target)
            var input: InputStream? = null
            var displayName = target.name
            try {
                if ("file" == uri.scheme) {
                    val path = uri.path ?: throw IOException("无法读取文件路径")
                    input = FileInputStream(File(path))
                    val last = uri.lastPathSegment
                    if (!last.isNullOrEmpty()) {
                        displayName = last
                    }
                } else {
                    input = contentResolver.openInputStream(uri)
                    contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                        val column = cursor.getColumnIndex("_display_name")
                        if (cursor.moveToFirst() && column >= 0 && !cursor.isNull(column)) {
                            val name = cursor.getString(column)
                            if (!name.isNullOrEmpty()) {
                                displayName = name
                            }
                        }
                    }
                }
                val source = input ?: throw IOException("openInputStream returned null")
                source.use { ins ->
                    FileOutputStream(target).use { out ->
                        val buffer = ByteArray(131072)
                        while (true) {
                            val read = ins.read(buffer)
                            if (read == -1) break
                            out.write(buffer, 0, read)
                        }
                        out.flush()
                    }
                }
                log("已读取: " + displayName + "（" + Util.humanSize(target.length()) + "）")
                setBusy(false)
                installFile(target)
                return@Thread
            } catch (e: Exception) {
                log("读取 APK 失败: " + Util.describe(e))
            } finally {
                closeQuietly(input)
            }
            setBusy(false)
        }.start()
    }

    /**
     * 生成一个本次安装/更新专用的缓存 APK 路径（形如 install_1728000000000_1.apk）。
     *
     * 为什么要唯一：把不同的 APK 反复写到同一个路径，系统安装器会复用上一次的解析结果，
     * 导致第二次点别的 APK 时界面/安装的仍是上一个包。
     */
    fun newInstallCacheFile(prefix: String): File {
        val seq = installSequence.incrementAndGet()
        var file = File(cacheDir, prefix + "_" + System.currentTimeMillis() + "_" + seq + ".apk")
        var retry = 0
        while (file.exists() && retry < 100) {
            retry++
            file = File(cacheDir, prefix + "_" + System.currentTimeMillis() + "_" + seq + "_" + retry + ".apk")
        }
        return file
    }

    /** 清掉旧的缓存 APK，只保留当前这一次用的。 */
    fun cleanupOldCacheApks(keep: File?) {
        val files = cacheDir?.listFiles() ?: return
        val keepName = keep?.name ?: ""
        for (file in files) {
            val name = file.name
            if (name == keepName) continue
            if ((name.startsWith("install") || name.startsWith("update")) && name.endsWith(".apk")) {
                file.delete()
            }
        }
    }

    // -------------------------------------------------------------- 界面辅助

    private fun saveTarget(target: String) {
        getSharedPreferences(PREF, 0).edit().putString(KEY_TARGET, target).apply()
    }

    private fun setAdbState(text: String, color: Int) {
        runOnUiThread {
            textAdbState.text = text
            textAdbState.setTextColor(color)
        }
    }

    private fun setBusy(value: Boolean) {
        runOnUiThread {
            busy = value
            btnTabSettings.isEnabled = !value
            btnTabScan.isEnabled = !value
            btnTabFiles.isEnabled = !value
            btnTabPush.isEnabled = !value
            btnScan.isEnabled = !value && !scanning
            btnGetAdb.isEnabled = !value
            editTarget.isEnabled = !value
            for (i in 0 until listFiles.childCount) {
                listFiles.getChildAt(i).isEnabled = !value
            }
        }
    }

    /** 写日志：最多保留约 3 万字符，超出裁到 2.5 万。 */
    override fun log(message: String) {
        runOnUiThread {
            if (textLog.length() > 30000) {
                val text = textLog.text
                textLog.setText(text.subSequence(text.length - 25000, text.length))
            }
            textLog.append(message)
            textLog.append("\n")
            scrollLog.post { scrollLog.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun toast(message: String) {
        runOnUiThread {
            Toast.makeText(this@MainActivity, message, Toast.LENGTH_SHORT).show()
        }
    }

    override fun string(resId: Int): String = getString(resId)

    companion object {
        private const val DEFAULT_TARGET = "127.0.0.1:5555"

        /** 推送文件落在外部存储的目录名。 */
        private const val PUSH_DIR_NAME = "AdbInstaller"
        private const val PREF = "settings"
        private const val KEY_TARGET = "target"
        private const val PUSH_PORT = 56789
        private const val DEFAULT_PORT = 5555
        private const val REQ_STORAGE = 1002
        private const val REQ_PICK_PERM = 1003
        private const val APK_MIME = "application/vnd.android.package-archive"

        /** 状态色。 */
        private val COLOR_AMBER = 0xFFF5A623.toInt()
        private val COLOR_GREEN = 0xFF4CAF50.toInt()
        private val COLOR_RED = 0xFFF44336.toInt()
        private val COLOR_GRAY = 0xFF9AA7B0.toInt()
        private val COLOR_TEXT = 0xFFE8EAED.toInt()

        private val NAME_ORDER = Comparator<File> { left, right ->
            left.name.compareTo(right.name, ignoreCase = true)
        }

        /**
         * 哪些文件算「可安装」：正常的 .apk，以及以 .1 结尾的（典型 xxx.apk.1，
         * 分卷下载或被下载器改名），内容和 APK 一样，adb install 可以直接装。
         */
        @JvmStatic
        fun isInstallableName(name: String): Boolean {
            val lower = name.lowercase(Locale.US)
            return lower.endsWith(".apk") || lower.endsWith(".1")
        }

        /** 列表里给可安装文件加的前缀标签。 */
        @JvmStatic
        fun installableLabel(file: File): String =
            if (file.name.lowercase(Locale.US).endsWith(".1")) "[APK.1] " else "[APK] "

        private fun closeQuietly(closeable: Closeable?) {
            try {
                closeable?.close()
            } catch (ignored: Exception) {
            }
        }
    }
}
