package com.wxut.agentplaza.quota;

import com.wxut.agentplaza.entity.Agent;
import com.wxut.agentplaza.exception.QuotaExceededException;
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
import org.mockito.ArgumentCaptor;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class KbChatQuotaTest {

    @Test
    void quotaExceededSendsStructuredErrorAndCompletes() throws Exception {
        AgentMapper agentMapper = mock(AgentMapper.class);
        KbMapper kbMapper = mock(KbMapper.class);
        SysUserMapper userMapper = mock(SysUserMapper.class);
        KbSearchService searchService = mock(KbSearchService.class);
        FormLlmService llm = mock(FormLlmService.class);
        PermissionService permissionService = mock(PermissionService.class);
        AgentChatLogMapper chatLogMapper = mock(AgentChatLogMapper.class);
        QuotaService quotaService = mock(QuotaService.class);

        Agent agent = new Agent();
        agent.setId(5L);
        agent.setAgentType("native-rag");
        agent.setName("制度助手");
        when(agentMapper.selectById(5L)).thenReturn(agent);
        doThrow(new QuotaExceededException()).when(quotaService).assertNotExhausted(eq(11L), any());

        KbAgentChatService svc = new KbAgentChatService(agentMapper, kbMapper, userMapper,
                searchService, llm, permissionService, chatLogMapper, quotaService);
        SseEmitter emitter = mock(SseEmitter.class);
        svc.chat(5L, "奖学金怎么申请", 11L, emitter);

        verify(emitter).complete();
        verify(emitter, never()).completeWithError(any());
        verifyNoInteractions(llm);
        ArgumentCaptor<SseEmitter.SseEventBuilder> cap = ArgumentCaptor.forClass(SseEmitter.SseEventBuilder.class);
        verify(emitter, atLeastOnce()).send(cap.capture());
        StringBuilder payload = new StringBuilder();
        for (SseEmitter.SseEventBuilder b : cap.getAllValues()) {
            for (org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter.DataWithMediaType d : b.build()) {
                payload.append(d.getData());
            }
        }
        assertTrue(payload.toString().contains("quota_exceeded"), "error 事件必须带结构化 code");
    }
}
