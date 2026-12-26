package com.wxut.agentplaza.service.agent;

import com.wxut.agentplaza.dto.AgentReviewDTO;
import com.wxut.agentplaza.dto.AgentSubmitDTO;
import com.wxut.agentplaza.dto.MyAgentDTO;
import com.wxut.agentplaza.entity.Agent;
import com.wxut.agentplaza.entity.AgentCategory;
import com.wxut.agentplaza.entity.Kb;
import com.wxut.agentplaza.entity.SysCollege;
import com.wxut.agentplaza.entity.SysUser;
import com.wxut.agentplaza.exception.BusinessException;
import com.wxut.agentplaza.mapper.AgentCategoryMapper;
import com.wxut.agentplaza.mapper.AgentMapper;
import com.wxut.agentplaza.mapper.KbMapper;
import com.wxut.agentplaza.mapper.SysCollegeMapper;
import com.wxut.agentplaza.mapper.SysUserMapper;
import com.wxut.agentplaza.service.PermissionService;
import com.wxut.agentplaza.service.SysConfigService;
import com.wxut.agentplaza.service.impl.MyAgentServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MyAgentServiceTest {

    @Mock AgentMapper agentMapper;
    @Mock KbMapper kbMapper;
    @Mock SysUserMapper userMapper;
    @Mock AgentCategoryMapper categoryMapper;
    @Mock SysCollegeMapper collegeMapper;
    @Mock PermissionService permissionService;
    @Mock SysConfigService configService;

    MyAgentServiceImpl svc;

    @BeforeEach
    void setup() {
        svc = new MyAgentServiceImpl(agentMapper, kbMapper, userMapper, categoryMapper, collegeMapper, permissionService, configService);
        lenient().when(categoryMapper.selectById(1L)).thenReturn(category(1L, "制度建设"));
        // 既有上架相关用例默认以管理员（具备 admin.agent）身份提交；普通用户限制见 submit_without_admin_agent_perm_is_forbidden
        lenient().when(permissionService.has(1L, "admin.agent")).thenReturn(true);
    }

    private AgentCategory category(long id, String label) {
        AgentCategory c = new AgentCategory();
        c.setId(id); c.setLabel(label); c.setCategoryKey("institution"); c.setStatus(1);
        return c;
    }

    private AgentSubmitDTO submitDto() {
        AgentSubmitDTO d = new AgentSubmitDTO();
        d.setReason("用于解答部门制度问题");
        d.setAudience("本学院教职工");
        d.setCommit(true);
        d.setCategoryId(1L);
        return d;
    }

    private Kb kb(long id, long owner, String visibility, String status) {
        Kb k = new Kb();
        k.setId(id); k.setName("KB" + id); k.setOwnerUserId(owner);
        k.setVisibility(visibility); k.setStatus(status);
        k.setDeptId(3);
        return k;
    }

    private SysUser user(long id, int college) {
        SysUser u = new SysUser();
        u.setId(id); u.setUsername("u" + id); u.setNickname("用户" + id); u.setCollegeId(college);
        return u;
    }

    @Test
    void update_other_users_agent_is_forbidden() {
        Agent a = new Agent();
        a.setId(5L); a.setOwnerUserId(1L); a.setPublishStatus("private");
        when(agentMapper.selectById(5L)).thenReturn(a);
        MyAgentDTO dto = new MyAgentDTO(); dto.setName("x"); dto.setKbIds("27");
        BusinessException ex = assertThrows(BusinessException.class, () -> svc.update(2L, 5L, dto));
        assertEquals(403, ex.getCode());
        verify(agentMapper, never()).updateById(any(Agent.class));
    }

    @Test
    void submit_with_private_kb_becomes_pending() {
        Agent a = new Agent();
        a.setId(5L); a.setOwnerUserId(1L); a.setPublishStatus("private"); a.setKbIds("27");
        when(agentMapper.selectById(5L)).thenReturn(a);
        when(userMapper.selectById(1L)).thenReturn(user(1L, 3));
        when(kbMapper.selectBatchIds(Collections.singletonList(27L))).thenReturn(Collections.singletonList(kb(27L, 1L, "private", "ok")));
        svc.submit(1L, 5L, submitDto());
        assertEquals("pending", a.getPublishStatus());
        verify(agentMapper).updateById(a);
    }

    @Test
    void submit_with_dept_kb_becomes_pending() {
        Agent a = new Agent();
        a.setId(5L); a.setOwnerUserId(1L); a.setPublishStatus("private"); a.setKbIds("14");
        when(agentMapper.selectById(5L)).thenReturn(a);
        when(userMapper.selectById(1L)).thenReturn(user(1L, 3));
        when(kbMapper.selectBatchIds(Collections.singletonList(14L))).thenReturn(Collections.singletonList(kb(14L, 9L, "dept", "ok")));
        svc.submit(1L, 5L, submitDto());
        assertEquals("pending", a.getPublishStatus());
    }

    @Test
    void submit_with_public_kb_is_rejected() {
        Agent a = new Agent();
        a.setId(5L); a.setOwnerUserId(1L); a.setPublishStatus("private"); a.setKbIds("13");
        when(agentMapper.selectById(5L)).thenReturn(a);
        when(userMapper.selectById(1L)).thenReturn(user(1L, 3));
        when(kbMapper.selectBatchIds(Collections.singletonList(13L))).thenReturn(Collections.singletonList(kb(13L, 1L, "public", "ok")));
        BusinessException ex = assertThrows(BusinessException.class, () -> svc.submit(1L, 5L, submitDto()));
        assertEquals(400, ex.getCode());
        assertTrue(ex.getMessage().contains("个人库或部门库"));
        assertEquals("private", a.getPublishStatus());
    }

    @Test
    void submit_without_admin_agent_perm_is_forbidden() {
        Agent a = new Agent();
        a.setId(6L); a.setOwnerUserId(2L); a.setPublishStatus("private"); a.setKbIds("27");
        when(agentMapper.selectById(6L)).thenReturn(a);
        when(userMapper.selectById(2L)).thenReturn(user(2L, 3));
        BusinessException ex = assertThrows(BusinessException.class, () -> svc.submit(2L, 6L, submitDto()));
        assertEquals(403, ex.getCode());
        assertTrue(ex.getMessage().contains("提交上架审核"));
        assertEquals("private", a.getPublishStatus());
        verify(agentMapper, never()).updateById(any(Agent.class));
    }

    @Test
    void edit_published_agent_auto_unpublish_to_private() {
        Agent a = new Agent();
        a.setId(5L); a.setOwnerUserId(1L); a.setPublishStatus("published"); a.setKbIds("27");
        when(agentMapper.selectById(5L)).thenReturn(a);
        when(userMapper.selectById(1L)).thenReturn(user(1L, 3));
        when(kbMapper.selectBatchIds(Collections.singletonList(27L))).thenReturn(Collections.singletonList(kb(27L, 1L, "private", "ok")));
        MyAgentDTO dto = new MyAgentDTO(); dto.setName("新名字"); dto.setKbIds("27");
        svc.update(1L, 5L, dto);
        assertEquals("private", a.getPublishStatus());
        assertEquals("新名字", a.getName());
    }

    @Test
    void review_approve_with_private_binding_publishes() {
        Agent a = new Agent();
        a.setId(5L); a.setOwnerUserId(1L); a.setPublishStatus("pending"); a.setKbIds("27");
        when(agentMapper.selectById(5L)).thenReturn(a);
        when(kbMapper.selectBatchIds(Collections.singletonList(27L))).thenReturn(Collections.singletonList(kb(27L, 1L, "private", "ok")));
        AgentReviewDTO r = new AgentReviewDTO(); r.setApprove(true); r.setNote("通过");
        svc.review(5L, r);
        assertEquals("published", a.getPublishStatus());
    }

    @Test
    void review_reject_requires_reason() {
        Agent a = new Agent();
        a.setId(5L); a.setOwnerUserId(1L); a.setPublishStatus("pending"); a.setKbIds("13");
        when(agentMapper.selectById(5L)).thenReturn(a);
        AgentReviewDTO r = new AgentReviewDTO(); r.setApprove(false);
        BusinessException ex = assertThrows(BusinessException.class, () -> svc.review(5L, r));
        assertEquals(400, ex.getCode());
        assertEquals("pending", a.getPublishStatus());
    }

    @Test
    void create_with_unreadable_kb_is_forbidden() {
        when(agentMapper.selectCount(any())).thenReturn(0L);
        when(userMapper.selectById(1L)).thenReturn(user(1L, 3));
        when(permissionService.has(1L, "kb.manage")).thenReturn(false);
        when(kbMapper.selectBatchIds(Collections.singletonList(28L))).thenReturn(Collections.singletonList(kb(28L, 2L, "private", "ok")));
        MyAgentDTO dto = new MyAgentDTO(); dto.setName("测试"); dto.setKbIds("28");
        BusinessException ex = assertThrows(BusinessException.class, () -> svc.create(1L, dto));
        assertEquals(403, ex.getCode());
        verify(agentMapper, never()).insert(any(Agent.class));
    }

    @Test
    void create_stores_owner_private_and_returns_kb_names() {
        when(agentMapper.selectCount(any())).thenReturn(0L);
        when(userMapper.selectById(1L)).thenReturn(user(1L, 3));
        when(kbMapper.selectBatchIds(Arrays.asList(14L, 27L)))
                .thenReturn(Arrays.asList(kb(14L, 9L, "dept", "ok"), kb(27L, 1L, "private", "ok")));
        MyAgentDTO dto = new MyAgentDTO();
        dto.setName("我的助手"); dto.setKbIds("14,27"); dto.setSystemPrompt("你的角色是辅导员助理");
        com.wxut.agentplaza.vo.AgentVO vo = svc.create(1L, dto);
        assertEquals(1L, vo.getOwnerUserId().longValue());
        assertEquals("private", vo.getPublishStatus());
        assertEquals("14,27", vo.getKbIds());
        assertEquals(2, vo.getKbNames().size());
        verify(agentMapper).insert(any(Agent.class));
    }

    @Test
    void create_with_public_kb_is_rejected() {
        when(agentMapper.selectCount(any())).thenReturn(0L);
        when(userMapper.selectById(1L)).thenReturn(user(1L, 3));
        when(kbMapper.selectBatchIds(Collections.singletonList(13L))).thenReturn(Collections.singletonList(kb(13L, 1L, "public", "ok")));
        MyAgentDTO dto = new MyAgentDTO(); dto.setName("测试"); dto.setKbIds("13");
        BusinessException ex = assertThrows(BusinessException.class, () -> svc.create(1L, dto));
        assertEquals(400, ex.getCode());
        assertTrue(ex.getMessage().contains("个人库或部门库"));
        verify(agentMapper, never()).insert(any(Agent.class));
    }

    @Test
    void submit_requires_application_form() {
        Agent a = new Agent();
        a.setId(5L); a.setOwnerUserId(1L); a.setPublishStatus("private"); a.setKbIds("27");
        when(agentMapper.selectById(5L)).thenReturn(a);
        AgentSubmitDTO d1 = submitDto(); d1.setReason("  ");
        assertEquals(400, assertThrows(BusinessException.class, () -> svc.submit(1L, 5L, d1)).getCode());
        AgentSubmitDTO d2 = submitDto(); d2.setAudience("");
        assertEquals(400, assertThrows(BusinessException.class, () -> svc.submit(1L, 5L, d2)).getCode());
        AgentSubmitDTO d3 = submitDto(); d3.setCommit(false);
        assertEquals(400, assertThrows(BusinessException.class, () -> svc.submit(1L, 5L, d3)).getCode());
        AgentSubmitDTO d4 = submitDto(); d4.setCategoryId(null);
        BusinessException ex4 = assertThrows(BusinessException.class, () -> svc.submit(1L, 5L, d4));
        assertTrue(ex4.getMessage().contains("请选择申请分类"));
        AgentSubmitDTO d5 = submitDto(); d5.setCategoryId(999L);
        BusinessException ex5 = assertThrows(BusinessException.class, () -> svc.submit(1L, 5L, d5));
        assertTrue(ex5.getMessage().contains("分类不存在"));
        assertEquals("private", a.getPublishStatus());
        verify(agentMapper, never()).updateById(any(Agent.class));
    }

    @Test
    void submit_stores_application_fields_and_review_passes_them_to_vo() {
        Agent a = new Agent();
        a.setId(5L); a.setOwnerUserId(1L); a.setPublishStatus("private"); a.setKbIds("27");
        when(agentMapper.selectById(5L)).thenReturn(a);
        when(userMapper.selectById(1L)).thenReturn(user(1L, 3));
        when(kbMapper.selectBatchIds(Collections.singletonList(27L))).thenReturn(Collections.singletonList(kb(27L, 1L, "private", "ok")));
        com.wxut.agentplaza.vo.AgentVO vo = svc.submit(1L, 5L, submitDto());
        assertEquals("pending", a.getPublishStatus());
        assertEquals("用于解答部门制度问题", a.getSubmitReason());
        assertEquals("本学院教职工", a.getSubmitAudience());
        assertEquals(1, a.getSubmitCommit().intValue());
        assertEquals(Long.valueOf(1L), a.getCategoryId());
        assertEquals("制度建设", vo.getCategoryName());
        assertEquals("用于解答部门制度问题", vo.getSubmitReason());
        assertEquals(1, vo.getSubmitCommit().intValue());
        verify(agentMapper).updateById(a);
    }

    private SysCollege college(int id, String name) {
        SysCollege c = new SysCollege();
        c.setId(id); c.setName(name);
        return c;
    }

    @Test
    void submit_with_college_scope_snapshots_owner_college() {
        Agent a = new Agent();
        a.setId(5L); a.setOwnerUserId(1L); a.setPublishStatus("private"); a.setKbIds("27");
        when(agentMapper.selectById(5L)).thenReturn(a);
        when(userMapper.selectById(1L)).thenReturn(user(1L, 3));
        when(collegeMapper.selectById(3)).thenReturn(college(3, "机械工程学院"));
        when(kbMapper.selectBatchIds(Collections.singletonList(27L))).thenReturn(Collections.singletonList(kb(27L, 1L, "private", "ok")));
        AgentSubmitDTO d = submitDto();
        d.setScopeType("college");
        com.wxut.agentplaza.vo.AgentVO vo = svc.submit(1L, 5L, d);
        assertEquals("college", a.getSubmitScopeType());
        assertEquals(Integer.valueOf(3), a.getSubmitScopeCollegeId());
        assertEquals("college", vo.getSubmitScopeType());
        assertEquals("机械工程学院", vo.getSubmitScopeCollegeName());
    }

    @Test
    void submit_rejects_invalid_scope_and_owner_without_college() {
        Agent a = new Agent();
        a.setId(5L); a.setOwnerUserId(1L); a.setPublishStatus("private"); a.setKbIds("27");
        when(agentMapper.selectById(5L)).thenReturn(a);
        AgentSubmitDTO bad = submitDto(); bad.setScopeType("dept");
        assertEquals(400, assertThrows(BusinessException.class, () -> svc.submit(1L, 5L, bad)).getCode());
        AgentSubmitDTO c = submitDto(); c.setScopeType("college");
        SysUser noCollege = user(1L, 0); noCollege.setCollegeId(null);
        when(userMapper.selectById(1L)).thenReturn(noCollege);
        BusinessException ex = assertThrows(BusinessException.class, () -> svc.submit(1L, 5L, c));
        assertEquals(400, ex.getCode());
        assertTrue(ex.getMessage().contains("未归属学院"));
        assertEquals("private", a.getPublishStatus());
        verify(agentMapper, never()).updateById(any(Agent.class));
    }

    @Test
    void review_cannot_widen_college_request_to_all() {
        Agent a = new Agent();
        a.setId(5L); a.setOwnerUserId(1L); a.setPublishStatus("pending"); a.setKbIds("27");
        a.setSubmitScopeType("college"); a.setSubmitScopeCollegeId(3);
        when(agentMapper.selectById(5L)).thenReturn(a);
        when(userMapper.selectById(1L)).thenReturn(user(1L, 3));
        when(kbMapper.selectBatchIds(Collections.singletonList(27L))).thenReturn(Collections.singletonList(kb(27L, 1L, "private", "ok")));
        AgentReviewDTO r = new AgentReviewDTO(); r.setApprove(true); r.setScopeType("all");
        BusinessException ex = assertThrows(BusinessException.class, () -> svc.review(5L, r));
        assertEquals(400, ex.getCode());
        assertTrue(ex.getMessage().contains("不能扩大"));
        assertEquals("pending", a.getPublishStatus());
        verify(agentMapper, never()).updateById(any(Agent.class));
    }

    @Test
    void review_can_narrow_all_request_to_college() {
        Agent a = new Agent();
        a.setId(5L); a.setOwnerUserId(1L); a.setPublishStatus("pending"); a.setKbIds("27");
        a.setSubmitScopeType("all");
        when(agentMapper.selectById(5L)).thenReturn(a);
        when(userMapper.selectById(1L)).thenReturn(user(1L, 3));
        when(collegeMapper.selectById(3)).thenReturn(college(3, "机械工程学院"));
        when(kbMapper.selectBatchIds(Collections.singletonList(27L))).thenReturn(Collections.singletonList(kb(27L, 1L, "private", "ok")));
        AgentReviewDTO r = new AgentReviewDTO(); r.setApprove(true); r.setScopeType("college");
        com.wxut.agentplaza.vo.AgentVO vo = svc.review(5L, r);
        assertEquals("published", a.getPublishStatus());
        assertEquals("college", a.getScopeType());
        assertEquals(Integer.valueOf(3), a.getScopeCollegeId());
        assertEquals("机械工程学院", vo.getScopeCollegeName());
    }

    @Test
    void review_default_scope_follows_request() {
        Agent a = new Agent();
        a.setId(5L); a.setOwnerUserId(1L); a.setPublishStatus("pending"); a.setKbIds("27");
        a.setSubmitScopeType("college"); a.setSubmitScopeCollegeId(3);
        when(agentMapper.selectById(5L)).thenReturn(a);
        when(userMapper.selectById(1L)).thenReturn(user(1L, 3));
        when(collegeMapper.selectById(3)).thenReturn(college(3, "机械工程学院"));
        when(kbMapper.selectBatchIds(Collections.singletonList(27L))).thenReturn(Collections.singletonList(kb(27L, 1L, "private", "ok")));
        AgentReviewDTO r = new AgentReviewDTO(); r.setApprove(true);
        svc.review(5L, r);
        assertEquals("published", a.getPublishStatus());
        assertEquals("college", a.getScopeType());
        assertEquals(Integer.valueOf(3), a.getScopeCollegeId());
    }

    @Test
    void review_defaults_to_applicant_category_and_can_override() {
        Agent keep = new Agent();
        keep.setId(5L); keep.setOwnerUserId(1L); keep.setPublishStatus("pending"); keep.setKbIds("27"); keep.setCategoryId(1L);
        when(agentMapper.selectById(5L)).thenReturn(keep);
        when(userMapper.selectById(1L)).thenReturn(user(1L, 3));
        when(kbMapper.selectBatchIds(Collections.singletonList(27L))).thenReturn(Collections.singletonList(kb(27L, 1L, "private", "ok")));
        AgentReviewDTO r1 = new AgentReviewDTO(); r1.setApprove(true);
        svc.review(5L, r1);
        assertEquals(Long.valueOf(1L), keep.getCategoryId());

        Agent change = new Agent();
        change.setId(6L); change.setOwnerUserId(1L); change.setPublishStatus("pending"); change.setKbIds("27"); change.setCategoryId(1L);
        when(agentMapper.selectById(6L)).thenReturn(change);
        when(categoryMapper.selectById(2L)).thenReturn(category(2L, "教师工作"));
        AgentReviewDTO r2 = new AgentReviewDTO(); r2.setApprove(true); r2.setCategoryId(2L);
        svc.review(6L, r2);
        assertEquals(Long.valueOf(2L), change.getCategoryId());
    }

    @Test
    void kb_options_default_only_returns_personal_and_dept() {
        when(userMapper.selectById(1L)).thenReturn(user(1L, 3));
        when(kbMapper.selectList(null)).thenReturn(Arrays.asList(
                kb(13L, 1L, "public", "ok"),
                kb(14L, 9L, "dept", "ok"),
                kb(27L, 1L, "private", "ok")));
        java.util.List<java.util.Map<String, Object>> opts = svc.kbOptions(1L, null);
        assertEquals(2, opts.size());
        assertTrue(opts.stream().noneMatch(m -> "public".equals(m.get("visibility"))));
    }
}
