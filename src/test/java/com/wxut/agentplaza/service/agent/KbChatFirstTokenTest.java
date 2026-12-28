package com.wxut.agentplaza.service.agent;

import com.wxut.agentplaza.entity.Agent;
import com.wxut.agentplaza.entity.AgentChatLog;
import com.wxut.agentplaza.entity.Kb;
import com.wxut.agentplaza.mapper.AgentChatLogMapper;
import com.wxut.agentplaza.mapper.AgentMapper;
import com.wxut.agentplaza.mapper.KbMapper;
import com.wxut.agentplaza.mapper.SysUserMapper;
import com.wxut.agentplaza.service.PermissionService;
import com.wxut.agentplaza.service.form.FormLlmService;
import com.wxut.agentplaza.service.kb.KbAgentChatService;
import com.wxut.agentplaza.service.kb.KbSearchService;
import com.wxut.agentplaza.service.quota.QuotaService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Collections;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 首字时延埋点：正常问答应记录 firstTokenMs 且不超过总耗时 latencyMs。 */
@ExtendWith(MockitoExtension.class)
class KbChatFirstTokenTest {

    @Mock AgentMapper agentMapper;
    @Mock KbMapper kbMapper;
    @Mock SysUserMapper userMapper;
    @Mock KbSearchService searchService;
    @Mock FormLlmService llm;
    @Mock PermissionService permissionService;
    @Mock AgentChatLogMapper chatLogMapper;
    @Mock QuotaService quotaService;
    @Mock SseEmitter emitter;

    @Test
    void ok_chat_records_first_token_ms() throws Exception {
        Agent a = new Agent();
        a.setId(13L); a.setName("知识助手"); a.setAgentType("native-rag"); a.setKbIds("13");
        when(agentMapper.selectById(13L)).thenReturn(a);
        Kb kb = new Kb();
        kb.setId(13L); kb.setName("公开库"); kb.setVisibility("public"); kb.setStatus("ok");
        when(kbMapper.selectById(13L)).thenReturn(kb);
        when(kbMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(searchService.routeKbIds(anyList(), anyString())).thenAnswer(inv -> inv.getArgument(0));
        KbSearchService.Hit hit = new KbSearchService.Hit();
        hit.type = "raw"; hit.doc = "制度.md"; hit.loc = "第1条"; hit.txt = "制度原文";
        when(searchService.search(anyList(), anyString(), anyInt())).thenReturn(Collections.singletonList(hit));
        when(llm.chatStream(anyString(), anyString(), any(Consumer.class), anyLong())).thenAnswer(inv -> {
            Consumer<String> cb = inv.getArgument(2);
            cb.accept("答复");
            return "答复正文";
        });

        KbAgentChatService svc = new KbAgentChatService(agentMapper, kbMapper, userMapper,
                searchService, llm, permissionService, chatLogMapper, quotaService);
        svc.chat(13L, "图书馆几点开门", 2L, emitter);

        ArgumentCaptor<AgentChatLog> cap = ArgumentCaptor.forClass(AgentChatLog.class);
        verify(chatLogMapper).insert(cap.capture());
        AgentChatLog row = cap.getValue();
        assertNotNull(row.getFirstTokenMs(), "成功回答必须记录首字时延");
        assertNotNull(row.getLatencyMs());
        assertTrue(row.getFirstTokenMs() >= 0);
        assertTrue(row.getFirstTokenMs() <= row.getLatencyMs());
        assertEquals("ok", row.getStatus());
    }
}
