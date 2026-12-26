package com.wxut.agentplaza.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 数据洞察工作台访问用量（按天累计一次），供后台「数据洞察使用排名」统计 */
@Data
@TableName("insight_view")
public class InsightView {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 工作台标识：funding / safety / academic / mental / employment */
    private String workbench;

    /** 统计日 */
    private LocalDate statDate;

    private LocalDateTime createdAt;
}
