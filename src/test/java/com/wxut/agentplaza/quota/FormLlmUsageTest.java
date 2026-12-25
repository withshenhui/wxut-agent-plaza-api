package com.wxut.agentplaza.quota;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.wxut.agentplaza.mapper.QuotaUsageMapper;
import com.wxut.agentplaza.service.SysConfigService;
import com.wxut.agentplaza.service.form.FormLlmService;
import com.wxut.agentplaza.service.quota.QuotaService;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class FormLlmUsageTest {

    private final ObjectMapper om = new ObjectMapper();

    private FormLlmService newSvc() {
        return new FormLlmService(mock(SysConfigService.class),
                new QuotaService(mock(SysConfigService.class), mock(QuotaUsageMapper.class)));
    }

    @Test
    void estTokensCharsTimes1Point2() {
        assertEquals(4, FormLlmService.estTokens("abc"));   // 3*1.2=3.6 → 4
        assertEquals(0, FormLlmService.estTokens(null));
        assertEquals(0, FormLlmService.estTokens(""));
        assertEquals(12, FormLlmService.estTokens("0123456789")); // 10*1.2
    }

    @Test
    void usageOfReadsFinalChunk() throws Exception {
        ObjectNode evt = om.createObjectNode();
        ObjectNode u = evt.putObject("usage");
        u.put("prompt_tokens", 120);
        u.put("completion_tokens", 80);
        long[] got = FormLlmService.usageOf(om.readTree(om.writeValueAsString(evt)));
        assertNotNull(got);
        assertEquals(120, got[0]);
        assertEquals(80, got[1]);
    }

    @Test
    void usageOfNullForDeltaChunk() throws Exception {
        assertNull(FormLlmService.usageOf(om.readTree("{\"choices\":[{\"delta\":{\"content\":\"x\"}}]}")));
    }

    @Test
    void streamBodyHasIncludeUsage() {
        ObjectNode body = newSvc().buildBody("m", true, "s", "u");
        assertTrue(body.path("stream_options").path("include_usage").asBoolean());
    }

    @Test
    void nonStreamBodyHasNoStreamOptions() {
        ObjectNode body = newSvc().buildBody("m", false, "s", "u");
        assertTrue(body.path("stream_options").isMissingNode());
    }
}
