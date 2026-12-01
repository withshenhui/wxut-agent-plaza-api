package com.wxut.agentplaza.service.industry;

import com.wxut.agentplaza.mapper.IndNewsMapper;
import com.wxut.agentplaza.mapper.IndSourceMapper;
import com.wxut.agentplaza.service.SysConfigService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** P1 域配置保存：校验 + 写回 sys_config industry.domains */
public class IndustryDomainsSaveTest {

    private IndustryService svc(SysConfigService cfg) {
        return new IndustryService(mock(IndSourceMapper.class), mock(IndNewsMapper.class), cfg);
    }

    @Test
    public void savesValidDomains() {
        SysConfigService cfg = mock(SysConfigService.class);
        List<Map<String, Object>> ds = new ArrayList<>();
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("code", "gaoxiao"); d.put("name", "高等教育与产教融合");
        d.put("keywords", Arrays.asList("高校")); d.put("colleges", Arrays.asList());
        d.put("majorKeywords", Arrays.asList());
        ds.add(d);
        svc(cfg).saveDomains(ds);
        ArgumentCaptor<String> cap = ArgumentCaptor.forClass(String.class);
        verify(cfg).updateByKey(eq("industry.domains"), cap.capture());
        assertTrue(cap.getValue().contains("gaoxiao"));
    }

    @Test
    public void rejectsDuplicateCode() {
        SysConfigService cfg = mock(SysConfigService.class);
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("code", "x"); d.put("name", "a");
        assertThrows(IllegalArgumentException.class, () -> svc(cfg).saveDomains(Arrays.asList(d, new LinkedHashMap<>(d))));
        verify(cfg, never()).updateByKey(anyString(), anyString());
    }

    @Test
    public void rejectsMissingName() {
        SysConfigService cfg = mock(SysConfigService.class);
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("code", "x");
        assertThrows(IllegalArgumentException.class, () -> svc(cfg).saveDomains(Arrays.asList(d)));
    }
}