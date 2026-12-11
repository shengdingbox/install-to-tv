package com.tv.adbinstall;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 内置 adb 的释放与命令执行。
 *
 * 原版行为要点（全部保留）：
 *  - assets/adb 是 32 位 ARM 静态二进制，释放到 filesDir/adb 并 chmod +x
 *  - 用 {@link #ADB_SERVER_PORT}（5039）当独立 adb server 端口，避免和系统 adb 抢占 5037
 *  - HOME / TMPDIR / ANDROID_SDK_HOME 都指到应用私有目录，保证 adbkey 落在应用内
 *  - 每个命令 600 秒看门狗，超时 destroy
 *  - 版本号写进 SharedPreferences，内置 adb 升级后重新释放
 */
public final class AdbRunner {

    public static final int ADB_SERVER_PORT = 5039;
    public static final String ADB_VERSION = "29.0.6-didjdk";
    public static final String PREF = "settings";
    public static final String KEY_ADB_VERSION = "adb_version";

    /** 让 AdbRunner 能写日志、取资源字符串（由 Activity 实现）。 */
    public interface Host {
        void log(String message);

        String string(int resId);
    }

    public static final class Result {
        public final int code;
        public final String output;

        public Result(int code, String output) {
            this.code = code;
            this.output = output == null ? "" : output;
        }
    }

    private final Context context;
    private final Host host;
    private File adb;

    public AdbRunner(Context context, Host host) {
        this.context = context;
        this.host = host;
    }

    public File adbBinary() {
        return adb;
    }

    /** 把 assets/adb 释放到私有目录并确保可执行。 */
    public File ensureAdb() throws IOException {
        File target = new File(context.getFilesDir(), "adb");
        SharedPreferences prefs = context.getSharedPreferences(PREF, 0);
        boolean needExtract = !target.exists()
                || !isElf(target)
                || target.length() < 1000000
                || !ADB_VERSION.equals(prefs.getString(KEY_ADB_VERSION, ""));
        if (needExtract) {
            host.log("正在释放内置 adb ...");
            try (InputStream in = context.getAssets().open("adb")) {
                copyStream(in, target);
            }
            prefs.edit().putString(KEY_ADB_VERSION, ADB_VERSION).apply();
        }
        //noinspection ResultOfMethodCallIgnored
        target.setReadable(true, false);
        if (!target.setExecutable(true, false) || !target.canExecute()) {
            throw new IOException("无法执行内置 adb（设备可能不支持 32 位 ARM 程序）");
        }
        File sdkHome = new File(context.getFilesDir(), ".android");
        if (!sdkHome.exists()) {
            //noinspection ResultOfMethodCallIgnored
            sdkHome.mkdirs();
        }
        this.adb = target;
        return target;
    }

    /** 执行 adb 子命令（自动带 "-P 5039" 前缀）。 */
    public Result run(String... args) {
        if (adb == null || !adb.exists()) {
            return new Result(-1, "adb 不存在");
        }
        return exec(adb, args);
    }

    /** 执行 adb 子命令，并把 input 写进 stdin（配对码用）。 */
    public Result runWithInput(String input, String... args) {
        if (adb == null || !adb.exists()) {
            return new Result(-1, "adb 不存在");
        }
        return execWithInput(adb, input, args);
    }

    /** adb devices 的原始输出。 */
    public Result devices() {
        return run("devices");
    }

    /**
     * 用 adb devices 判断目标是否就绪；失败时写和原版一样的日志。
     */
    public boolean checkDeviceReady(String target) {
        String output = devices().output;
        if (output.contains("unauthorized")) {
            host.log(host.string(R.string.unauthorized));
            return false;
        }
        if (isReady(output, target)) {
            return true;
        }
        if (output.contains("offline")) {
            host.log(host.string(R.string.offline));
            return false;
        }
        host.log("未连接目标设备：请确认已开启「开发者选项 → USB 调试 / 网络调试」，再点“获取 ADB 权限”，或到「搜索设备」里扫描连接。");
        return false;
    }

    /**
     * 连接并确认授权，失败时按 断开重连 → 重启 server 三轮重试（原版逻辑）。
     */
    public boolean ensureAdbConnection(String target) {
        if (adb == null || !adb.exists()) {
            try {
                ensureAdb();
            } catch (IOException e) {
                host.log("释放内置 adb 失败: " + Util.describe(e));
                return false;
            }
        }
        host.log("启动 adb 服务 ...");
        run("start-server");
        host.log("连接 " + target + " ...");
        run("connect", target);
        if (checkDeviceReady(target)) {
            return true;
        }
        host.log("重新握手 ADB 授权（断开后重连）...");
        run("disconnect", target);
        run("connect", target);
        if (checkDeviceReady(target)) {
            return true;
        }
        host.log("重启 adb 服务后再次握手 ...");
        run("kill-server");
        run("start-server");
        run("connect", target);
        return checkDeviceReady(target);
    }

    // ------------------------------------------------------------------ 执行

    /** adb 命令的完整命令行；单测会直接校验这个列表。 */
    static List<String> commandLine(String adbPath, String... args) {
        List<String> command = new ArrayList<>();
        command.add(adbPath);
        command.add("-P");
        command.add(String.valueOf(ADB_SERVER_PORT));
        for (String arg : args) {
            command.add(arg);
        }
        return command;
    }

    /** 在 devices 输出里判断 "target\tdevice" / "target device"。 */
    static boolean isReady(String devicesOutput, String target) {
        if (devicesOutput == null || target == null) {
            return false;
        }
        return devicesOutput.contains(target + "\tdevice") || devicesOutput.contains(target + " device");
    }

    private Result exec(File executable, String... args) {
        return execInternal(executable, null, args);
    }

    private Result execWithInput(File executable, String input, String... args) {
        return execInternal(executable, input, args);
    }

    private Result execInternal(File executable, String input, String... args) {
        StringBuilder output = new StringBuilder();
        Process process = null;
        try {
            ProcessBuilder builder = new ProcessBuilder(commandLine(executable.getAbsolutePath(), args));
            Map<String, String> env = builder.environment();
            env.put("HOME", context.getFilesDir().getAbsolutePath());
            env.put("TMPDIR", context.getCacheDir().getAbsolutePath());
            env.put("ANDROID_SDK_HOME", context.getFilesDir().getAbsolutePath());
            builder.redirectErrorStream(true);
            builder.directory(context.getFilesDir());
            process = builder.start();
            startWatchdog(process);

            if (input != null) {
                try (OutputStream stdin = process.getOutputStream()) {
                    stdin.write(input.getBytes("UTF-8"));
                    stdin.flush();
                } catch (Exception e) {
                    host.log("写入配对码失败: " + Util.describe(e));
                }
            }

            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), "UTF-8"))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    output.append(line).append('\n');
                    host.log(line);
                }
            }
            return new Result(process.waitFor(), output.toString());
        } catch (Exception e) {
            output.append(Util.describe(e));
            host.log("adb 命令出错: " + Util.describe(e));
            return new Result(-1, output.toString());
        } finally {
            if (process != null) {
                try {
                    process.destroy();
                } catch (Exception ignored) {
                }
            }
        }
    }

    /** 600 秒看门狗：adb 卡住时杀掉，避免界面永远 busy。 */
    private static void startWatchdog(final Process process) {
        Thread watchdog = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(600000L);
                    if (process.isAlive()) {
                        process.destroy();
                    }
                } catch (InterruptedException ignored) {
                }
            }
        });
        watchdog.setDaemon(true);
        watchdog.start();
    }

    // ------------------------------------------------------------- 文件工具

    static boolean isElf(File file) {
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] magic = new byte[4];
            if (in.read(magic) != 4) {
                return false;
            }
            return magic[0] == 127 && magic[1] == 69 && magic[2] == 76 && magic[3] == 70;
        } catch (Exception e) {
            return false;
        }
    }

    static void copyStream(InputStream in, File target) throws IOException {
        try (FileOutputStream out = new FileOutputStream(target)) {
            byte[] buffer = new byte[131072];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
            out.flush();
        }
    }
}
