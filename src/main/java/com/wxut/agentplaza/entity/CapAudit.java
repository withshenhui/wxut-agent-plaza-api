package com.wxut.agentplaza.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 能力广场调用审计：不记录查询结果正文与完整令牌。 */
@Data
@TableName("cap_audit")
public class CapAudit {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tokenId;
    private String userCid;
    private String capId;
    private String tool;
    private Integer durationMs;
    @TableField("`rows`")
    private Integer rows;
    private String ip;
    private String ua;
    private Integer ok;
    private String errCode;
    private LocalDateTime createdAt;
}
