package com.wxut.agentplaza.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 能力广场个人接入令牌（PAT）。明文不落库：只存哈希 + AES-GCM 密文（仅本人详情页再展示）。 */
@Data
@TableName("cap_token")
public class CapToken {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String tokenPrefix;
    private String tokenHash;
    private String tokenCipher;
    private Long userId;
    private String userCid;
    private String username;
    private String displayName;
    private String scopes;
    private LocalDateTime expiresAt;
    private LocalDateTime revokedAt;
    private LocalDateTime lastUsedAt;
    private LocalDateTime createdAt;
}
