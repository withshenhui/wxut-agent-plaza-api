package com.wxut.agentplaza.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 能力上架申请（一期仅管理员可提交）。 */
@Data
@TableName("cap_apply")
public class CapApply {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private String userCid;
    private String username;
    private String kind;
    private String name;
    private String category;
    private String level;
    private String description;
    private String status;
    private String handleNote;
    private LocalDateTime handledAt;
    private LocalDateTime createdAt;
}
