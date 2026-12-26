package com.wxut.agentplaza.dto;

import lombok.Data;

@Data
public class AgentQueryDTO {
    private Long categoryId;
    private String keyword;
    private Integer page = 1;
    private Integer size = 20;
    /** 管理端传 1：包含"建设中"的智能体；不传（前台）只返回已上架 */
    private Integer includeBuilding;
    /** 管理端传 1：包含"已下架"的智能体（仪表盘全量统计用）；不传只返回 status=1 */
    private Integer includeDisabled;
    /** 管理端筛选状态：on 已上架 / building 建设中 / off 已下架（不传=全部可用） */
    private String status;
    /** 管理端筛选：1 仅推荐位 */
    private Integer recommend;
    /** 管理端显式传 1 才包含用户自建未公开智能体（服务端校验 admin.agent） */
    private Integer adminView;
    /** 管理端审核状态筛选：private / pending / published / rejected */
    private String publishStatus;

    /** 当前登录用户 id（由服务端根据鉴权上下文写入，用于按开放范围过滤；不接受前端传值） */
    private Long viewerId;
    /** 当前登录用户是否管理员（由服务端写入，管理员不受学院开放范围限制） */
    private Boolean viewerAdmin;
}
