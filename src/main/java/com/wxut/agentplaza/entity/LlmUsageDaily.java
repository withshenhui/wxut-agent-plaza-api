package com.wxut.agentplaza.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 对话 token 每日用量账本（广场 + 工作台同表；user_id + stat_date 唯一）。 */
@Data
@TableName("llm_usage_daily")
public class LlmUsageDaily {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private LocalDate statDate;

    private Long promptTokens;

    private Long completionTokens;

    private Long totalTokens;

    private Integer requests;

    private LocalDateTime updateTime;
}
