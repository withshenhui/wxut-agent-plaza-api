package com.wxut.agentplaza.service.industry;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wxut.agentplaza.entity.IndNews;
import com.wxut.agentplaza.entity.IndSource;
import com.wxut.agentplaza.entity.SysConfig;
import com.wxut.agentplaza.mapper.IndNewsMapper;
import com.wxut.agentplaza.mapper.IndSourceMapper;
import com.wxut.agentplaza.service.SysConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.*;

/** 行业资讯：域映射（配置驱动）+ 检索 + 源管理 + 后台概览 */
@Slf4j
@Service
@RequiredArgsConstructor
public class IndustryService {

    private final IndSourceMapper sourceMapper;
    private final IndNewsMapper newsMapper;
    private final SysConfigService configService;
    private final ObjectMapper om = new ObjectMapper();

    /** 域映射（sys_config industry.domains，配置驱动） */
    public List<Map<String, Object>> domains() {
        SysConfig c = configService.getByKey("industry.domains");
        if (c == null || c.getConfigValue() == null || c.getConfigValue().isEmpty()) return Collections.emptyList();
        try {
            return om.readValue(c.getConfigValue(), new TypeReference<List<Map<String, Object>>>() {});
        } catch (Exception e) {
            log.warn("industry.domains 解析失败: {}", e.getMessage());
            return Collections.emptyList();
        }
    }

    /** 学院 code → 默认域（无映射返回 null = 全域） */
    public String collegeDomain(String collegeCode) {
        if (collegeCode == null) return null;
        for (Map<String, Object> d : domains()) {
            Object cs = d.get("colleges");
            if (cs instanceof List && ((List<?>) cs).contains(collegeCode)) return (String) d.get("code");
        }
        return null;
    }

    /** 资讯检索：domain 可空(全域)；days 时间窗；keyword 标题模糊；分页 */
    public Map<String, Object> searchNews(String domain, String keyword, int days, int page, int size) {
        QueryWrapper<IndNews> w = new QueryWrapper<IndNews>();
        w.eq("status", "active").ne("enrich", "pending");
        if (domain != null && !domain.isEmpty()) w.eq("domain", domain);
        if (keyword != null && !keyword.trim().isEmpty()) w.like("title", keyword.trim());
        LocalDate since = LocalDate.now().minusDays(Math.max(1, days));
        w.and(q -> q.ge("publish_date", since).or(o -> o.isNull("publish_date").ge("fetched_at", since.atStartOfDay())));
        w.orderByDesc("importance").orderByDesc("publish_date").orderByDesc("id");
        Page<IndNews> p = newsMapper.selectPage(new Page<IndNews>(Math.max(1, page), Math.min(50, Math.max(1, size))), w);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("list", p.getRecords());
        out.put("total", p.getTotal());
        out.put("page", page);
        out.put("size", size);
        return out;
    }

    public List<IndSource> listSources() {
        return sourceMapper.selectList(new QueryWrapper<IndSource>().orderByAsc("domain").orderByAsc("id"));
    }

    public IndSource saveSource(IndSource s) {
        if (s.getId() == null) {
            if (s.getEnabled() == null) s.setEnabled(1);
            if (s.getFetchGap() == null) s.setFetchGap(3);
            if (s.getKind() == null) s.setKind("html");
            sourceMapper.insert(s);
        } else {
            sourceMapper.updateById(s);
        }
        return s;
    }

    /** 后台概览 */
    public Map<String, Object> overview() {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        List<Map<String, Object>> byDomain = newsMapper.countByDomain();
        out.put("byDomain", byDomain);
        out.put("today", newsMapper.todayCount());
        out.put("pending", newsMapper.pendingCount());
        List<IndSource> ss = listSources();
        long enabled = 0, failing = 0;
        for (IndSource s : ss) {
            if (s.getEnabled() != null && s.getEnabled() == 1) enabled++;
            if (s.getFailStreak() != null && s.getFailStreak() > 0) failing++;
        }
        out.put("sources", ss.size());
        out.put("sourcesEnabled", enabled);
        out.put("sourcesFailing", failing);
        long total = 0;
        for (Map<String, Object> m : byDomain) total += ((Number) m.get("n")).longValue();
        out.put("total", total);
        return out;
    }

    /** 后台资讯浏览（含 pending，供复核） */
    public Map<String, Object> adminNews(String domain, String keyword, int page, int size) {
        QueryWrapper<IndNews> w = new QueryWrapper<IndNews>();
        w.eq("status", "active");
        if (domain != null && !domain.isEmpty()) w.eq("domain", domain);
        if (keyword != null && !keyword.trim().isEmpty()) w.like("title", keyword.trim());
        w.orderByDesc("id");
        Page<IndNews> p = newsMapper.selectPage(new Page<IndNews>(Math.max(1, page), Math.min(50, Math.max(1, size))), w);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("list", p.getRecords());
        out.put("total", p.getTotal());
        out.put("page", page);
        out.put("size", size);
        return out;
    }
}