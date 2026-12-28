package com.wxut.agentplaza.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("agent_chat_log")
public class AgentChatLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long agentId;

    private Long userId;

    private String question;

    private Integer hitCount;

    private Integer citationCount;

    private Integer answerChars;

    private Integer latencyMs;

    /** 首字响应耗时(ms)：提问到首个正文可见字；旧数据为空 */
    private Integer firstTokenMs;

    /** ok | no_hit | no_cite | error */
    private String status;

    /** 1=未命中（无检索命中或回答未引用依据） */
    private Integer miss;

    /** 1=管理员已处理 */
    private Integer handled;

    private Long handledBy;

    private LocalDateTime handledAt;

    private String handleNote;

    /** 1=有帮助 -1=没帮助 null=未评价 */
    private Integer feedback;

    private LocalDateTime createdAt;
}
