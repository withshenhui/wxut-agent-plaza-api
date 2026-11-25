package com.wxut.agentplaza.util;

/**
 * 根据 User-Agent 解析浏览器 / 操作系统友好名（供「操作日志」展示）。
 * 纯字符串匹配，无第三方依赖，Java 8 兼容。
 */
public final class UserAgentParser {

    private UserAgentParser() {
    }

    /**
     * UA → 浏览器友好名。规则（顺序敏感，需先判企业微信/微信/Edge，再判 Chrome）：
     * wxwork=企业微信、MicroMessenger=微信、Edg=Edge、Chrome=Chrome、Firefox=Firefox、
     * Safari=Firefox 之外的 Safari；其它=其他；空 UA 返回空串。
     */
    public static String parseBrowser(String ua) {
        if (ua == null || ua.trim().isEmpty()) {
            return "";
        }
        String s = ua.toLowerCase();
        if (s.contains("wxwork")) {
            return "企业微信";
        }
        if (s.contains("micromessenger")) {
            return "微信";
        }
        if (s.contains("edg")) {
            return "Edge";
        }
        if (s.contains("chrome")) {
            return "Chrome";
        }
        if (s.contains("firefox")) {
            return "Firefox";
        }
        if (s.contains("safari")) {
            return "Safari";
        }
        return "其他";
    }

    /**
     * UA → 操作系统友好名（可选展示）。空 UA 返回空串，未识别返回「其他」。
     */
    public static String parseOs(String ua) {
        if (ua == null || ua.trim().isEmpty()) {
            return "";
        }
        String s = ua.toLowerCase();
        // iOS 的 UA 同时含 "Mac OS X"，需先判 iPhone/iPad
        if (s.contains("iphone") || s.contains("ipad") || s.contains("ipod")) {
            return "iOS";
        }
        if (s.contains("android")) {
            return "Android";
        }
        if (s.contains("windows")) {
            return "Windows";
        }
        if (s.contains("mac os x") || s.contains("macintosh")) {
            return "macOS";
        }
        if (s.contains("linux")) {
            return "Linux";
        }
        return "其他";
    }
}
