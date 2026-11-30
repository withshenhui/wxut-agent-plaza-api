package com.wxut.agentplaza.service.industry;

import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class IndustryChatParseTest {

    private List<Map<String, Object>> domains() {
        Map<String, Object> d = new LinkedHashMap<String, Object>();
        d.put("code", "jicheng");
        d.put("name", "集成电路与半导体");
        d.put("keywords", Arrays.asList("芯片", "晶圆"));
        Map<String, Object> z = new LinkedHashMap<String, Object>();
        z.put("code", "zhizao");
        z.put("name", "智能制造与高端装备");
        z.put("keywords", Arrays.asList("数控", "工业母机"));
        List<Map<String, Object>> ds = new ArrayList<Map<String, Object>>();
        ds.add(d);
        ds.add(z);
        return ds;
    }

    @Test
    void daysWindowParsing() {
        assertEquals(7, IndustryChatService.daysOf("本周要闻"));
        assertEquals(1, IndustryChatService.daysOf("今天有什么新闻"));
        assertEquals(30, IndustryChatService.daysOf("本月资讯"));
        assertEquals(14, IndustryChatService.daysOf("最近动态"));
    }

    @Test
    void domainKeywordParsing() {
        assertEquals("jicheng", IndustryChatService.domainOf("芯片行业最近怎么样", domains()));
        assertEquals("zhizao", IndustryChatService.domainOf("智能制造与高端装备最近有什么动态", domains()));
        assertNull(IndustryChatService.domainOf("随便聊聊", domains()));
    }
}