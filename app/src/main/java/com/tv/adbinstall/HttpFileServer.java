package com.tv.adbinstall;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PushbackInputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 手机 → 电视 的传文件服务（HTTP）。
 *
 * 电视上跑一个极简 HTTP 服务：浏览器/手机扫码打开上传页，multipart POST 上传，
 * 文件落到 /sdcard/AdbInstaller，之后在「文件目录」里就能直接安装。
 *
 * 行为与原版一致：端口从 56789 起最多尝试 21 个；GET /files 返回 JSON 列表；
 * 其它 GET 返回上传页；POST 走 multipart/form-data。
 */
public final class HttpFileServer {

    private static final int MAX_NAME_LEN = 120;
    private static final int PORT_TRIES = 20;

    public interface Listener {
        void onServerLog(String message);
    }

    private final File dir;
    private final int basePort;
    private final Listener listener;
    private volatile int port;
    private volatile boolean running;
    private ServerSocket server;

    public HttpFileServer(File dir, int basePort, Listener listener) {
        this.dir = dir;
        this.basePort = basePort;
        this.port = basePort;
        this.listener = listener;
    }

    public boolean isRunning() {
        return running;
    }

    public int getPort() {
        return port;
    }

    public File getDir() {
        return dir;
    }

    public synchronized void start() {
        if (running) {
            return;
        }
        try {
            if (!dir.exists() && !dir.mkdirs()) {
                log("创建目录失败：" + dir.getAbsolutePath());
            }
        } catch (Exception e) {
            log("创建目录失败：" + e.getMessage());
        }
        IOException lastError = null;
        for (int i = 0; i <= PORT_TRIES; i++) {
            int candidate = basePort + i;
            try {
                server = new ServerSocket(candidate);
                port = candidate;
                running = true;
                final ServerSocket socket = server;
                Thread acceptor = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        acceptLoop(socket);
                    }
                }, "push-server");
                acceptor.setDaemon(true);
                acceptor.start();
                if (i == 0) {
                    log("传输服务已启动：端口 " + candidate);
                } else {
                    log("端口 " + basePort + " 被占用，已改用端口 " + candidate);
                }
                return;
            } catch (IOException e) {
                lastError = e;
            }
        }
        running = false;
        port = basePort;
        log("启动传输服务失败：" + basePort + "-" + (basePort + PORT_TRIES) + " 端口都被占用"
                + (lastError == null ? "" : "（" + lastError.getMessage() + "）"));
    }

    public synchronized void stop() {
        running = false;
        if (server != null) {
            try {
                server.close();
            } catch (IOException ignored) {
            }
            server = null;
        }
    }

    private void acceptLoop(ServerSocket serverSocket) {
        while (running) {
            try {
                final Socket socket = serverSocket.accept();
                Thread worker = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        handle(socket);
                    }
                });
                worker.setDaemon(true);
                worker.start();
            } catch (IOException e) {
                if (!running) {
                    return;
                }
                log("accept 失败：" + e.getMessage());
            }
        }
    }

    private void handle(Socket socket) {
        try {
            socket.setSoTimeout(120000);
            try {
                socket.setReceiveBufferSize(262144);
            } catch (Exception ignored) {
            }

            BufferedInputStream in = new BufferedInputStream(socket.getInputStream(), 131072);
            String requestLine = readLine(in);
            if (requestLine == null || requestLine.length() == 0) {
                return;
            }
            String[] parts = requestLine.split(" ");
            String method = parts.length > 0 ? parts[0] : "";
            String path = parts.length > 1 ? parts[1] : "/";

            Map<String, String> headers = new HashMap<>();
            while (true) {
                String line = readLine(in);
                if (line == null || line.length() == 0) {
                    break;
                }
                int colon = line.indexOf(':');
                if (colon > 0) {
                    headers.put(line.substring(0, colon).trim().toLowerCase(Locale.US), line.substring(colon + 1).trim());
                }
            }

            String remote = socket.getInetAddress() == null ? "?" : socket.getInetAddress().getHostAddress();

            if ("POST".equals(method)) {
                String boundary = extractBoundary(headers.get("content-type"));
                if (boundary == null) {
                    sendJson(socket, "{\"ok\":false,\"error\":\"需要 multipart/form-data\"}");
                    return;
                }
                if (!dir.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    dir.mkdirs();
                }
                List<File> received = new ArrayList<>();
                receiveMultipart(new PushbackInputStream(in, 98304), boundary, received);

                StringBuilder json = new StringBuilder();
                json.append("{\"ok\":").append(!received.isEmpty()).append(",\"files\":[");
                for (int i = 0; i < received.size(); i++) {
                    File file = received.get(i);
                    if (i > 0) {
                        json.append(',');
                    }
                    json.append("{\"name\":\"").append(jsonEscape(file.getName()))
                            .append("\",\"size\":").append(file.length()).append('}');
                }
                json.append("]}");
                sendJson(socket, json.toString());
                for (File file : received) {
                    log("已接收 " + remote + " 发来的 " + file.getName() + "（" + humanSize(file.length()) + "）");
                }
                return;
            }

            if (!"GET".equals(method) && !"HEAD".equals(method)) {
                sendJson(socket, "{\"ok\":false,\"error\":\"method not allowed\"}");
                return;
            }

            if (path.startsWith("/files")) {
                sendJson(socket, listJson());
            } else {
                sendHtml(socket, uploadPage());
            }
        } catch (Exception e) {
            log("处理请求出错：" + e.getMessage());
        } finally {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    // ------------------------------------------------------------- multipart

    private void receiveMultipart(PushbackInputStream in, String boundary, List<File> files) throws IOException {
        byte[] marker = ("\r\n--" + boundary).getBytes("ISO-8859-1");
        if (readLine(in) == null) {
            return;
        }
        while (true) {
            String filename = null;
            String line;
            while (true) {
                line = readLine(in);
                if (line == null || line.length() == 0) {
                    break;
                }
                String lower = line.toLowerCase(Locale.US);
                if (lower.startsWith("content-disposition:") && lower.contains("filename")) {
                    filename = extractFilename(line);
                }
            }
            if (line == null) {
                return;
            }

            File file = null;
            FileOutputStream fileOut = null;
            BufferedOutputStream out = null;
            if (filename != null && filename.length() > 0) {
                file = uniqueFile(sanitize(filename));
                fileOut = new FileOutputStream(file);
                out = new BufferedOutputStream(fileOut, 262144);
            }
            try {
                boolean finished = copyUntilBoundary(in, out, marker);
                if (out != null) {
                    try {
                        out.flush();
                        out.close();
                    } catch (IOException ignored) {
                    }
                } else if (fileOut != null) {
                    fileOut.close();
                }
                if (!finished) {
                    if (file == null || file.length() != 0) {
                        return;
                    }
                    //noinspection ResultOfMethodCallIgnored
                    file.delete();
                    return;
                }
                if (file != null) {
                    if (file.length() == 0) {
                        //noinspection ResultOfMethodCallIgnored
                        file.delete();
                    } else {
                        files.add(file);
                    }
                }
                int first = in.read();
                int second = in.read();
                if ((first == '-' && second == '-') || first != '\r') {
                    return;
                }
                if (second != '\n') {
                    return;
                }
            } catch (Throwable t) {
                if (out != null) {
                    try {
                        out.flush();
                        out.close();
                    } catch (IOException ignored) {
                    }
                } else if (fileOut != null) {
                    fileOut.close();
                }
                throw t;
            }
        }
    }

    /** 把数据写到 boundary 为止；找不到 boundary 返回 false。 */
    private static boolean copyUntilBoundary(PushbackInputStream in, OutputStream out, byte[] marker)
            throws IOException {
        int markerLength = marker.length;
        byte[] buffer = new byte[markerLength + 65536];
        int keep = 0;
        while (true) {
            int read = in.read(buffer, keep, 65536);
            if (read < 0) {
                return false;
            }
            int total = keep + read;
            int index = indexOf(buffer, total, marker);
            if (index >= 0) {
                if (out != null && index > 0) {
                    out.write(buffer, 0, index);
                }
                int afterMarker = index + markerLength;
                if (total > afterMarker) {
                    in.unread(buffer, afterMarker, total - afterMarker);
                }
                return true;
            }
            int keepCount = Math.min(markerLength - 1, total);
            int flushCount = total - keepCount;
            if (out != null && flushCount > 0) {
                out.write(buffer, 0, flushCount);
            }
            if (keepCount > 0) {
                System.arraycopy(buffer, flushCount, buffer, 0, keepCount);
            }
            keep = keepCount;
        }
    }

    private static int indexOf(byte[] data, int length, byte[] pattern) {
        int patternLength = pattern.length;
        int max = length - patternLength;
        if (max < 0) {
            return -1;
        }
        byte first = pattern[0];
        for (int i = 0; i <= max; i++) {
            if (data[i] != first) {
                continue;
            }
            int j = 1;
            while (j < patternLength && data[i + j] == pattern[j]) {
                j++;
            }
            if (j == patternLength) {
                return i;
            }
        }
        return -1;
    }

    private static String extractBoundary(String contentType) {
        if (contentType == null) {
            return null;
        }
        int index = contentType.toLowerCase(Locale.US).indexOf("boundary=");
        if (index < 0) {
            return null;
        }
        String value = contentType.substring(index + 9).trim();
        int semicolon = value.indexOf(';');
        if (semicolon >= 0) {
            value = value.substring(0, semicolon).trim();
        }
        if (value.length() > 1 && value.startsWith("\"") && value.endsWith("\"")) {
            value = value.substring(1, value.length() - 1);
        }
        return value.length() == 0 ? null : value;
    }

    private static String extractFilename(String line) {
        int index = line.toLowerCase(Locale.US).indexOf("filename");
        if (index < 0) {
            return null;
        }
        int equals = line.indexOf('=', index);
        if (equals <= 0) {
            return null;
        }
        String value = line.substring(equals + 1).trim();
        if (value.startsWith("\"")) {
            int end = value.indexOf('"', 1);
            value = end > 0 ? value.substring(1, end) : value.substring(1);
        } else {
            int semicolon = value.indexOf(';');
            if (semicolon >= 0) {
                value = value.substring(0, semicolon);
            }
        }
        return value.trim();
    }

    /** 文件名去路径、去控制字符、限长，空名给个默认值。 */
    static String sanitize(String name) {
        String value = name.replace('\\', '/');
        int slash = value.lastIndexOf('/');
        if (slash >= 0) {
            value = value.substring(slash + 1);
        }
        value = value.replaceAll("[\\p{Cntrl}]", "").trim();
        if (value.length() == 0 || ".".equals(value) || "..".equals(value)) {
            value = "upload_" + System.currentTimeMillis();
        }
        if (value.length() <= MAX_NAME_LEN) {
            return value;
        }
        String extension = "";
        int dot = value.lastIndexOf('.');
        if (dot > 0 && value.length() - dot <= 12) {
            extension = value.substring(dot);
        }
        return value.substring(0, MAX_NAME_LEN - extension.length()) + extension;
    }

    private File uniqueFile(String name) {
        File file = new File(dir, name);
        if (!file.exists()) {
            return file;
        }
        String base = name;
        String extension = "";
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            base = name.substring(0, dot);
            extension = name.substring(dot);
        }
        for (int i = 1; i < 1000; i++) {
            File candidate = new File(dir, base + "-" + i + extension);
            if (!candidate.exists()) {
                return candidate;
            }
        }
        return new File(dir, base + "-" + System.currentTimeMillis() + extension);
    }

    // --------------------------------------------------------------- 响应

    private void sendHtml(Socket socket, String html) throws IOException {
        byte[] body = html.getBytes("UTF-8");
        String header = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: "
                + body.length + "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n";
        OutputStream out = socket.getOutputStream();
        out.write(header.getBytes("ISO-8859-1"));
        out.write(body);
        out.flush();
    }

    private void sendJson(Socket socket, String json) throws IOException {
        byte[] body = json.getBytes("UTF-8");
        String header = "HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: "
                + body.length + "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n";
        OutputStream out = socket.getOutputStream();
        out.write(header.getBytes("ISO-8859-1"));
        out.write(body);
        out.flush();
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(128);
        boolean sawAnything = false;
        while (true) {
            int value = in.read();
            if (value == -1) {
                break;
            }
            if (value == '\n') {
                sawAnything = true;
                break;
            }
            if (value != '\r') {
                out.write(value);
            }
            sawAnything = true;
        }
        return sawAnything ? new String(out.toByteArray(), "ISO-8859-1") : null;
    }

    private String listJson() {
        StringBuilder json = new StringBuilder("{\"dir\":\"");
        json.append(jsonEscape(dir.getAbsolutePath())).append("\",\"files\":[");
        File[] files = dir.listFiles();
        if (files != null) {
            boolean first = true;
            for (File file : files) {
                if (file.isFile()) {
                    if (!first) {
                        json.append(',');
                    }
                    json.append("{\"name\":\"").append(jsonEscape(file.getName()))
                            .append("\",\"size\":").append(file.length()).append('}');
                    first = false;
                }
            }
        }
        json.append("]}");
        return json.toString();
    }

    static String jsonEscape(String value) {
        StringBuilder out = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '\t':
                    out.append("\\t");
                    break;
                case '\n':
                    out.append("\\n");
                    break;
                case '\r':
                    out.append("\\r");
                    break;
                case '"':
                    out.append("\\\"");
                    break;
                case '\\':
                    out.append("\\\\");
                    break;
                default:
                    if (c < ' ') {
                        out.append(String.format(Locale.US, "\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
            }
        }
        return out.toString();
    }

    /** 上传页与扫码页面的 HTML（与原版一致）。 */
    private String uploadPage() {
        return UploadPage.HEAD + dir.getAbsolutePath() + UploadPage.TAIL;
    }

    // ------------------------------------------------------------- 网络信息

    /** 本机局域网 IPv4：优先 192.168/10./172.16-31，找不到就用第一个。 */
    public static String localIpv4() {
        List<String> addresses = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface nif = interfaces.nextElement();
                if (!nif.isUp() || nif.isLoopback()) {
                    continue;
                }
                Enumeration<InetAddress> inetAddresses = nif.getInetAddresses();
                while (inetAddresses.hasMoreElements()) {
                    InetAddress address = inetAddresses.nextElement();
                    if (address instanceof Inet4Address && !address.isLoopbackAddress()) {
                        String host = address.getHostAddress();
                        if (host != null && !host.startsWith("169.254.")) {
                            addresses.add(host);
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        for (String address : addresses) {
            if (address.startsWith("192.168.") || address.startsWith("10.") || isPrivate172(address)) {
                return address;
            }
        }
        return addresses.isEmpty() ? null : addresses.get(0);
    }

    private static boolean isPrivate172(String address) {
        if (!address.startsWith("172.")) {
            return false;
        }
        int firstDot = address.indexOf('.');
        if (firstDot < 0) {
            return false;
        }
        int start = firstDot + 1;
        int secondDot = address.indexOf('.', start);
        if (secondDot < 0) {
            return false;
        }
        try {
            int second = Integer.parseInt(address.substring(start, secondDot));
            return second >= 16 && second <= 31;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    static String humanSize(long size) {
        if (size < 1024) {
            return size + " B";
        }
        if (size < 1048576) {
            return String.format(Locale.US, "%.1f KB", size / 1024.0d);
        }
        if (size < 1073741824) {
            return String.format(Locale.US, "%.1f MB", size / 1048576.0d);
        }
        return String.format(Locale.US, "%.2f GB", size / 1073741824.0d);
    }

    private void log(String message) {
        if (listener != null) {
            listener.onServerLog(message);
        }
    }
}
