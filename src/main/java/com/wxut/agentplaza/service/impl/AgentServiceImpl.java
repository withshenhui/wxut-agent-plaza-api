package com.wxut.agentplaza.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wxut.agentplaza.common.PageResult;
import com.wxut.agentplaza.dto.AgentCreateDTO;
import com.wxut.agentplaza.dto.AgentQueryDTO;
import com.wxut.agentplaza.entity.Agent;
import com.wxut.agentplaza.entity.AgentCategory;
import com.wxut.agentplaza.entity.AgentTag;
import com.wxut.agentplaza.entity.Kb;
import com.wxut.agentplaza.entity.SysCollege;
import com.wxut.agentplaza.entity.SysUser;
import com.wxut.agentplaza.exception.BusinessException;
import com.wxut.agentplaza.mapper.AgentCategoryMapper;
import com.wxut.agentplaza.mapper.AgentMapper;
import com.wxut.agentplaza.mapper.AgentTagMapper;
import com.wxut.agentplaza.mapper.KbMapper;
import com.wxut.agentplaza.mapper.SysCollegeMapper;
import com.wxut.agentplaza.mapper.SysUserMapper;
import com.wxut.agentplaza.service.AgentService;
import com.wxut.agentplaza.service.kb.KbBindingSupport;
import com.wxut.agentplaza.vo.AgentDetailVO;
import com.wxut.agentplaza.vo.AgentVO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class AgentServiceImpl implements AgentService {

    private static final String TYPE_EXTERNAL = "external";
    private static final String TYPE_RAG = "native-rag";

    private final AgentMapper agentMapper;
    private final AgentTagMapper agentTagMapper;
    private final AgentCategoryMapper categoryMapper;
    private final SysCollegeMapper collegeMapper;
    private final KbMapper kbMapper;
    private final SysUserMapper userMapper;

    @Override
    public PageResult<AgentVO> search(AgentQueryDTO dto) {
        Page<Agent> page = new Page<>(dto.getPage(), dto.getSize());
        Integer building = (dto.getIncludeBuilding() != null && dto.getIncludeBuilding() == 1) ? null : 0;
        Integer statusFilter = (dto.getIncludeDisabled() != null && dto.getIncludeDisabled() == 1) ? null : 1;
        // 管理端显式状态筛选优先于 includeBuilding/includeDisabled
        String st = dto.getStatus();
        if ("on".equals(st)) { statusFilter = 1; building = 0; }
        else if ("building".equals(st)) { statusFilter = 1; building = 1; }
        else if ("off".equals(st)) { statusFilter = 0; building = 0; }
        boolean adminView = dto.getAdminView() != null && dto.getAdminView() == 1;
        Boolean onlyPublished = adminView ? null : Boolean.TRUE;
        String publishStatus = adminView ? dto.getPublishStatus() : null;
        Long viewerId = dto.getViewerId();
        Integer viewerCollegeId = null;
        if (viewerId != null) {
            SysUser viewer = userMapper.selectById(viewerId);
            if (viewer != null) viewerCollegeId = viewer.getCollegeId();
        }
        boolean bypassScope = adminView || Boolean.TRUE.equals(dto.getViewerAdmin());
        IPage<Agent> result = agentMapper.searchAgents(page, dto.getCategoryId(), dto.getKeyword(),
                building, statusFilter, dto.getRecommend(), onlyPublished, publishStatus,
                viewerId, viewerCollegeId, bypassScope);
        Map<Long, String> categoryMap = getCategoryMap();
        Map<Long, List<String>> tagMap = getTagMap(result.getRecords());
        List<AgentVO> vos = result.getRecords().stream().map(a -> toAgentVO(a, categoryMap, tagMap)).collect(Collectors.toList());
        PageResult<AgentVO> pr = new PageResult<>();
        pr.setRecords(vos);
        pr.setTotal(result.getTotal());
        pr.setPage(result.getCurrent());
        pr.setSize(result.getSize());
        return pr;
    }

    @Override
    public AgentDetailVO getDetail(Long id, Long viewerId, boolean admin) {
        Agent agent = agentMapper.selectById(id);
        if (agent == null) throw new BusinessException(404, "智能体不存在");
        Integer viewerCollegeId = null;
        if (viewerId != null) {
            SysUser viewer = userMapper.selectById(viewerId);
            if (viewer != null) viewerCollegeId = viewer.getCollegeId();
        }
        if (agent.getOwnerUserId() != null && !"published".equals(agent.getPublishStatus())) {
            boolean owner = viewerId != null && viewerId.equals(agent.getOwnerUserId());
            if (!owner && !admin) throw new BusinessException(403, "该智能体未公开");
        }
        if (agent.getOwnerUserId() != null && "published".equals(agent.getPublishStatus())
                && !admin && !scopeVisible(agent, viewerId, viewerCollegeId)) {
            throw new BusinessException(403, "该智能体仅面向创建者所在学院开放");
        }
        agent.setVisitCount((agent.getVisitCount() == null ? 0L : agent.getVisitCount()) + 1);
        agentMapper.updateById(agent);
        AgentDetailVO vo = new AgentDetailVO();
        vo.setId(agent.getId());
        vo.setName(agent.getName());
        vo.setIcon(agent.getIcon());
        vo.setDescription(agent.getDescription());
        vo.setDetail(agent.getDetail());
        vo.setExternalUrl(agent.getExternalUrl());
        vo.setIsRecommended(agent.getIsRecommended());
        vo.setVisitCount(agent.getVisitCount());
        vo.setCollegeId(agent.getCollegeId());
        vo.setAgentType(agent.getAgentType());
        vo.setSuggest(agent.getSuggest());
        if (agent.getCollegeId() != null) {
            SysCollege c = collegeMapper.selectById(agent.getCollegeId());
            vo.setCollegeName(c != null ? c.getName() : null);
        }
        List<AgentTag> tags = agentTagMapper.selectList(
                new LambdaQueryWrapper<AgentTag>().eq(AgentTag::getAgentId, id));
        vo.setTags(tags.stream().map(AgentTag::getTagName).collect(Collectors.toList()));
        if (agent.getCategoryId() != null) {
            AgentCategory cat = categoryMapper.selectById(agent.getCategoryId());
            if (cat != null) {
                vo.setCategoryKey(cat.getCategoryKey());
                vo.setCategoryName(cat.getLabel());
            }
        }
        return vo;
    }

    @Override
    public List<AgentVO> listRecommended(Long viewerId, boolean admin) {
        List<Agent> agents = agentMapper.selectList(
                new LambdaQueryWrapper<Agent>().eq(Agent::getIsRecommended, 1).eq(Agent::getStatus, 1)
                        .and(w -> w.isNull(Agent::getIsBuilding).or().eq(Agent::getIsBuilding, 0))
                        .and(w -> w.isNull(Agent::getOwnerUserId).or().eq(Agent::getPublishStatus, "published"))
                        .orderByAsc(Agent::getSortOrder));
        Integer viewerCollegeId = null;
        if (viewerId != null) {
            SysUser viewer = userMapper.selectById(viewerId);
            if (viewer != null) viewerCollegeId = viewer.getCollegeId();
        }
        if (!admin) {
            final Long vid = viewerId;
            final Integer vcid = viewerCollegeId;
            agents = agents.stream().filter(a -> scopeVisible(a, vid, vcid)).collect(Collectors.toList());
        }
        Map<Long, String> categoryMap = getCategoryMap();
        Map<Long, List<String>> tagMap = getTagMap(agents);
        return agents.stream().map(a -> toAgentVO(a, categoryMap, tagMap)).collect(Collectors.toList());
    }

    @Override
    public Map<String, Object> publicStats() {
        List<Agent> all = agentMapper.selectList(null);
        long online = 0, building = 0, visits = 0;
        for (Agent a : all) {
            if (a.getIsBuilding() != null && a.getIsBuilding() == 1) building++;
            else if (a.getStatus() == null || a.getStatus() != 0) online++;
            visits += a.getVisitCount() == null ? 0 : a.getVisitCount();
        }
        Map<String, Object> m = new HashMap<String, Object>();
        m.put("total", all.size());
        m.put("online", online);
        m.put("building", building);
        m.put("visits", visits);
        return m;
    }

    /** 发布后的开放范围校验：官方始终可见；用户自建要求已发布，且仅本学院开放时须同学院或本人。 */
    private boolean scopeVisible(Agent a, Long viewerId, Integer viewerCollegeId) {
        if (a.getOwnerUserId() == null) return true;
        if (!"published".equals(a.getPublishStatus())) return false;
        if (!"college".equals(a.getScopeType())) return true;
        if (viewerId != null && viewerId.equals(a.getOwnerUserId())) return true;
        return viewerCollegeId != null && viewerCollegeId.equals(a.getScopeCollegeId());
    }

    @Override
    @Transactional
    public void create(AgentCreateDTO dto) {
        String type = dto.getAgentType() == null || dto.getAgentType().trim().isEmpty()
                ? TYPE_EXTERNAL : dto.getAgentType().trim();
        if (!TYPE_EXTERNAL.equals(type) && !TYPE_RAG.equals(type)) {
            throw new BusinessException(400, "不支持的智能体类型（后台仅可创建外部链接或知识库问答类型）");
        }
        String kbIds = "";
        if (TYPE_RAG.equals(type)) {
            kbIds = validatePublicKbIds(dto.getKbIds());
        } else if (dto.getKbIds() != null && !KbBindingSupport.parseIds(dto.getKbIds()).isEmpty()) {
            throw new BusinessException(400, "仅知识库问答类型可绑定知识库");
        }
        Agent agent = new Agent();
        agent.setName(dto.getName());
        agent.setIcon(dto.getIcon());
        agent.setDescription(dto.getDescription());
        agent.setSuggest(dto.getSuggest());
        agent.setDetail(dto.getDetail());
        agent.setCategoryId(dto.getCategoryId());
        agent.setExternalUrl(TYPE_RAG.equals(type) ? "" : dto.getExternalUrl());
        agent.setIsRecommended(dto.getIsRecommended() != null ? dto.getIsRecommended() : 0);
        agent.setIsBuilding(dto.getIsBuilding() != null ? dto.getIsBuilding() : 0);
        agent.setSortOrder(dto.getSortOrder() != null ? dto.getSortOrder() : 0);
        agent.setStatus(dto.getStatus() != null ? dto.getStatus() : 1);
        agent.setAgentType(type);
        agent.setKbIds(kbIds);
        agent.setOwnerUserId(null);
        agent.setPublishStatus("published");
        agent.setVisitCount(0L);
        agentMapper.insert(agent);
        saveTags(agent.getId(), dto.getTags());
    }

    @Override
    @Transactional
    public void update(Long id, AgentCreateDTO dto) {
        Agent agent = agentMapper.selectById(id);
        if (agent == null) throw new BusinessException(404, "智能体不存在");
        String oldType = agent.getAgentType();
        String newType = oldType;
        if (dto.getAgentType() != null) {
            String req = dto.getAgentType().trim();
            boolean builtInSpecial = oldType != null && oldType.startsWith("native-") && !TYPE_RAG.equals(oldType);
            if (builtInSpecial && !oldType.equals(req)) {
                throw new BusinessException(400, "系统内置智能体类型不可修改");
            }
            if (!TYPE_EXTERNAL.equals(req) && !TYPE_RAG.equals(req) && !req.equals(oldType)) {
                throw new BusinessException(400, "不支持的智能体类型");
            }
            newType = req;
            agent.setAgentType(newType);
        }
        agent.setName(dto.getName());
        agent.setIcon(dto.getIcon());
        agent.setDescription(dto.getDescription());
        if (dto.getSuggest() != null) agent.setSuggest(dto.getSuggest());
        agent.setDetail(dto.getDetail());
        agent.setCategoryId(dto.getCategoryId());
        agent.setExternalUrl(TYPE_RAG.equals(newType) ? "" : dto.getExternalUrl());
        agent.setIsRecommended(dto.getIsRecommended());
        agent.setIsBuilding(dto.getIsBuilding() != null ? dto.getIsBuilding() : 0);
        agent.setSortOrder(dto.getSortOrder());
        agent.setStatus(dto.getStatus());
        if (dto.getKbIds() != null) {
            if (TYPE_RAG.equals(newType)) {
                agent.setKbIds(validatePublicKbIds(dto.getKbIds()));
            } else {
                if (!KbBindingSupport.parseIds(dto.getKbIds()).isEmpty()) {
                    throw new BusinessException(400, "仅知识库问答类型可绑定知识库");
                }
                agent.setKbIds("");
            }
        }
        agentMapper.updateById(agent);
        agentTagMapper.delete(new LambdaQueryWrapper<AgentTag>().eq(AgentTag::getAgentId, id));
        saveTags(id, dto.getTags());
    }

    @Override
    @Transactional
    public void delete(Long id) {
        agentMapper.deleteById(id);
        agentTagMapper.delete(new LambdaQueryWrapper<AgentTag>().eq(AgentTag::getAgentId, id));
    }

    /** 管理端/共享智能体绑库：只允许存在的公开且已审核通过知识库。 */
    private String validatePublicKbIds(String raw) {
        List<Long> ids = KbBindingSupport.parseIds(raw);
        if (ids.isEmpty()) return "";
        List<Kb> kbs = kbMapper.selectBatchIds(ids);
        Map<Long, Kb> byId = new HashMap<Long, Kb>();
        for (Kb k : kbs) byId.put(k.getId(), k);
        List<Long> clean = new ArrayList<Long>();
        for (Long id : ids) {
            Kb kb = byId.get(id);
            if (kb == null) throw new BusinessException(400, "知识库不存在：" + id);
            if (!KbBindingSupport.isPublicApproved(kb)) {
                throw new BusinessException(400, "只能绑定公开且已审核通过的知识库：" + kb.getName());
            }
            if (!clean.contains(id)) clean.add(id);
        }
        return KbBindingSupport.joinIds(clean);
    }

    private void saveTags(Long agentId, List<String> tags) {
        if (tags != null) {
            for (String tag : tags) {
                AgentTag at = new AgentTag();
                at.setAgentId(agentId);
                at.setTagName(tag);
                agentTagMapper.insert(at);
            }
        }
    }

    private Map<Long, String> getCategoryMap() {
        return categoryMapper.selectList(null).stream()
                .collect(Collectors.toMap(AgentCategory::getId, AgentCategory::getLabel));
    }

    private Map<Long, List<String>> getTagMap(List<Agent> agents) {
        if (agents.isEmpty()) return Collections.emptyMap();
        List<Long> ids = agents.stream().map(Agent::getId).collect(Collectors.toList());
        List<AgentTag> allTags = agentTagMapper.selectList(
                new LambdaQueryWrapper<AgentTag>().in(AgentTag::getAgentId, ids));
        return allTags.stream().collect(Collectors.groupingBy(AgentTag::getAgentId,
                Collectors.mapping(AgentTag::getTagName, Collectors.toList())));
    }

    private AgentVO toAgentVO(Agent a, Map<Long, String> categoryMap, Map<Long, List<String>> tagMap) {
        AgentVO vo = new AgentVO();
        vo.setId(a.getId());
        vo.setName(a.getName());
        vo.setIcon(a.getIcon());
        vo.setDescription(a.getDescription());
        vo.setSuggest(a.getSuggest());
        vo.setTags(tagMap.getOrDefault(a.getId(), Collections.emptyList()));
        vo.setIsRecommended(a.getIsRecommended());
        vo.setIsBuilding(a.getIsBuilding() != null && a.getIsBuilding() == 1 ? 1 : 0);
        vo.setStatus(a.getStatus() != null ? a.getStatus() : 1);
        vo.setVisitCount(a.getVisitCount());
        vo.setAgentType(a.getAgentType());
        vo.setCollegeId(a.getCollegeId());
        vo.setCategoryId(a.getCategoryId());
        vo.setExternalUrl(a.getExternalUrl());
        vo.setKbIds(a.getKbIds());
        vo.setKbNames(kbNames(a.getKbIds()));
        vo.setOwnerUserId(a.getOwnerUserId());
        vo.setPublishStatus(a.getPublishStatus() == null ? "published" : a.getPublishStatus());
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
        if (a.getOwnerUserId() != null) {
            SysUser owner = userMapper.selectById(a.getOwnerUserId());
            vo.setOwnerName(owner == null ? ("用户#" + a.getOwnerUserId())
                    : (owner.getNickname() == null || owner.getNickname().isEmpty() ? owner.getUsername() : owner.getNickname()));
            if (owner != null) {
                vo.setOwnerCollegeId(owner.getCollegeId());
                vo.setOwnerCollegeName(collegeName(owner.getCollegeId()));
            }
        }
        if (a.getCollegeId() != null) {
            SysCollege c = collegeMapper.selectById(a.getCollegeId());
            vo.setCollegeName(c != null ? c.getName() : null);
        }
        if (a.getCategoryId() != null) {
            vo.setCategoryKey(categoryMap.keySet().stream()
                    .filter(k -> k.equals(a.getCategoryId())).findFirst()
                    .map(k -> categoryMapper.selectById(k)).map(AgentCategory::getCategoryKey).orElse(null));
            vo.setCategoryName(categoryMap.get(a.getCategoryId()));
        }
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
}
