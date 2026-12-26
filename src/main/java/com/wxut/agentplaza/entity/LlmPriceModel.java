package com.wxut.agentplaza.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 大模型价格雷达·当前价格库（后台维护，前台实时读取） */
@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("llm_price_model")
public class LlmPriceModel {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 雷达页模型标识（与原单文件数据 id 一致） */
    private String modelKey;

    private String name;

    private String vendor;

    private BigDecimal input;

    private BigDecimal output;

    private BigDecimal cacheInput;

    /** 上下文窗口，如 128K */
    private String context;

    /** 逗号分隔场景标签 */
    private String scenarios;

    private String bestFor;

    private String note;

    private Integer sortOrder;

    private Integer status;

    private LocalDateTime updatedAt;
}