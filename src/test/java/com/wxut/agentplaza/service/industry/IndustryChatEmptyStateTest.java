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
        IndustryChatService chat = new IndustryChatService(svc, um, cm, llm);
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
}