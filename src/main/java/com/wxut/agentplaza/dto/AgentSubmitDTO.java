package com.wxut.agentplaza.dto;

import lombok.Data;

import javax.validation.constraints.AssertTrue;
import javax.validation.constraints.NotBlank;
import javax.validation.constraints.Size;

/** 用户提交智能体上架审核时填写的申请信息。 */
@Data
public class AgentSubmitDTO {
    /** 上架说明：向管理员说明用途与公开理由 */
    @NotBlank(message = "请填写上架说明")
    @Size(max = 500, message = "上架说明不超过 500 字")
    private String reason;

    /** 适用对象与使用场景 */
    @NotBlank(message = "请填写适用对象与使用场景")
    @Size(max = 300, message = "适用对象与使用场景不超过 300 字")
    private String audience;

    /** 公开内容承诺：确认绑定知识库不含敏感/隐私信息，知悉通过后对全校开放检索 */
    @AssertTrue(message = "请确认公开内容承诺")
    private Boolean commit;

    /** 申请开放范围：all 全校公开（默认） | college 仅创建者所在学院 */
    private String scopeType;

    /** 申请归入的广场分类（agent_category.id） */
    private Long categoryId;
}
