package com.tv.adbinstall;

import android.net.Uri;
import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.os.Looper;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowLooper;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

/** 界面层行为：页签切换、扫描端口解析、目录列表、日志裁剪、无 ADB 时回退系统安装器。 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class MainActivityTest {

    private ActivityController<MainActivity> controller;
    private MainActivity activity;

    @Before
    public void setUp() {
        controller = Robolectric.buildActivity(MainActivity.class).setup();
        activity = controller.get();
        idle();
    }

    @After
    public void tearDown() {
        controller.pause().stop().destroy();
    }

    private static void idle() {
        ShadowLooper.idleMainLooper();
    }

    private View id(int resId) {
        return activity.findViewById(resId);
    }

    private String text(int resId) {
        return ((TextView) id(resId)).getText().toString();
    }

    @Test
    public void startsOnSettingsTabWithWelcomeLog() {
        assertTrue(text(R.id.textLog).contains("就绪"));
        assertEquals(View.VISIBLE, id(R.id.panelSettings).getVisibility());
        assertEquals(View.GONE, id(R.id.panelScan).getVisibility());
        assertEquals(View.GONE, id(R.id.panelFiles).getVisibility());
        assertEquals(View.GONE, id(R.id.panelPush).getVisibility());
        assertTrue(text(R.id.textUpdateState).startsWith("当前版本"));
        assertTrue(text(R.id.textAdbState).contains("未获取"));
        assertEquals("127.0.0.1:5555", ((EditText) id(R.id.editTarget)).getText().toString());
    }

    @Test
    public void tabButtonsSwitchPanels() {
        id(R.id.btnTabScan).performClick();
        idle();
        assertEquals(View.VISIBLE, id(R.id.panelScan).getVisibility());
        assertEquals(View.GONE, id(R.id.panelSettings).getVisibility());

        id(R.id.btnTabSettings).performClick();
        idle();
        assertEquals(View.VISIBLE, id(R.id.panelSettings).getVisibility());

        id(R.id.btnTabFiles).performClick();
        idle();
        assertEquals(View.VISIBLE, id(R.id.panelFiles).getVisibility());

        id(R.id.btnTabPush).performClick();
        idle();
        assertEquals(View.VISIBLE, id(R.id.panelPush).getVisibility());
    }

    @Test
    public void scanPortFallsBackTo5555() {
        EditText port = (EditText) id(R.id.editScanPort);
        port.setText("8080");
        assertEquals(8080, activity.scanPort());

        port.setText("0");
        assertEquals(5555, activity.scanPort());

        port.setText("65536");
        assertEquals(5555, activity.scanPort());

        port.setText("abc");
        assertEquals(5555, activity.scanPort());

        port.setText("");
        assertEquals(5555, activity.scanPort());
    }

    @Test
    public void loadDirShowsFoldersApksAndParent() throws Exception {
        File root = Files.createTempDirectory("browse").toFile();
        File sub = new File(root, "subdir");
        assertTrue(sub.mkdirs());
        File apk = new File(root, "demo.apk");
        Files.write(apk.toPath(), new byte[2048]);
        // .1 结尾的文件（典型 xxx.apk.1，分卷/被下载器改名）也要列出来
        Files.write(new File(root, "split.apk.1").toPath(), new byte[1024]);
        Files.write(new File(root, "part.1").toPath(), new byte[10]);
        Files.write(new File(root, "note.txt").toPath(), new byte[10]);
        File hidden = new File(root, ".hidden.apk");
        Files.write(hidden.toPath(), new byte[10]);

        activity.loadDir(root);
        idle();

        LinearLayout list = (LinearLayout) id(R.id.listFiles);
        String path = text(R.id.textPath);
        assertTrue("textPath=" + path, path.contains("APK 3 个"));
        // 上级目录 + subdir + demo.apk + split.apk.1 + part.1（隐藏文件和非 APK 不显示）
        assertTrue("rows=" + list.getChildCount(), list.getChildCount() == 5);
        assertEquals("‹ 上级目录", ((TextView) list.getChildAt(0)).getText().toString());
        assertEquals("[目录] subdir", ((TextView) list.getChildAt(1)).getText().toString());
        String row2 = ((TextView) list.getChildAt(2)).getText().toString();
        assertTrue(row2, row2.startsWith("[APK] demo.apk"));
        assertTrue(row2, row2.contains("2.0 KB"));
        String row3 = ((TextView) list.getChildAt(3)).getText().toString();
        assertTrue(row3, row3.startsWith("[APK.1] part.1"));
        String row4 = ((TextView) list.getChildAt(4)).getText().toString();
        assertTrue(row4, row4.startsWith("[APK.1] split.apk.1"));
        assertTrue(row4, row4.contains("1.0 KB"));
    }

    @Test
    public void installableNamesCoverApkAndDotOne() {
        assertTrue(MainActivity.isInstallableName("base.apk"));
        assertTrue(MainActivity.isInstallableName("BASE.APK"));
        assertTrue(MainActivity.isInstallableName("base.apk.1"));
        assertTrue(MainActivity.isInstallableName("movie.mkv.1"));
        assertTrue(MainActivity.isInstallableName("download.1"));
        assertFalse(MainActivity.isInstallableName("note.txt"));
        assertFalse(MainActivity.isInstallableName("apk"));
        assertFalse(MainActivity.isInstallableName("x.apk1"));

        assertEquals("[APK] ", MainActivity.installableLabel(new File("a.apk")));
        assertEquals("[APK.1] ", MainActivity.installableLabel(new File("a.apk.1")));
        assertEquals("[APK.1] ", MainActivity.installableLabel(new File("a.1")));
    }

    @Test
    public void logKeepsOnlyRecentHistory() {
        for (int i = 0; i < 5000; i++) {
            activity.log("line " + i + " ..............................................");
        }
        idle();
        int length = text(R.id.textLog).length();
        assertTrue("日志应被裁剪，实际 " + length, length <= 30000);
        assertTrue(text(R.id.textLog).contains("line 4999"));
    }

    @Test
    public void adbBinaryIsExtractedFromAssets() throws Exception {
        AdbRunner runner = new AdbRunner(activity, activity);
        File adb = runner.ensureAdb();
        assertTrue(adb.isFile());
        assertEquals(2546616, adb.length());
        assertTrue(AdbRunner.isElf(adb));
        assertTrue(adb.canExecute());
        // 二次调用不会重复解压
        File again = runner.ensureAdb();
        assertEquals(adb.getAbsolutePath(), again.getAbsolutePath());
    }

    @Test
    public void installWithoutUsefulAdbFallsBackToSystemInstaller() throws Exception {
        File apk = File.createTempFile("fake", ".apk");
        Files.write(apk.toPath(), "not a real apk".getBytes(StandardCharsets.UTF_8));

        activity.installFile(apk);

        ShadowActivity shadowActivity = Shadows.shadowOf(activity);
        Intent intent = null;
        Intent stray;
        while ((stray = shadowActivity.getNextStartedActivity()) != null) {
            if (Intent.ACTION_VIEW.equals(stray.getAction())) {
                intent = stray;
                break;
            }
        }
        for (int i = 0; i < 200 && intent == null; i++) {
            idle();
            Intent next = shadowActivity.getNextStartedActivity();
            if (next != null && Intent.ACTION_VIEW.equals(next.getAction())) {
                intent = next;
            } else if (next == null) {
                Thread.sleep(50);
            }
        }
        assertNotNull("ADB 不可用时应拉起系统安装器，日志：" + text(R.id.textLog), intent);
        assertEquals(Intent.ACTION_VIEW, intent.getAction());
        assertEquals("application/vnd.android.package-archive", intent.getType());
        assertNotNull(intent.getData());
        assertTrue(intent.getData().toString().startsWith("content://com.tv.adbinstall.apk/"));
    }

    /** 取下一个 ACTION_VIEW intent（跳过权限申请之类的其它 intent）。 */
    private Intent pollViewIntent(ShadowActivity shadowActivity) {
        idle();
        Intent next;
        while ((next = shadowActivity.getNextStartedActivity()) != null) {
            if (Intent.ACTION_VIEW.equals(next.getAction())) {
                return next;
            }
        }
        return null;
    }

    private String readProviderFile(Uri uri) throws Exception {
        try (java.io.InputStream in = activity.getContentResolver().openInputStream(uri)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int read;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    /**
     * 回归测试：先点 A 取消，再点 B，必须是 B。
     * 之前所有 APK 都写到固定的 cache/install.apk（URI 也不变），系统安装器会复用上一次的解析结果。
     */
    @Test
    public void consecutiveInstallsUseFreshCacheFile() throws Exception {
        File a = File.createTempFile("app-a", ".apk");
        Files.write(a.toPath(), "AAAA-content".getBytes(StandardCharsets.UTF_8));
        File b = File.createTempFile("app-b", ".apk");
        Files.write(b.toPath(), "BBBBBBBB-content".getBytes(StandardCharsets.UTF_8));

        ShadowActivity shadowActivity = Shadows.shadowOf(activity);

        Intent first = null;
        for (int i = 0; i < 60 && first == null; i++) {
            activity.installFile(a);
            first = pollViewIntent(shadowActivity);
            if (first == null) {
                Thread.sleep(50);
            }
        }
        assertNotNull("第一次安装应拉起系统安装器", first);
        String firstText = readProviderFile(first.getData());
        assertEquals("AAAA-content", firstText);

        Thread.sleep(10); // 让两次的时间戳一定不同

        Intent second = null;
        for (int i = 0; i < 60 && second == null; i++) {
            activity.installFile(b);
            second = pollViewIntent(shadowActivity);
            if (second == null) {
                Thread.sleep(50);
            }
        }
        assertNotNull("第二次安装应拉起系统安装器", second);

        assertNotEquals("两次安装不能共用同一个缓存 URI（否则会装成上一个 APK）",
                first.getData(), second.getData());
        assertEquals("BBBBBBBB-content", readProviderFile(second.getData()));
        // 旧的缓存 APK 应被清掉，避免越积越多
        assertFalse("上一次的缓存文件应已删除",
                new File(activity.getCacheDir(), first.getData().getLastPathSegment()).exists());
        assertTrue("当前这次的文件应存在",
                new File(activity.getCacheDir(), second.getData().getLastPathSegment()).exists());
    }

    @Test
    public void cacheFilesAreUniqueAndPruned() throws Exception {
        File keep = activity.newInstallCacheFile("install");
        File stale = activity.newInstallCacheFile("install");
        assertNotEquals(keep.getName(), stale.getName());
        assertTrue(stale.createNewFile());
        activity.cleanupOldCacheApks(keep);
        assertFalse(stale.exists());
    }

    @Test
    public void pushTabStartsServerWhenStorageGranted() {
        Shadows.shadowOf(activity.getApplication())
                .grantPermissions(Manifest.permission.READ_EXTERNAL_STORAGE,
                        Manifest.permission.WRITE_EXTERNAL_STORAGE);
        id(R.id.btnTabPush).performClick();
        idle();
        String url = text(R.id.textPushUrl);
        // 要么给出可访问地址，要么明确提示没网络
        assertTrue(url, url.startsWith("http://") || url.equals("未连接网络"));
        if (url.startsWith("http://")) {
            assertTrue(url.contains(":56789") || url.matches(".*:\\d{5}$"));
        }
        controller.pause().stop().destroy();
        // onDestroy 之后服务应已停止，重建不会崩溃
        controller = Robolectric.buildActivity(MainActivity.class).setup();
        activity = controller.get();
        idle();
        assertTrue(text(R.id.textLog).contains("就绪"));
    }
}
