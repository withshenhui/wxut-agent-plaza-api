package com.wxut.agentplaza.exception;

/**
 * 每日 token 配额已用完（业务码 quota_exceeded）。
 * 对话入口捕获后经 SSE error 事件下发结构化 code，前端渲染友好提示卡（照 context_exceeded 模式）。
 */
public class QuotaExceededException extends RuntimeException {

    public static final String CODE = "quota_exceeded";
    public static final String MESSAGE = "今日对话额度已用完，明日 0 点恢复，如需加急请联系管理员";

    public QuotaExceededException() {
        super(MESSAGE);
    }

    public static String sseData() {
        return "{\"code\":\"" + CODE + "\",\"message\":\"" + MESSAGE + "\"}";
    }
}
