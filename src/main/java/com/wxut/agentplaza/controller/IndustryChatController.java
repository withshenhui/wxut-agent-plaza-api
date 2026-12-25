package com.wxut.agentplaza.controller;

import com.wxut.agentplaza.service.industry.IndustryChatService;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** 行业资讯助手 SSE chat（native-industry）。 */
@RestController
@RequestMapping("/api/v1/industry")
public class IndustryChatController {

    private final IndustryChatService chatService;

    public IndustryChatController(IndustryChatService chatService) {
        this.chatService = chatService;
    }

    @GetMapping(value = "/chat", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chat(@RequestParam String q, Authentication auth) {
        Long userId = auth == null ? null : (Long) auth.getPrincipal();
        SseEmitter emitter = new SseEmitter(180000L);
        final Long uid = userId;
        new Thread(new Runnable() {
            public void run() {
                try {
                    chatService.chat(q, uid, emitter);
                } catch (Exception e) {
                    try {
                        String data = e instanceof com.wxut.agentplaza.exception.QuotaExceededException
                                ? com.wxut.agentplaza.exception.QuotaExceededException.sseData()
                                : "{\"message\":\"" + String.valueOf(e.getMessage()).replace("\"", "'") + "\"}";
                        emitter.send(SseEmitter.event().name("error").data(data));
                        emitter.complete();
                    } catch (Exception ignore) {}
                }
            }
        }, "industry-chat").start();
        return emitter;
    }
}