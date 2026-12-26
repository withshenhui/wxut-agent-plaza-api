package com.wxut.agentplaza.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wxut.agentplaza.common.Result;
import com.wxut.agentplaza.entity.CapApply;
import com.wxut.agentplaza.entity.CapItem;
import com.wxut.agentplaza.entity.SysUser;
import com.wxut.agentplaza.mapper.CapApplyMapper;
import com.wxut.agentplaza.mapper.CapItemMapper;
import com.wxut.agentplaza.mapper.SysUserMapper;
import com.wxut.agentplaza.service.CapTokenService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 插件广场（MCP / Skills 目录 + 个人接入令牌）。
 * 一期全部接口仅平台管理员（role=admin）可用：
 * - 未登录：SecurityConfig 拦截 401
 * - 已登录非管理员：FeatureAccessInterceptor（cap 功能项 permKey=cap.access）与本类 requireAdmin 双重拦截 403
 */
@Tag(name = "插件广场")
@RestController
@RequestMapping("/api/v1/cap")
@RequiredArgsConstructor
public class CapController {

    private static final ObjectMapper OM = new ObjectMapper();

    private final CapItemMapper itemMapper;
    private final CapApplyMapper applyMapper;
    private final SysUserMapper userMapper;
    private final CapTokenService tokenService;

    /** 任意已登录且未禁用账号（个人接入令牌为本人自助能力，不要求管理员） */
    private SysUser requireUser(Authentication auth) {
        if (auth == null || !(auth.getPrincipal() instanceof Long)) {
            throw new AccessDeniedException("请先登录");
        }
        SysUser u = userMapper.selectById((Long) auth.getPrincipal());
        if (u == null) throw new AccessDeniedException("请先登录");
        if (u.getStatus() != null && u.getStatus() == 0) throw new AccessDeniedException("账号已禁用");
        return u;
    }

    private SysUser requireAdmin(Authentication auth) {
        if (auth == null || !(auth.getPrincipal() instanceof Long)) {
            throw new AccessDeniedException("请先登录");
        }
        Long uid = (Long) auth.getPrincipal();
        SysUser u = userMapper.selectById(uid);
        if (u == null) throw new AccessDeniedException("请先登录");
        if (!"admin".equals(u.getRole())) {
            throw new AccessDeniedException("插件广场仅管理员可用");
        }
        return u;
    }

    private static String displayName(SysUser u) {
        if (u == null) return null;
        return StringUtils.hasText(u.getNickname()) ? u.getNickname() : u.getUsername();
    }

    private Map<String, Object> summary(CapItem it) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", it.getId());
        m.put("kind", it.getKind());
        m.put("name", it.getName());
        m.put("category", it.getCategory());
        m.put("level", it.getLevel());
        m.put("status", it.getStatus());
        m.put("version", it.getVersion());
        m.put("updated", it.getUpdatedAt() == null ? null : it.getUpdatedAt().toString());
        m.put("provider", it.getProvider());
        m.put("icon", it.getIcon());
        m.put("tint", it.getTint());
        m.put("clients", parseList(it.getClients()));
        m.put("endpoint", it.getEndpoint());
        m.put("tagline", it.getTagline());
        m.put("desc", it.getDescription());
        m.put("authMode", it.getAuthMode());
        Map<String, Object> detail = parseMap(it.getDetailJson());
        // 列表接口一并带出 details（tools/dataSources/exclusions/notes/example/skill 等），
        // 管理员端一次拉全量做本地筛选与搜索（条目量级 22，数据约几十 KB）。
        m.putAll(detail);
        if (detail.containsKey("dep")) m.put("dep", detail.get("dep"));
        if (detail.containsKey("toolCountLabel")) m.put("toolCountLabel", detail.get("toolCountLabel"));
        if (detail.containsKey("accessNote")) m.put("accessNote", detail.get("accessNote"));
        return m;
    }

    private List<String> parseList(String json) {
        if (!StringUtils.hasText(json)) return Collections.emptyList();
        try {
            return OM.readValue(json, new TypeReference<List<String>>() {});
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    private Map<String, Object> parseMap(String json) {
        if (!StringUtils.hasText(json)) return new LinkedHashMap<>();
        try {
            return OM.readValue(json, new TypeReference<Map<String, Object>>() {});
        } catch (Exception e) {
            return new LinkedHashMap<>();
        }
    }

    private List<CapItem> allEnabled() {
        return itemMapper.selectList(new LambdaQueryWrapper<CapItem>()
                .eq(CapItem::getEnabled, 1)
                .orderByAsc(CapItem::getSortNo));
    }

    private static boolean matches(CapItem it, String q) {
        if (!StringUtils.hasText(q)) return true;
        String k = q.trim().toLowerCase();
        return contains(it.getName(), k) || contains(it.getTagline(), k) || contains(it.getDescription(), k)
                || contains(it.getId(), k) || contains(it.getCategory(), k);
    }

    private static boolean contains(String s, String k) {
        return s != null && s.toLowerCase().contains(k);
    }

    @GetMapping("/items")
    @Operation(summary = "能力列表（筛选 + 分页 + facets）")
    public Result<Map<String, Object>> items(
            @RequestParam(required = false) String kind,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String level,
            @RequestParam(required = false) String client,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String q,
            @RequestParam(required = false, defaultValue = "1") Integer page,
            @RequestParam(required = false, defaultValue = "9") Integer pageSize,
            Authentication auth) {
        requireAdmin(auth);
        List<CapItem> all = allEnabled();

        // facets：基于全部已启用条目（与筛选条件无关，供左侧筛选计数）
        Map<String, Integer> levelCnt = new LinkedHashMap<>();
        Map<String, Integer> statusCnt = new LinkedHashMap<>();
        Map<String, Integer> categoryCnt = new LinkedHashMap<>();
        Map<String, Integer> clientCnt = new LinkedHashMap<>();
        for (CapItem it : all) {
            inc(levelCnt, it.getLevel());
            inc(statusCnt, it.getStatus());
            inc(categoryCnt, it.getCategory());
            for (String c : parseList(it.getClients())) inc(clientCnt, c);
        }
        Map<String, Object> facets = new LinkedHashMap<>();
        facets.put("level", levelCnt);
        facets.put("status", statusCnt);
        facets.put("category", categoryCnt);
        facets.put("client", clientCnt);

        List<CapItem> filtered = all.stream().filter(it ->
                (!StringUtils.hasText(kind) || kind.equals(it.getKind()))
                        && (!StringUtils.hasText(category) || category.equals(it.getCategory()))
                        && (!StringUtils.hasText(level) || level.equals(it.getLevel()))
                        && (!StringUtils.hasText(status) || status.equals(it.getStatus()))
                        && (!StringUtils.hasText(client) || parseList(it.getClients()).contains(client))
                        && matches(it, q)
        ).collect(Collectors.toList());

        int p = page == null || page < 1 ? 1 : page;
        int ps = pageSize == null || pageSize < 1 ? 9 : Math.min(pageSize, 100);
        int from = Math.min((p - 1) * ps, filtered.size());
        int to = Math.min(from + ps, filtered.size());
        List<Map<String, Object>> items = filtered.subList(from, to).stream()
                .map(this::summary).collect(Collectors.toList());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        out.put("total", filtered.size());
        out.put("page", p);
        out.put("pageSize", ps);
        out.put("facets", facets);
        return Result.success(out);
    }

    private static void inc(Map<String, Integer> m, String k) {
        if (k == null || k.isEmpty()) return;
        m.put(k, m.getOrDefault(k, 0) + 1);
    }

    @GetMapping("/items/{id}")
    @Operation(summary = "能力详情（含当前管理员账号的接入令牌与现成配置）")
    public Result<Map<String, Object>> detail(@PathVariable String id, Authentication auth) {
        SysUser u = requireAdmin(auth);
        CapItem it = itemMapper.selectById(id);
        if (it == null || it.getEnabled() == null || it.getEnabled() != 1) {
            return Result.error(404, "能力不存在或已下架");
        }
        Map<String, Object> out = summary(it);
        out.putAll(parseMap(it.getDetailJson()));
        out.put("visibility", it.getVisibility());
        // XixiBuddy 插件包条目是安装目录，不签发个人接入令牌（其关联的 MCP 详情页才需要）
        if ("plugin".equals(it.getKind())) {
            out.put("token", "");
            out.put("tokenMasked", "");
            out.put("tokenPrefix", "");
            out.put("tokenExpiresAt", null);
            out.put("tokenScope", "");
            out.put("boundUser", displayName(u));
            return Result.success(out);
        }
        // 自动配置个人接入令牌（幂等；明文仅返回给本人会话，不写日志）
        CapTokenService.Issued issued = tokenService.ensureToken(u.getId(), u.getUsername(), displayName(u));
        out.put("token", issued.raw);
        out.put("tokenMasked", CapTokenService.mask(issued.raw));
        out.put("tokenPrefix", CapTokenService.TOKEN_PREFIX + issued.row.getTokenPrefix());
        out.put("tokenExpiresAt", issued.row.getExpiresAt());
        out.put("tokenScope", issued.row.getScopes());
        out.put("boundUser", displayName(u));
        return Result.success(out);
    }

    private static final String MARKET_META_JSON = "{\"categories\":{\"branding\":{\"title\":{\"en\":\"Branding\",\"zh\":\"品牌\"}},\"knowledge\":{\"title\":{\"en\":\"Knowledge\",\"zh\":\"知识\"}},\"tools\":{\"title\":{\"en\":\"Tools\",\"zh\":\"工具\"}},\"productivity\":{\"title\":{\"en\":\"Productivity\",\"zh\":\"办公效率\"}}},\"labels\":{\"campus\":{\"title\":{\"en\":\"Campus\",\"zh\":\"校园\"}},\"official\":{\"title\":{\"en\":\"Official\",\"zh\":\"官方\"}}}}";

    @GetMapping("/market/index")
    @Operation(summary = "公开：XixiBuddy 插件市场索引（由统一插件目录生成，供一体机市场服务拉取）")
    public Map<String, Object> marketIndex() {
        List<CapItem> plugins = itemMapper.selectList(new LambdaQueryWrapper<CapItem>()
                .eq(CapItem::getEnabled, 1)
                .eq(CapItem::getKind, "plugin")
                .orderByAsc(CapItem::getSortNo));
        List<Map<String, Object>> outPlugins = new ArrayList<>();
        for (CapItem it : plugins) {
            Map<String, Object> detail = parseMap(it.getDetailJson());
            Object xp = detail.get("xixiPlugin");
            if (!(xp instanceof Map)) continue;
            Object entry = ((Map<?, ?>) xp).get("marketEntry");
            if (entry instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> me = (Map<String, Object>) entry;
                outPlugins.add(me);
            }
        }
        Map<String, Object> title = new LinkedHashMap<>();
        title.put("en", "XixiBuddy Campus Market");
        title.put("zh", "XixiBuddy插件市场");
        Map<String, Object> idx = new LinkedHashMap<>();
        idx.put("format", 1);
        idx.put("title", title);
        idx.put("description", "无锡职业技术大学 XixiBuddy 校园插件索引");
        idx.put("metadata", parseMap(MARKET_META_JSON));
        idx.put("plugins", outPlugins);
        return idx;
    }

    @GetMapping("/guide")
    @Operation(summary = "接入指南元信息")
    public Result<Map<String, Object>> guide(Authentication auth) {
        requireAdmin(auth);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("version", "v1");
        m.put("updatedAt", "2026-12-25");
        m.put("tokenLimitPerMinute", 60);
        m.put("ipLimitPerMinute", 120);
        return Result.success(m);
    }

    @PostMapping("/apply")
    @Operation(summary = "提交能力上架申请（一期仅管理员）")
    public Result<Map<String, Object>> apply(@RequestBody Map<String, Object> body, Authentication auth) {
        SysUser u = requireAdmin(auth);
        String name = body == null || body.get("name") == null ? "" : String.valueOf(body.get("name")).trim();
        if (name.isEmpty()) return Result.error(400, "请填写能力名称");
        if (name.length() > 128) name = name.substring(0, 128);
        String kind = body.get("kind") == null ? "mcp" : String.valueOf(body.get("kind")).trim();
        if (!"mcp".equals(kind) && !"skill".equals(kind)) kind = "mcp";
        String level = body.get("level") == null ? "public" : String.valueOf(body.get("level")).trim();
        if (!"public".equals(level) && !"campus".equals(level)) level = "public";
        CapApply a = new CapApply();
        a.setUserId(u.getId());
        a.setUserCid(u.getUsername());
        a.setUsername(displayName(u));
        a.setKind(kind);
        a.setName(name);
        a.setCategory(body.get("category") == null ? null : String.valueOf(body.get("category")));
        a.setLevel(level);
        a.setDescription(body.get("description") == null ? null : String.valueOf(body.get("description")));
        a.setStatus("pending");
        a.setCreatedAt(LocalDateTime.now());
        applyMapper.insert(a);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", a.getId());
        out.put("status", a.getStatus());
        return Result.success(out);
    }

    @GetMapping("/token/current")
    @Operation(summary = "我的接入：查看/自动开通当前账号令牌与数据范围（本人自助，不要求管理员）")
    public Result<Map<String, Object>> tokenCurrent(Authentication auth) {
        SysUser u = requireUser(auth);
        return Result.success(tokenService.currentInfo(u.getId(), u.getUsername(), displayName(u)));
    }

    @PostMapping("/token/reset")
    @Operation(summary = "重置本人令牌（旧令牌立即失效，本人自助）")
    public Result<Map<String, Object>> tokenReset(Authentication auth) {
        SysUser u = requireUser(auth);
        tokenService.resetToken(u.getId(), u.getUsername(), displayName(u));
        return Result.success(tokenService.currentInfo(u.getId(), u.getUsername(), displayName(u)));
    }

    @PostMapping("/token/revoke")
    @Operation(summary = "吊销本人令牌（本人自助）")
    public Result<Map<String, Object>> tokenRevoke(Authentication auth) {
        SysUser u = requireUser(auth);
        tokenService.revokeToken(u.getUsername());
        // 吊销后不要调用 currentInfo（会 ensureToken 立即重建）；仅返回吊销状态
        Map<String, Object> out = new HashMap<>();
        out.put("boundUser", displayName(u));
        out.put("scope", "mcp:public");
        out.put("token", "");
        out.put("tokenMasked", "");
        out.put("status", "revoked");
        return Result.success(out);
    }
}
