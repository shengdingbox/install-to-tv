package com.tv.adbinstall;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 应用内更新检查：走本仓库的 GitHub Releases API（经 gh-proxy 加速），
 * 失败时回退到仓库里的 version.json（三个镜像按优先级尝试）。
 * 网络与解析逻辑独立出来，便于单元测试。
 */
public final class UpdateChecker {

    /** 项目仓库（本仓库）：更新检查只认这里。 */
    public static final String REPO = "shengdingbox/install-to-tv";

    public static final String GITHUB_PREFIX = "https://github.com/";
    /** GitHub 加速代理（国内网络常用），可换成你自己的反代。 */
    public static final String GH_PROXY_PREFIX = "https://gh-proxy.org/";

    /** GitHub Releases 最新版本查询（经加速代理）。 */
    public static final String UPDATE_API_URL =
            GH_PROXY_PREFIX + "https://api.github.com/repos/" + REPO + "/releases/latest";

    /** 依次尝试的 version.json 镜像（cdn.jsdelivr → gh-proxy → raw）。 */
    public static final String[] UPDATE_JSON_URLS = {
            "https://cdn.jsdelivr.net/gh/" + REPO + "@main/version.json",
            GH_PROXY_PREFIX + "https://raw.githubusercontent.com/" + REPO + "/main/version.json",
            "https://raw.githubusercontent.com/" + REPO + "/main/version.json"
    };

    private static final String USER_AGENT = "install-to-tv";
    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int READ_TIMEOUT_MS = 15000;
    private static final int DOWNLOAD_CONNECT_TIMEOUT_MS = 20000;
    private static final int DOWNLOAD_READ_TIMEOUT_MS = 30000;

    public interface Logger {
        void log(String message);
    }

    /** 一次检查得到的结果。 */
    public static final class UpdateInfo {
        public final String versionName;
        public final String apkUrl;
        public final int versionCode;

        public UpdateInfo(String versionName, String apkUrl, int versionCode) {
            this.versionName = versionName == null ? "" : versionName;
            this.apkUrl = apkUrl == null ? "" : apkUrl;
            this.versionCode = versionCode;
        }

        public boolean hasDownload() {
            return apkUrl.length() > 0;
        }

        public boolean hasVersion() {
            return versionName.length() > 0;
        }
    }

    /** 下载进度回调（percent 0-100，未知总量时为 -1；received/total 单位字节）。 */
    public interface Progress {
        void onProgress(int percent, long received, long total);
    }

    private final Logger logger;

    public UpdateChecker(Logger logger) {
        this.logger = logger;
    }

    /**
     * 查最新版本：GitHub API 优先，拿不到再依次试 version.json 镜像。
     *
     * @return 结果，全部失败返回 null
     */
    public UpdateInfo findLatest() {
        UpdateInfo info = null;
        try {
            info = parseGithubApi(httpGet(UPDATE_API_URL));
            if (info.hasVersion()) {
                logger.log("版本信息来自 GitHub API（经 gh-proxy）：v" + info.versionName);
            }
        } catch (Exception e) {
            logger.log("GitHub API 不可用: " + Util.describe(e));
        }

        if (info == null || !info.hasDownload() || !info.hasVersion()) {
            UpdateInfo best = null;
            int bestCode = -1;
            for (String url : UPDATE_JSON_URLS) {
                try {
                    UpdateInfo candidate = parseVersionJson(httpGet(url));
                    if (candidate.versionCode > bestCode && candidate.hasDownload()) {
                        best = candidate;
                        bestCode = candidate.versionCode;
                        logger.log("版本信息来自 " + Util.hostOf(url) + "：v" + candidate.versionName);
                    }
                } catch (Exception e) {
                    logger.log("从 " + Util.hostOf(url) + " 取版本信息失败: " + Util.describe(e));
                }
            }
            if (best != null) {
                info = best;
            }
        }
        if (info == null || !info.hasDownload()) {
            return null;
        }
        return info;
    }

    /** 解析 GitHub releases/latest 的 JSON。 */
    public static UpdateInfo parseGithubApi(String json) throws Exception {
        JSONObject object = new JSONObject(json);
        String tag = object.optString("tag_name", "");
        if (tag.startsWith("v")) {
            tag = tag.substring(1);
        }
        String apkUrl = "";
        JSONArray assets = object.optJSONArray("assets");
        if (assets != null) {
            for (int i = 0; i < assets.length(); i++) {
                String url = assets.getJSONObject(i).optString("browser_download_url", "");
                if (url.endsWith(".apk")) {
                    apkUrl = url;
                    break;
                }
            }
        }
        return new UpdateInfo(tag, apkUrl, 0);
    }

    /** 解析仓库里的 version.json：{"versionCode":18,"versionName":"1.17","apk":"https://..."} */
    public static UpdateInfo parseVersionJson(String json) throws Exception {
        JSONObject object = new JSONObject(json);
        return new UpdateInfo(
                object.optString("versionName", ""),
                object.optString("apk", ""),
                object.optInt("versionCode", 0));
    }

    /** 简单 GET，返回 UTF-8 文本。 */
    public static String httpGet(String url) throws IOException {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setInstanceFollowRedirects(true);
            connection.setRequestProperty("User-Agent", USER_AGENT);
            int code = connection.getResponseCode();
            if (code != 200) {
                throw new IOException("HTTP " + code);
            }
            try (InputStream in = new BufferedInputStream(connection.getInputStream(), 16384)) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) > 0) {
                    out.write(buffer, 0, read);
                }
                return new String(out.toByteArray(), "UTF-8");
            }
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    /**
     * 下载 APK。GitHub 直链会自动改走 gh-proxy，两个地址依次尝试。
     *
     * @param destination 目标文件（存在会先删除）
     * @return 下载好的文件
     */
    public File download(String url, File destination, Progress progress) throws IOException {
        String[] candidates = url.startsWith(GITHUB_PREFIX)
                ? new String[]{GH_PROXY_PREFIX + url, url}
                : new String[]{url};

        IOException lastError = null;
        for (String candidate : candidates) {
            HttpURLConnection connection = null;
            try {
                if (destination.exists() && !destination.delete()) {
                    throw new IOException("无法删除旧的 update.apk");
                }
                connection = (HttpURLConnection) new URL(candidate).openConnection();
                connection.setConnectTimeout(DOWNLOAD_CONNECT_TIMEOUT_MS);
                connection.setReadTimeout(DOWNLOAD_READ_TIMEOUT_MS);
                connection.setInstanceFollowRedirects(true);
                connection.setRequestProperty("User-Agent", USER_AGENT);
                int code = connection.getResponseCode();
                if (code != 200) {
                    throw new IOException("HTTP " + code);
                }
                long total = connection.getContentLength();
                long received = 0;
                try (InputStream in = new BufferedInputStream(connection.getInputStream(), 65536);
                     FileOutputStream out = new FileOutputStream(destination)) {
                    byte[] buffer = new byte[65536];
                    int read;
                    while ((read = in.read(buffer)) > 0) {
                        out.write(buffer, 0, read);
                        received += read;
                        if (progress != null) {
                            progress.onProgress(total > 0 ? (int) (received * 100 / total) : -1, received, total);
                        }
                    }
                    out.flush();
                }
                if (destination.length() == 0) {
                    throw new IOException("下载内容为空");
                }
                return destination;
            } catch (IOException e) {
                lastError = e;
                logger.log("下载失败（" + Util.hostOf(candidate) + "）: " + Util.describe(e));
            } finally {
                if (connection != null) {
                    connection.disconnect();
                }
            }
        }
        throw lastError != null ? lastError : new IOException("下载失败");
    }
}
