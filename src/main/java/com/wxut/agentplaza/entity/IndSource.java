package com.wxut.agentplaza.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 行业资讯源配置（ind_source） */
@Data
@TableName("ind_source")
public class IndSource {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String domain;
    private String name;
    private String url;
    private String kind;
    private String listPattern;
    private Integer enabled;
    private Integer fetchGap;
    private LocalDateTime lastFetchAt;
    private String lastStatus;
    private Integer lastCount;
    private Integer failStreak;
    private LocalDateTime createdAt;
}