package com.tv.adbinstall;

import java.util.Locale;

/** 与界面无关的小工具，方便单元测试。 */
public final class Util {

    private Util() {
    }

    /** 把字节数格式化成人看的字符串，和原版行为一致。 */
    public static String humanSize(long size) {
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

    /** 异常 → “类名: 信息”，日志里用。 */
    public static String describe(Exception e) {
        if (e == null) {
            return "未知错误";
        }
        String message = e.getMessage();
        return e.getClass().getSimpleName() + (message == null ? "" : ": " + message);
    }

    /**
     * 目标地址规范化：去掉 adb:// 前缀和空格，必须带冒号（IP:端口）。
     * 返回 null 表示无效。
     */
    public static String normalizeTarget(String target) {
        if (target == null) {
            return null;
        }
        String value = target.trim();
        if (value.length() == 0) {
            return null;
        }
        if (value.startsWith("adb://")) {
            value = value.substring(6);
        }
        value = value.replace(" ", "");
        if (value.indexOf(':') < 0) {
            return null;
        }
        return value;
    }

    /** 提取 URL 的 host，失败时返回原字符串。 */
    public static String hostOf(String url) {
        try {
            return new java.net.URL(url).getHost();
        } catch (Exception e) {
            return url;
        }
    }

    /** "1.16" → [1,16]；非数字片段按 0 处理。 */
    public static int[] versionParts(String version) {
        String[] parts = version.split("\\.");
        int[] result = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            try {
                result[i] = Integer.parseInt(parts[i].replaceAll("[^0-9]", ""));
            } catch (Exception e) {
                result[i] = 0;
            }
        }
        return result;
    }

    /** 远端版本是否比当前版本新（按点分数字比较）。 */
    public static boolean isNewer(String remote, String current) {
        if (remote == null || remote.length() == 0) {
            return false;
        }
        int[] remoteParts = versionParts(remote);
        int[] currentParts = versionParts(current);
        int max = Math.max(remoteParts.length, currentParts.length);
        for (int i = 0; i < max; i++) {
            int left = i < remoteParts.length ? remoteParts[i] : 0;
            int right = i < currentParts.length ? currentParts[i] : 0;
            if (left != right) {
                return left > right;
            }
        }
        return false;
    }
}
