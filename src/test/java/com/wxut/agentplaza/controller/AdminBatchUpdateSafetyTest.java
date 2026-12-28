package com.wxut.agentplaza.controller;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.wxut.agentplaza.entity.Model;
import com.wxut.agentplaza.entity.SysUser;
import com.wxut.agentplaza.mapper.AgentMapper;
import com.wxut.agentplaza.mapper.AgentTagMapper;
import com.wxut.agentplaza.mapper.CapItemMapper;
import com.wxut.agentplaza.mapper.KbMapper;
import com.wxut.agentplaza.mapper.ModelMapper;
import com.wxut.agentplaza.mapper.SensitiveWordMapper;
import com.wxut.agentplaza.mapper.SysLoginLogMapper;
import com.wxut.agentplaza.mapper.SysUserMapper;
import com.wxut.agentplaza.service.SysConfigService;
import com.wxut.agentplaza.service.SysOperationLogService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

import javax.sql.DataSource;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 批量启停只能更新目标状态字段：实体上带默认值的 role/category 不得被一并回写。
 */
@ExtendWith(MockitoExtension.class)
class AdminBatchUpdateSafetyTest {

    @Mock SysConfigService configService;
    @Mock SysLoginLogMapper loginLogMapper;
    @Mock SensitiveWordMapper sensitiveWordMapper;
    @Mock AgentMapper agentMapper;
    @Mock AgentTagMapper agentTagMapper;
    @Mock ModelMapper modelMapper;
    @Mock SysUserMapper sysUserMapper;
    @Mock KbMapper kbMapper;
    @Mock CapItemMapper capItemMapper;
    @Mock SysOperationLogService opLogService;
    @Mock DataSource dataSource;

    private AdminConsoleController controller() {
        return new AdminConsoleController(configService, loginLogMapper, sensitiveWordMapper,
                agentMapper, agentTagMapper, modelMapper, sysUserMapper, kbMapper,
                capItemMapper, opLogService, dataSource);
    }

    private Map<String, Object> body(Object ids, String action) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ids", ids);
        body.put("action", action);
        return body;
    }

    @Test
    void batchUsers_updates_status_only_and_preserves_admin_role() {
        SysUser operator = new SysUser();
        operator.setId(1L);
        operator.setUsername("admin");
        operator.setRole("admin");
        SysUser target = new SysUser();
        target.setId(3L);
        target.setUsername("2013070823");
        target.setRole("admin");

        when(sysUserMapper.selectById(1L)).thenReturn(operator);
        when(sysUserMapper.selectBatchIds(Arrays.asList(3L))).thenReturn(Collections.singletonList(target));
        when(sysUserMapper.update(isNull(), any(UpdateWrapper.class))).thenReturn(1);

        controller().batchUsers(body(Arrays.asList(3), "disable"),
                new UsernamePasswordAuthenticationToken(1L, null));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<UpdateWrapper<SysUser>> cap = ArgumentCaptor.forClass(UpdateWrapper.class);
        verify(sysUserMapper).update(isNull(), cap.capture());
        String sqlSet = cap.getValue().getSqlSet();
        assertTrue(sqlSet.contains("status"));
        assertFalse(sqlSet.contains("role"));
        assertTrue(cap.getValue().getParamNameValuePairs().containsValue(0));
    }

    @Test
    void batchModels_updates_status_only_and_preserves_category() {
        when(modelMapper.update(isNull(), any(UpdateWrapper.class))).thenReturn(1);

        controller().batchModels(body(Arrays.asList(7), "enable"), null);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<UpdateWrapper<Model>> cap = ArgumentCaptor.forClass(UpdateWrapper.class);
        verify(modelMapper).update(isNull(), cap.capture());
        String sqlSet = cap.getValue().getSqlSet();
        assertTrue(sqlSet.contains("status"));
        assertFalse(sqlSet.contains("category"));
        assertTrue(cap.getValue().getParamNameValuePairs().containsValue(1));
    }
}
