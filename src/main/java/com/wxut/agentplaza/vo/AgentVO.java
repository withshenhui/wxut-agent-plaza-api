package com.wxut.agentplaza.vo;

import lombok.Data;
import java.util.List;

@Data
public class AgentVO {
    private Long id;

    /** external | native-chat | native-rag */
    private String agentType;
    private String name;
    private String icon;
    private String description;
    /** 推荐问题（|分隔，聊天页 placeholder 轮换） */
    private String suggest;
    private List<String> tags;
    private Long categoryId;
    private String categoryKey;
    private String categoryName;
    /** 外链地址（external 类型智能体；企微仿真预览用） */
    private String externalUrl;
    private Integer isRecommended;
    private Integer isBuilding;
    /** 1=已上架 0=已下架（仅管理端 includeDisabled 时可见下架项） */
    private Integer status;
    private Long visitCount;
    private Integer collegeId;
    private String collegeName;
    /** 绑定的知识库 id（逗号分隔）与名称（管理端/我的智能体回显） */
    private String kbIds;
    private List<String> kbNames;
    /** 创建者（用户自建）；ownerUserId=null 为平台官方 */
    private Long ownerUserId;
    private String ownerName;
    /** 创建者所属学院（管理端审核设为「仅本学院」时展示） */
    private Integer ownerCollegeId;
    private String ownerCollegeName;
    /** private | pending | published | rejected */
    private String publishStatus;
    private String systemPrompt;
    private String reviewNote;
    /** 提交上架审核时的申请信息（管理端审核弹窗展示） */
    private String submitReason;
    private String submitAudience;
    private Integer submitCommit;
    /** 提交审核时申请的开放范围：all 全校 | college 仅本学院 */
    private String submitScopeType;
    private Integer submitScopeCollegeId;
    private String submitScopeCollegeName;
    /** 已上架后的生效开放范围：all 全校 | college 仅本学院 */
    private String scopeType;
    private Integer scopeCollegeId;
    private String scopeCollegeName;
}
