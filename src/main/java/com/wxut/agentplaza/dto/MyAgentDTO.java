package com.wxut.agentplaza.dto;

import lombok.Data;

import javax.validation.constraints.NotBlank;
import javax.validation.constraints.Size;

/** 用户自建轻量知识库问答智能体：创建/编辑请求。 */
@Data
public class MyAgentDTO {
    @NotBlank(message = "名称不能为空")
    @Size(max = 60, message = "名称不超过 60 字")
    private String name;
    private String icon;
    @Size(max = 500, message = "简介不超过 500 字")
    private String description;
    /** 推荐问题，| 分隔 */
    private String suggest;
    /** 自定义系统提示词（后端会强制追加“仅依据资料 + [n] 引用 + 不足如实说明”底线） */
    @Size(max = 2000, message = "系统提示词不超过 2000 字")
    private String systemPrompt;
    /** 绑定的知识库 id，逗号分隔；必须为当前用户可读的知识库 */
    private String kbIds;
}
