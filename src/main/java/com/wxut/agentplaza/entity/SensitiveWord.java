package com.wxut.agentplaza.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/** 敏感词（sys_sensitive_word）：内容安全维护词表。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("sys_sensitive_word")
public class SensitiveWord {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String word;
    private String category;
    private Integer enabled;
    private LocalDateTime createTime;
}
