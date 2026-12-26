package com.wxut.agentplaza.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wxut.agentplaza.dto.AgentReviewDTO;
import com.wxut.agentplaza.dto.AgentSubmitDTO;
import com.wxut.agentplaza.dto.MyAgentDTO;
import com.wxut.agentplaza.entity.Agent;
import com.wxut.agentplaza.entity.AgentCategory;
import com.wxut.agentplaza.entity.Kb;
import com.wxut.agentplaza.entity.SysCollege;
import com.wxut.agentplaza.entity.SysConfig;
import com.wxut.agentplaza.entity.SysUser;
import com.wxut.agentplaza.exception.BusinessException;
import com.wxut.agentplaza.mapper.AgentCategoryMapper;
import com.wxut.agentplaza.mapper.AgentMapper;
import com.wxut.agentplaza.mapper.KbMapper;
import com.wxut.agentplaza.mapper.SysCollegeMapper;
import com.wxut.agentplaza.mapper.SysUserMapper;
import com.wxut.agentplaza.service.MyAgentService;
import com.wxut.agentplaza.service.PermissionService;
import com.wxut.agentplaza.service.SysConfigService;
import com.wxut.agentplaza.service.kb.KbBindingSupport;
import com.wxut.agentplaza.vo.AgentVO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class MyAgentServiceImpl implements MyAgentService {

    private static final String STATUS_PRIVATE = "private";
    private static final String STATUS_PENDING = "pending";
    private static final String STATUS_PUBLISHED = "published";
    private static final String STATUS_REJECTED = "rejected";
    private static final int DEFAULT_MAX = 20;

    private final AgentMapper agentMapper;
    private final KbMapper kbMapper;
    private final SysUserMapper userMapper;
    private final AgentCategoryMapper categoryMapper;
    private final SysCollegeMapper collegeMapper;
    private final PermissionService permissionService;
    private final SysConfigService configService;

    @Override
    public List<AgentVO> listMine(Long userId) {
        List<Agent> list = agentMapper.selectList(new LambdaQueryWrapper<Agent>()
                .eq(Agent::getOwnerUserId, userId).orderByDesc(Agent::getId));
        List<AgentVO> out = new ArrayList<AgentVO>();
        for (Agent a : list) out.add(toVO(a));
        return out;
    }

    @Override
    @Transactional
    public AgentVO create(Long userId, MyAgentDTO dto) {
        String name = clean(dto.getName());
        if (name.isEmpty()) throw new BusinessException(400, "名称不能为空");
        int limit = maxAgents();
        Long count = agentMapper.selectCount(new LambdaQueryWrapper<Agent>().eq(Agent::getOwnerUserId, userId));
        if (count != null && count >= limit) {
            throw new BusinessException(400, "每人最多创建 " + limit + " 个智能体，请先删除不用的");
        }
        String kbIds = validateBindable(dto.getKbIds(), userId, true);
        Agent a = new Agent();
        a.setName(name);
        a.setIcon(clean(dto.getIcon()).isEmpty() ? "robot" : dto.getIcon().trim());
        a.setDescription(clean(dto.getDescription()));
        a.setSuggest(clean(dto.getSuggest()));
        a.setSystemPrompt(clean(dto.getSystemPrompt()));
        a.setKbIds(kbIds);
        a.setAgentType("native-rag");
        a.setExternalUrl("");
        a.setCategoryId(null);
        a.setIsRecommended(0);
        a.setIsBuilding(0);
        a.setSortOrder(0);
        a.setStatus(1);
        a.setVisitCount(0L);
        a.setOwnerUserId(userId);
        a.setPublishStatus(STATUS_PRIVATE);
        a.setScopeType("all");
        agentMapper.insert(a);
        return toVO(a);
    }

    @Override
    @Transactional
    public AgentVO update(Long userId, Long id, MyAgentDTO dto) {
        Agent a = requireOwned(userId, id);
        String name = clean(dto.getName());
        if (name.isEmpty()) throw new BusinessException(400, "名称不能为空");
        String kbIds = validateBindable(dto.getKbIds(), userId, true);
        a.setName(name);
        a.setIcon(clean(dto.getIcon()).isEmpty() ? "robot" : dto.getIcon().trim());
        a.setDescription(clean(dto.getDescription()));
        a.setSuggest(clean(dto.getSuggest()));
        a.setSystemPrompt(clean(dto.getSystemPrompt()));
        a.setKbIds(kbIds);
        if (STATUS_PUBLISHED.equals(a.getPublishStatus())) {
            // 已上架被编辑后自动下架为仅自己可见，需重新填写上架说明提交审核，防止绕过审核改动公开内容
            a.setPublishStatus(STATUS_PRIVATE);
            a.setReviewNote("");
        }
        agentMapper.updateById(a);
        return toVO(a);
    }

    @Override
    @Transactional
    public void delete(Long userId, Long id) {
        requireOwned(userId, id);
        agentMapper.deleteById(id);
    }

    @Override
    @Transactional
    public AgentVO submit(Long userId, Long id, AgentSubmitDTO dto) {
        Agent a = requireOwned(userId, id);
        // 提交上架审核仅限管理员（role=admin 或具备 admin.agent 权限点）；普通用户可自建自管智能体，但不能提交上架
        SysUser operator = userMapper.selectById(userId);
        boolean canSubmitReview = (operator != null && "admin".equals(operator.getRole()))
                || permissionService.has(userId, "admin.agent");
        if (!canSubmitReview) {
            throw new BusinessException(403, "普通用户暂不能提交上架审核，如需上架广场请联系管理员");
        }
        if (STATUS_PENDING.equals(a.getPublishStatus())) throw new BusinessException(400, "已在审核中，请耐心等待");
        if (STATUS_PUBLISHED.equals(a.getPublishStatus())) throw new BusinessException(400, "已上架，无需重复提交");
        String reason = dto == null ? "" : clean(dto.getReason());
        String audience = dto == null ? "" : clean(dto.getAudience());
        if (reason.isEmpty()) throw new BusinessException(400, "请填写上架说明");
        if (reason.length() > 500) throw new BusinessException(400, "上架说明不超过 500 字");
        if (audience.isEmpty()) throw new BusinessException(400, "请填写适用对象与使用场景");
        if (audience.length() > 300) throw new BusinessException(400, "适用对象与使用场景不超过 300 字");
        if (dto == null || !Boolean.TRUE.equals(dto.getCommit())) {
            throw new BusinessException(400, "请确认公开内容承诺");
        }
        if (dto.getCategoryId() == null) {
            throw new BusinessException(400, "请选择申请分类");
        }
        AgentCategory applyCat = categoryMapper.selectById(dto.getCategoryId());
        if (applyCat == null) {
            throw new BusinessException(400, "所选分类不存在，请重新选择");
        }
        if (applyCat.getStatus() != null && applyCat.getStatus() != 1) {
            throw new BusinessException(400, "所选分类已停用，请重新选择");
        }
        String scopeType = dto.getScopeType() == null ? "" : clean(dto.getScopeType()).toLowerCase();
        if (scopeType.isEmpty()) scopeType = "all";
        if (!"all".equals(scopeType) && !"college".equals(scopeType)) {
            throw new BusinessException(400, "开放范围不合法（仅支持全校公开或仅本学院）");
        }
        Integer scopeCollegeId = null;
        if ("college".equals(scopeType)) {
            SysUser owner = userMapper.selectById(userId);
            if (owner == null || owner.getCollegeId() == null) {
                throw new BusinessException(400, "当前账号未归属学院，无法选择仅本学院开放");
            }
            scopeCollegeId = owner.getCollegeId();
        }
        a.setKbIds(validateBindable(a.getKbIds(), userId, true));
        a.setSubmitReason(reason);
        a.setSubmitAudience(audience);
        a.setSubmitCommit(1);
        a.setSubmitScopeType(scopeType);
        a.setSubmitScopeCollegeId(scopeCollegeId);
        a.setCategoryId(applyCat.getId());
        a.setPublishStatus(STATUS_PENDING);
        a.setReviewNote("");
        agentMapper.updateById(a);
        return toVO(a);
    }

    @Override
    @Transactional
    public AgentVO withdraw(Long userId, Long id) {
        Agent a = requireOwned(userId, id);
        if (!STATUS_PENDING.equals(a.getPublishStatus()) && !STATUS_PUBLISHED.equals(a.getPublishStatus())) {
            throw new BusinessException(400, "当前状态无需撤回");
        }
        a.setPublishStatus(STATUS_PRIVATE);
        agentMapper.updateById(a);
        return toVO(a);
    }

    @Override
    public List<Map<String, Object>> kbOptions(Long userId, String scope) {
        SysUser u = userMapper.selectById(userId);
        boolean manage = permissionService.has(userId, "kb.manage");
        boolean official = "official".equalsIgnoreCase(scope);
        List<Kb> all = kbMapper.selectList(null);
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (Kb kb : all) {
            if (!KbBindingSupport.canRead(kb, u, manage)) continue;
            // 个人智能体只能绑定个人库/部门库；管理端 official 场景只列出公开且已审核通过的库
            if (official) {
                if (!KbBindingSupport.isPublicApproved(kb)) continue;
            } else {
                if (!KbBindingSupport.isPersonalBindable(kb)) continue;
            }
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("id", kb.getId());
            m.put("name", kb.getName());
            m.put("description", kb.getDescription());
            m.put("visibility", kb.getVisibility());
            m.put("status", kb.getStatus());
            m.put("fileCount", kb.getFileCount());
            m.put("chunkCount", kb.getChunkCount());
            m.put("canPublish", official);
            m.put("owned", kb.getOwnerUserId() != null && kb.getOwnerUserId().equals(userId));
            out.add(m);
        }
        return out;
    }

    @Override
    @Transactional
    public AgentVO review(Long id, AgentReviewDTO dto) {
        Agent a = agentMapper.selectById(id);
        if (a == null) throw new BusinessException(404, "智能体不存在");
        if (a.getOwnerUserId() == null) throw new BusinessException(400, "官方智能体无需审核");
        if (!STATUS_PENDING.equals(a.getPublishStatus())) {
            throw new BusinessException(400, "该智能体当前不在待审核状态");
        }
        boolean approve = dto != null && Boolean.TRUE.equals(dto.getApprove());
        if (approve) {
            requireShareableBindings(a.getKbIds());
            String reqScope = "college".equals(a.getSubmitScopeType()) ? "college" : "all";
            SysUser owner = a.getOwnerUserId() == null ? null : userMapper.selectById(a.getOwnerUserId());
            Integer reqCollege = a.getSubmitScopeCollegeId();
            if (reqCollege == null && owner != null) reqCollege = owner.getCollegeId();
            String finalScope = dto.getScopeType() == null ? "" : clean(dto.getScopeType()).toLowerCase();
            if (finalScope.isEmpty()) finalScope = reqScope;
            if (!"all".equals(finalScope) && !"college".equals(finalScope)) {
                throw new BusinessException(400, "开放范围不合法（仅支持全校公开或仅本学院）");
            }
            if ("college".equals(reqScope) && "all".equals(finalScope)) {
                throw new BusinessException(400, "申请人仅申请本学院开放，审批不能扩大为全校公开");
            }
            if ("college".equals(finalScope) && reqCollege == null) {
                throw new BusinessException(400, "无法确定创建者所属学院，不能设置为仅本学院开放");
            }
            if ("college".equals(finalScope)) {
                a.setScopeType("college");
                a.setScopeCollegeId(reqCollege);
            } else {
                a.setScopeType("all");
                a.setScopeCollegeId(null);
            }
            a.setPublishStatus(STATUS_PUBLISHED);
            a.setStatus(1);
            a.setIsBuilding(0);
            if (dto.getCategoryId() != null) {
                AgentCategory cat = categoryMapper.selectById(dto.getCategoryId());
                if (cat == null) throw new BusinessException(400, "分类不存在");
                a.setCategoryId(dto.getCategoryId());
            }
            a.setReviewNote(clean(dto.getNote()));
        } else {
            String note = dto == null ? "" : clean(dto.getNote());
            if (note.isEmpty()) throw new BusinessException(400, "驳回时请填写原因，方便创建者修改");
            a.setPublishStatus(STATUS_REJECTED);
            a.setReviewNote(note);
        }
        agentMapper.updateById(a);
        return toVO(a);
    }

    private Agent requireOwned(Long userId, Long id) {
        Agent a = agentMapper.selectById(id);
        if (a == null) throw new BusinessException(404, "智能体不存在");
        if (a.getOwnerUserId() == null || !a.getOwnerUserId().equals(userId)) {
            throw new BusinessException(403, "无权操作他人的智能体");
        }
        return a;
    }

    /** 校验当前用户可读且类型允许的绑定集合（个人自建智能体只能绑定个人库或部门库，不能选公开库）。 */
    private String validateBindable(String raw, Long userId, boolean requireNonEmpty) {
        List<Long> ids = KbBindingSupport.parseIds(raw);
        if (requireNonEmpty && ids.isEmpty()) {
            throw new BusinessException(400, "请至少绑定一个个人库或部门库");
        }
        if (ids.isEmpty()) return "";
        SysUser u = userMapper.selectById(userId);
        boolean manage = permissionService.has(userId, "kb.manage");
        List<Kb> kbs = kbMapper.selectBatchIds(ids);
        Map<Long, Kb> byId = new HashMap<Long, Kb>();
        for (Kb k : kbs) byId.put(k.getId(), k);
        for (Long kid : ids) {
            Kb kb = byId.get(kid);
            if (kb == null) throw new BusinessException(400, "知识库不存在：" + kid);
            if (!KbBindingSupport.canRead(kb, u, manage)) {
                throw new BusinessException(403, "不能绑定无权访问的知识库：" + kb.getName());
            }
            if (!KbBindingSupport.isPersonalBindable(kb)) {
                throw new BusinessException(400,
                        "个人智能体只能绑定个人库或部门库（且状态已就绪），不能绑定公开库：" + kb.getName());
            }
        }
        return KbBindingSupport.joinIds(ids);
    }

    /** 上架前强校验：所绑知识库必须全部为个人库或部门库（经管理员审核后随智能体开放检索）。 */
    private void requireShareableBindings(String raw) {
        List<Long> ids = KbBindingSupport.parseIds(raw);
        if (ids.isEmpty()) throw new BusinessException(400, "上架前请先绑定至少一个个人库或部门库");
        List<Kb> kbs = kbMapper.selectBatchIds(ids);
        Map<Long, Kb> byId = new HashMap<Long, Kb>();
        for (Kb k : kbs) byId.put(k.getId(), k);
        for (Long kid : ids) {
            Kb kb = byId.get(kid);
            if (kb == null) throw new BusinessException(400, "绑定的知识库不存在：" + kid);
            if (!KbBindingSupport.isPersonalBindable(kb)) {
                throw new BusinessException(400,
                        "上架只能绑定个人库或部门库（且状态已就绪），请先调整绑定关系：" + kb.getName());
            }
        }
    }

    private int maxAgents() {
        try {
            SysConfig c = configService.getByKey("agent.my.max");
            if (c != null && c.getConfigValue() != null) {
                int v = Integer.parseInt(c.getConfigValue().trim());
                if (v > 0) return v;
            }
        } catch (Exception ignore) {}
        return DEFAULT_MAX;
    }

    private AgentVO toVO(Agent a) {
        AgentVO vo = new AgentVO();
        vo.setId(a.getId());
        vo.setName(a.getName());
        vo.setIcon(a.getIcon());
        vo.setDescription(a.getDescription());
        vo.setSuggest(a.getSuggest());
        vo.setTags(Collections.<String>emptyList());
        vo.setAgentType(a.getAgentType());
        vo.setIsRecommended(0);
        vo.setIsBuilding(0);
        vo.setStatus(a.getStatus() == null ? 1 : a.getStatus());
        vo.setVisitCount(a.getVisitCount());
        vo.setCategoryId(a.getCategoryId());
        if (a.getCategoryId() != null) {
            AgentCategory cat = categoryMapper.selectById(a.getCategoryId());
            if (cat != null) {
                vo.setCategoryKey(cat.getCategoryKey());
                vo.setCategoryName(cat.getLabel());
            }
        }
        vo.setExternalUrl(a.getExternalUrl());
        vo.setKbIds(a.getKbIds());
        vo.setKbNames(kbNames(a.getKbIds()));
        vo.setOwnerUserId(a.getOwnerUserId());
        vo.setOwnerName(ownerName(a.getOwnerUserId()));
        if (a.getOwnerUserId() != null) {
            SysUser owner = userMapper.selectById(a.getOwnerUserId());
            if (owner != null) {
                vo.setOwnerCollegeId(owner.getCollegeId());
                vo.setOwnerCollegeName(collegeName(owner.getCollegeId()));
            }
        }
        vo.setPublishStatus(a.getPublishStatus() == null ? STATUS_PRIVATE : a.getPublishStatus());
        vo.setSystemPrompt(a.getSystemPrompt());
        vo.setReviewNote(a.getReviewNote());
        vo.setSubmitReason(a.getSubmitReason());
        vo.setSubmitAudience(a.getSubmitAudience());
        vo.setSubmitCommit(a.getSubmitCommit());
        vo.setSubmitScopeType(a.getSubmitScopeType() == null ? "all" : a.getSubmitScopeType());
        vo.setSubmitScopeCollegeId(a.getSubmitScopeCollegeId());
        vo.setSubmitScopeCollegeName(collegeName(a.getSubmitScopeCollegeId()));
        vo.setScopeType(a.getScopeType() == null ? "all" : a.getScopeType());
        vo.setScopeCollegeId(a.getScopeCollegeId());
        vo.setScopeCollegeName(collegeName(a.getScopeCollegeId()));
        return vo;
    }

    private String collegeName(Integer collegeId) {
        if (collegeId == null) return null;
        SysCollege c = collegeMapper.selectById(collegeId);
        return c == null ? null : c.getName();
    }

    private List<String> kbNames(String kbIds) {
        List<Long> ids = KbBindingSupport.parseIds(kbIds);
        if (ids.isEmpty()) return Collections.emptyList();
        Map<Long, Kb> byId = new HashMap<Long, Kb>();
        for (Kb k : kbMapper.selectBatchIds(ids)) byId.put(k.getId(), k);
        List<String> out = new ArrayList<String>();
        for (Long id : ids) {
            Kb k = byId.get(id);
            if (k != null) out.add(k.getName());
        }
        return out;
    }

    private String ownerName(Long userId) {
        if (userId == null) return null;
        SysUser u = userMapper.selectById(userId);
        if (u == null) return "用户#" + userId;
        return u.getNickname() == null || u.getNickname().isEmpty() ? u.getUsername() : u.getNickname();
    }

    private String clean(String s) { return s == null ? "" : s.trim(); }
}
