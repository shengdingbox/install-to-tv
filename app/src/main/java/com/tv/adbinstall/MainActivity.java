package com.tv.adbinstall;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 「隔空装」主界面：4 个页签（设置 / 搜索设备 / 文件目录 / 推送文件），
 * 内置 adb 二进制，通过 adb install 把 APK 装到本机或同一局域网的另一台设备。
 *
 * 本类只做界面与流程编排；adb 执行、局域网探测、更新检查、传文件服务分别由
 * {@link AdbRunner}、{@link LanScanner}、{@link UpdateChecker}、{@link HttpFileServer} 完成。
 */
public class MainActivity extends Activity implements AdbRunner.Host {

    private static final String DEFAULT_TARGET = "127.0.0.1:5555";
    /** 推送文件落在外部存储的目录名。 */
    private static final String PUSH_DIR_NAME = "AdbInstaller";
    private static final String PREF = "settings";
    private static final String KEY_TARGET = "target";
    private static final int PUSH_PORT = 56789;
    private static final int REQ_STORAGE = 1002;
    private static final int REQ_PICK_PERM = 1003;

    /** 状态色，与原版一致的 ARGB 值。 */
    private static final int COLOR_AMBER = 0xFFF5A623;
    private static final int COLOR_GREEN = 0xFF4CAF50;
    private static final int COLOR_RED = 0xFFF44336;
    private static final int COLOR_GRAY = 0xFF9AA7B0;
    private static final int COLOR_TEXT = 0xFFE8EAED;

    private static final Comparator<File> NAME_ORDER = new Comparator<File>() {
        @Override
        public int compare(File left, File right) {
            return left.getName().compareToIgnoreCase(right.getName());
        }
    };

    private Button btnTabSettings;
    private Button btnTabScan;
    private Button btnTabFiles;
    private Button btnTabPush;
    private Button btnScan;
    private Button btnGetAdb;
    private Button btnCheckUpdate;
    private Button btnManualConnect;
    private Button btnPair;
    private EditText editTarget;
    private EditText editScanPort;
    private EditText editManualTarget;
    private EditText editPairTarget;
    private EditText editPairCode;
    private TextView textAdbState;
    private TextView textScanState;
    private TextView textPushUrl;
    private TextView textPushState;
    private TextView textUpdateState;
    private TextView textPath;
    private TextView textFilesHint;
    private TextView textLog;
    private ImageView imgQr;
    private LinearLayout listScan;
    private LinearLayout listFiles;
    private ScrollView scrollScan;
    private ScrollView scrollFiles;
    private ScrollView scrollLog;
    private View panelSettings;
    private View panelScan;
    private View panelFiles;
    private View panelPush;

    private final List<File> entries = new ArrayList<>();
    private volatile String mTarget = DEFAULT_TARGET;
    private volatile boolean adbReady;
    private volatile boolean busy;
    private volatile boolean scanning;
    private File currentDir;
    private File pushDir;
    private HttpFileServer server;
    private AdbRunner adbRunner;
    private UpdateChecker updateChecker;
    private Uri pendingUri;
    private int currentTab = -1;
    private final java.util.concurrent.atomic.AtomicInteger installSequence = new java.util.concurrent.atomic.AtomicInteger();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        setContentView(R.layout.activity_main);

        bindViews();
        adbRunner = new AdbRunner(this, this);
        updateChecker = new UpdateChecker(new UpdateChecker.Logger() {
            @Override
            public void log(String message) {
                MainActivity.this.log(message);
            }
        });

        textUpdateState.setText(getString(R.string.update_idle) + " v" + currentVersionName());
        wireNavigation();
        wireClicks();

        textLog.setFocusable(false);
        mTarget = Util.normalizeTarget(getSharedPreferences(PREF, 0).getString(KEY_TARGET, DEFAULT_TARGET));
        if (mTarget == null) {
            mTarget = DEFAULT_TARGET;
        }
        editTarget.setText(mTarget);
        editTarget.clearFocus();

        log(getString(R.string.welcome));
        showTab(0);

        if (getResources().getConfiguration().screenWidthDp < 600) {
            btnTabScan.setText(R.string.tab_scan_short);
            btnTabFiles.setText(R.string.tab_files_short);
            btnTabPush.setText(R.string.tab_push_short);
            btnTabSettings.setTextSize(17.0f);
            btnTabScan.setTextSize(17.0f);
            btnTabFiles.setTextSize(17.0f);
            btnTabPush.setTextSize(17.0f);
        }

        hardenFocus();
        ensurePushDir();
        handleIntent(getIntent());
    }

    private void bindViews() {
        btnTabSettings = (Button) findViewById(R.id.btnTabSettings);
        btnTabScan = (Button) findViewById(R.id.btnTabScan);
        btnTabFiles = (Button) findViewById(R.id.btnTabFiles);
        btnTabPush = (Button) findViewById(R.id.btnTabPush);
        btnScan = (Button) findViewById(R.id.btnScan);
        btnGetAdb = (Button) findViewById(R.id.btnGetAdb);
        btnCheckUpdate = (Button) findViewById(R.id.btnCheckUpdate);
        btnManualConnect = (Button) findViewById(R.id.btnManualConnect);
        btnPair = (Button) findViewById(R.id.btnPair);
        editTarget = (EditText) findViewById(R.id.editTarget);
        editScanPort = (EditText) findViewById(R.id.editScanPort);
        editManualTarget = (EditText) findViewById(R.id.editManualTarget);
        editPairTarget = (EditText) findViewById(R.id.editPairTarget);
        editPairCode = (EditText) findViewById(R.id.editPairCode);
        textAdbState = (TextView) findViewById(R.id.textAdbState);
        textScanState = (TextView) findViewById(R.id.textScanState);
        textPushUrl = (TextView) findViewById(R.id.textPushUrl);
        textPushState = (TextView) findViewById(R.id.textPushState);
        textUpdateState = (TextView) findViewById(R.id.textUpdateState);
        textPath = (TextView) findViewById(R.id.textPath);
        textFilesHint = (TextView) findViewById(R.id.textFilesHint);
        textLog = (TextView) findViewById(R.id.textLog);
        imgQr = (ImageView) findViewById(R.id.imgQr);
        listScan = (LinearLayout) findViewById(R.id.listScan);
        listFiles = (LinearLayout) findViewById(R.id.listFiles);
        scrollScan = (ScrollView) findViewById(R.id.scrollScan);
        scrollFiles = (ScrollView) findViewById(R.id.scrollFiles);
        scrollLog = (ScrollView) findViewById(R.id.scrollLog);
        panelSettings = findViewById(R.id.panelSettings);
        panelScan = findViewById(R.id.panelScan);
        panelFiles = findViewById(R.id.panelFiles);
        panelPush = findViewById(R.id.panelPush);
    }

    /** 遥控器上下键的焦点链，与原版一致。 */
    private void wireNavigation() {
        navVertical(editTarget, btnTabSettings, btnGetAdb);
        navVertical(btnGetAdb, btnTabSettings, btnCheckUpdate);
        navVertical(btnCheckUpdate, btnTabSettings, null);
        navVertical(btnScan, btnTabScan, null);
        navVertical(editScanPort, btnTabScan, btnScan);
        navVertical(editManualTarget, btnTabScan, btnManualConnect);
        navVertical(btnManualConnect, btnTabScan, null);
        navVertical(editPairTarget, btnTabSettings, btnPair);
        navVertical(editPairCode, btnTabSettings, btnPair);
        navVertical(btnPair, btnTabSettings, null);

        btnGetAdb.post(new Runnable() {
            @Override
            public void run() {
                btnGetAdb.requestFocus();
            }
        });

        tabDownToPanel(btnTabSettings, 0);
        tabDownToPanel(btnTabScan, 1);
        tabDownToPanel(btnTabFiles, 2);
        tabDownToPanel(btnTabPush, 3);
    }

    private void wireClicks() {
        btnTabSettings.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                showTab(0);
            }
        });
        btnTabScan.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                showTab(1);
            }
        });
        btnTabFiles.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                showTab(2);
            }
        });
        btnTabPush.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                showTab(3);
            }
        });
        btnCheckUpdate.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                checkUpdate();
            }
        });
        btnManualConnect.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                manualConnect();
            }
        });
        btnPair.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                pairWireless();
            }
        });
        btnScan.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                startLanScan();
            }
        });
        btnGetAdb.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                requestAdbPermission();
            }
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    @Override
    protected void onPause() {
        super.onPause();
        saveTarget(editTarget.getText().toString());
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (server != null) {
            server.stop();
        }
    }

    // ------------------------------------------------------------------ 页签

    private void showTab(int tab) {
        if (currentTab == tab && tab >= 0) {
            return;
        }
        currentTab = tab;
        panelSettings.setVisibility(tab == 0 ? View.VISIBLE : View.GONE);
        panelScan.setVisibility(tab == 1 ? View.VISIBLE : View.GONE);
        panelFiles.setVisibility(tab == 2 ? View.VISIBLE : View.GONE);
        panelPush.setVisibility(tab == 3 ? View.VISIBLE : View.GONE);
        btnTabSettings.setSelected(tab == 0);
        btnTabScan.setSelected(tab == 1);
        btnTabFiles.setSelected(tab == 2);
        btnTabPush.setSelected(tab == 3);

        if (tab == 0) {
            btnGetAdb.requestFocus();
            return;
        }
        if (tab == 1) {
            btnScan.requestFocus();
            return;
        }
        if (tab == 2) {
            if (ensureStoragePermission()) {
                loadDir(currentDir != null ? currentDir : Environment.getExternalStorageDirectory());
            }
            return;
        }
        startPushServer();
        btnTabPush.requestFocus();
    }

    private void navVertical(View view, final View up, final View down) {
        if (view == null) {
            return;
        }
        view.setOnKeyListener(new View.OnKeyListener() {
            @Override
            public boolean onKey(View v, int keyCode, KeyEvent event) {
                if (event.getAction() != KeyEvent.ACTION_DOWN) {
                    return false;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP && up != null) {
                    up.requestFocus();
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && down != null) {
                    down.requestFocus();
                    return true;
                }
                return false;
            }
        });
    }

    private void upToTab(View view, View tab) {
        navVertical(view, tab, null);
    }

    private void tabDownToPanel(View view, final int tab) {
        if (view == null) {
            return;
        }
        view.setOnKeyListener(new View.OnKeyListener() {
            @Override
            public boolean onKey(View v, int keyCode, KeyEvent event) {
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && event.getAction() == KeyEvent.ACTION_DOWN) {
                    if (currentTab != tab) {
                        showTab(tab);
                        return true;
                    }
                    View first = firstFocusInPanel(tab);
                    if (first != null) {
                        first.requestFocus();
                        return true;
                    }
                }
                return false;
            }
        });
    }

    private View firstFocusInPanel(int tab) {
        if (tab == 0) {
            return editTarget;
        }
        if (tab == 1) {
            return btnScan;
        }
        if (tab == 2 && listFiles.getChildCount() > 0) {
            return listFiles.getChildAt(0);
        }
        return null;
    }

    private void hardenFocus() {
        scrollLog.setFocusable(false);
        scrollLog.setFocusableInTouchMode(false);
        View[] containers = {panelSettings, panelScan, panelFiles, panelPush, scrollScan, scrollFiles};
        for (View view : containers) {
            if (view != null) {
                view.setFocusable(false);
                view.setFocusableInTouchMode(false);
            }
        }
        ensureInitialFocus();
    }

    private void ensureInitialFocus() {
        btnGetAdb.post(new Runnable() {
            @Override
            public void run() {
                View focus = getCurrentFocus();
                if (focus == null || focus == scrollLog) {
                    btnGetAdb.requestFocus();
                }
            }
        });
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            ensureInitialFocus();
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN && currentTab >= 0) {
            View focus = getCurrentFocus();
            int keyCode = event.getKeyCode();
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                if (focus == editTarget || focus == btnGetAdb || focus == btnCheckUpdate
                        || focus == btnScan || focus == scrollLog) {
                    View tab = tabAt(currentTab);
                    if (tab != null) {
                        tab.requestFocus();
                        return true;
                    }
                }
            } else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (focus == null || focus == scrollLog) {
                    View first = firstFocusInPanel(currentTab);
                    if (first != null) {
                        first.requestFocus();
                        return true;
                    }
                }
                if (focus == editTarget) {
                    btnGetAdb.requestFocus();
                    return true;
                }
                if (focus == btnGetAdb) {
                    btnCheckUpdate.requestFocus();
                    return true;
                }
                if (focus == btnCheckUpdate) {
                    editTarget.requestFocus();
                    return true;
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private View tabAt(int tab) {
        if (tab == 0) {
            return btnTabSettings;
        }
        if (tab == 1) {
            return btnTabScan;
        }
        if (tab == 2) {
            return btnTabFiles;
        }
        return btnTabPush;
    }

    // ------------------------------------------------------------------ 更新

    private int currentVersionCode() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionCode;
        } catch (Exception e) {
            return 0;
        }
    }

    private String currentVersionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    private void checkUpdate() {
        if (busy) {
            return;
        }
        setBusy(true);
        setUpdateState(getString(R.string.update_checking), COLOR_GRAY);
        log("检查更新 ...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    UpdateChecker.UpdateInfo info = updateChecker.findLatest();
                    if (info == null || !info.hasDownload()) {
                        setUpdateState(getString(R.string.update_failed), COLOR_RED);
                        return;
                    }
                    String current = currentVersionName();
                    if (!Util.isNewer(info.versionName, current)) {
                        setUpdateState(getString(R.string.update_is_latest) + "（v" + current + "）", COLOR_GREEN);
                        log("已是最新版本 v" + current + "（远端 v" + info.versionName + "）。");
                        return;
                    }
                    log("发现新版本 v" + info.versionName + "（当前 v" + current + "），开始下载 ...");
                    setUpdateState(getString(R.string.update_found), COLOR_AMBER);
                    final int[] lastPercent = {-1};
                    File apk = updateChecker.download(info.apkUrl, newInstallCacheFile("update"),
                            new UpdateChecker.Progress() {
                                @Override
                                public void onProgress(int percent, long received, long total) {
                                    // 与原版一致：总长未知时显示“已下载 N KB”，可知时每 5% 刷新一次
                                    if (percent == lastPercent[0]) {
                                        return;
                                    }
                                    if (percent >= 0 && percent % 5 != 0) {
                                        return;
                                    }
                                    String text = percent >= 0
                                            ? "下载中 " + percent + "%"
                                            : "已下载 " + (received / 1024) + " KB";
                                    setUpdateState(text, COLOR_AMBER);
                                    lastPercent[0] = percent;
                                }
                            });
                    log("下载完成：" + (apk.length() / 1024) + " KB");
                    if (verifyDownloadedApk(apk)) {
                        setUpdateState("下载完成，请在系统界面点「安装」（v" + info.versionName + "）", COLOR_GREEN);
                        launchInstaller(apk);
                    } else {
                        //noinspection ResultOfMethodCallIgnored
                        apk.delete();
                        setUpdateState("下载的安装包校验未通过，已丢弃", COLOR_RED);
                    }
                } catch (Exception e) {
                    setUpdateState(getString(R.string.update_failed), COLOR_RED);
                    log("检查更新失败: " + Util.describe(e));
                } finally {
                    setBusy(false);
                }
            }
        }).start();
    }

    /** 只接受「包名一致 + 版本号更高」的安装包，防止被投毒。 */
    private boolean verifyDownloadedApk(File file) {
        try {
            PackageInfo info = getPackageManager().getPackageArchiveInfo(file.getAbsolutePath(), 0);
            if (info == null) {
                log("下载的包无法解析，已丢弃。");
                return false;
            }
            if (!getPackageName().equals(info.packageName)) {
                log("下载的包不属于本应用（" + info.packageName + "），已丢弃。");
                return false;
            }
            if (info.versionCode <= currentVersionCode()) {
                log("下载的包不比当前版本新（" + info.versionCode + "），已丢弃。");
                return false;
            }
            log("已校验安装包：v" + info.versionName + "（code " + info.versionCode + "）");
            return true;
        } catch (Exception e) {
            log("校验安装包失败: " + Util.describe(e));
            return false;
        }
    }

    private void launchInstaller(final File file) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                toast("请在系统界面点「安装」");
                try {
                    Intent intent = new Intent(Intent.ACTION_VIEW);
                    intent.setDataAndType(ApkProvider.uriFor(file), "application/vnd.android.package-archive");
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(intent);
                } catch (Exception e) {
                    log("无法打开系统安装器: " + Util.describe(e));
                    setUpdateState("无法打开系统安装器，可手动安装 " + file.getAbsolutePath(), COLOR_RED);
                }
            }
        });
    }

    private void setUpdateState(final String text, final int color) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (textUpdateState == null) {
                    return;
                }
                textUpdateState.setTextColor(color);
                textUpdateState.setText(text);
            }
        });
    }

    // ------------------------------------------------------------------ 扫描

    /** 扫描页端口输入框的值，非法时回落到 5555。 */
    int scanPort() {
        try {
            if (editScanPort == null) {
                return 5555;
            }
            String text = editScanPort.getText().toString().trim();
            if (text.length() <= 0) {
                return 5555;
            }
            int port = Integer.parseInt(text);
            if (port <= 0 || port >= 65536) {
                return 5555;
            }
            return port;
        } catch (Exception e) {
            return 5555;
        }
    }

    private void startLanScan() {
        if (scanning) {
            return;
        }
        String localIp = HttpFileServer.localIpv4();
        if (localIp == null) {
            textScanState.setText("本机未连接网络，无法扫描");
            return;
        }
        String prefix = LanScanner.subnetPrefix(localIp);
        if (prefix == null) {
            textScanState.setText("无法识别网段：" + localIp);
            return;
        }
        final int port = scanPort();
        scanning = true;
        listScan.removeAllViews();
        btnScan.setEnabled(false);
        textScanState.setText("正在扫描 " + prefix + "1-254 的 " + port + " 端口 …");
        log("开始扫描网段 " + prefix + "0/24 的 " + port + " 端口");

        new Thread(new Runnable() {
            @Override
            public void run() {
                LanScanner.scanSubnet(prefix, port, new java.util.concurrent.atomic.AtomicBoolean(true), 32,
                        new LanScanner.PortListener() {
                            @Override
                            public void onFound(final String host, final int foundPort) {
                                runOnUiThread(new Runnable() {
                                    @Override
                                    public void run() {
                                        addScanRow(host, foundPort);
                                    }
                                });
                            }

                            @Override
                            public void onProgress(final int done, final int found) {
                                runOnUiThread(new Runnable() {
                                    @Override
                                    public void run() {
                                        textScanState.setText("正在扫描 " + port + " 端口 … " + done + "/254，已发现 " + found + " 台");
                                    }
                                });
                            }
                        });

                scanning = false;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        btnScan.setEnabled(true);
                        btnScan.setText("重新扫描");
                        if (listScan.getChildCount() == 0) {
                            textScanState.setText("没有发现设备。请确认目标已开「网络调试」，且与本机同一网段");
                            log("扫描完成，没有发现设备");
                            return;
                        }
                        textScanState.setText("扫描完成，发现 " + listScan.getChildCount() + " 台设备，选中后按确定即连接");
                        log("扫描完成，发现 " + listScan.getChildCount() + " 台设备");
                    }
                });
            }
        }).start();
    }

    private void addScanRow(final String host, final int port) {
        TextView row = new TextView(this);
        row.setText(host + ":" + port);
        row.setTextSize(16.0f);
        row.setTextColor(COLOR_TEXT);
        row.setBackgroundResource(R.drawable.btn_bg);
        int padding = dp(12);
        row.setPadding(padding, padding, padding, padding);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(8);
        row.setFocusable(true);
        row.setFocusableInTouchMode(true);
        row.setClickable(true);
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                connectScanned(host, port);
            }
        });
        row.setOnKeyListener(new View.OnKeyListener() {
            @Override
            public boolean onKey(View view, int keyCode, KeyEvent event) {
                if (event.getAction() != KeyEvent.ACTION_UP) {
                    return false;
                }
                if (keyCode != KeyEvent.KEYCODE_DPAD_CENTER && keyCode != KeyEvent.KEYCODE_ENTER
                        && keyCode != KeyEvent.KEYCODE_NUMPAD_ENTER) {
                    return false;
                }
                connectScanned(host, port);
                return true;
            }
        });
        listScan.addView(row, params);
        if (listScan.getChildCount() == 1) {
            upToTab(row, btnTabScan);
            row.requestFocus();
        }
    }

    private void connectScanned(final String host, final int port) {
        if (busy) {
            return;
        }
        final String target = host + ":" + port;
        mTarget = target;
        editTarget.setText(target);
        saveTarget(target);
        setBusy(true);
        toast("正在连接 " + target);
        log("连接 " + target + " ...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    boolean ready = adbRunner.ensureAdbConnection(target);
                    adbReady = ready;
                    if (ready) {
                        setAdbState(getString(R.string.adb_state_ready) + "（" + target + "）", COLOR_GREEN);
                        log("已连接 " + target + "，可以到「文件目录」选 APK 安装到这台设备。");
                        toast("已连接 " + target);
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                showTab(2);
                            }
                        });
                    } else {
                        setAdbState(getString(R.string.adb_state_fail), COLOR_RED);
                        log("连接 " + target + " 失败：需要在该设备上点“允许 USB 调试”。");
                        toast("连接失败，需在设备上允许调试");
                    }
                } catch (Exception e) {
                    log("连接出错: " + Util.describe(e));
                } finally {
                    setBusy(false);
                }
            }
        }).start();
    }

    private void manualConnect() {
        if (busy) {
            return;
        }
        String text = editManualTarget.getText().toString().trim();
        int port = scanPort();
        int lastColon = text.lastIndexOf(':');
        if (lastColon > 0) {
            String host = text.substring(0, lastColon);
            try {
                port = Integer.parseInt(text.substring(lastColon + 1).trim());
                text = host;
            } catch (Exception e) {
                log("端口格式不对：" + text);
                return;
            }
        }
        String host = text.trim();
        if (host.length() == 0) {
            toast("请先填写电视的 IP:端口");
        } else {
            connectScanned(host, port);
        }
    }

    // ------------------------------------------------------- 无线调试配对

    private void pairWireless() {
        if (busy) {
            return;
        }
        final String pairTarget = editPairTarget.getText().toString().trim();
        final String pairCode = editPairCode.getText().toString().trim();
        if (pairTarget.length() == 0 || pairCode.length() == 0) {
            toast("请填写配对地址和 6 位配对码");
            return;
        }
        setBusy(true);
        log("配对无线调试 " + pairTarget + " ...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (adbRunner.adbBinary() == null || !adbRunner.adbBinary().exists()) {
                        adbRunner.ensureAdb();
                    }
                    adbRunner.run("start-server");
                    // Android 11+ 的 adb pair 从 stdin 读配对码；老版本可能只支持命令行参数
                    AdbRunner.Result result = adbRunner.runWithInput(pairCode + "\n", "pair", pairTarget);
                    String output = result.output == null ? "" : result.output;
                    String lower = output.toLowerCase(Locale.US);
                    if (!lower.contains("successfully paired") && lower.contains("usage")) {
                        log("该 adb 不接受 stdin 配对码，改用命令行参数重试 ...");
                        result = adbRunner.run("pair", pairTarget, pairCode);
                        lower = result.output == null ? "" : result.output.toLowerCase(Locale.US);
                        output = result.output == null ? "" : result.output;
                    }
                    if (!lower.contains("successfully paired")) {
                        log("配对未成功：" + output.trim());
                        toast("配对失败，请确认配对码没过期");
                        return;
                    }

                    String hostText = pairTarget;
                    int colon = pairTarget.lastIndexOf(':');
                    if (colon > 0) {
                        hostText = pairTarget.substring(0, colon);
                    }
                    final String host = hostText;
                    log("配对成功。开始在本机探测 " + host + " 的 adb 连接端口 ...");
                    int connectedPort = autoConnectAfterPair(host);
                    if (connectedPort > 0) {
                        final String connected = host + ":" + connectedPort;
                        mTarget = connected;
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                editTarget.setText(connected);
                                saveTarget(connected);
                                setAdbState(getString(R.string.adb_state_ready) + "（" + connected + "）", COLOR_GREEN);
                                showTab(2);
                            }
                        });
                        log("已自动连上 " + connected + "，可以到「文件目录」选 APK 安装了。");
                        toast("已连接 " + connected);
                    } else {
                        log("没自动找到连接端口。请把「无线调试」界面上「IP 地址和端口」里的端口填到");
                        log("扫描页下面的输入框（例如 " + host + ":33321）点「连接」。");
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                editManualTarget.setText(host + ":");
                                editManualTarget.requestFocus();
                                showTab(1);
                            }
                        });
                        toast("配对成功，但需手动填连接端口");
                    }
                } catch (Exception e) {
                    log("配对出错: " + Util.describe(e));
                } finally {
                    setBusy(false);
                }
            }
        }).start();
    }

    /** 配对成功后，扫描 30000-45999 的开放端口并逐个 adb connect，返回成功的端口。 */
    private int autoConnectAfterPair(String host) {
        log("探测端口 30000-45999（约 10-30 秒）...");
        List<Integer> ports = LanScanner.findPairConnectPorts(host, 30000, 45999, 96, 220);
        log("发现 " + ports.size() + " 个开放端口，逐个尝试 adb connect ...");
        for (Integer port : ports) {
            String target = host + ":" + port;
            adbRunner.run("connect", target);
            if (adbRunner.checkDeviceReady(target)) {
                return port;
            }
        }
        return -1;
    }

    // -------------------------------------------------------------- 推送文件

    private File pushDir() {
        if (pushDir == null) {
            File external = Environment.getExternalStorageDirectory();
            if (external == null) {
                external = new File("/sdcard");
            }
            pushDir = new File(external, PUSH_DIR_NAME);
        }
        return pushDir;
    }

    private void ensurePushDir() {
        if (!ensureStoragePermission()) {
            return;
        }
        File dir = pushDir();
        if (!dir.exists() && !dir.mkdirs()) {
            log("创建推送目录失败：" + dir.getAbsolutePath());
        } else if (dir.exists()) {
            log("推送接收目录：" + dir.getAbsolutePath());
        }
    }

    private void startPushServer() {
        if (!ensureStoragePermission()) {
            return;
        }
        if (server == null) {
            server = new HttpFileServer(pushDir(), PUSH_PORT, new HttpFileServer.Listener() {
                @Override
                public void onServerLog(String message) {
                    log(message);
                }
            });
        }
        if (!server.isRunning()) {
            server.start();
        }
        updatePushUi();
    }

    private void updatePushUi() {
        String localIp = HttpFileServer.localIpv4();
        if (localIp == null) {
            textPushUrl.setText("未连接网络");
            textPushState.setText("请先让电视连上 WiFi / 网线");
            imgQr.setImageBitmap(null);
            return;
        }
        int port = server != null ? server.getPort() : PUSH_PORT;
        String url = "http://" + localIp + ":" + port;
        textPushUrl.setText(url);
        if (server != null && server.isRunning()) {
            if (port == PUSH_PORT) {
                textPushState.setText(getString(R.string.push_state_on));
            } else {
                textPushState.setText(getString(R.string.push_state_on) + "（端口 " + PUSH_PORT + " 被占用，已改用 " + port + "）");
            }
        } else {
            textPushState.setText(getString(R.string.push_state_off));
        }
        Bitmap qr = qrBitmap(url, 512);
        if (qr != null) {
            imgQr.setImageBitmap(qr);
        }
    }

    /** 生成带 4 模块白边的二维码位图（与原版算法一致）。 */
    private Bitmap qrBitmap(String text, int targetSize) {
        try {
            QrPainter.Pattern pattern = QrPainter.create(text, targetSize);
            Bitmap bitmap = Bitmap.createBitmap(pattern.width, pattern.width, Bitmap.Config.ARGB_8888);
            bitmap.setPixels(pattern.argb, 0, pattern.width, 0, 0, pattern.width, pattern.width);
            return bitmap;
        } catch (Exception e) {
            log("生成二维码失败：" + Util.describe(e));
            return null;
        }
    }

    // -------------------------------------------------------------- ADB 权限

    private void requestAdbPermission() {
        if (busy) {
            return;
        }
        final String target = Util.normalizeTarget(editTarget.getText().toString());
        if (target == null) {
            log("目标地址无效，请填写例如 127.0.0.1:5555");
            return;
        }
        mTarget = target;
        editTarget.setText(target);
        saveTarget(target);
        setBusy(true);
        setAdbState(getString(R.string.adb_state_none), COLOR_AMBER);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    adbRunner.ensureAdb();
                    boolean ready = adbRunner.ensureAdbConnection(target);
                    adbReady = ready;
                    if (ready) {
                        setAdbState(getString(R.string.adb_state_ready) + "（" + target + "）", COLOR_GREEN);
                        log("已连接 " + target + "，ADB 权限已获取，可以到「文件目录」选 APK 安装了。");
                    } else {
                        setAdbState(getString(R.string.adb_state_fail), COLOR_RED);
                        log("仍未拿到 " + target + " 的 ADB 权限。请在目标设备弹出「允许 USB 调试吗」时勾选“始终允许”，然后再点一次这个按钮。");
                    }
                } catch (Exception e) {
                    adbReady = false;
                    setAdbState(getString(R.string.adb_state_fail), COLOR_RED);
                    log("获取 " + target + " 的 ADB 权限失败: " + Util.describe(e));
                } finally {
                    setBusy(false);
                }
            }
        }).start();
    }

    private boolean ensureStoragePermission() {
        if (Build.VERSION.SDK_INT < 23) {
            return true;
        }
        ArrayList<String> missing = new ArrayList<>();
        if (checkSelfPermission("android.permission.READ_EXTERNAL_STORAGE") != 0) {
            missing.add("android.permission.READ_EXTERNAL_STORAGE");
        }
        if (checkSelfPermission("android.permission.WRITE_EXTERNAL_STORAGE") != 0) {
            missing.add("android.permission.WRITE_EXTERNAL_STORAGE");
        }
        if (missing.isEmpty()) {
            return true;
        }
        requestPermissions(missing.toArray(new String[0]), REQ_PICK_PERM);
        return false;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_STORAGE) {
            Uri uri = pendingUri;
            pendingUri = null;
            if (grantResults.length > 0 && grantResults[0] == 0 && uri != null) {
                copyAndInstall(uri);
            } else {
                log("没有存储权限，无法读取该文件。");
            }
            return;
        }
        if (requestCode != REQ_PICK_PERM) {
            return;
        }
        if (grantResults.length > 0 && grantResults[0] == 0) {
            ensurePushDir();
            if (currentTab == 2) {
                loadDir(currentDir != null ? currentDir : Environment.getExternalStorageDirectory());
            } else if (currentTab == 3) {
                startPushServer();
            }
            return;
        }
        log("没有存储权限，无法浏览/接收文件；请在系统设置里给本应用授予存储权限。");
    }

    // -------------------------------------------------------------- 文件目录

    void loadDir(File dir) {
        if (dir == null) {
            log("找不到存储目录。");
            return;
        }
        File[] files = dir.listFiles();
        if (files == null) {
            log("无法读取目录: " + dir.getAbsolutePath() + "（已跳过）");
            return;
        }
        currentDir = dir;
        entries.clear();

        List<File> directories = new ArrayList<>();
        List<File> apks = new ArrayList<>();
        for (File file : files) {
            String name = file.getName();
            if (name.startsWith(".")) {
                continue;
            }
            if (file.isDirectory()) {
                directories.add(file);
            } else if (isInstallableName(name)) {
                apks.add(file);
            }
        }
        Collections.sort(directories, NAME_ORDER);
        Collections.sort(apks, NAME_ORDER);

        File parent = dir.getParentFile();
        if (parent != null) {
            entries.add(parent);
        }
        entries.addAll(directories);
        entries.addAll(apks);

        listFiles.removeAllViews();
        textPath.setText(dir.getAbsolutePath() + "    （APK " + apks.size() + " 个）");
        if (parent != null) {
            addRow("‹ 上级目录");
        }
        for (File directory : directories) {
            addRow("[目录] " + directory.getName());
        }
        for (File apk : apks) {
            addRow(installableLabel(apk) + apk.getName() + "（" + Util.humanSize(apk.length()) + "）");
        }
        if (entries.isEmpty()) {
            addRow("（空目录）");
        }
        if (listFiles.getChildCount() > 0) {
            listFiles.getChildAt(0).requestFocus();
        }
        if (scrollFiles != null) {
            scrollFiles.scrollTo(0, 0);
        }
    }

    /**
     * 哪些文件算「可安装」：
     *  - 正常的 .apk
     *  - 以 .1 结尾的文件，典型是 xxx.apk.1（分卷/被下载器改名），内容和 APK 一样，adb install 可以直接装
     */
    static boolean isInstallableName(String name) {
        String lower = name.toLowerCase(Locale.US);
        return lower.endsWith(".apk") || lower.endsWith(".1");
    }

    /** 列表里给可安装文件加的前缀标签。 */
    static String installableLabel(File file) {
        return file.getName().toLowerCase(Locale.US).endsWith(".1") ? "[APK.1] " : "[APK] ";
    }

    private void addRow(String text) {
        final int index = listFiles.getChildCount();
        TextView row = new TextView(this);
        row.setText(text);
        row.setTextSize(16.0f);
        row.setTextColor(COLOR_TEXT);
        row.setBackgroundResource(R.drawable.btn_bg);
        int padding = dp(12);
        row.setPadding(padding, padding, padding, padding);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(8);
        row.setFocusable(true);
        row.setFocusableInTouchMode(true);
        row.setClickable(true);
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                onRowClick(index);
            }
        });
        row.setOnKeyListener(new View.OnKeyListener() {
            @Override
            public boolean onKey(View view, int keyCode, KeyEvent event) {
                if (event.getAction() != KeyEvent.ACTION_UP) {
                    return false;
                }
                if (keyCode != KeyEvent.KEYCODE_DPAD_CENTER && keyCode != KeyEvent.KEYCODE_ENTER
                        && keyCode != KeyEvent.KEYCODE_NUMPAD_ENTER) {
                    return false;
                }
                onRowClick(index);
                return true;
            }
        });
        if (listFiles.getChildCount() == 0) {
            upToTab(row, btnTabFiles);
        }
        listFiles.addView(row, params);
    }

    private void onRowClick(int index) {
        if (busy || index < 0 || index >= entries.size()) {
            return;
        }
        File file = entries.get(index);
        if (file.isDirectory()) {
            loadDir(file);
        } else {
            installFile(file);
        }
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density);
    }

    // ------------------------------------------------------------------ 安装

    void installFile(final File file) {
        if (busy) {
            return;
        }
        if (file == null || !file.isFile()) {
            log("文件不存在：" + (file == null ? "null" : file.getAbsolutePath()));
            return;
        }
        setBusy(true);
        log("准备安装: " + file.getName() + "（" + Util.humanSize(file.length()) + "）");
        toast("开始安装: " + file.getName());
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String target = Util.normalizeTarget(editTarget.getText().toString());
                    if (target == null) {
                        target = mTarget != null ? mTarget : DEFAULT_TARGET;
                    }
                    if (!adbReady) {
                        if (!adbRunner.ensureAdbConnection(target)) {
                            adbReady = false;
                            setAdbState(getString(R.string.adb_state_fail), COLOR_RED);
                            log("ADB 权限不足（adbd 未授权），改用系统安装器安装。");
                            installWithSystemInstaller(file);
                            return;
                        }
                        adbReady = true;
                        setAdbState(getString(R.string.adb_state_ready), COLOR_GREEN);
                    }
                    log("开始安装 " + file.getName() + " ...");
                    AdbRunner.Result result = adbRunner.run("-s", target, "install", "-r", "-d",
                            file.getAbsolutePath());
                    if (result.code == 0 && !result.output.contains("Failure")) {
                        log(getString(R.string.install_ok) + " " + file.getName());
                        toast("安装完成: " + file.getName());
                    } else {
                        log(getString(R.string.install_fail, result.code));
                        toast("安装失败，请看下方日志");
                        explainInstallFailure(result.output);
                        String lower = result.output.toLowerCase(Locale.US);
                        if (lower.contains("unauthorized") || lower.contains("device offline")
                                || lower.contains("no devices") || lower.contains("error: closed")
                                || lower.contains("device not found")) {
                            log("ADB 通道不可用，改用系统安装器安装。");
                            installWithSystemInstaller(file);
                        }
                    }
                } catch (Exception e) {
                    log("安装出错: " + Util.describe(e));
                } finally {
                    setBusy(false);
                }
            }
        }).start();
    }

    /** 把 adb install 的常见错误翻译成中文提示。 */
    private void explainInstallFailure(String output) {
        if (output.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE")) {
            log("签名不一致：请先在电视上卸载旧版本，或使用同签名的 APK。");
        } else if (output.contains("INSTALL_FAILED_INSUFFICIENT_STORAGE")) {
            log("电视存储空间不足。");
        } else if (output.contains("INSTALL_FAILED_OLDER_SDK")) {
            log("APK 要求更高的 Android 版本。");
        } else if (output.contains("INSTALL_PARSE_FAILED")) {
            log("APK 解析失败，文件可能不完整或已损坏。");
        } else if (output.contains("INSTALL_FAILED_TEST_ONLY")) {
            log("该 APK 标记为 test-only，需加 -t 参数才能安装。");
        }
    }

    /** ADB 通道不可用时的兜底：拷到缓存，用系统安装器安装。 */
    private void installWithSystemInstaller(final File file) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                // 每次都用新的缓存文件名：系统安装器/包管理器会按路径缓存解析结果，
                // 如果一直写同一个 install.apk，第二次点其它 APK 时仍会显示上一次那个包。
                final File target = newInstallCacheFile("install");
                cleanupOldCacheApks(target);
                try (InputStream in = new FileInputStream(file)) {
                    AdbRunner.copyStream(in, target);
                } catch (Exception e) {
                    log("复制 APK 到缓存失败: " + Util.describe(e));
                    //noinspection ResultOfMethodCallIgnored
                    target.delete();
                    return;
                }
                log("改用系统安装器（无需 ADB）。若提示“安装未知应用”，请允许本应用安装应用。");
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        toast("请在系统界面点“安装”");
                        try {
                            Intent intent = new Intent(Intent.ACTION_VIEW);
                            intent.setDataAndType(ApkProvider.uriFor(target), "application/vnd.android.package-archive");
                            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                            startActivity(intent);
                        } catch (Exception e) {
                            log("无法打开系统安装器: " + Util.describe(e));
                        }
                    }
                });
            }
        }).start();
    }

    // -------------------------------------------------------------- Intent

    private void handleIntent(Intent intent) {
        if (intent == null) {
            return;
        }
        Uri data = intent.getData();
        if (data == null && Intent.ACTION_SEND.equals(intent.getAction())) {
            data = intent.getParcelableExtra(Intent.EXTRA_STREAM);
        }
        if (data == null) {
            return;
        }
        if ("file".equals(data.getScheme()) && Build.VERSION.SDK_INT >= 23
                && checkSelfPermission("android.permission.READ_EXTERNAL_STORAGE") != 0) {
            pendingUri = data;
            requestPermissions(new String[]{"android.permission.READ_EXTERNAL_STORAGE"}, REQ_STORAGE);
        } else {
            copyAndInstall(data);
        }
    }

    /** 把外部传入的 APK（file:// 或 content://）拷到 cache/install.apk 再安装。 */
    private void copyAndInstall(final Uri uri) {
        if (busy) {
            return;
        }
        setBusy(true);
        log("正在读取 APK ...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                File target = newInstallCacheFile("install");
                cleanupOldCacheApks(target);
                InputStream in = null;
                String displayName = target.getName();
                try {
                    if ("file".equals(uri.getScheme())) {
                        String path = uri.getPath();
                        if (path == null) {
                            throw new IOException("无法读取文件路径");
                        }
                        in = new FileInputStream(new File(path));
                        String last = uri.getLastPathSegment();
                        if (last != null && last.length() > 0) {
                            displayName = last;
                        }
                    } else {
                        in = getContentResolver().openInputStream(uri);
                        Cursor cursor = getContentResolver().query(uri, null, null, null, null);
                        if (cursor != null) {
                            try {
                                int column = cursor.getColumnIndex("_display_name");
                                if (cursor.moveToFirst() && column >= 0 && !cursor.isNull(column)) {
                                    String name = cursor.getString(column);
                                    if (name != null && name.length() > 0) {
                                        displayName = name;
                                    }
                                }
                            } finally {
                                cursor.close();
                            }
                        }
                    }
                    if (in == null) {
                        throw new IOException("openInputStream returned null");
                    }
                    try (InputStream input = in; FileOutputStream out = new FileOutputStream(target)) {
                        byte[] buffer = new byte[131072];
                        int read;
                        while ((read = input.read(buffer)) != -1) {
                            out.write(buffer, 0, read);
                        }
                        out.flush();
                    }
                    log("已读取: " + displayName + "（" + Util.humanSize(target.length()) + "）");
                    setBusy(false);
                    installFile(target);
                    return;
                } catch (Exception e) {
                    log("读取 APK 失败: " + Util.describe(e));
                } finally {
                    closeQuietly(in);
                }
                setBusy(false);
            }
        }).start();
    }

    /**
     * 生成一个本次安装/更新专用的缓存 APK 路径（形如 {@code install_1728000000000.apk}）。
     *
     * 为什么要唯一：把不同的 APK 反复写到同一个路径（原版的 {@code cache/install.apk}），
     * 系统安装器会复用上一次的解析结果，导致第二次点别的 APK 时界面/安装的仍是上一个包。
     */
    File newInstallCacheFile(String prefix) {
        // 时间戳 + 进程内自增序号，保证同一毫秒内连续点两个 APK 也不会撞名
        int seq = installSequence.incrementAndGet();
        File file = new File(getCacheDir(), prefix + "_" + System.currentTimeMillis() + "_" + seq + ".apk");
        int retry = 0;
        while (file.exists() && retry < 100) {
            file = new File(getCacheDir(), prefix + "_" + System.currentTimeMillis() + "_" + seq + "_" + (++retry) + ".apk");
        }
        return file;
    }

    /** 清掉旧的缓存 APK，只保留当前这一次用的。 */
    void cleanupOldCacheApks(File keep) {
        File[] files = getCacheDir() == null ? null : getCacheDir().listFiles();
        if (files == null) {
            return;
        }
        String keepName = keep == null ? "" : keep.getName();
        for (File file : files) {
            String name = file.getName();
            if (name.equals(keepName)) {
                continue;
            }
            boolean ours = (name.startsWith("install") || name.startsWith("update")) && name.endsWith(".apk");
            if (ours) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
            }
        }
    }

    private static void closeQuietly(Closeable closeable) {
        if (closeable != null) {
            try {
                closeable.close();
            } catch (Exception ignored) {
            }
        }
    }

    // -------------------------------------------------------------- 界面辅助

    private void saveTarget(String target) {
        getSharedPreferences(PREF, 0).edit().putString(KEY_TARGET, target).apply();
    }

    private void setAdbState(final String text, final int color) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (textAdbState != null) {
                    textAdbState.setText(text);
                    textAdbState.setTextColor(color);
                }
            }
        });
    }

    private void setBusy(final boolean value) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                busy = value;
                btnTabSettings.setEnabled(!value);
                btnTabScan.setEnabled(!value);
                btnTabFiles.setEnabled(!value);
                btnTabPush.setEnabled(!value);
                if (btnScan != null) {
                    btnScan.setEnabled(!value && !scanning);
                }
                btnGetAdb.setEnabled(!value);
                editTarget.setEnabled(!value);
                if (listFiles != null) {
                    for (int i = 0; i < listFiles.getChildCount(); i++) {
                        listFiles.getChildAt(i).setEnabled(!value);
                    }
                }
            }
        });
    }

    /** 写日志：最多保留约 3 万字符，超出裁到 2.5 万。 */
    @Override
    public void log(final String message) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (textLog == null) {
                    return;
                }
                if (textLog.length() > 30000) {
                    CharSequence text = textLog.getText();
                    textLog.setText(text.subSequence(text.length() - 25000, text.length()));
                }
                textLog.append(message);
                textLog.append("\n");
                if (scrollLog != null) {
                    scrollLog.post(new Runnable() {
                        @Override
                        public void run() {
                            scrollLog.fullScroll(View.FOCUS_DOWN);
                        }
                    });
                }
            }
        });
    }

    private void toast(final String message) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show();
            }
        });
    }

    @Override
    public String string(int resId) {
        return getString(resId);
    }
}
