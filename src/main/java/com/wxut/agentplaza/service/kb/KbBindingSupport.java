package com.wxut.agentplaza.service.kb;

import com.wxut.agentplaza.entity.Kb;
import com.wxut.agentplaza.entity.SysUser;
import com.wxut.agentplaza.exception.BusinessException;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** 智能体绑定知识库的公共校验：id 解析、公开可上架校验、提问人可读判定。 */
public final class KbBindingSupport {

    private KbBindingSupport() {}

    public static List<Long> parseIds(String raw) {
        List<Long> out = new ArrayList<Long>();
        if (raw == null || raw.trim().isEmpty()) return out;
        Set<Long> seen = new LinkedHashSet<Long>();
        for (String s : raw.split(",")) {
            String t = s == null ? "" : s.trim();
            if (t.isEmpty()) continue;
            try {
                seen.add(Long.parseLong(t));
            } catch (Exception e) {
                throw new BusinessException(400, "知识库 ID 格式非法：" + t);
            }
        }
        out.addAll(seen);
        return out;
    }

    public static String joinIds(List<Long> ids) {
        if (ids == null || ids.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (Long id : ids) {
            if (id == null) continue;
            if (sb.length() > 0) sb.append(',');
            sb.append(id);
        }
        return sb.toString();
    }

    /** 公开且已审核通过：允许写入共享/上架智能体的绑定。 */
    public static boolean isPublicApproved(Kb kb) {
        return kb != null && "public".equals(kb.getVisibility()) && "ok".equals(kb.getStatus());
    }

    /** 个人自建智能体可绑定并可随上架共享的知识库：个人库或部门库（不含公开库），且状态已就绪。 */
    public static boolean isPersonalBindable(Kb kb) {
        if (kb == null) return false;
        String vis = kb.getVisibility();
        return ("private".equals(vis) || "dept".equals(vis)) && "ok".equals(kb.getStatus());
    }

    /** 当前用户是否可读该库（用于“我的智能体”绑库与运行时兜底过滤）。 */
    public static boolean canRead(Kb kb, SysUser u, boolean kbManage) {
        if (kb == null || u == null) return false;
        if (kb.getOwnerUserId() != null && kb.getOwnerUserId().equals(u.getId())) return true;
        if ("public".equals(kb.getVisibility())) return "ok".equals(kb.getStatus());
        if ("dept".equals(kb.getVisibility())) {
            if (!"ok".equals(kb.getStatus())) return false;
            return kbManage || (kb.getDeptId() != null && kb.getDeptId().equals(u.getCollegeId()));
        }
        return false;
    }
}
