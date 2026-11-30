package com.wxut.agentplaza.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 行业资讯（ind_news）：标题+摘要+链接，不存全文 */
@Data
@TableName("ind_news")
public class IndNews {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long sourceId;
    private String domain;
    private String title;
    private String excerpt;
    private String summary;
    private String url;
    private String sourceName;
    private String majorTags;
    private Integer importance;
    private String enrich;
    private LocalDate publishDate;
    private String fingerprint;
    private String status;
    private LocalDateTime fetchedAt;
    private LocalDateTime createdAt;
}