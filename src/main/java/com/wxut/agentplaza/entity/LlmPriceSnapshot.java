package com.wxut.agentplaza.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDate;

/** 大模型价格雷达·每日价格快照（趋势图数据源） */
@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("llm_price_snapshot")
public class LlmPriceSnapshot {

    @TableId(type = IdType.AUTO)
    private Long id;

    private LocalDate snapDate;

    private String modelKey;

    private String name;

    private String vendor;

    private BigDecimal input;

    private BigDecimal output;

    private BigDecimal cacheInput;
}