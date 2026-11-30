package com.wxut.agentplaza.exception;

import lombok.Getter;

/**
 * 上下文超长（一次输入超出模型可处理范围）业务异常。
 *
 * <p>背景：一体机本地模型上下文有限，超长时上游 vLLM 返回 HTTP 400
 * （body 含 "maximum context length"）。这类错误不能把原始报错抛给用户，
 * 统一转成本异常，由各调用点（SSE 场景发 event:error + code=context_exceeded）
 * 或全局异常处理器输出友好提示。</p>
 */
@Getter
public class ContextExceededException extends RuntimeException {

    /** 对外业务错误码（前端据此渲染"内容较长"友好提示卡）。 */
    public static final String CODE = "context_exceeded";

    /** 统一友好文案（不出现任何技术字眼）。 */
    public static final String MESSAGE = "本次内容较长，超出可处理范围。建议精简后再发，或新建对话继续。";

    public ContextExceededException() {
        super(MESSAGE);
    }

    public ContextExceededException(String message) {
        super(message);
    }

    /**
     * SSE 场景统一错误事件体：{"code":"context_exceeded","message":"..."}。
     * 前端只按 code 渲染"内容较长"友好提示卡，不展示任何技术字眼。
     */
    public static String sseData() {
        return "{\"code\":\"" + CODE + "\",\"message\":\"" + MESSAGE + "\"}";
    }
}
