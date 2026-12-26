package com.wxut.agentplaza.controller;

import com.wxut.agentplaza.common.Result;
import com.wxut.agentplaza.entity.IndSource;
import com.wxut.agentplaza.entity.SysUser;
import com.wxut.agentplaza.mapper.SysUserMapper;
import com.wxut.agentplaza.service.PermissionService;
import com.wxut.agentplaza.service.industry.IndustryService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/** 行业资讯：师生端检索 + 后台源/资讯管理（admin.industry）。 */
@RestController
@RequestMapping("/api/v1/industry")
@RequiredArgsConstructor
public class IndustryController {

    private final IndustryService service;
    private final com.wxut.agentplaza.service.industry.IndustryFeedService feedService;
    private final SysUserMapper userMapper;
    private final PermissionService permissionService;

    private boolean canAdmin(Authentication auth) {
        if (auth == null) return false;
        for (GrantedAuthority a : auth.getAuthorities()) {
            if ("ROLE_ADMIN".equals(a.getAuthority())) return true;
        }
        SysUser u = userMapper.selectById((Long) auth.getPrincipal());
        return u != null && permissionService.has(u.getId(), "admin.industry");
    }

    @GetMapping("/domains")
    public Result<List<Map<String, Object>>> domains() {
        return Result.success(service.domains());
    }

    @GetMapping("/news")
    public Result<Map<String, Object>> news(@RequestParam(required = false) String domain,
                                            @RequestParam(required = false) String keyword,
                                            @RequestParam(defaultValue = "14") int days,
                                            @RequestParam(defaultValue = "1") int page,
                                            @RequestParam(defaultValue = "10") int size) {
        return Result.success(service.searchNews(domain, keyword, days, page, size));
    }

    @GetMapping("/admin/overview")
    public Result<Map<String, Object>> overview(Authentication auth) {
        if (!canAdmin(auth)) return Result.error(403, "没有权限访问行业资讯管理");
        return Result.success(service.overview());
    }

    @GetMapping("/admin/sources")
    public Result<List<IndSource>> sources(Authentication auth) {
        if (!canAdmin(auth)) return Result.error(403, "没有权限访问行业资讯管理");
        return Result.success(service.listSources());
    }

    @PostMapping("/admin/sources")
    public Result<IndSource> create(@RequestBody IndSource s, Authentication auth) {
        if (!canAdmin(auth)) return Result.error(403, "没有权限访问行业资讯管理");
        s.setId(null);
        return Result.success(service.saveSource(s));
    }

    @PutMapping("/admin/sources/{id}")
    public Result<IndSource> update(@PathVariable Long id, @RequestBody IndSource s, Authentication auth) {
        if (!canAdmin(auth)) return Result.error(403, "没有权限访问行业资讯管理");
        s.setId(id);
        return Result.success(service.saveSource(s));
    }

    @GetMapping("/admin/news")
    public Result<Map<String, Object>> adminNews(@RequestParam(required = false) String domain,
                                                 @RequestParam(required = false) String keyword,
                                                 @RequestParam(defaultValue = "1") int page,
                                                 @RequestParam(defaultValue = "10") int size,
                                                 Authentication auth) {
        if (!canAdmin(auth)) return Result.error(403, "没有权限访问行业资讯管理");
        return Result.success(service.adminNews(domain, keyword, page, size));
    }

    /** P1 开屏推送（需登录，按专业/院系个性化，零LLM） */
    @GetMapping("/push")
    public Result<Map<String, Object>> push(Authentication auth) {
        Long uid = auth == null ? null : (Long) auth.getPrincipal();
        if (uid == null) return Result.error(401, "请先登录");
        return Result.success(feedService.push(uid));
    }

    /** P1 信息流（公开；带 token 按专业/院系个性化）——首页锡锡旁与教师工作台共用 */
    @GetMapping("/feed")
    public Result<Map<String, Object>> feed(@RequestParam(defaultValue = "5") int limit,
                                            @RequestParam(defaultValue = "") String domain,
                                            @RequestParam(defaultValue = "0") int offset,
                                            Authentication auth) {
        Long uid = auth == null ? null : (Long) auth.getPrincipal();
        return Result.success(feedService.feed(uid, limit, domain, offset));
    }

    /** P1 单条资讯（对话页 ?news= 自动提问取标题） */
    @GetMapping("/news/{id}")
    public Result<Map<String, Object>> newsOne(@PathVariable Long id) {
        Map<String, Object> m = feedService.newsById(id);
        return m == null ? Result.error(404, "资讯不存在") : Result.success(m);
    }

    /** P1 域配置读取（后台「域配置」Tab） */
    @GetMapping("/admin/domains")
    public Result<List<Map<String, Object>>> adminDomains(Authentication auth) {
        if (!canAdmin(auth)) return Result.error(403, "没有权限访问行业资讯管理");
        return Result.success(service.domains());
    }

    /** P1 域配置整表保存（校验失败400不落库） */
    @PutMapping("/admin/domains")
    public Result<List<Map<String, Object>>> saveDomains(@RequestBody List<Map<String, Object>> domains, Authentication auth) {
        if (!canAdmin(auth)) return Result.error(403, "没有权限访问行业资讯管理");
        try {
            service.saveDomains(domains);
        } catch (IllegalArgumentException e) {
            return Result.error(400, e.getMessage());
        }
        return Result.success(service.domains());
    }
}