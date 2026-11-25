package com.wxut.agentplaza.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("sys_operation_log")
public class SysOperationLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private String username;

    private String operation;

    private String method;

    private String params;

    private String ip;

    /**
     * 浏览器 User-Agent 原文。
     * 表列 {@code user_agent} 为后加列，标记 exist=false 让 MyBatis-Plus 的通用
     * insert/select 不引用该列（缺列时不报错）；落库/读取改走
     * SysOperationLogMapper 的专用语句，仅当日志表已存在该列时启用。
     */
    @TableField(exist = false)
    private String userAgent;

    private LocalDateTime createTime;
}
