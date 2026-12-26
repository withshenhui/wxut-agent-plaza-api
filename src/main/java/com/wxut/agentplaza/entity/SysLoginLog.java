package com.wxut.agentplaza.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/** 登录审计日志（sys_login_log）：记录账号/CAS 登录的成功与失败。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("sys_login_log")
public class SysLoginLog {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String username;
    private String nickname;
    private String ip;
    private String ua;
    private String method;   // account / cas / wecom
    private Integer success;  // 1 成功 / 0 失败
    private String msg;
    private LocalDateTime createTime;
}
