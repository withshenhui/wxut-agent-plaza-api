package com.wxut.agentplaza.service.agent;

import com.wxut.agentplaza.entity.Agent;
import com.wxut.agentplaza.entity.SysUser;
import com.wxut.agentplaza.mapper.AgentChatLogMapper;
import com.wxut.agentplaza.mapper.AgentMapper;
import com.wxut.agentplaza.mapper.KbMapper;
import com.wxut.agentplaza.mapper.SysUserMapper;
import com.wxut.agentplaza.service.PermissionService;
import com.wxut.agentplaza.service.form.FormLlmService;
import com.wxut.agentplaza.service.kb.KbAgentChatService;
import com.wxut.agentplaza.service.kb.KbSearchService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 用户自建智能体对话隔离：非本人不能使用未公开智能体。 */
@ExtendWith(MockitoExtension.class)
class KbAgentChatAccessTest {

    @Mock AgentMapper agentMapper;
    @Mock KbMapper kbMapper;
    @Mock SysUserMapper userMapper;
    @Mock KbSearchService searchService;
    @Mock FormLlmService llm;
    @Mock PermissionService permissionService;
    @Mock AgentChatLogMapper chatLogMapper;
    @Mock com.wxut.agentplaza.service.quota.QuotaService quotaService;
    @Mock SseEmitter emitter;

    KbAgentChatService svc;

    @BeforeEach
    void setup() {
        svc = new KbAgentChatService(agentMapper, kbMapper, userMapper, searchService, llm, permissionService, chatLogMapper, quotaService);
    }

    @Test
    void other_user_cannot_chat_with_private_user_agent() throws Exception {
        Agent a = new Agent();
        a.setId(9L); a.setName("私人助手"); a.setAgentType("native-rag");
        a.setOwnerUserId(1L); a.setPublishStatus("private"); a.setKbIds("27");
        when(agentMapper.selectById(9L)).thenReturn(a);
        SysUser other = new SysUser();
        other.setId(2L);
        when(userMapper.selectById(2L)).thenReturn(other);
        svc.chat(9L, "图书馆几点开门", 2L, emitter);
        verify(searchService, never()).search(anyList(), anyString(), anyInt());
        verify(emitter).send(any(SseEmitter.SseEventBuilder.class));
        verify(emitter).complete();
    }

    @Test
    void guest_cannot_chat_with_user_agent() throws Exception {
        Agent a = new Agent();
        a.setId(9L); a.setName("私人助手"); a.setAgentType("native-rag");
        a.setOwnerUserId(1L); a.setPublishStatus("published"); a.setKbIds("13");
        when(agentMapper.selectById(9L)).thenReturn(a);
        svc.chat(9L, "图书馆几点开门", null, emitter);
        verify(searchService, never()).search(anyList(), anyString(), anyInt());
        verify(emitter).complete();
    }

    @Test
    void published_agent_with_private_kb_searchable_by_other_user() throws Exception {
        Agent a = new Agent();
        a.setId(9L); a.setName("公开助手"); a.setAgentType("native-rag");
        a.setOwnerUserId(1L); a.setPublishStatus("published"); a.setKbIds("27");
        when(agentMapper.selectById(9L)).thenReturn(a);
        SysUser u = new SysUser(); u.setId(2L); u.setCollegeId(3);
        when(userMapper.selectById(2L)).thenReturn(u);
        com.wxut.agentplaza.entity.Kb priv = new com.wxut.agentplaza.entity.Kb();
        priv.setId(27L); priv.setName("私有库"); priv.setOwnerUserId(1L); priv.setVisibility("private"); priv.setStatus("ok");
        when(kbMapper.selectById(27L)).thenReturn(priv);
        when(searchService.search(anyList(), anyString(), anyInt())).thenReturn(Collections.emptyList());
        try {
            svc.chat(9L, "请问图书馆开放时间是几点到几点呢", 2L, emitter);
        } catch (Exception ignore) {}
        verify(searchService, atLeastOnce()).search(eq(Collections.singletonList(27L)), anyString(), anyInt());
    }

    @Test
    void published_college_scoped_agent_blocked_for_other_college() throws Exception {
        Agent a = new Agent();
        a.setId(9L); a.setName("本院助手"); a.setAgentType("native-rag");
        a.setOwnerUserId(1L); a.setPublishStatus("published"); a.setKbIds("27");
        a.setScopeType("college"); a.setScopeCollegeId(5);
        when(agentMapper.selectById(9L)).thenReturn(a);
        SysUser u = new SysUser(); u.setId(2L); u.setCollegeId(3);
        when(userMapper.selectById(2L)).thenReturn(u);
        svc.chat(9L, "图书馆几点开门", 2L, emitter);
        verify(searchService, never()).search(anyList(), anyString(), anyInt());
        verify(emitter).complete();
    }

    @Test
    void published_college_scoped_agent_allowed_for_same_college() throws Exception {
        Agent a = new Agent();
        a.setId(9L); a.setName("本院助手"); a.setAgentType("native-rag");
        a.setOwnerUserId(1L); a.setPublishStatus("published"); a.setKbIds("27");
        a.setScopeType("college"); a.setScopeCollegeId(5);
        when(agentMapper.selectById(9L)).thenReturn(a);
        SysUser u = new SysUser(); u.setId(2L); u.setCollegeId(5);
        when(userMapper.selectById(2L)).thenReturn(u);
        com.wxut.agentplaza.entity.Kb priv = new com.wxut.agentplaza.entity.Kb();
        priv.setId(27L); priv.setName("私有库"); priv.setOwnerUserId(1L); priv.setVisibility("private"); priv.setStatus("ok");
        when(kbMapper.selectById(27L)).thenReturn(priv);
        when(searchService.search(anyList(), anyString(), anyInt())).thenReturn(Collections.emptyList());
        try {
            svc.chat(9L, "请问图书馆开放时间是几点到几点呢", 2L, emitter);
        } catch (Exception ignore) {}
        verify(searchService, atLeastOnce()).search(eq(Collections.singletonList(27L)), anyString(), anyInt());
    }

    private com.wxut.agentplaza.entity.Kb publicKb() {
        com.wxut.agentplaza.entity.Kb k = new com.wxut.agentplaza.entity.Kb();
        k.setId(13L); k.setName("公开库"); k.setVisibility("public"); k.setStatus("ok");
        return k;
    }
}
