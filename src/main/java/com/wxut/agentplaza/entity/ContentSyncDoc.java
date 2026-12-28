package com.wxut.agentplaza.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 门户新闻 / 校内通知定时同步台账（按 job + 源文档 id 唯一）。 */
@Data
@TableName("content_sync_doc")
public class ContentSyncDoc {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** news=门户新闻 / notice=校内通知 */
    private String job;

    /** 源库文档 id（t_wzqxt_xydtxw.id / t_xtbg_wdxxb.id） */
    private String docId;

    private String title;

    private String category;

    private String releaseTime;

    /** 标题/部门/日期/链接等内容指纹，变化时重新生成知识块 */
    private String docHash;

    private Long kbId;

    private Long kbFileId;

    /** done | failed */
    private String state;

    private String errorMsg;

    private LocalDateTime syncedAt;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
