package com.wxut.agentplaza.service.industry;

import com.wxut.agentplaza.entity.IndNews;
import com.wxut.agentplaza.entity.SysCollege;
import com.wxut.agentplaza.entity.SysUser;
import com.wxut.agentplaza.mapper.IndNewsMapper;
import com.wxut.agentplaza.mapper.SysCollegeMapper;
import com.wxut.agentplaza.mapper.SysUserMapper;
import com.wxut.agentplaza.service.employment.EmploymentService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;

import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** P1 推送/信息流：归属解析、排序、条数夹取、降级回落 */
public class IndustryFeedServiceTest {

    private IndustryFeedService svc;
    private IndustryService industry;
    private SysUserMapper um;
    private SysCollegeMapper cm;
    private EmploymentService emp;
    private IndNewsMapper nm;

    private Map<String, Object> dom(String code, String name, List<String> colleges, List<String> majors) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("code", code); d.put("name", name);
        d.put("colleges", colleges); d.put("majorKeywords", majors);
        return d;
    }

    private IndNews news(long id, String domain, int importance, String title, String tags) {
        IndNews n = new IndNews();
        n.setId(id); n.setDomain(domain); n.setImportance(importance);
        n.setTitle(title); n.setMajorTags(tags); n.setSummary("s"); n.setUrl("https://x/" + id);
        n.setSourceName("src"); n.setPublishDate(LocalDate.now().minusDays(1));
        return n;
    }

    /** 显式指定发布日期与抓取时间，用于时间排序断言（null 表示库里缺失） */
    private IndNews newsAt(long id, String domain, int importance, LocalDate pub, java.time.LocalDateTime fetched) {
        IndNews n = news(id, domain, importance, "t" + id, "");
        n.setPublishDate(pub);
        n.setFetchedAt(fetched);
        return n;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> cardsOf(Map<String, Object> r) {
        return (List<Map<String, Object>>) r.get("cards");
    }

    private void setup(List<Map<String, Object>> domains, List<IndNews> pool) {
        industry = mock(IndustryService.class);
        um = mock(SysUserMapper.class); cm = mock(SysCollegeMapper.class);
        emp = mock(EmploymentService.class); nm = mock(IndNewsMapper.class);
        when(industry.domains()).thenReturn(domains);
        when(industry.collegeDomain("jx")).thenReturn("zhizao");
        when(nm.selectList(ArgumentMatchers.any())).thenReturn(pool);
        svc = new IndustryFeedService(industry, um, cm, emp, nm);
    }

    private SysUser student(Integer collegeId) {
        SysUser u = new SysUser();
        u.setId(22L); u.setUsername("1112232115"); u.setCollegeId(collegeId);
        return u;
    }

    @Test
    public void pushRanksPrimaryDomainFirst() {
        List<Map<String, Object>> ds = Arrays.asList(
                dom("zhizao", "智能制造", Arrays.asList("jx"), Arrays.asList("机械")),
                dom("wulian", "物联网", Arrays.asList(), Arrays.asList("物联网")),
                dom("gaoxiao", "高等教育与产教融合", Arrays.asList(), Arrays.asList()));
        // 主域低重要度 vs 公共域高重要度 → 主域仍排前
        setup(ds, Arrays.asList(news(1, "gaoxiao", 99, "高校新闻", ""), news(2, "zhizao", 50, "制造新闻", "")));
        SysCollege c = new SysCollege(); c.setCode("jx"); c.setName("机械工程学院");
        when(um.selectById(22L)).thenReturn(student(5));
        when(cm.selectById(5)).thenReturn(c);
        when(emp.profile("1112232115")).thenReturn(new LinkedHashMap<>());
        Map<String, Object> r = svc.push(22L);
        List<?> cards = (List<?>) r.get("cards");
        assertEquals(2, cards.size());
        assertEquals(2L, ((Map<?, ?>) cards.get(0)).get("id"));
        assertEquals("zhizao", ((Map<?, ?>) r.get("basis")).get("domain"));
    }

    @Test
    public void majorKeywordsMapToDomain() {
        List<Map<String, Object>> ds = Arrays.asList(
                dom("zhizao", "智能制造", Arrays.asList("jx"), Arrays.asList("机械")),
                dom("wulian", "物联网", Arrays.asList(), Arrays.asList("物联网")));
        setup(ds, Arrays.asList(news(1, "wulian", 60, "物联网新闻", ""), news(2, "gaoxiao", 90, "高校", "")));
        when(um.selectById(22L)).thenReturn(student(null)); // college_id 空 → 走画像学院名回落
        SysCollege c = new SysCollege(); c.setCode("xx"); c.setName("物联网学院");
        when(cm.selectOne(ArgumentMatchers.any())).thenReturn(c);
        Map<String, Object> prof = new LinkedHashMap<>();
        prof.put("college", "物联网学院"); prof.put("major", "物联网应用技术");
        when(emp.profile("1112232115")).thenReturn(prof);
        when(industry.collegeDomain("xx")).thenReturn(null); // 该学院无主域映射
        Map<String, Object> r = svc.push(22L);
        // 专业域 wulian 命中(2分) > gaoxiao(0分)
        assertEquals(1L, ((Map<?, ?>) ((List<?>) r.get("cards")).get(0)).get("id"));
        assertEquals("物联网应用技术", ((Map<?, ?>) r.get("basis")).get("major"));
    }

    @Test
    public void pushClampsTo19() {
        List<IndNews> pool = new ArrayList<>();
        for (int i = 1; i <= 30; i++) pool.add(news(i, "zhizao", 50, "t" + i, ""));
        setup(Arrays.asList(dom("zhizao", "智能制造", Arrays.asList("jx"), Arrays.asList())), pool);
        SysCollege c = new SysCollege(); c.setCode("jx"); c.setName("机械工程学院");
        when(um.selectById(22L)).thenReturn(student(5));
        when(cm.selectById(5)).thenReturn(c);
        when(emp.profile("1112232115")).thenReturn(new LinkedHashMap<>());
        Map<String, Object> r = svc.push(22L);
        assertEquals(19, ((List<?>) r.get("cards")).size());
        assertEquals(19, r.get("count"));
    }

    @Test
    public void emptyPoolHonestZero() {
        setup(Arrays.asList(dom("zhizao", "智能制造", Arrays.asList("jx"), Arrays.asList())), new ArrayList<IndNews>());
        SysCollege c = new SysCollege(); c.setCode("jx"); c.setName("机械工程学院");
        when(um.selectById(22L)).thenReturn(student(5));
        when(cm.selectById(5)).thenReturn(c);
        when(emp.profile("1112232115")).thenReturn(new LinkedHashMap<>());
        Map<String, Object> r = svc.push(22L);
        assertEquals(0, ((List<?>) r.get("cards")).size());
        assertEquals(30, r.get("days")); // 不足5条已放宽到30天
    }

    @Test
    public void guestFeedGlobalHotNotPersonalized() {
        setup(Arrays.asList(dom("zhizao", "智能制造", Arrays.asList("jx"), Arrays.asList())),
                Arrays.asList(news(1, "zhizao", 90, "a", ""), news(2, "wulian", 50, "b", "")));
        Map<String, Object> r = svc.feed(null, 5);
        assertEquals(false, r.get("personalized"));
        assertNull(r.get("basis"));
        assertEquals(1L, ((Map<?, ?>) ((List<?>) r.get("cards")).get(0)).get("id"));
    }

    @Test
    public void warehouseFailureDegradesSilently() {
        setup(Arrays.asList(dom("zhizao", "智能制造", Arrays.asList("jx"), Arrays.asList())),
                Arrays.asList(news(1, "zhizao", 50, "a", "")));
        when(um.selectById(22L)).thenReturn(student(null));
        when(emp.profile("1112232115")).thenThrow(new RuntimeException("245 down"));
        Map<String, Object> r = svc.push(22L);
        assertEquals(1, ((List<?>) r.get("cards")).size()); // 不抛错，全域兜底
    }

    // ---- 时间优先排序（首页行业动态要显示最新数据） ----

    /** 新日期压过旧日期的高权重：时间是第一排序键，importance 只在同日内生效 */
    @Test
    public void feedOrdersNewestFirstEvenAgainstHigherImportance() {
        LocalDate today = LocalDate.now();
        setup(Arrays.asList(dom("zhizao", "智能制造", Arrays.asList("jx"), Arrays.asList())),
                Arrays.asList(newsAt(1, "zhizao", 92, today.minusDays(3), null),
                              newsAt(2, "wulian", 50, today.minusDays(1), null)));
        List<Map<String, Object>> cards = cardsOf(svc.feed(null, 5));
        assertEquals(2L, cards.get(0).get("id"));
        assertEquals(1L, cards.get(1).get("id"));
    }

    /** 发布日期缺失（库里占 40%）回落抓取时间，今天刚收录的排最前，不被当成最旧 */
    @Test
    public void nullPublishDateFallsBackToFetchedAtAndWins() {
        LocalDate today = LocalDate.now();
        setup(Arrays.asList(dom("zhizao", "智能制造", Arrays.asList("jx"), Arrays.asList())),
                Arrays.asList(newsAt(1, "zhizao", 92, today.minusDays(3), null),
                              newsAt(2, "wulian", 50, null, today.atTime(1, 5))));
        List<Map<String, Object>> cards = cardsOf(svc.feed(null, 5));
        assertEquals(2L, cards.get(0).get("id"));
    }

    /** 发布日期与抓取时间都缺 → 排最后，不靠权重插到前面 */
    @Test
    public void itemWithNoDateAtAllSortsLast() {
        LocalDate today = LocalDate.now();
        setup(Arrays.asList(dom("zhizao", "智能制造", Arrays.asList("jx"), Arrays.asList())),
                Arrays.asList(newsAt(1, "zhizao", 99, null, null),
                              newsAt(2, "wulian", 10, today.minusDays(5), null)));
        List<Map<String, Object>> cards = cardsOf(svc.feed(null, 5));
        assertEquals(2L, cards.get(0).get("id"));
        assertEquals(1L, cards.get(1).get("id"));
    }

    /** 卡片输出排序用的有效日期并标明来源，前端才能诚实区分「发布」与「收录」 */
    @Test
    public void cardsExposeEffectiveDateAndKind() {
        LocalDate today = LocalDate.now();
        setup(Arrays.asList(dom("zhizao", "智能制造", Arrays.asList("jx"), Arrays.asList())),
                Arrays.asList(newsAt(1, "zhizao", 60, today.minusDays(2), today.atTime(1, 5)),
                              newsAt(2, "wulian", 50, null, today.atTime(1, 5))));
        List<Map<String, Object>> cards = cardsOf(svc.feed(null, 5));
        Map<String, Object> withPub = cards.stream().filter(c -> Long.valueOf(1L).equals(c.get("id")))
                .findFirst().orElseThrow(AssertionError::new);
        Map<String, Object> noPub = cards.stream().filter(c -> Long.valueOf(2L).equals(c.get("id")))
                .findFirst().orElseThrow(AssertionError::new);
        assertEquals(today.minusDays(2).toString(), withPub.get("date"));
        assertEquals("publish", withPub.get("dateKind"));
        assertEquals(today.minusDays(2).toString(), withPub.get("publishDate"));
        assertEquals(today.toString(), noPub.get("date"));
        assertEquals("fetched", noPub.get("dateKind"));
        assertNull(noPub.get("publishDate")); // 不拿收录日期冒充发布日期
    }

    /** 同一天内仍按学院相关度优先：个性化不因时间排序而丢失 */
    @Test
    public void sameDateStillRanksPrimaryDomainFirst() {
        LocalDate today = LocalDate.now();
        List<Map<String, Object>> ds = Arrays.asList(
                dom("zhizao", "智能制造", Arrays.asList("jx"), Arrays.asList("机械")),
                dom("gaoxiao", "高等教育与产教融合", Arrays.asList(), Arrays.asList()));
        setup(ds, Arrays.asList(newsAt(1, "gaoxiao", 99, today, null),
                              newsAt(2, "zhizao", 50, today, null)));
        SysCollege c = new SysCollege(); c.setCode("jx"); c.setName("机械工程学院");
        when(um.selectById(22L)).thenReturn(student(5));
        when(cm.selectById(5)).thenReturn(c);
        when(emp.profile("1112232115")).thenReturn(new LinkedHashMap<>());
        List<Map<String, Object>> cards = cardsOf(svc.push(22L));
        assertEquals(2L, cards.get(0).get("id"));
    }

    /** 开屏推送与信息流共用同一排序：push 也必须最新在前 */
    @Test
    public void pushAlsoOrdersNewestFirst() {
        LocalDate today = LocalDate.now();
        setup(Arrays.asList(dom("zhizao", "智能制造", Arrays.asList("jx"), Arrays.asList())),
                Arrays.asList(newsAt(1, "zhizao", 92, today.minusDays(6), null),
                              newsAt(2, "zhizao", 40, today, null)));
        List<Map<String, Object>> cards = cardsOf(svc.push(null));
        assertEquals(2L, cards.get(0).get("id"));
    }
}