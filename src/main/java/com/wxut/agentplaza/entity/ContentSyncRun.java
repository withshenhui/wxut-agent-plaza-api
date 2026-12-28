package com.wxut.agentplaza.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 门户新闻 / 校内通知同步运行记录。 */
@Data
@TableName("content_sync_run")
public class ContentSyncRun {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** all | news | notice */
    private String job;

    /** manual | schedule | preview */
    private String triggerType;

    /** preview | sync */
    private String mode;

    /** running | success | partial | failed */
    private String status;

    private Integer totalCount;

    private Integer newCount;

    private Integer updatedCount;

    private Integer unchangedCount;

    private Integer skippedCount;

    private Integer failedCount;

    private String summary;

    private String detailJson;

    private LocalDateTime startedAt;

    private LocalDateTime finishedAt;
}
