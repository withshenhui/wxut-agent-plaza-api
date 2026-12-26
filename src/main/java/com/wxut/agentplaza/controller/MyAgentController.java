package com.wxut.agentplaza.controller;

import com.wxut.agentplaza.annotation.OperationLog;
import com.wxut.agentplaza.common.Result;
import com.wxut.agentplaza.dto.AgentSubmitDTO;
import com.wxut.agentplaza.dto.MyAgentDTO;
import com.wxut.agentplaza.exception.BusinessException;
import com.wxut.agentplaza.service.MyAgentService;
import com.wxut.agentplaza.vo.AgentVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import javax.validation.Valid;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@Tag(name = "我的智能体")
@RestController
@RequestMapping("/api/v1/my-agents")
@RequiredArgsConstructor
public class MyAgentController {

    private final MyAgentService myAgentService;

    private Long uid(Authentication auth) {
        if (auth == null || !(auth.getPrincipal() instanceof Long)) {
            throw new BusinessException(401, "请先登录");
        }
        return (Long) auth.getPrincipal();
    }

    @GetMapping
    @Operation(summary = "我的智能体列表")
    public Result<List<AgentVO>> list(Authentication auth) {
        return Result.success(myAgentService.listMine(uid(auth)));
    }

    @PostMapping
    @Operation(summary = "创建我的智能体")
    @OperationLog("创建我的智能体")
    public Result<AgentVO> create(@RequestBody @Valid MyAgentDTO dto, Authentication auth) {
        return Result.success(myAgentService.create(uid(auth), dto));
    }

    @PutMapping("/{id}")
    @Operation(summary = "编辑我的智能体")
    @OperationLog("编辑我的智能体")
    public Result<AgentVO> update(@PathVariable Long id, @RequestBody @Valid MyAgentDTO dto, Authentication auth) {
        return Result.success(myAgentService.update(uid(auth), id, dto));
    }

    @DeleteMapping("/{id}")
    @Operation(summary = "删除我的智能体")
    @OperationLog("删除我的智能体")
    public Result<Void> delete(@PathVariable Long id, Authentication auth) {
        myAgentService.delete(uid(auth), id);
        return Result.success();
    }

    @PostMapping("/{id}/submit")
    @Operation(summary = "提交上架审核（需填写上架说明、适用对象与场景并确认公开内容承诺）")
    @OperationLog("提交智能体上架审核")
    public Result<AgentVO> submit(@PathVariable Long id, @RequestBody(required = false) AgentSubmitDTO dto, Authentication auth) {
        return Result.success(myAgentService.submit(uid(auth), id, dto));
    }

    @PostMapping("/{id}/withdraw")
    @Operation(summary = "撤回审核/下架")
    @OperationLog("撤回我的智能体")
    public Result<AgentVO> withdraw(@PathVariable Long id, Authentication auth) {
        return Result.success(myAgentService.withdraw(uid(auth), id));
    }

    @GetMapping("/kb-options")
    @Operation(summary = "可绑定知识库选项（个人智能体默认仅个人库/部门库；scope=official 返回公开已审核库）")
    public Result<List<Map<String, Object>>> kbOptions(@RequestParam(required = false) String scope, Authentication auth) {
        return Result.success(myAgentService.kbOptions(uid(auth), scope));
    }
}
