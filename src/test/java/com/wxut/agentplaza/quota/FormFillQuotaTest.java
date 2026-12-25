package com.wxut.agentplaza.quota;

import com.wxut.agentplaza.entity.FormRecord;
import com.wxut.agentplaza.entity.SysConfig;
import com.wxut.agentplaza.mapper.FormRecordMapper;
import com.wxut.agentplaza.service.SysConfigService;
import com.wxut.agentplaza.service.form.FormFillService;
import com.wxut.agentplaza.service.form.FormLlmService;
import com.wxut.agentplaza.service.form.FormWarehouseService;
import com.wxut.agentplaza.service.quota.QuotaService;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.context.SecurityContextHolder;

import java.io.ByteArrayOutputStream;
import java.net.HttpURLConnection;
import java.util.LinkedHashMap;
import java.util.function.Consumer;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * I-1（spec §5.3）：填报 SSE 流水线跑在 form-fill 池线程（SecurityContext 为空），
 * userId 必须由请求线程显式传入并线透 run→narrative/assessYear，最终以显式 userId 调 record。
 * 异步断言用 Mockito timeout（不重构生产代码、不引入可注入 executor）。
 */
class FormFillQuotaTest {

    /** _khnf 已有值（regen 跳过 assessYear）+ 一个待起草的 AI 叙述字段。 */
    private static final String FIELDS =
            "[{\"key\":\"_khnf\",\"label\":\"考核年度\",\"src\":\"need\",\"val\":\"2025\"},"
            + "{\"key\":\"narr1\",\"label\":\"本人总结\",\"src\":\"ai\",\"val\":\"\"}]";

    private static final String SSE_PAYLOAD =
            "data: {\"choices\":[{\"delta\":{\"content\":\"hi\"}}]}\n\n"
            + "data: {\"usage\":{\"prompt_tokens\":120,\"completion_tokens\":80}}\n\n"
            + "data: [DONE]\n\n";

    private static SysConfig cfgVal(String v) {
        SysConfig s = new SysConfig();
        s.setConfigValue(v);
        return s;
    }

    private static FormRecord record() {
        FormRecord r = new FormRecord();
        r.setId(1L);
        r.setTeacherId("T001");
        r.setTeacherName("张老师");
        r.setFieldsJson(FIELDS);
        return r;
    }

    private static FormRecordMapper recordMapper() {
        FormRecordMapper m = mock(FormRecordMapper.class);
        when(m.selectById(1L)).thenReturn(record());
        return m;
    }

    private static FormWarehouseService warehouse() {
        FormWarehouseService w = mock(FormWarehouseService.class);
        when(w.getProfile(anyString(), anyString())).thenReturn(new LinkedHashMap<String, Object>());
        return w;
    }

    /** 端到端：regen 池线程路径经真实 FormLlmService（llmtest:// stub）以显式 userId=42 调 record。 */
    @Test
    void regenPoolThreadRecordsWithExplicitUserId() throws Exception {
        SecurityContextHolder.clearContext(); // 请求线程亦无身份：userId 只能靠显式传入
        HttpURLConnection conn = mock(HttpURLConnection.class);
        when(conn.getOutputStream()).thenReturn(new ByteArrayOutputStream());
        when(conn.getResponseCode()).thenReturn(200);
        // 每次调用返回新流（同连接可能被多次读取）
        when(conn.getInputStream()).thenAnswer(inv -> FormLlmUsageTest.sse(SSE_PAYLOAD, false));
        FormLlmUsageTest.stubConn = conn;

        SysConfigService cfg = mock(SysConfigService.class);
        when(cfg.getByKey("llm.base_url")).thenReturn(cfgVal("llmtest://local"));
        when(cfg.getByKey("llm.api_key")).thenReturn(cfgVal(""));
        when(cfg.getByKey("llm.model")).thenReturn(cfgVal("m"));
        QuotaService quota = mock(QuotaService.class);
        FormLlmService llm = new FormLlmService(cfg, quota);

        FormRecordMapper mapper = recordMapper();
        FormFillService svc = new FormFillService(warehouse(), llm, mapper);
        svc.regen(1L, 1, 42L);

        // 池线程异步：timeout 等待；若回归为无 userId 重载，resolveUserId 取空 → record 不会以 42 调用
        verify(quota, timeout(5000).times(1)).record(42L, 120L, 80L);
        verify(mapper, timeout(5000)).updateById(any(FormRecord.class)); // 流水线完整跑完落库
    }

    /** stream 池线程路径：assessYear 与 narrative 都必须走带 userId 的重载，不得走无 userId 重载。 */
    @Test
    void streamPoolThreadPassesUserIdToAssessAndNarrative() throws Exception {
        SecurityContextHolder.clearContext();
        FormLlmService llm = mock(FormLlmService.class);
        when(llm.chat(anyString(), anyString(), eq(42L)))
                .thenReturn(String.valueOf(java.time.LocalDate.now().getYear()));
        when(llm.chatStream(anyString(), anyString(), any(Consumer.class), eq(42L))).thenReturn("起草正文");

        FormFillService svc = new FormFillService(warehouse(), llm, recordMapper());
        svc.stream(1L, 42L);

        verify(llm, timeout(5000)).chat(anyString(), anyString(), eq(42L));
        verify(llm, timeout(5000)).chatStream(anyString(), anyString(), any(Consumer.class), eq(42L));
        verify(llm, never()).chat(anyString(), anyString());
        verify(llm, never()).chatStream(anyString(), anyString(), any(Consumer.class));
    }

    /** regen 池线程路径：narrative 以显式 userId 调 4 参重载（FormFillService 边界锁定）。 */
    @Test
    void regenPoolThreadPassesExplicitUserIdToLlm() throws Exception {
        SecurityContextHolder.clearContext();
        FormLlmService llm = mock(FormLlmService.class);
        when(llm.chatStream(anyString(), anyString(), any(Consumer.class), eq(42L))).thenReturn("起草正文");

        FormFillService svc = new FormFillService(warehouse(), llm, recordMapper());
        svc.regen(1L, 1, 42L);

        verify(llm, timeout(5000)).chatStream(anyString(), anyString(), any(Consumer.class), eq(42L));
        verify(llm, never()).chatStream(anyString(), anyString(), any(Consumer.class));
    }
}
