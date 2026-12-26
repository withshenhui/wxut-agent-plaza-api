package com.wxut.agentplaza.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("office_guide")
public class OfficeGuide {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private String userName;

    private String scenarioKey;

    private String question;

    private String guideJson;

    private String citationsJson;

    private Long templateId;

    private String templateName;

    /** generated | started | done */
    private String status;

    /** 回答反馈：1 有帮助 | -1 没帮助 | null 未反馈 */
    private Integer feedback;

    /** 点踩原因（预置标签） */
    private String feedbackReason;

    /** 点踩补充说明 */
    private String feedbackNote;

    private LocalDateTime feedbackAt;

    /** 差评处理闭环：0 待处理 | 1 已处理 */
    private Integer feedbackHandled;

    /** 处理说明 / 改进要求（会用于优化后续同类问题回答） */
    private String feedbackHandleNote;

    private Long feedbackHandledBy;

    private LocalDateTime feedbackHandledAt;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
