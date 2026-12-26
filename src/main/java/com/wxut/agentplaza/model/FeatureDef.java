package com.wxut.agentplaza.model;

import lombok.Data;
import java.util.List;
import java.util.Map;

@Data
public class FeatureDef {
    private String key;
    private String label;
    private String group;
    private String kind;        // page|channel|external|perm|route
    private String route;
    private String href;
    private String api;         // 后端 URL 前缀（可空）
    private String gate;        // guest|login|perm
    private String permKey;
    /** 可选：满足任一权限点即可通过 gate=perm（例如入口或管理权限均可进入） */
    private List<String> anyPerms;
    /** 可选：即使所有角色默认已开启，也允许后台逐人授权/收回 */
    private Boolean grantable;
    /** 可选：限制可见角色（如 [\"admin\"]：仅平台管理员可见可用，游客与其他角色不可见）；为空不限制 */
    private List<String> roles;
    private boolean enabled = true;
    private boolean navHidden = false;
    /** 工作台展示状态：ready=已上线 / planning=规划中（仅场景分析等工作台卡片用；空按 ready 处理） */
    private String status;
    private Map<String, Boolean> defaults;
    private List<FeatureDef> children;
}
