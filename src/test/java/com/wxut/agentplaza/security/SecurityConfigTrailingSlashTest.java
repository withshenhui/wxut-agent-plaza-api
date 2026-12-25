package com.wxut.agentplaza.security;

import org.junit.jupiter.api.Test;
import org.springframework.util.AntPathMatcher;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 系统性尾斜杠权限绕过锁定测试（P-27）。
 *
 * 背景：Spring Boot 2.7 MVC 默认 useTrailingSlashMatch=true 会把 /agents/ 也路由到
 * /agents 的控制器方法，但 Spring Security 的 AntPathMatcher 精确 matcher 不匹配尾斜杠，
 * 请求落入 anyRequest().authenticated() —— 任意登录用户即可绕过 admin.* 权限。
 *
 * 本测试解析 SecurityConfig 源码中 antMatchers 的声明顺序（method + patterns + access），
 * 用真实 AntPathMatcher 语义模拟「首个命中规则」，断言每个受保护端点的尾斜杠变体
 * 与精确路径解析到同一权限规则。新增精确 matcher 若漏配尾斜杠变体，本测试的攻击面
 * 清单应同步扩展（见 ATTACK_CASES）。
 */
class SecurityConfigTrailingSlashTest {

    private static final class Rule {
        final String method; // null = 任意方法
        final List<String> patterns;
        final String access; // "permitAll" / "authenticated" / "@authz.has('x')"

        Rule(String method, List<String> patterns, String access) {
            this.method = method;
            this.patterns = patterns;
            this.access = access;
        }
    }

    private static List<Rule> parseRules() throws Exception {
        Path cfg = Paths.get("src/main/java/com/wxut/agentplaza/config/SecurityConfig.java");
        String src = new String(Files.readAllBytes(cfg), StandardCharsets.UTF_8);
        List<Rule> rules = new ArrayList<>();
        Pattern quoted = Pattern.compile("\"([^\"]+)\"");
        Pattern accessPat = Pattern.compile("\\.access\\(\"([^\"]+)\"\\)");
        for (String line : src.split("\n")) {
            int idx = line.indexOf(".antMatchers(");
            if (idx < 0) {
                continue;
            }
            int close = line.indexOf(')', idx);
            assertTrue(close > idx, "antMatchers 行必须有闭合括号: " + line);
            String args = line.substring(idx, close);
            String tail = line.substring(close + 1);
            String method = null;
            for (String m : new String[]{"GET", "POST", "PUT", "DELETE"}) {
                if (args.contains("HttpMethod." + m)) {
                    method = m;
                    break;
                }
            }
            List<String> patterns = new ArrayList<>();
            Matcher qm = quoted.matcher(args);
            while (qm.find()) {
                patterns.add(qm.group(1));
            }
            String access;
            Matcher am = accessPat.matcher(tail);
            if (am.find()) {
                access = am.group(1);
            } else if (tail.contains(".permitAll()")) {
                access = "permitAll";
            } else if (tail.contains(".authenticated()")) {
                access = "authenticated";
            } else {
                throw new IllegalStateException("无法识别的授权规则: " + line);
            }
            rules.add(new Rule(method, patterns, access));
        }
        assertTrue(src.contains(".anyRequest().authenticated()"), "anyRequest 登录兜底必须存在");
        assertTrue(rules.size() > 20, "应解析到完整 matcher 链，实际: " + rules.size());
        return rules;
    }

    /** 模拟 Spring Security 首个命中规则（method 匹配 + AntPathMatcher 任一 pattern 命中）。 */
    private static String resolve(List<Rule> rules, String method, String path) {
        AntPathMatcher m = new AntPathMatcher();
        for (Rule r : rules) {
            if (r.method != null && !r.method.equals(method)) {
                continue;
            }
            for (String p : r.patterns) {
                if (m.match(p, path)) {
                    return r.access;
                }
            }
        }
        return "authenticated"; // anyRequest 兜底
    }

    /**
     * 攻击面清单：受保护端点的尾斜杠变体必须与精确路径同权限。
     * {method, 精确路径, 尾斜杠变体, 期望 access}
     */
    private static final String[][] ATTACK_CASES = {
            {"POST", "/api/v1/agents", "/api/v1/agents/", "@authz.has('admin.agent')"},
            {"POST", "/api/v1/categories", "/api/v1/categories/", "@authz.has('admin.agent')"},
            {"POST", "/api/v1/models", "/api/v1/models/", "@authz.has('admin.model')"},
            {"PUT", "/api/v1/feedback/123/status", "/api/v1/feedback/123/status/", "@authz.has('admin.dashboard')"},
            {"GET", "/api/v1/feedback/list", "/api/v1/feedback/list/", "@authz.has('admin.dashboard')"},
    };

    @Test
    void trailingSlashVariantsResolveToSameAdminRule() throws Exception {
        List<Rule> rules = parseRules();
        for (String[] c : ATTACK_CASES) {
            assertEquals(c[3], resolve(rules, c[0], c[1]),
                    "精确路径权限回归: " + c[0] + " " + c[1]);
            assertEquals(c[3], resolve(rules, c[0], c[2]),
                    "尾斜杠绕过未堵住: " + c[0] + " " + c[2] + " 应要求 " + c[3]);
        }
    }

    @Test
    void wildcardAdminMatchersAlreadyCoverTrailingSlash() throws Exception {
        List<Rule> rules = parseRules();
        // /** 通配 matcher 天然覆盖尾斜杠与子路径（无需变体），锁定现状防回退。
        assertEquals("@authz.has('admin.agent')", resolve(rules, "PUT", "/api/v1/agents/9/"));
        assertEquals("@authz.has('admin.agent')", resolve(rules, "DELETE", "/api/v1/categories/9/"));
        assertEquals("@authz.has('admin.model')", resolve(rules, "PUT", "/api/v1/models/9/"));
        assertEquals("@authz.has('admin.model')", resolve(rules, "DELETE", "/api/v1/models/9/"));
        assertEquals("@authz.has('admin.user')", resolve(rules, "GET", "/api/v1/users/"));
        assertEquals("@authz.has('admin.log')", resolve(rules, "GET", "/api/v1/logs/"));
        assertEquals("@authz.has('admin.model')", resolve(rules, "GET", "/api/v1/llm-price/admin/models/"));
        // GET 公开通配在 POST 精确 matcher 之前，公开读不受影响。
        assertEquals("permitAll", resolve(rules, "GET", "/api/v1/agents/"));
        assertEquals("permitAll", resolve(rules, "GET", "/api/v1/categories/"));
        assertEquals("permitAll", resolve(rules, "GET", "/api/v1/models/"));
    }

    @Test
    void failClosedEdgesStayClosed() throws Exception {
        List<Rule> rules = parseRules();
        // 本人资料精确 matcher 的尾斜杠变体落入 /users/**（admin.user）——fail-closed，
        // 普通用户用尾斜杠改自己资料会被拒（403），不是提权。锁定该语义防误判。
        assertEquals("authenticated", resolve(rules, "PUT", "/api/v1/users/profile"));
        assertEquals("@authz.has('admin.user')", resolve(rules, "PUT", "/api/v1/users/profile/"));
        // 敏感配置键的尾斜杠变体不落入 GET /configs/* permitAll（* 不跨段），
        // 安全层 fail-closed 到 authenticated，控制器 PUBLIC_READ_KEYS 白名单再兜一层。
        assertEquals("authenticated", resolve(rules, "GET", "/api/v1/configs/llm.quota/"));
        // 配额 matcher（T3 已修）保持：today 双变体 admin.user 在前，usage/** 兜底 admin.dashboard。
        assertEquals("@authz.has('admin.user')", resolve(rules, "GET", "/api/v1/admin/quota/usage/today/"));
        assertEquals("@authz.has('admin.dashboard')", resolve(rules, "GET", "/api/v1/admin/quota/usage/"));
    }
}
