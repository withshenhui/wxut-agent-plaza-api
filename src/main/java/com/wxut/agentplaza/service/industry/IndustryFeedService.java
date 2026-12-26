package com.wxut.agentplaza.service.industry;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.wxut.agentplaza.entity.IndNews;
import com.wxut.agentplaza.entity.SysCollege;
import com.wxut.agentplaza.entity.SysUser;
import com.wxut.agentplaza.mapper.IndNewsMapper;
import com.wxut.agentplaza.mapper.SysCollegeMapper;
import com.wxut.agentplaza.mapper.SysUserMapper;
import com.wxut.agentplaza.service.employment.EmploymentService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.*;

/**
 * P1：开屏推送 + 双落点信息流的单一实现。
 * 归属解析（院系+专业）→ 候选池（主域/专业域/gaoxiao 公共域）→ 打分排序 → 条数夹取。
 * 零 LLM 调用；数仓失败静默降级；无归属用户全域兜底。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class IndustryFeedService {

    private final IndustryService industryService;
    private final SysUserMapper userMapper;
    private final SysCollegeMapper collegeMapper;
    private final EmploymentService employmentService;
    private final IndNewsMapper newsMapper;

    /** 归属：collegeName/major/domain(主域)/domainName/majorDomain */
    Map<String, Object> resolveBasis(Long userId) {
        Map<String, Object> b = new LinkedHashMap<String, Object>();
        b.put("collegeName", null); b.put("major", null);
        b.put("domain", null); b.put("domainName", null); b.put("majorDomain", null);
        if (userId == null) return b;
        SysUser u = userMapper.selectById(userId);
        if (u == null) return b;
        String collegeName = null;
        String code = null;
        if (u.getCollegeId() != null) {
            SysCollege c = collegeMapper.selectById(u.getCollegeId());
            if (c != null) { collegeName = c.getName(); code = c.getCode(); }
        }
        // 学生画像：专业 + 学院名回落（college_id 为空时）；数仓只读、失败降级
        Map<String, Object> prof = Collections.emptyMap();
        try {
            if (u.getUsername() != null && u.getUsername().matches("\\d{6,}")) {
                prof = employmentService.profile(u.getUsername());
            }
        } catch (Exception e) {
            log.warn("industry push 画像降级: {}", e.getMessage());
        }
        Object major = prof.get("major");
        if (major != null && !String.valueOf(major).isEmpty()) b.put("major", String.valueOf(major));
        if (code == null && prof.get("college") != null) {
            collegeName = String.valueOf(prof.get("college"));
            try {
                SysCollege c = collegeMapper.selectOne(new QueryWrapper<SysCollege>().eq("name", collegeName).last("LIMIT 1"));
                if (c != null) code = c.getCode();
            } catch (Exception ignore) {}
        }
        b.put("collegeName", collegeName);
        List<Map<String, Object>> domains = industryService.domains();
        String domain = industryService.collegeDomain(code);
        b.put("domain", domain);
        b.put("domainName", domainName(domains, domain));
        // 专业→域（majorKeywords 配置驱动，取首个命中）
        String m = (String) b.get("major");
        if (m != null) {
            for (Map<String, Object> d : domains) {
                Object kws = d.get("majorKeywords");
                if (kws instanceof List) {
                    for (Object k : (List<?>) kws) {
                        String ks = String.valueOf(k);
                        if (ks.length() >= 2 && m.contains(ks)) { b.put("majorDomain", d.get("code")); break; }
                    }
                }
                if (b.get("majorDomain") != null) break;
            }
        }
        return b;
    }

    private String domainName(List<Map<String, Object>> domains, String code) {
        if (code == null) return null;
        for (Map<String, Object> d : domains) if (code.equals(d.get("code"))) return String.valueOf(d.get("name"));
        return code;
    }

    /** 候选池：近 days 天、active、已加工；域集合空=全域 */
    private List<IndNews> pool(Set<String> domainSet, int days) {
        QueryWrapper<IndNews> w = new QueryWrapper<IndNews>();
        w.eq("status", "active").ne("enrich", "pending");
        LocalDate since = LocalDate.now().minusDays(days);
        w.and(q -> q.ge("publish_date", since).or(o -> o.isNull("publish_date").ge("fetched_at", since.atStartOfDay())));
        if (domainSet != null && !domainSet.isEmpty()) w.in("domain", domainSet);
        return newsMapper.selectList(w);
    }

    /**
     * 排序用的有效日期：发布日期优先，缺失时回落抓取日期。
     * 库里约四成条目源站没给发布日期（含当天刚收录的），若一律当成最旧，
     * 最新内容反而沉底、首页看不到「最新数据」。两者都缺才回落 MIN 排最后。
     */
    private LocalDate effectiveDate(IndNews n) {
        if (n.getPublishDate() != null) return n.getPublishDate();
        if (n.getFetchedAt() != null) return n.getFetchedAt().toLocalDate();
        return LocalDate.MIN;
    }

    /** 打分：主域3 > 专业域2 > 专业标签/标题命中1 > 其他0；同日同分 importance↓ id↓ */
    private List<IndNews> rank(List<IndNews> list, Map<String, Object> basis) {
        final String primary = (String) basis.get("domain");
        final String majorDom = (String) basis.get("majorDomain");
        final String major = (String) basis.get("major");
        List<String> majorKws = new ArrayList<String>();
        if (major != null) {
            for (Map<String, Object> d : industryService.domains()) {
                Object kws = d.get("majorKeywords");
                if (kws instanceof List) for (Object k : (List<?>) kws) {
                    String ks = String.valueOf(k);
                    if (ks.length() >= 2 && major.contains(ks)) majorKws.add(ks);
                }
            }
        }
        final List<String> kws = majorKws;
        List<IndNews> out = new ArrayList<IndNews>(list);
        Collections.sort(out, new Comparator<IndNews>() {
            private int score(IndNews n) {
                if (primary != null && primary.equals(n.getDomain())) return 3;
                if (majorDom != null && majorDom.equals(n.getDomain())) return 2;
                String text = (n.getMajorTags() == null ? "" : n.getMajorTags()) + "|" + (n.getTitle() == null ? "" : n.getTitle());
                for (String k : kws) if (text.contains(k)) return 1;
                return 0;
            }
            public int compare(IndNews a, IndNews b) {
                // 时间第一：首页/教师工作台/开屏推送都要最新在前。
                // 学院相关度降为同日次级键，个性化由候选池 + 同日排序共同保留。
                int s = effectiveDate(b).compareTo(effectiveDate(a));
                if (s != 0) return s;
                s = Integer.compare(score(b), score(a));
                if (s != 0) return s;
                int ia = a.getImportance() == null ? 0 : a.getImportance();
                int ib = b.getImportance() == null ? 0 : b.getImportance();
                s = Integer.compare(ib, ia);
                if (s != 0) return s;
                return Long.compare(b.getId(), a.getId());
            }
        });
        return out;
    }

    /** 主域/专业域 + gaoxiao 公共域；均无 → 空集=全域（无归属用户） */
    private Set<String> domainSet(Map<String, Object> basis) {
        Set<String> s = new LinkedHashSet<String>();
        if (basis.get("domain") != null) s.add((String) basis.get("domain"));
        if (basis.get("majorDomain") != null) s.add((String) basis.get("majorDomain"));
        if (!s.isEmpty()) {
            for (Map<String, Object> d : industryService.domains()) {
                Object cs = d.get("colleges");
                if ("gaoxiao".equals(d.get("code")) && cs instanceof List && ((List<?>) cs).isEmpty()) s.add("gaoxiao");
            }
        }
        return s;
    }

    private List<Map<String, Object>> cards(List<IndNews> list, List<Map<String, Object>> domains) {
        return cards(list, domains, 1);
    }

    private List<Map<String, Object>> cards(List<IndNews> list, List<Map<String, Object>> domains, int startN) {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        int n = startN;
        for (IndNews it : list) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("n", n++); m.put("id", it.getId()); m.put("title", it.getTitle());
            m.put("summary", it.getSummary()); m.put("url", it.getUrl());
            m.put("sourceName", it.getSourceName()); m.put("domain", it.getDomain());
            m.put("domainName", domainName(domains, it.getDomain()));
            // publishDate 保持原义（源站发布日期，缺失即 null，不拿收录日期冒充）；
            // date/dateKind 供前端诚实展示：publish=发布日期，fetched=本站收录日期。
            LocalDate pub = it.getPublishDate();
            LocalDate fetched = it.getFetchedAt() == null ? null : it.getFetchedAt().toLocalDate();
            LocalDate eff = pub != null ? pub : fetched;
            m.put("publishDate", pub == null ? null : pub.toString());
            m.put("date", eff == null ? null : eff.toString());
            m.put("dateKind", pub != null ? "publish" : (fetched != null ? "fetched" : null));
            m.put("updatedAt", it.getFetchedAt() == null ? null : it.getFetchedAt().toString().replace('T', ' ').substring(0, Math.min(16, it.getFetchedAt().toString().replace('T', ' ').length())));
            m.put("importance", it.getImportance());
            out.add(m);
        }
        return out;
    }

    /** 开屏推送：上限19；不足5放宽30天；仍不足如实返回（不造数） */
    public Map<String, Object> push(Long userId) {
        Map<String, Object> basis = resolveBasis(userId);
        List<Map<String, Object>> domains = industryService.domains();
        Set<String> ds = domainSet(basis);
        int days = 14;
        List<IndNews> ranked = rank(pool(ds, days), basis);
        if (ranked.size() < 5) { days = 30; ranked = rank(pool(ds, days), basis); }
        List<IndNews> take = ranked.subList(0, Math.min(19, ranked.size()));
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("cards", cards(take, domains));
        Map<String, Object> bb = new LinkedHashMap<String, Object>(basis);
        bb.remove("majorDomain");
        out.put("basis", bb);
        out.put("days", days);
        out.put("count", take.size());
        return out;
    }

    /** 信息流（首页/教师工作台共用）：limit 夹取1..10；游客全域热门 */
    public Map<String, Object> feed(Long userId, int limit) {
        return feed(userId, limit, "");
    }

    /** 信息流 + 可选行业领域筛选（手动选域时在全域 30 天池按该域取数，仍按最新优先） */
    public Map<String, Object> feed(Long userId, int limit, String domain) {
        return feed(userId, limit, domain, 0);
    }

    /** 信息流分页：limit 夹取 1..30，offset 用于「加载更多 / 换一换」 */
    public Map<String, Object> feed(Long userId, int limit, String domain, int offset) {
        int lim = Math.max(1, Math.min(30, limit));
        int off = Math.max(0, offset);
        String dom = domain == null ? "" : domain.trim();
        Map<String, Object> basis = resolveBasis(userId);
        boolean personalized = basis.get("domain") != null || basis.get("majorDomain") != null;
        List<Map<String, Object>> domains = industryService.domains();
        int days = 14;
        List<IndNews> pool;
        if (!dom.isEmpty()) {
            Set<String> ds = new LinkedHashSet<String>();
            ds.add(dom);
            days = 30;
            pool = pool(ds, days);
        } else {
            pool = pool(personalized ? domainSet(basis) : null, days);
        }
        List<IndNews> ranked = rank(pool, basis);
        int total = ranked.size();
        int start = Math.min(off, total);
        int end = Math.min(start + lim, total);
        List<IndNews> take = ranked.subList(start, end);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("cards", cards(take, domains, start + 1));
        out.put("total", total);
        out.put("offset", start);
        out.put("nextOffset", end);
        out.put("hasMore", end < total);
        String updatedAt = null;
        for (IndNews it : ranked) {
            if (it.getFetchedAt() == null) continue;
            String u = it.getFetchedAt().toString().replace('T', ' ');
            if (u.length() > 16) u = u.substring(0, 16);
            if (updatedAt == null || u.compareTo(updatedAt) > 0) updatedAt = u;
        }
        out.put("updatedAt", updatedAt);
        out.put("personalized", personalized && dom.isEmpty());
        out.put("domain", dom.isEmpty() ? null : dom);
        out.put("days", days);
        List<Map<String, Object>> domList = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> d : domains) {
            Map<String, Object> x = new LinkedHashMap<String, Object>();
            x.put("code", d.get("code"));
            x.put("name", d.get("name"));
            domList.add(x);
        }
        out.put("domains", domList);
        if (personalized && dom.isEmpty()) {
            Map<String, Object> bb = new LinkedHashMap<String, Object>(basis);
            bb.remove("majorDomain");
            out.put("basis", bb);
        } else out.put("basis", null);
        return out;
    }

    /** 单条（?news= 自动提问取标题用） */
    public Map<String, Object> newsById(Long id) {
        IndNews it = id == null ? null : newsMapper.selectById(id);
        if (it == null || !"active".equals(it.getStatus())) return null;
        return cards(Collections.singletonList(it), industryService.domains()).get(0);
    }
}