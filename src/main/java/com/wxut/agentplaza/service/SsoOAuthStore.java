package com.wxut.agentplaza.service;

import org.springframework.stereotype.Component;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * OneAPI（new-api）CAS 登录桥接用的内存存储：
 * - 一次性授权码（5 分钟 TTL，消费即作废，绑定 client_id）
 * - 访问令牌（1 小时 TTL，供 new-api 的 generic OAuth provider 调 userinfo）
 * 仅适用于单实例部署（当前 agent-pg-api 为单实例）。
 */
@Component
public class SsoOAuthStore {

    private static final long CODE_TTL_MS = 5 * 60_000L;
    private static final long TOKEN_TTL_MS = 60 * 60_000L;

    private final SecureRandom random = new SecureRandom();
    private final Map<String, CodeEntry> codes = new ConcurrentHashMap<>();
    private final Map<String, TokenEntry> tokens = new ConcurrentHashMap<>();

    public static class CodeEntry {
        public final String username;
        public final String name;
        public final String clientId;
        final long expiresAt;

        CodeEntry(String username, String name, String clientId, long expiresAt) {
            this.username = username;
            this.name = name;
            this.clientId = clientId;
            this.expiresAt = expiresAt;
        }
    }

    public static class TokenEntry {
        public final String username;
        public final String name;
        final long expiresAt;

        TokenEntry(String username, String name, long expiresAt) {
            this.username = username;
            this.name = name;
            this.expiresAt = expiresAt;
        }
    }

    public String createCode(String username, String name, String clientId) {
        String code = randomToken();
        codes.put(code, new CodeEntry(username, name, clientId, System.currentTimeMillis() + CODE_TTL_MS));
        cleanup();
        return code;
    }

    /** 一次性消费：授权码不存在/过期/client 不匹配均返回 null（取出即删除，防重放）。 */
    public CodeEntry consumeCode(String code, String clientId) {
        if (code == null || code.isEmpty()) {
            return null;
        }
        CodeEntry e = codes.remove(code);
        if (e == null || System.currentTimeMillis() >= e.expiresAt) {
            return null;
        }
        if (e.clientId == null || !e.clientId.equals(clientId)) {
            return null;
        }
        return e;
    }

    public String createAccessToken(String username, String name) {
        String token = randomToken();
        tokens.put(token, new TokenEntry(username, name, System.currentTimeMillis() + TOKEN_TTL_MS));
        cleanup();
        return token;
    }

    public TokenEntry getAccessToken(String token) {
        if (token == null || token.isEmpty()) {
            return null;
        }
        TokenEntry e = tokens.get(token);
        if (e != null && System.currentTimeMillis() >= e.expiresAt) {
            tokens.remove(token);
            return null;
        }
        return e;
    }

    private String randomToken() {
        byte[] buf = new byte[32];
        random.nextBytes(buf);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buf);
    }

    private void cleanup() {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<String, CodeEntry>> ci = codes.entrySet().iterator();
        while (ci.hasNext()) {
            if (now >= ci.next().getValue().expiresAt) {
                ci.remove();
            }
        }
        Iterator<Map.Entry<String, TokenEntry>> ti = tokens.entrySet().iterator();
        while (ti.hasNext()) {
            if (now >= ti.next().getValue().expiresAt) {
                ti.remove();
            }
        }
    }
}
