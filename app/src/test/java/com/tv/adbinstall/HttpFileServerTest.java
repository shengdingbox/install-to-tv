package com.tv.adbinstall;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * 推送文件服务：真起一个 HTTP 服务，走真实 multipart 上传/列表/上传页请求。
 */
public class HttpFileServerTest {

    private File dir;
    private HttpFileServer server;
    private int port;
    private final List<String> logs = new ArrayList<>();

    @Before
    public void setUp() throws Exception {
        dir = Files.createTempDirectory("pushdir").toFile();
        port = freePort();
        server = new HttpFileServer(dir, port, new HttpFileServer.Listener() {
            @Override
            public void onServerLog(String message) {
                synchronized (logs) {
                    logs.add(message);
                }
            }
        });
        server.start();
        assertTrue("服务应启动成功", server.isRunning());
        assertEquals(port, server.getPort());
    }

    @After
    public void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    private static int freePort() throws Exception {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    /** 用原始 socket 拼 multipart 请求，避免依赖客户端库。 */
    private String postMultipart(String boundary, String filename, byte[] content) throws Exception {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
        body.write(("Content-Disposition: form-data; name=\"file\"; filename=\"" + filename + "\"\r\n")
                .getBytes(StandardCharsets.UTF_8));
        body.write("Content-Type: application/octet-stream\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
        body.write(content);
        body.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.ISO_8859_1));
        return post("/upload", "multipart/form-data; boundary=" + boundary, body.toByteArray());
    }

    private String post(String path, String contentType, byte[] body) throws Exception {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            String header = "POST " + path + " HTTP/1.1\r\nHost: 127.0.0.1\r\n"
                    + "Content-Type: " + contentType + "\r\n"
                    + "Content-Length: " + body.length + "\r\n\r\n";
            OutputStream out = socket.getOutputStream();
            out.write(header.getBytes(StandardCharsets.ISO_8859_1));
            out.write(body);
            out.flush();
            return readAll(socket.getInputStream());
        }
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) > 0) {
            out.write(buffer, 0, read);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private String get(String path) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL("http://127.0.0.1:" + port + path).openConnection();
        connection.setConnectTimeout(3000);
        connection.setReadTimeout(3000);
        try (InputStream in = connection.getInputStream()) {
            return readAll(in);
        } finally {
            connection.disconnect();
        }
    }

    @Test
    public void uploadSavesFileAndReportsJson() throws Exception {
        byte[] content = "hello adb installer".getBytes(StandardCharsets.UTF_8);
        String response = postMultipart("----testboundary", "demo.apk", content);
        assertTrue(response, response.contains("\"ok\":true"));
        assertTrue(response, response.contains("\"name\":\"demo.apk\""));
        assertTrue(response, response.contains("\"size\":" + content.length));

        File saved = new File(dir, "demo.apk");
        assertTrue("文件应落盘", saved.isFile());
        assertTrue(contentEquals(saved, content));

        synchronized (logs) {
            assertTrue("应记录接收日志: " + logs, logs.toString().contains("已接收"));
        }
    }

    @Test
    public void duplicateNamesGetSuffix() throws Exception {
        byte[] content = "1".getBytes(StandardCharsets.UTF_8);
        postMultipart("b", "same.apk", content);
        postMultipart("b", "same.apk", content);
        assertTrue(new File(dir, "same.apk").isFile());
        assertTrue(new File(dir, "same-1.apk").isFile());
    }

    @Test
    public void pathTraversalIsStripped() throws Exception {
        postMultipart("b", "../../evil.apk", "x".getBytes(StandardCharsets.UTF_8));
        assertTrue(new File(dir, "evil.apk").isFile());
        assertFalse(new File(dir.getParentFile(), "evil.apk").exists());
    }

    @Test
    public void filesEndpointListsSavedFiles() throws Exception {
        postMultipart("b", "a.apk", "1234".getBytes(StandardCharsets.UTF_8));
        String json = get("/files");
        assertTrue(json, json.contains("\"dir\":\"" + dir.getAbsolutePath() + "\""));
        assertTrue(json, json.contains("\"name\":\"a.apk\""));
        assertTrue(json, json.contains("\"size\":4"));
    }

    @Test
    public void uploadPageContainsDirectory() throws Exception {
        String html = get("/");
        assertTrue(html.contains("推送文件到电视"));
        assertTrue(html.contains("保存目录："));
        assertTrue(html.contains(dir.getAbsolutePath()));
    }

    @Test
    public void postWithoutMultipartReturnsError() throws Exception {
        String response = post("/upload", "text/plain", "hello".getBytes(StandardCharsets.UTF_8));
        assertTrue(response, response.contains("需要 multipart/form-data"));
    }

    @Test
    public void putMethodIsRejected() throws Exception {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.getOutputStream().write("PUT / HTTP/1.1\r\nHost: x\r\nContent-Length: 0\r\n\r\n"
                    .getBytes(StandardCharsets.ISO_8859_1));
            String response = readAll(socket.getInputStream());
            assertTrue(response, response.contains("method not allowed"));
        }
    }

    @Test
    public void sanitizeKeepsNamesSafe() {
        assertEquals("evil.apk", HttpFileServer.sanitize("../../evil.apk"));
        assertEquals("evil.apk", HttpFileServer.sanitize("C:\\tmp\\evil.apk"));
        assertTrue(HttpFileServer.sanitize("..").startsWith("upload_"));
        assertTrue(HttpFileServer.sanitize("   ").startsWith("upload_"));
        String longName = HttpFileServer.sanitize(repeat('a', 200) + ".apk");
        assertTrue(longName.length() <= 120);
        assertTrue(longName.endsWith(".apk"));
    }

    @Test
    public void jsonEscapeHandlesSpecials() {
        assertEquals("a\\\"b", HttpFileServer.jsonEscape("a\"b"));
        assertEquals("a\\\\b", HttpFileServer.jsonEscape("a\\b"));
        assertEquals("a\\nb", HttpFileServer.jsonEscape("a\nb"));
        assertEquals("a\\u0001b", HttpFileServer.jsonEscape("a\u0001b"));
    }

    @Test
    public void occupiesNextPortWhenBusy() throws Exception {
        // 占用 basePort，服务应自动换到下一个端口
        try (ServerSocket blocker = new ServerSocket(0)) {
            int blocked = blocker.getLocalPort();
            File otherDir = Files.createTempDirectory("pushdir2").toFile();
            HttpFileServer fallback = new HttpFileServer(otherDir, blocked, null);
            fallback.start();
            try {
                assertTrue(fallback.isRunning());
                assertEquals(blocked + 1, fallback.getPort());
            } finally {
                fallback.stop();
            }
        }
    }

    private static boolean contentEquals(File file, byte[] expected) throws Exception {
        byte[] actual = Files.readAllBytes(file.toPath());
        if (actual.length != expected.length) {
            return false;
        }
        for (int i = 0; i < actual.length; i++) {
            if (actual[i] != expected[i]) {
                return false;
            }
        }
        return true;
    }

    private static String repeat(char c, int count) {
        StringBuilder builder = new StringBuilder(count);
        for (int i = 0; i < count; i++) {
            builder.append(c);
        }
        return builder.toString();
    }
}
