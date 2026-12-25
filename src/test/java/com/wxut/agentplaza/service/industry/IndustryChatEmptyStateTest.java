package com.wxut.agentplaza.service.industry;

import com.wxut.agentplaza.entity.SysUser;
import com.wxut.agentplaza.mapper.SysCollegeMapper;
import com.wxut.agentplaza.mapper.SysUserMapper;
import com.wxut.agentplaza.service.form.FormLlmService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 空态分支回归：检索 0 条时必须诚实告知「暂无新资讯入库」并给出换窗/换域建议，
 * 不得调用 LLM 编造综述（T9 验收：8 域当日均有真实数据，无法线上构造空态，以单测覆盖）。
 */
class IndustryChatEmptyStateTest {

    @Test
    void emptyResultSendsHonestMessageWithoutLlm() throws Exception {
        IndustryService svc = mock(IndustryService.class);
        SysUserMapper um = mock(SysUserMapper.class);
        SysCollegeMapper cm = mock(SysCollegeMapper.class);
        FormLlmService llm = mock(FormLlmService.class);

        Map<String, Object> dom = new HashMap<String, Object>();
        dom.put("code", "jicheng");
        dom.put("name", "集成电路与半导体");
        dom.put("keywords", Arrays.asList("集成电路", "芯片"));
        List<Map<String, Object>> domains = new ArrayList<Map<String, Object>>();
        domains.add(dom);
        when(svc.domains()).thenReturn(domains);

        Map<String, Object> empty = new HashMap<String, Object>();
        empty.put("list", new ArrayList<Object>());
        empty.put("total", 0);
        when(svc.searchNews(anyString(), any(), anyInt(), anyInt(), anyInt())).thenReturn(empty);

        SysUser u = new SysUser();
        u.setId(22L);
        when(um.selectById(anyLong())).thenReturn(u);

        SseEmitter emitter = mock(SseEmitter.class);
        IndustryChatService chat = new IndustryChatService(svc, um, cm, llm,
                mock(com.wxut.agentplaza.service.quota.QuotaService.class), agentMapper("行业指令智能体"));
        chat.chat("集成电路今天有什么新闻", 22L, emitter);

        ArgumentCaptor<SseEmitter.SseEventBuilder> cap = ArgumentCaptor.forClass(SseEmitter.SseEventBuilder.class);
        verify(emitter, atLeastOnce()).send(cap.capture());
        StringBuilder all = new StringBuilder();
        for (SseEmitter.SseEventBuilder b : cap.getAllValues()) {
            for (org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter.DataWithMediaType d : b.build()) {
                all.append(d.getData());
            }
        }
        String s = all.toString();
        assertTrue(s.contains("event:news"), "应发 news 事件");
        assertTrue(s.contains("暂无新资讯入库"), "空态须诚实告知: " + s);
        assertTrue(s.contains("本月"), "应建议换时间窗");
        assertTrue(s.contains("event:done"), "应有 done 事件");
        verify(llm, never()).chatStream(anyString(), anyString(), any());
        verify(emitter).complete();
    }

    /** P1：名字单一来源 agent.name——未登录提示与欢迎语都动态读，后台改名即传播 */
    @Test
    void agentNameComesFromDbNotHardcoded() throws Exception {
        IndustryService svc = mock(IndustryService.class);
        SysUserMapper um = mock(SysUserMapper.class);
        SysCollegeMapper cm = mock(SysCollegeMapper.class);
        FormLlmService llm = mock(FormLlmService.class);

        // 未登录分支：error 文案含动态名
        SseEmitter em1 = mock(SseEmitter.class);
        IndustryChatService chat = new IndustryChatService(svc, um, cm, llm,
                mock(com.wxut.agentplaza.service.quota.QuotaService.class), agentMapper("行业指令智能体·测试名"));
        chat.chat("你好", null, em1);
        ArgumentCaptor<SseEmitter.SseEventBuilder> cap1 = ArgumentCaptor.forClass(SseEmitter.SseEventBuilder.class);
        verify(em1, atLeastOnce()).send(cap1.capture());
        StringBuilder s1 = new StringBuilder();
        for (SseEmitter.SseEventBuilder b : cap1.getAllValues())
            for (org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter.DataWithMediaType d : b.build())
                s1.append(d.getData());
        assertTrue(s1.toString().contains("行业指令智能体·测试名"), "未登录提示须用动态名: " + s1);

        // 寒暄分支：欢迎语含动态名
        SysUser u = new SysUser();
        u.setId(22L);
        when(um.selectById(anyLong())).thenReturn(u);
        SseEmitter em2 = mock(SseEmitter.class);
        chat.chat("你好", 22L, em2);
        ArgumentCaptor<SseEmitter.SseEventBuilder> cap2 = ArgumentCaptor.forClass(SseEmitter.SseEventBuilder.class);
        verify(em2, atLeastOnce()).send(cap2.capture());
        StringBuilder s2 = new StringBuilder();
        for (SseEmitter.SseEventBuilder b : cap2.getAllValues())
            for (org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter.DataWithMediaType d : b.build())
                s2.append(d.getData());
        assertTrue(s2.toString().contains("行业指令智能体·测试名"), "欢迎语须用动态名: " + s2);
        verify(llm, never()).chatStream(anyString(), anyString(), any());
    }

    private com.wxut.agentplaza.mapper.AgentMapper agentMapper(String name) {
        com.wxut.agentplaza.mapper.AgentMapper am = mock(com.wxut.agentplaza.mapper.AgentMapper.class);
        com.wxut.agentplaza.entity.Agent ag = new com.wxut.agentplaza.entity.Agent();
        ag.setName(name);
        when(am.selectOne(any())).thenReturn(ag);
        return am;
    }
}