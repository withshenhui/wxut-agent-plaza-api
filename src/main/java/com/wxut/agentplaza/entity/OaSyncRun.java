package com.wxut.agentplaza.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** OA 制度同步运行记录（预演 / 手动 / 定时 / 测试连接）。 */
@Data
@TableName("oa_sync_run")
public class OaSyncRun {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** manual | schedule | preview | test */
    private String triggerType;

    /** preview | sync | test */
    private String mode;

    /** running | success | partial | failed */
    private String status;

    private Integer totalCount;

    private Integer newCount;

    private Integer updatedCount;

    private Integer admittedCount;

    private Integer pendingCount;

    private Integer skippedCount;

    private Integer unchangedCount;

    private Integer failedCount;

    private String summary;

    private String detailJson;

    private LocalDateTime startedAt;

    private LocalDateTime finishedAt;

    private LocalDateTime createdAt;
}
