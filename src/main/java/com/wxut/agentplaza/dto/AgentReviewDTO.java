package com.wxut.agentplaza.dto;

import lombok.Data;

/** 管理端审核用户自建智能体：通过 / 驳回。 */
@Data
public class AgentReviewDTO {
    /** true=通过上架；false=驳回 */
    private Boolean approve;
    /** 审核意见 / 驳回原因 */
    private String note;
    /** 可选：通过时归入的广场分类 */
    private Long categoryId;

    /** 通过时最终生效的开放范围：all 全校 | college 仅本学院；不传默认同申请范围，仅允许从 all 缩小为 college */
    private String scopeType;
}
