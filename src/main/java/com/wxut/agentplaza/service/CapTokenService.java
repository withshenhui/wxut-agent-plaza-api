package com.wxut.agentplaza.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wxut.agentplaza.entity.CapAudit;
import com.wxut.agentplaza.entity.CapToken;
import com.wxut.agentplaza.entity.SysCollege;
import com.wxut.agentplaza.entity.SysUser;
import com.wxut.agentplaza.mapper.CapAuditMapper;
import com.wxut.agentplaza.mapper.CapTokenMapper;
import com.wxut.agentplaza.mapper.SysCollegeMapper;
import com.wxut.agentplaza.mapper.SysUserMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 能力广场个人接入令牌（PAT）：
 * - 格式 wxut_cap_ + 32 字节 SecureRandom 的 Base64URL（无 =，43 字符）
 * - 只存 SHA-256 哈希用于校验；另存 AES-GCM 密文（密钥由 jwt.secret 派生，仅服务端可解）
 *   以便同一账号在本人详情页再次看到同一个令牌，不存明文
 * - 有效期 180 天；重置 = 吊销旧令牌并立即签发新令牌；verify 结果缓存 60s，重置/吊销即清缓存
 */
@Service
public class CapTokenService {

    public static final String TOKEN_PREFIX = "wxut_cap_";
    public static final String SCOPE_PUBLIC = "mcp:public";
    private static final int EXPIRE_DAYS = 180;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final CapTokenMapper tokenMapper;
    private final CapAuditMapper auditMapper;
    private final SysUserMapper userMapper;
    private final PermissionService permissionService;
    private final SysCollegeMapper collegeMapper;
    private final SecretKeySpec aesKey;
    /** key = token_hash */
    private final Map<String, Verified> verifyCache = new ConcurrentHashMap<>();

    public CapTokenService(CapTokenMapper tokenMapper, CapAuditMapper auditMapper, SysUserMapper userMapper,
                           PermissionService permissionService, SysCollegeMapper collegeMapper,
                           @Value("${jwt.secret}") String jwtSecret) {
        this.tokenMapper = tokenMapper;
        this.auditMapper = auditMapper;
        this.userMapper = userMapper;
        this.permissionService = permissionService;
        this.collegeMapper = collegeMapper;
        this.aesKey = new SecretKeySpec(sha256((jwtSecret == null ? "" : jwtSecret) + "|cap-token-v1"), "AES");
    }

    public static class Issued {
        public CapToken row;
        public String raw;
    }

    private static class Verified {
        long tokenId;
        String userCid;
        String scopes;
        long expiresAtMs;
        String role;
        int collegeId;
        String collegeCode;
        String collegeName;
        String dataScope;
        String scopeLabel;
    }

    /**
     * 个人接入令牌对应的数据身份（每次按权威账号数据现算：sys_user + sys_college + RBAC 数据范围）。
     * dataScope：all=全校 / college=本学院 / none=无学籍数据范围（仅公开与制度类能力）。
     */
    private static class CapIdentity {
        String role = "user";
        int collegeId = -1;
        String collegeCode = "";
        String collegeName = "";
        String dataScope = "none";
        String scopeLabel = "仅公开能力（无学籍数据范围）";
    }

    private SysUser loadUser(Long userId, String username) {
        SysUser u = null;
        if (userId != null) u = userMapper.selectById(userId);
        if (u == null && StringUtils.hasText(username)) {
            u = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                    .eq(SysUser::getUsername, username).last("LIMIT 1"));
        }
        return u;
    }

    private CapIdentity identity(SysUser u) {
        CapIdentity id = new CapIdentity();
        if (u == null) return id;
        id.role = StringUtils.hasText(u.getRole()) ? u.getRole() : "user";
        boolean pending = u.getPending() != null && u.getPending() == 1;
        if (pending) {
            // 待分配账号：与 PermissionService 一致，仅广场可见，不下发任何学籍数据范围
            return id;
        }
        Map<String, Object> sc = permissionService.scope(u.getId());
        String scope = String.valueOf(sc.get("scope"));
        Object cidObj = sc.get("collegeId");
        int cid = cidObj instanceof Number ? ((Number) cidObj).intValue() : -1;
        SysCollege c = cid > 0 ? collegeMapper.selectById(cid) : null;
        id.collegeId = cid;
        if (c != null) {
            id.collegeCode = c.getCode() == null ? "" : c.getCode().trim();
            id.collegeName = c.getName() == null ? "" : c.getName().trim();
        }
        if ("all".equals(scope)) {
            id.dataScope = "all";
            id.collegeId = 0;
            id.collegeCode = "quanxiao";
            id.collegeName = "全校";
            id.scopeLabel = "全校数据范围";
        } else if ("college".equals(scope) && cid > 0 && cid != 99 && StringUtils.hasText(id.collegeCode)) {
            // 机构号（99 非学院机构）不含学生数据（与 PermissionService.resolveCollegeFilter 口径一致）
            id.dataScope = "college";
            id.scopeLabel = "本学院数据范围（" + (StringUtils.hasText(id.collegeName) ? id.collegeName : id.collegeCode) + "）";
        } else {
            id.dataScope = "none";
            id.scopeLabel = "仅公开能力（无学籍数据范围）";
        }
        return id;
    }

    /** 为当前账号幂等确保有一个有效令牌（无则创建，有则解密返回原令牌）。 */
    public Issued ensureToken(Long userId, String username, String displayName) {
        if (!StringUtils.hasText(username)) throw new IllegalArgumentException("缺少账号标识");
        CapToken row = findActive(username);
        if (row != null) {
            String raw = decrypt(row.getTokenCipher());
            if (raw != null) {
                Issued out = new Issued();
                out.row = row; out.raw = raw;
                return out;
            }
        }
        return createToken(userId, username, displayName);
    }

    private CapToken findActive(String username) {
        return tokenMapper.selectOne(new LambdaQueryWrapper<CapToken>()
                .eq(CapToken::getUserCid, username)
                .eq(CapToken::getScopes, SCOPE_PUBLIC)
                .isNull(CapToken::getRevokedAt)
                .gt(CapToken::getExpiresAt, LocalDateTime.now())
                .orderByDesc(CapToken::getId)
                .last("LIMIT 1"));
    }

    private Issued createToken(Long userId, String username, String displayName) {
        byte[] buf = new byte[32];
        RANDOM.nextBytes(buf);
        String body = Base64.getUrlEncoder().withoutPadding().encodeToString(buf);
        String raw = TOKEN_PREFIX + body;
        LocalDateTime now = LocalDateTime.now();
        CapToken t = new CapToken();
        t.setTokenPrefix(body.substring(0, Math.min(8, body.length())));
        t.setTokenHash(sha256Hex(raw));
        t.setTokenCipher(encrypt(raw));
        t.setUserId(userId);
        t.setUserCid(username);
        t.setUsername(username);
        t.setDisplayName(displayName);
        t.setScopes(SCOPE_PUBLIC);
        t.setExpiresAt(now.plusDays(EXPIRE_DAYS));
        t.setCreatedAt(now);
        tokenMapper.insert(t);
        Issued out = new Issued();
        out.row = t; out.raw = raw;
        return out;
    }

    /** 重置：吊销当前账号所有有效公开令牌 + 立即签发新令牌。 */
    public Issued resetToken(Long userId, String username, String displayName) {
        revokeActive(username);
        return ensureToken(userId, username, displayName);
    }

    /** 吊销当前账号所有未吊销的公开令牌（旧令牌立即可失效，缓存同步清理）。 */
    public void revokeToken(String username) {
        revokeActive(username);
    }

    private void revokeActive(String username) {
        tokenMapper.update(null, new LambdaUpdateWrapper<CapToken>()
                .eq(CapToken::getUserCid, username)
                .eq(CapToken::getScopes, SCOPE_PUBLIC)
                .isNull(CapToken::getRevokedAt)
                .set(CapToken::getRevokedAt, LocalDateTime.now()));
        verifyCache.clear();
    }

    /** 当前令牌信息（不含明文）：绑定账号 / 掩码 / 状态 / 有效期 / 最近使用 / 数据范围。 */
    public Map<String, Object> currentInfo(Long userId, String username, String displayName) {
        Issued issued = ensureToken(userId, username, displayName);
        CapToken t = issued.row;
        CapIdentity id = identity(loadUser(userId, username));
        Map<String, Object> m = new HashMap<>();
        m.put("boundUser", StringUtils.hasText(t.getDisplayName()) ? t.getDisplayName() : username);
        m.put("scope", SCOPE_PUBLIC);
        m.put("tokenPrefix", TOKEN_PREFIX + t.getTokenPrefix());
        m.put("tokenMasked", mask(issued.raw));
        // 明文仅返回给本人会话（详情页 / 「我的接入」复制按钮），不写日志
        m.put("token", issued.raw);
        m.put("status", "active");
        m.put("createdAt", t.getCreatedAt());
        m.put("expiresAt", t.getExpiresAt());
        m.put("lastUsedAt", t.getLastUsedAt());
        m.put("expireDays", EXPIRE_DAYS);
        // 数据范围按权威账号数据实时推导：令牌不固化学院，账号学院/角色变更后（≤60s 校验缓存）自动生效
        m.put("role", id.role);
        m.put("collegeId", id.collegeId);
        m.put("collegeCode", id.collegeCode);
        m.put("collegeName", id.collegeName);
        m.put("dataScope", id.dataScope);
        m.put("scopeLabel", id.scopeLabel);
        return m;
    }

    public static String mask(String raw) {
        if (raw == null) return "";
        String body = raw.startsWith(TOKEN_PREFIX) ? raw.substring(TOKEN_PREFIX.length()) : raw;
        String head = body.substring(0, Math.min(4, body.length()));
        String tail = body.length() > 4 ? body.substring(body.length() - 3) : "";
        return TOKEN_PREFIX + head + "…" + tail;
    }

    /**
     * 校验原始令牌。合法返回 {tokenId, userCid, scopes, username}，否则 null。
     */
    public Map<String, Object> verify(String raw) {
        if (raw == null) return null;
        raw = raw.trim();
        if (!raw.startsWith(TOKEN_PREFIX) || raw.length() < TOKEN_PREFIX.length() + 20 || raw.length() > 128) return null;
        String hash = sha256Hex(raw);
        long nowMs = System.currentTimeMillis();
        Verified v = verifyCache.get(hash);
        if (v != null && v.expiresAtMs > nowMs) {
            return result(v.tokenId, v.userCid, v.scopes, v.role, v.collegeId, v.collegeCode, v.collegeName, v.dataScope, v.scopeLabel);
        }
        CapToken t = tokenMapper.selectOne(new LambdaQueryWrapper<CapToken>()
                .eq(CapToken::getTokenHash, hash).last("LIMIT 1"));
        if (t == null || t.getRevokedAt() != null || t.getExpiresAt() == null
                || !t.getExpiresAt().isAfter(LocalDateTime.now())) return null;
        SysUser u = loadUser(t.getUserId(), t.getUserCid());
        // 账号已删除或已禁用 → 令牌失效（数据范围以账号现值为准）
        if (u == null || (u.getStatus() != null && u.getStatus() == 0)) return null;
        CapIdentity id = identity(u);
        Verified nv = new Verified();
        nv.tokenId = t.getId();
        nv.userCid = t.getUserCid();
        nv.scopes = t.getScopes();
        nv.expiresAtMs = t.getExpiresAt().atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
        nv.role = id.role;
        nv.collegeId = id.collegeId;
        nv.collegeCode = id.collegeCode;
        nv.collegeName = id.collegeName;
        nv.dataScope = id.dataScope;
        nv.scopeLabel = id.scopeLabel;
        verifyCache.put(hash, nv);
        // 最近使用时间：节流写入（距上次超过 60s 才更新）
        if (t.getLastUsedAt() == null || t.getLastUsedAt().isBefore(LocalDateTime.now().minusSeconds(60))) {
            try {
                tokenMapper.update(null, new LambdaUpdateWrapper<CapToken>()
                        .eq(CapToken::getId, t.getId())
                        .set(CapToken::getLastUsedAt, LocalDateTime.now()));
            } catch (Exception ignore) { /* 统计字段，失败不影响校验 */ }
        }
        return result(nv.tokenId, nv.userCid, nv.scopes, nv.role, nv.collegeId, nv.collegeCode, nv.collegeName, nv.dataScope, nv.scopeLabel);
    }

    private Map<String, Object> result(long tokenId, String userCid, String scopes, String role,
                                       int collegeId, String collegeCode, String collegeName,
                                       String dataScope, String scopeLabel) {
        Map<String, Object> m = new HashMap<>();
        m.put("tokenId", tokenId);
        m.put("userCid", userCid);
        m.put("scopes", scopes);
        m.put("role", role);
        m.put("collegeId", collegeId);
        m.put("collegeCode", collegeCode == null ? "" : collegeCode);
        m.put("collegeName", collegeName == null ? "" : collegeName);
        m.put("dataScope", dataScope);
        m.put("scopeLabel", scopeLabel);
        return m;
    }

    /** 记录一次调用审计（不记录结果正文与完整令牌）。 */
    public void audit(Map<String, Object> body, String remoteIp) {
        CapAudit a = new CapAudit();
        a.setTokenId(toLong(body.get("tokenId")));
        a.setUserCid(str(body.get("userCid"), 64));
        a.setCapId(str(body.get("capId"), 64));
        a.setTool(str(body.get("tool"), 64));
        a.setDurationMs(toInt(body.get("durationMs")));
        a.setRows(toInt(body.get("rows")));
        a.setIp(str(body.get("ip") != null ? body.get("ip") : remoteIp, 64));
        a.setUa(str(body.get("ua"), 255));
        Object ok = body.get("ok");
        a.setOk(ok == null || Boolean.TRUE.equals(ok) || "1".equals(String.valueOf(ok)) || "true".equals(String.valueOf(ok)) ? 1 : 0);
        a.setErrCode(str(body.get("errCode"), 32));
        a.setCreatedAt(LocalDateTime.now());
        auditMapper.insert(a);
    }

    private static Long toLong(Object o) {
        if (o == null) return null;
        try { return Long.valueOf(String.valueOf(o).trim()); } catch (Exception e) { return null; }
    }

    private static Integer toInt(Object o) {
        if (o == null) return null;
        try { return Integer.valueOf(String.valueOf(o).trim()); } catch (Exception e) { return null; }
    }

    private static String str(Object o, int max) {
        if (o == null) return null;
        String s = String.valueOf(o);
        return s.length() > max ? s.substring(0, max) : s;
    }

    private String encrypt(String plain) {
        try {
            byte[] iv = new byte[12];
            RANDOM.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, aesKey, new GCMParameterSpec(128, iv));
            byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(ct, 0, out, iv.length, ct.length);
            return Base64.getEncoder().encodeToString(out);
        } catch (Exception e) {
            throw new IllegalStateException("令牌加密失败", e);
        }
    }

    private String decrypt(String cipherText) {
        if (!StringUtils.hasText(cipherText)) return null;
        try {
            byte[] all = Base64.getDecoder().decode(cipherText);
            if (all.length <= 12) return null;
            byte[] iv = new byte[12];
            System.arraycopy(all, 0, iv, 0, 12);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, aesKey, new GCMParameterSpec(128, iv));
            byte[] pt = c.doFinal(all, 12, all.length - 12);
            return new String(pt, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    private static byte[] sha256(String s) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String sha256Hex(String s) {
        byte[] d = sha256(s);
        StringBuilder sb = new StringBuilder(d.length * 2);
        for (byte b : d) sb.append(String.format("%02x", b));
        return sb.toString();
    }
}
