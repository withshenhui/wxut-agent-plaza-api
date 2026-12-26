package com.wxut.agentplaza.controller;

import com.wxut.agentplaza.common.Result;
import com.wxut.agentplaza.entity.AgentChatLog;
import com.wxut.agentplaza.exception.BusinessException;
import com.wxut.agentplaza.mapper.AgentChatLogMapper;
import com.wxut.agentplaza.service.PermissionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * 前台问答反馈：用户对某次回答点「有帮助 / 没帮助」，按问答日志 id 回填到质量中心。
 */
@Tag(name = "智能体运营与质量")
@RestController
@RequestMapping("/api/v1/agent-quality")
@RequiredArgsConstructor
public class AgentQualityController {

    private final AgentChatLogMapper chatLogMapper;
    private final PermissionService permissionService;

    @PostMapping("/feedback")
    @Operation(summary = "提交回答反馈（1=有帮助 -1=没帮助，本人或管理员）")
    public Result<Void> feedback(@RequestBody Map<String, Object> body, Authentication auth) {
        if (auth == null || !(auth.getPrincipal() instanceof Long)) throw new BusinessException(401, "请先登录后反馈");
        Long uid = (Long) auth.getPrincipal();
        Long logId = null;
        Integer feedback = null;
        try {
            if (body != null && body.get("logId") != null) logId = Long.valueOf(String.valueOf(body.get("logId")));
            if (body != null && body.get("feedback") != null) feedback = Integer.valueOf(String.valueOf(body.get("feedback")));
        } catch (Exception ignore) {
        }
        if (logId == null) throw new BusinessException(400, "缺少问答记录");
        if (feedback == null || (feedback != 1 && feedback != -1)) throw new BusinessException(400, "反馈值无效");
        AgentChatLog log = chatLogMapper.selectById(logId);
        if (log == null) throw new BusinessException(404, "问答记录不存在");
        boolean owner = log.getUserId() != null && log.getUserId().equals(uid);
        if (!owner && !permissionService.has(uid, "admin.quality")) {
            throw new BusinessException(403, "仅可评价本人的对话");
        }
        log.setFeedback(feedback);
        chatLogMapper.updateById(log);
        return Result.success();
    }
}
