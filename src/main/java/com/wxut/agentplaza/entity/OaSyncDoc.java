package com.wxut.agentplaza.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** OA 制度同步文档台账：按 source category + docid 唯一，记录分类、去重与入库状态。 */
@Data
@TableName("oa_sync_doc")
public class OaSyncDoc {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** OA 分类 ID：31 校级发文 / 33 部门发文-规章制度 / 7 校级规章制度 */
    private Integer categoryId;

    private String docId;

    /** OA 原始标题 */
    private String title;

    /** 规范化核心制度名（取《》内标题，用于入库文件名与同名去重） */
    private String coreTitle;

    /** 来源更新时间（也用于判断源文件是否更新） */
    private String releaseTime;

    private String docType;

    /** OA 正文 fileid（下载参数中的 fileid） */
    private String oaFileId;

    private String sha256;

    private Long sizeBytes;

    private String classifyLabel;

    private Long classifyKbId;

    private Integer classifyScore;

    private String classifyBasis;

    private String classifyMethod;

    /** pending_review | queued | processing | done | skipped | failed | ignored */
    private String state;

    private Long kbId;

    /** 人工指定分类（优先于规则分类） */
    private Long manualKbId;

    private Long kbFileId;

    private Long lastRunId;

    private String errorMsg;

    private LocalDateTime firstSeenAt;

    private LocalDateTime lastSeenAt;

    private LocalDateTime syncedAt;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
