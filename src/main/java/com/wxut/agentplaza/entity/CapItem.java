package com.wxut.agentplaza.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 能力广场条目（MCP / Skill）。新表 cap_item，只读展示为主。 */
@Data
@TableName("cap_item")
public class CapItem {
    @TableId(type = IdType.INPUT)
    private String id;
    private String kind;
    private String name;
    private String category;
    private String level;
    private String status;
    private String version;
    private LocalDate updatedAt;
    private String provider;
    private String icon;
    private String tint;
    /** JSON 数组字符串：可接入客户端 key 列表 */
    private String clients;
    private String endpoint;
    private String tagline;
    private String description;
    private String visibility;
    private String authMode;
    private Integer enabled;
    private Integer sortNo;
    /** JSON 对象字符串：tools / dataSources / exclusions / notes / example / skill / dep / toolCountLabel / accessNote */
    private String detailJson;
    private LocalDateTime createdAt;
    private LocalDateTime modifiedAt;
}
