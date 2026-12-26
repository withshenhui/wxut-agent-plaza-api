package com.wxut.agentplaza.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;

@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("agent")
public class Agent {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String name;

    private String icon;

    private String description;

    /** 推荐问题，|分隔 */
    private String suggest;

    private String detail;

    private Long categoryId;

    private String externalUrl;

    private Integer isRecommended;

    /** 建设中：1=建设中（广场列表不展示，后台可见） */
    private Integer isBuilding;

    /** 学院归属（sys_college.id；0=全校虚拟行；null=通用智能体不受学院管控） */
    private Integer collegeId;

    private Integer status;

    private Integer sortOrder;

    private Long visitCount;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    @TableField(exist = false)
    private List<String> tags;

    /** external | native-chat | native-rag */
    private String agentType;

    /** bound kb ids, comma separated; dept KBs auto-attached at runtime */
    private String kbIds;

    /** 创建者用户 id；null=平台官方智能体 */
    private Long ownerUserId;

    /** private 仅自己 | pending 待审核 | published 已上架 | rejected 已驳回（官方默认 published） */
    private String publishStatus;

    /** 用户自建智能体自定义系统提示词（为空回退默认制度问答提示词） */
    private String systemPrompt;

    /** 审核意见/驳回原因 */
    private String reviewNote;

    /** 提交上架审核时填写：上架说明 */
    private String submitReason;

    /** 提交上架审核时填写：适用对象与使用场景 */
    private String submitAudience;

    /** 提交上架审核时确认公开内容承诺：1=已确认 */
    private Integer submitCommit;

    /** 提交审核时申请的开放范围：all 全校 | college 仅本学院 */
    private String submitScopeType;

    /** 申请仅本学院开放时的学院 id（提交时对创建者学院的快照） */
    private Integer submitScopeCollegeId;

    /** 审核通过后的生效开放范围：all 全校（默认） | college 仅指定学院 */
    private String scopeType;

    /** 生效开放范围对应的学院 id */
    private Integer scopeCollegeId;
}
