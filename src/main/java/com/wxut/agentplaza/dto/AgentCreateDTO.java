package com.wxut.agentplaza.dto;

import javax.validation.constraints.NotBlank;
import lombok.Data;
import java.util.List;

@Data
public class AgentCreateDTO {
    @NotBlank(message = "名称不能为空")
    private String name;
    private String icon;
    private String description;
    private String detail;
    private Long categoryId;
    private String externalUrl;
    private Integer isRecommended;
    private Integer isBuilding;
    private Integer sortOrder;
    private Integer status;
    private List<String> tags;
    /** external | native-rag（后台可编辑类型；系统内置类型保持不变） */
    private String agentType;
    /** 绑定的知识库 id，逗号分隔；仅 native-rag 使用 */
    private String kbIds;
    /** 推荐问题，|分隔 */
    private String suggest;
}
