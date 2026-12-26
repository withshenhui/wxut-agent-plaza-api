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
@TableName("agent_kb_suggestion")
public class AgentKbSuggestion {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long agentId;

    private Long logId;

    private String question;

    private String draftAnswer;

    private Long kbId;

    /** pending | adopted | ignored */
    private String status;

    private Long createdBy;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
