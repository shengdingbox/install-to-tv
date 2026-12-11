package com.tv.adbinstall;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** 更新检查：JSON 解析、HTTP 下载（用本地极简 HTTP 服务，避免依赖 JDK 的 HttpServer）。 */
public class UpdateCheckerTest {

    private MiniHttp http;
    private String base;
    private final List<String> logs = new ArrayList<>();

    @Before
    public void setUp() throws Exception {
        byte[] apk = new byte[100000];
        for (int i = 0; i < apk.length; i++) {
            apk[i] = (byte) (i % 251);
        }
        http = new MiniHttp();
        http.route("/releases.json", 200,
                ("{\"tag_name\":\"v1.17\",\"assets\":[{\"browser_download_url\":"
                        + "\"https://github.com/shengdingbox/install-to-tv/releases/download/v1.17/app.apk\"}]}")
                        .getBytes(StandardCharsets.UTF_8));
        http.route("/version.json", 200,
                "{\"versionCode\":18,\"versionName\":\"1.17\",\"apk\":\"https://example.com/x.apk\"}"
                        .getBytes(StandardCharsets.UTF_8));
        http.route("/app.apk", 200, apk);
        base = "http://127.0.0.1:" + http.port();
        http.start();
    }

    @After
    public void tearDown() {
        if (http != null) {
            http.close();
        }
    }

    @Test
    public void parsesGithubReleaseJson() throws Exception {
        UpdateChecker.UpdateInfo info = UpdateChecker.parseGithubApi(
                "{\"tag_name\":\"v1.17\",\"assets\":[{\"browser_download_url\":\"https://x/app.apk\"}]}");
        assertEquals("1.17", info.versionName);
        assertEquals("https://x/app.apk", info.apkUrl);
        assertTrue(info.hasDownload());
    }

    @Test
    public void parsesVersionJson() throws Exception {
        UpdateChecker.UpdateInfo info = UpdateChecker.parseVersionJson(
                "{\"versionCode\":18,\"versionName\":\"1.17\",\"apk\":\"https://x/y.apk\"}");
        assertEquals(18, info.versionCode);
        assertEquals("1.17", info.versionName);
        assertEquals("https://x/y.apk", info.apkUrl);
    }

    @Test
    public void githubJsonWithoutApkAssetIsMarkedUnavailable() throws Exception {
        UpdateChecker.UpdateInfo info = UpdateChecker.parseGithubApi(
                "{\"tag_name\":\"v9\",\"assets\":[{\"browser_download_url\":\"https://x/readme.txt\"}]}");
        assertFalse(info.hasDownload());
    }

    @Test
    public void httpGetFetchesText() throws Exception {
        String json = UpdateChecker.httpGet(base + "/version.json");
        assertTrue(json.contains("\"versionName\":\"1.17\""));
    }

    @Test
    public void httpGetFailsOnNon200() {
        try {
            UpdateChecker.httpGet(base + "/missing");
            fail("404 应抛异常");
        } catch (IOException e) {
            assertTrue(e.getMessage().contains("404"));
        }
    }

    @Test
    public void downloadWritesFileAndReportsProgress() throws Exception {
        File destination = new File(Files.createTempDirectory("dl").toFile(), "update.apk");
        final int[] last = {-2};
        final long[] lastReceived = {0};
        UpdateChecker checker = new UpdateChecker(new UpdateChecker.Logger() {
            @Override
            public void log(String message) {
                logs.add(message);
            }
        });
        File result = checker.download(base + "/app.apk", destination, new UpdateChecker.Progress() {
            @Override
            public void onProgress(int percent, long received, long total) {
                last[0] = percent;
                lastReceived[0] = received;
                assertEquals(100000L, total);
            }
        });
        assertEquals(100000L, lastReceived[0]);
        assertEquals(destination.getAbsoluteFile(), result.getAbsoluteFile());
        assertEquals(100000, destination.length());
        assertEquals(100, last[0]);
        byte[] bytes = Files.readAllBytes(destination.toPath());
        assertEquals((byte) (99999 % 251), bytes[99999]);
    }

    @Test
    public void downloadFailureIsReported() throws Exception {
        File destination = new File(Files.createTempDirectory("dl2").toFile(), "update.apk");
        UpdateChecker checker = new UpdateChecker(new UpdateChecker.Logger() {
            @Override
            public void log(String message) {
                logs.add(message);
            }
        });
        try {
            checker.download(base + "/missing", destination, null);
            fail("应下载失败");
        } catch (IOException e) {
            assertTrue(logs.toString().contains("下载失败"));
        }
    }

    /** 极简 HTTP 服务：只处理 GET，路径 → 状态码/字节。 */
    private static final class MiniHttp implements Closeable {
        private final ServerSocket socket;
        private final Map<String, Object[]> routes = new HashMap<>();
        private volatile boolean running;
        private Thread thread;

        MiniHttp() throws IOException {
            socket = new ServerSocket(0);
        }

        int port() {
            return socket.getLocalPort();
        }

        void route(String path, int status, byte[] body) {
            routes.put(path, new Object[]{status, body});
        }

        void start() {
            running = true;
            thread = new Thread(new Runnable() {
                @Override
                public void run() {
                    while (running) {
                        try (Socket client = socket.accept()) {
                            serve(client);
                        } catch (IOException e) {
                            if (!running) {
                                return;
                            }
                        }
                    }
                }
            });
            thread.setDaemon(true);
            thread.start();
        }

        private void serve(Socket client) throws IOException {
            InputStream in = client.getInputStream();
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            String path = "/";
            int value;
            int stage = 0;
            while ((value = in.read()) != -1) {
                if (value == '\n') {
                    String text = new String(line.toByteArray(), StandardCharsets.ISO_8859_1).trim();
                    line.reset();
                    if (stage == 0 && text.contains(" ")) {
                        path = text.split(" ")[1];
                    }
                    if (text.length() == 0) {
                        break;
                    }
                    stage++;
                } else if (value != '\r') {
                    line.write(value);
                }
            }
            Object[] route = routes.get(path);
            int status = route == null ? 404 : (Integer) route[0];
            byte[] body = route == null ? new byte[0] : (byte[]) route[1];
            OutputStream out = client.getOutputStream();
            String header = "HTTP/1.1 " + status + " " + (status == 200 ? "OK" : "Not Found") + "\r\n"
                    + "Content-Length: " + body.length + "\r\nConnection: close\r\n\r\n";
            out.write(header.getBytes(StandardCharsets.ISO_8859_1));
            out.write(body);
            out.flush();
        }

        @Override
        public void close() {
            running = false;
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }
}
