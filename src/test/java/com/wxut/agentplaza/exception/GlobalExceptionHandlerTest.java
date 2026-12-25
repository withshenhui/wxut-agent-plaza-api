package com.wxut.agentplaza.exception;

import com.wxut.agentplaza.common.Result;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 空/畸形 JSON 请求体应回 400（HttpMessageNotReadableException 显式映射），
 * 不再落入 Exception 兜底变成 500；正常请求体不受影响。
 */
class GlobalExceptionHandlerTest {

    @RestController
    static class ProbeController {
        @PostMapping("/probe/echo")
        public Result<Map<String, Object>> echo(@RequestBody Map<String, Object> body) {
            return Result.success(body);
        }
    }

    private MockMvc mvc() {
        return MockMvcBuilders.standaloneSetup(new ProbeController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void malformedJsonBodyReturns400() throws Exception {
        mvc().perform(post("/probe/echo")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{bad-json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    void missingBodyReturns400() throws Exception {
        mvc().perform(post("/probe/echo")
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    void validJsonBodyStillPasses() throws Exception {
        mvc().perform(post("/probe/echo")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"a\":1}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.a").value(1));
    }
}
