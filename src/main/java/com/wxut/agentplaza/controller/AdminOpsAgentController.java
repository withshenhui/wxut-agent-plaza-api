package com.wxut.agentplaza.controller;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.wxut.agentplaza.common.Result;
import com.wxut.agentplaza.dto.AgentCreateDTO;
import com.wxut.agentplaza.entity.Agent;
import com.wxut.agentplaza.entity.AgentCategory;
import com.wxut.agentplaza.entity.AgentKbSuggestion;
import com.wxut.agentplaza.entity.AgentTag;
import com.wxut.agentplaza.entity.CapApply;
import com.wxut.agentplaza.entity.CapItem;
import com.wxut.agentplaza.entity.CapToken;
import com.wxut.agentplaza.entity.ChatMessage;
import com.wxut.agentplaza.entity.ClientBuild;
import com.wxut.agentplaza.entity.Kb;
import com.wxut.agentplaza.entity.KbFile;
import com.wxut.agentplaza.entity.LlmUsageDaily;
import com.wxut.agentplaza.entity.Model;
import com.wxut.agentplaza.entity.SensitiveWord;
import com.wxut.agentplaza.entity.SysCollege;
import com.wxut.agentplaza.entity.SysConfig;
import com.wxut.agentplaza.entity.SysFile;
import com.wxut.agentplaza.entity.SysLoginLog;
import com.wxut.agentplaza.entity.SysOperationLog;
import com.wxut.agentplaza.entity.SysUser;
import com.wxut.agentplaza.entity.SysUserPerm;
import com.wxut.agentplaza.entity.WecomUserMap;
import com.wxut.agentplaza.mapper.AgentCategoryMapper;
import com.wxut.agentplaza.mapper.AgentKbSuggestionMapper;
import com.wxut.agentplaza.mapper.AgentMapper;
import com.wxut.agentplaza.mapper.AgentTagMapper;
import com.wxut.agentplaza.mapper.CapApplyMapper;
import com.wxut.agentplaza.mapper.CapItemMapper;
import com.wxut.agentplaza.mapper.CapTokenMapper;
import com.wxut.agentplaza.mapper.ChatMessageMapper;
import com.wxut.agentplaza.mapper.ClientBuildMapper;
import com.wxut.agentplaza.mapper.KbFileMapper;
import com.wxut.agentplaza.mapper.KbMapper;
import com.wxut.agentplaza.mapper.QuotaUsageMapper;
import com.wxut.agentplaza.mapper.ModelMapper;
import com.wxut.agentplaza.mapper.SensitiveWordMapper;
import com.wxut.agentplaza.mapper.SysCollegeMapper;
import com.wxut.agentplaza.mapper.SysConfigMapper;
import com.wxut.agentplaza.mapper.SysFileMapper;
import com.wxut.agentplaza.mapper.SysLoginLogMapper;
import com.wxut.agentplaza.mapper.SysUserMapper;
import com.wxut.agentplaza.mapper.SysUserPermMapper;
import com.wxut.agentplaza.mapper.WecomUserMapMapper;
import com.wxut.agentplaza.mapper.YitiMapper;
import com.wxut.agentplaza.service.AgentService;
import com.wxut.agentplaza.service.CapTokenService;
import com.wxut.agentplaza.service.FeatureService;
import com.wxut.agentplaza.service.ModelService;
import com.wxut.agentplaza.service.SysConfigService;
import com.wxut.agentplaza.service.SysOperationLogService;
import com.wxut.agentplaza.service.oa.OaSyncService;
import com.wxut.agentplaza.vo.ModelVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.*;

/**
 * 管理后台·运营智能体：右下角对话助手，通过 LLM function-calling 调用本控制器内的
 * 管理后台工具（智能体/模型/分类/用户与权限/配置/敏感词/知识库审核/反馈/日志/统计），
 * 仅管理员可用；所有变更写入操作日志（method=OPS-AGENT），删除/停用/改配置类工具
 * 需管理员在对话中明确确认后才允许 confirm=true，敏感配置值读取自动脱敏。
 */
@Tag(name = "管理后台·运营智能体")
@Slf4j
@RestController
@RequestMapping("/api/v1/admin/ops")
@RequiredArgsConstructor
public class AdminOpsAgentController {

    private final SysConfigService configService;
    private final AgentMapper agentMapper;
    private final AgentTagMapper agentTagMapper;
    private final ModelMapper modelMapper;
    private final AgentCategoryMapper categoryMapper;
    private final SysUserMapper userMapper;
    private final SysUserPermMapper permMapper;
    private final KbMapper kbMapper;
    private final SensitiveWordMapper wordMapper;
    private final CapItemMapper capItemMapper;
    private final ChatMessageMapper chatMessageMapper;
    private final com.wxut.agentplaza.mapper.SysOperationLogMapper opLogMapper;
    private final SysLoginLogMapper loginLogMapper2;
    private final QuotaUsageMapper usageDailyMapper;
    private final KbFileMapper kbFileMapper;
    private final SysFileMapper sysFileMapper;
    private final CapTokenMapper capTokenMapper;
    private final CapApplyMapper capApplyMapper;
    private final SysCollegeMapper collegeMapper2;
    private final SysConfigMapper sysConfigMapper;
    private final WecomUserMapMapper wecomUserMapMapper;
    private final AgentKbSuggestionMapper suggestionMapper;
    private final YitiMapper yitiMapper;
    private final ClientBuildMapper clientBuildMapper;
    private final AgentService agentService;
    private final ModelService modelService;
    private final FeatureService featureService;
    private final SysOperationLogService opLogService;
    private final CapTokenService capTokenService;
    private final OaSyncService oaSyncService;
    private final PasswordEncoder passwordEncoder;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper om = new ObjectMapper();

    private static final int MAX_ROUNDS = 6;
    private static final int MAX_TOOL_RESULT_CHARS = 4000;
    private static final int PAGE_SIZE_CAP = 20;
    private static final SecureRandom RANDOM = new SecureRandom();

    private static final String SYSTEM_PROMPT =
            "你是「锡职大 AI 中台·管理后台运营智能体」，服务对象是已登录管理后台的平台管理员。" +
            "你只能操作管理后台范围内的功能：智能体（增删改查/排序/推荐/上下架/建设中/回收站恢复）、模型、智能体分类、" +
            "用户与权限（角色/状态/功能权限加授剥夺/重置密码）、系统配置 sys_config（功能开关、数据范围、每日额度等）、" +
            "敏感词、知识库（列表/审核/详情/改名称可见范围）、意见反馈、操作与登录日志、平台统计、" +
            "大模型配置查看、服务健康探测、对话管理查询、用量统计、算力一体机监控、客户端安装包管理、" +
            "制度同步（状态/触发）、运营质量建议、能力广场条目与令牌、企微映射、文件管理、数据抓取任务、前台功能开关。\n" +
            "规则：\n" +
            "1. 执行任何修改类工具前，先用一句话告诉管理员将要变更的内容；删除、停用用户、修改配置类工具都带 confirm 参数，" +
            "必须在管理员对话中明确确认后才能传 true，绝不擅自确认。\n" +
            "2. 不能对当前登录管理员本人修改角色或停用；工具会自动拒绝。\n" +
            "3. 敏感配置键（含 key/secret/password/token）读取时系统自动脱敏，不要尝试获取或复述密钥明文。\n" +
            "4. 所有增删改都会写入操作日志（method=OPS-AGENT），描述已执行动作时必须如实。\n" +
            "5. 与管理后台运营无关的请求，礼貌拒绝并引导回后台事务。\n" +
            "6. 用简体中文回答，简洁分点；列表结果优先给名称/状态/ID 等关键信息。\n" +
            "7. 用户的修改/删除/上下架/排序/推荐/配置类指令，必须调用对应写工具实际执行；绝不能用查询结果或重复输出统计来代替执行。\n" +
            "8. 「它 / 该智能体 / 那个用户」等指代，指上文最近一次提到的对象；执行写操作前如缺少必要 ID，先用查询工具确认 ID 再改。\n" +
            "9. 历史消息中的 assistant 长回复可能被截断，只保留要点；不要因为历史被截断而拒绝执行或要求重复提供信息。";

    // ================= 入口 =================

    @PostMapping("/chat")
    @PreAuthorize("@authz.has('admin.config')")
    @Operation(summary = "运营智能体对话（function-calling 调用后台管理工具）")
    public Result<Map<String, Object>> chat(@RequestBody Map<String, Object> body, Authentication auth) {
        Object raw = body.get("messages");
        if (!(raw instanceof List) || ((List<?>) raw).isEmpty()) {
            return Result.error(400, "缺少 messages");
        }
        AuthCtx ctx = new AuthCtx(usernameOf(auth), userIdOf(auth));
        List<ObjectNode> messages = new ArrayList<ObjectNode>();
        messages.add(msgNode("system", SYSTEM_PROMPT, null));
        int count = 0;
        List<?> list = (List<?>) raw;
        for (int i = list.size() - 1; i >= 0 && count < 12; i--) {
            Object o = list.get(i);
            if (!(o instanceof Map)) continue;
            String role = str(((Map<?, ?>) o).get("role"));
            String content = str(((Map<?, ?>) o).get("content"));
            if (content.isEmpty() || (!"user".equals(role) && !"assistant".equals(role))) continue;
            // 历史中的 assistant 长回复（统计表格等）截断，避免锚定模型复读旧答案
            if ("assistant".equals(role) && content.length() > 300) {
                content = content.substring(0, 300) + "…(历史回复已截断)";
            }
            // 从新到旧遍历、每次插到 system 之后：最终顺序 = system + 时间正序历史（最新一条在最后）
            messages.add(1, msgNode(role, content, null));
            count++;
        }
        List<Map<String, Object>> actions = new ArrayList<Map<String, Object>>();
        String reply = "";
        try {
            for (int round = 0; round < MAX_ROUNDS; round++) {
                boolean lastRound = (round == MAX_ROUNDS - 1);
                ObjectNode assistant = callLlm(messages, lastRound);
                messages.add(assistant);
                JsonNode toolCalls = assistant.path("tool_calls");
                if (!toolCalls.isArray() || toolCalls.size() == 0) {
                    reply = assistant.path("content").asText("");
                    break;
                }
                for (JsonNode tc : toolCalls) {
                    String callId = tc.path("id").asText("");
                    String name = tc.path("function").path("name").asText("");
                    Map<String, Object> args = parseArgs(tc.path("function").path("arguments").asText("{}"));
                    String result;
                    try {
                        Object out = execTool(name, args, ctx);
                        result = om.writeValueAsString(okNode(out));
                    } catch (Exception e) {
                        result = om.writeValueAsString(errNode(e.getMessage() == null ? "工具执行失败" : e.getMessage()));
                    }
                    Map<String, Object> action = new LinkedHashMap<String, Object>();
                    action.put("tool", name);
                    action.put("args", summarizeArgs(name, args));
                    actions.add(action);
                    ObjectNode toolMsg = om.createObjectNode();
                    toolMsg.put("role", "tool");
                    toolMsg.put("tool_call_id", callId);
                    toolMsg.put("content", truncate(result));
                    messages.add(toolMsg);
                }
            }
            if (reply.isEmpty()) {
                reply = "本轮工具调用次数达到上限，请把剩余操作拆成多步再让我继续。";
            }
        } catch (Exception e) {
            log.warn("ops-agent chat failed: {}", e.getMessage());
            return Result.error(502, "大模型调用失败：" + (e.getMessage() == null ? "未知错误" : e.getMessage()));
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("reply", reply);
        out.put("actions", actions);
        return Result.success(out);
    }

    // ================= 工具执行 =================

    private Object execTool(String name, Map<String, Object> a, AuthCtx ctx) throws Exception {
        if (name == null) throw new IllegalArgumentException("工具名缺失");
        switch (name) {
            case "platform_stats": return platformStats();
            case "search_platform": return searchPlatform(str(a.get("q")));
            case "list_agents": return listAgents(a);
            case "get_agent": return getAgent(argLong(a.get("id")));
            case "create_agent": return createAgent(a, ctx);
            case "update_agent": return updateAgent(a, ctx);
            case "delete_agent": return deleteAgent(a, ctx);
            case "list_models": return listModels(a);
            case "create_model": return createModel(a, ctx);
            case "update_model": return updateModel(a, ctx);
            case "delete_model": return deleteModel(a, ctx);
            case "list_categories": return listCategories();
            case "create_category": return createCategory(a, ctx);
            case "update_category": return updateCategory(a, ctx);
            case "delete_category": return deleteCategory(a, ctx);
            case "list_users": return listUsers(a);
            case "update_user": return updateUser(a, ctx);
            case "reset_user_password": return resetUserPassword(a, ctx);
            case "set_user_perm": return setUserPerm(a, ctx);
            case "get_config": return getConfig(str(a.get("key")));
            case "set_config": return setConfig(str(a.get("key")), str(a.get("value")), Boolean.TRUE.equals(a.get("confirm")), ctx);
            case "list_sensitive_words": return listSensitiveWords();
            case "add_sensitive_word": return addSensitiveWord(str(a.get("word")), str(a.get("category")), ctx);
            case "set_sensitive_word_enabled": return setSensitiveWordEnabled(argLong(a.get("id")), boolOrInt(a.get("enabled")), ctx);
            case "delete_sensitive_word": return deleteSensitiveWord(argLong(a.get("id")), Boolean.TRUE.equals(a.get("confirm")), ctx);
            case "list_kbs": return listKbs();
            case "audit_kb": return auditKb(argLong(a.get("kbId")), Boolean.TRUE.equals(a.get("approve")), ctx);
            case "list_feedback": return listFeedback(a);
            case "set_feedback_status": return setFeedbackStatus(argLong(a.get("id")), a.get("status"), ctx);
            case "list_operation_logs": return listOperationLogs(a);
            case "get_health": return getHealth();
            case "get_llm_config": return getLlmConfig();
            case "list_configs": return listConfigs(str(a.get("prefix")));
            case "get_role_matrix": return getRoleMatrix();
            case "list_login_logs": return listLoginLogs(a);
            case "list_conversations": return listConversations(a);
            case "get_conversation": return getConversation(argLong(a.get("sessionId")));
            case "get_usage_stats": return getUsageStats(str(a.get("date")));
            case "get_gpu_overview": return getGpuOverview();
            case "manage_client_builds": return manageClientBuilds(a, ctx);
            case "manage_recycle": return manageRecycle(a, ctx);
            case "get_oa_sync_status": return oaSyncService.status();
            case "trigger_oa_sync": return triggerOaSync(Boolean.TRUE.equals(a.get("confirm")), ctx);
            case "manage_suggestions": return manageSuggestions(a, ctx);
            case "manage_cap_tokens": return manageCapTokens(a, ctx);
            case "list_cap_applies": return listCapApplies(a);
            case "manage_wecom": return manageWecom(a, ctx);
            case "manage_files": return manageFiles(a, ctx);
            case "get_kb_detail": return getKbDetail(argLong(a.get("kbId")));
            case "update_kb": return updateKb(a, ctx);
            case "list_colleges": return listColleges();
            case "set_feature_enabled": return setFeatureEnabled(str(a.get("key")), Boolean.TRUE.equals(a.get("enabled")), Boolean.TRUE.equals(a.get("confirm")), ctx);
            case "run_scraper": return runScraper(str(a.get("target")), Boolean.TRUE.equals(a.get("confirm")), ctx);
            default: throw new IllegalArgumentException("未知工具：" + name);
        }
    }

    // ---------- 统计 / 搜索 ----------

    private Map<String, Object> platformStats() {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("agents_total", agentMapper.selectCount(null));
        // 与仪表盘同口径：上架=正常在广场可见；建设中=isBuilding=1（广场隐藏，后台可编辑）；下架=status=0
        m.put("agents_online", agentMapper.selectCount(new QueryWrapper<Agent>().eq("status", 1).eq("is_building", 0)));
        m.put("agents_building", agentMapper.selectCount(new QueryWrapper<Agent>().eq("status", 1).eq("is_building", 1)));
        m.put("agents_offline", agentMapper.selectCount(new QueryWrapper<Agent>().eq("status", 0)));
        m.put("models_total", modelMapper.selectCount(null));
        m.put("models_online", modelMapper.selectCount(new QueryWrapper<Model>().eq("status", 1)));
        m.put("users_total", userMapper.selectCount(null));
        LocalDateTime dayStart = LocalDateTime.now().toLocalDate().atStartOfDay();
        m.put("chat_messages_today", chatMessageMapper.selectCount(new QueryWrapper<ChatMessage>().ge("created_at", dayStart)));
        m.put("sensitive_enabled", wordMapper.selectCount(new QueryWrapper<SensitiveWord>().eq("enabled", 1)));
        m.put("kb_total", kbMapper.selectCount(null));
        return m;
    }

    private List<Map<String, Object>> searchPlatform(String q) {
        if (q == null || q.trim().isEmpty()) throw new IllegalArgumentException("缺少关键词 q");
        String kw = q.trim();
        String like = "%" + kw + "%";
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (Agent x : agentMapper.selectList(new QueryWrapper<Agent>().and(w -> w.like("name", kw).or().like("description", kw)).last("limit 5"))) {
            out.add(hit("agent", x.getId(), x.getName(), x.getDescription()));
        }
        for (Model x : modelMapper.selectList(new QueryWrapper<Model>().and(w -> w.like("name", kw).or().like("provider", kw)).last("limit 5"))) {
            out.add(hit("model", x.getId(), x.getName(), x.getProvider()));
        }
        for (SysUser x : userMapper.selectList(new QueryWrapper<SysUser>().and(w -> w.like("username", kw).or().like("nickname", kw)).last("limit 5"))) {
            out.add(hit("user", x.getId(), x.getNickname() + "（" + x.getUsername() + "）", "角色 " + x.getRole()));
        }
        for (Kb x : kbMapper.selectList(new QueryWrapper<Kb>().like("name", kw).last("limit 5"))) {
            out.add(hit("kb", x.getId(), x.getName(), x.getVisibility()));
        }
        for (SensitiveWord x : wordMapper.selectList(new QueryWrapper<SensitiveWord>().like("word", kw).last("limit 5"))) {
            out.add(hit("sensitive", x.getId(), x.getWord(), x.getCategory()));
        }
        return out;
    }

    private Map<String, Object> hit(String type, Object id, String title, String sub) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("type", type);
        m.put("id", id);
        m.put("title", title == null ? "" : title);
        m.put("sub", sub == null ? "" : sub);
        return m;
    }

    // ---------- 智能体 ----------

    private Map<String, Object> listAgents(Map<String, Object> a) {
        QueryWrapper<Agent> qw = new QueryWrapper<Agent>();
        String kw = str(a.get("keyword"));
        if (!kw.isEmpty()) qw.and(w -> w.like("name", kw).or().like("description", kw));
        Long categoryId = argLongOrNull(a.get("categoryId"));
        if (categoryId != null) qw.eq("category_id", categoryId);
        Integer status = argIntOrNull(a.get("status"));
        if (status != null) qw.eq("status", status);
        Integer isBuilding = argIntOrNull(a.get("isBuilding"));
        if (isBuilding != null) qw.eq("is_building", isBuilding);
        qw.orderByAsc("sort_order").orderByDesc("id");
        List<Agent> all = agentMapper.selectList(qw);
        int page = Math.max(1, (int) longOr(a.get("page"), 1));
        int size = (int) Math.min(PAGE_SIZE_CAP, Math.max(1, longOr(a.get("size"), 20)));
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (int i = (page - 1) * size; i < all.size() && out.size() < size; i++) {
            Agent x = all.get(i);
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("id", x.getId());
            m.put("name", x.getName());
            m.put("categoryId", x.getCategoryId());
            m.put("status", x.getStatus());
            m.put("isBuilding", x.getIsBuilding());
            m.put("isRecommended", x.getIsRecommended());
            m.put("sortOrder", x.getSortOrder());
            m.put("collegeId", x.getCollegeId());
            m.put("visitCount", x.getVisitCount());
            out.add(m);
        }
        Map<String, Object> r = new LinkedHashMap<String, Object>();
        r.put("total", all.size());
        r.put("page", page);
        r.put("records", out);
        return r;
    }

    private Map<String, Object> getAgent(Long id) {
        Agent x = agentMapper.selectById(id);
        if (x == null) throw new IllegalArgumentException("智能体不存在 #" + id);
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("id", x.getId());
        m.put("name", x.getName());
        m.put("description", x.getDescription());
        m.put("categoryId", x.getCategoryId());
        m.put("status", x.getStatus());
        m.put("isBuilding", x.getIsBuilding());
        m.put("isRecommended", x.getIsRecommended());
        m.put("sortOrder", x.getSortOrder());
        m.put("collegeId", x.getCollegeId());
        m.put("externalUrl", x.getExternalUrl());
        return m;
    }

    private String createAgent(Map<String, Object> a, AuthCtx ctx) {
        String name = str(a.get("name"));
        Long categoryId = argLong(a.get("categoryId"));
        if (name.isEmpty() || categoryId == null) throw new IllegalArgumentException("name 与 categoryId 必填");
        AgentCreateDTO dto = new AgentCreateDTO();
        dto.setName(name);
        dto.setDescription(str(a.get("description")));
        dto.setCategoryId(categoryId);
        dto.setIcon(str(a.get("icon")).isEmpty() ? "spark" : str(a.get("icon")));
        dto.setExternalUrl(str(a.get("externalUrl")));
        dto.setSuggest(str(a.get("suggest")));
        dto.setStatus(1);
        dto.setSortOrder(0);
        dto.setIsRecommended(0);
        dto.setIsBuilding(0);
        agentService.create(dto);
        logOp(ctx, "create_agent", "新增智能体「" + name + "」分类 #" + categoryId);
        return "已新增智能体「" + name + "」";
    }

    private String updateAgent(Map<String, Object> a, AuthCtx ctx) {
        Long id = argLong(a.get("id"));
        Agent x = agentMapper.selectById(id);
        if (x == null) throw new IllegalArgumentException("智能体不存在 #" + id);
        List<String> changed = new ArrayList<String>();
        Agent patch = new Agent();
        patch.setId(id);
        applyStr(a.get("name"), "name", x.getName(), patch::setName, changed);
        applyStr(a.get("description"), "description", x.getDescription(), patch::setDescription, changed);
        applyStr(a.get("suggest"), "suggest", x.getSuggest(), patch::setSuggest, changed);
        applyStr(a.get("externalUrl"), "externalUrl", x.getExternalUrl(), patch::setExternalUrl, changed);
        applyInt(a.get("status"), "status", x.getStatus(), patch::setStatus, changed);
        applyInt(a.get("isBuilding"), "isBuilding", x.getIsBuilding(), patch::setIsBuilding, changed);
        applyInt(a.get("isRecommended"), "isRecommended", x.getIsRecommended(), patch::setIsRecommended, changed);
        applyInt(a.get("sortOrder"), "sortOrder", x.getSortOrder(), patch::setSortOrder, changed);
        Long categoryId = argLongOrNull(a.get("categoryId"));
        if (categoryId != null && !categoryId.equals(x.getCategoryId())) { patch.setCategoryId(categoryId); changed.add("categoryId→" + categoryId); }
        if (changed.isEmpty()) throw new IllegalArgumentException("没有提供任何要修改的字段");
        agentMapper.updateById(patch);
        logOp(ctx, "update_agent", "智能体 #" + id + "「" + x.getName() + "」：" + String.join(", ", changed));
        return "已更新智能体 #" + id + "「" + x.getName() + "」：" + String.join(", ", changed);
    }

    private String deleteAgent(Map<String, Object> a, AuthCtx ctx) {
        if (!Boolean.TRUE.equals(a.get("confirm"))) throw new IllegalArgumentException("删除需要管理员确认后才能执行（confirm=true）");
        Long id = argLong(a.get("id"));
        Agent x = agentMapper.selectById(id);
        if (x == null) throw new IllegalArgumentException("智能体不存在 #" + id);
        agentTagMapper.delete(new QueryWrapper<AgentTag>().eq("agent_id", id));
        agentMapper.deleteById(id);
        logOp(ctx, "delete_agent", "删除智能体 #" + id + "「" + x.getName() + "」");
        return "已删除智能体 #" + id + "「" + x.getName() + "」（可在回收站查看历史）";
    }

    // ---------- 模型 ----------

    private Map<String, Object> listModels(Map<String, Object> a) {
        QueryWrapper<Model> qw = new QueryWrapper<Model>();
        String kw = str(a.get("keyword"));
        if (!kw.isEmpty()) qw.and(w -> w.like("name", kw).or().like("provider", kw));
        qw.orderByAsc("sort_order").orderByDesc("id");
        List<Model> all = modelMapper.selectList(qw);
        int page = Math.max(1, (int) longOr(a.get("page"), 1));
        int size = (int) Math.min(PAGE_SIZE_CAP, Math.max(1, longOr(a.get("size"), 20)));
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (int i = (page - 1) * size; i < all.size() && out.size() < size; i++) {
            Model x = all.get(i);
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("id", x.getId());
            m.put("name", x.getName());
            m.put("provider", x.getProvider());
            m.put("status", x.getStatus());
            m.put("sortOrder", x.getSortOrder());
            out.add(m);
        }
        Map<String, Object> r = new LinkedHashMap<String, Object>();
        r.put("total", all.size());
        r.put("page", page);
        r.put("records", out);
        return r;
    }

    private String createModel(Map<String, Object> a, AuthCtx ctx) {
        String name = str(a.get("name"));
        String provider = str(a.get("provider"));
        if (name.isEmpty() || provider.isEmpty()) throw new IllegalArgumentException("name 与 provider 必填");
        ModelVO vo = new ModelVO();
        vo.setName(name);
        vo.setProvider(provider);
        vo.setType(str(a.get("type")).isEmpty() ? "general" : str(a.get("type")));
        vo.setDescription(str(a.get("description")));
        modelService.create(vo);
        logOp(ctx, "create_model", "新增模型「" + name + "」（" + provider + "）");
        return "已新增模型「" + name + "」";
    }

    private String updateModel(Map<String, Object> a, AuthCtx ctx) {
        Long id = argLong(a.get("id"));
        Model x = modelMapper.selectById(id);
        if (x == null) throw new IllegalArgumentException("模型不存在 #" + id);
        List<String> changed = new ArrayList<String>();
        Model patch = new Model();
        patch.setId(id);
        applyStr(a.get("name"), "name", x.getName(), patch::setName, changed);
        applyStr(a.get("provider"), "provider", x.getProvider(), patch::setProvider, changed);
        applyStr(a.get("description"), "description", x.getDescription(), patch::setDescription, changed);
        applyInt(a.get("status"), "status", x.getStatus(), patch::setStatus, changed);
        applyInt(a.get("sortOrder"), "sortOrder", x.getSortOrder(), patch::setSortOrder, changed);
        if (changed.isEmpty()) throw new IllegalArgumentException("没有提供任何要修改的字段");
        modelMapper.updateById(patch);
        logOp(ctx, "update_model", "模型 #" + id + "「" + x.getName() + "」：" + String.join(", ", changed));
        return "已更新模型 #" + id + "「" + x.getName() + "」：" + String.join(", ", changed);
    }

    private String deleteModel(Map<String, Object> a, AuthCtx ctx) {
        if (!Boolean.TRUE.equals(a.get("confirm"))) throw new IllegalArgumentException("删除需要管理员确认后才能执行（confirm=true）");
        Long id = argLong(a.get("id"));
        Model x = modelMapper.selectById(id);
        if (x == null) throw new IllegalArgumentException("模型不存在 #" + id);
        modelMapper.deleteById(id);
        logOp(ctx, "delete_model", "删除模型 #" + id + "「" + x.getName() + "」");
        return "已删除模型 #" + id + "「" + x.getName() + "」";
    }

    // ---------- 分类 ----------

    private List<Map<String, Object>> listCategories() {
        List<AgentCategory> cats = categoryMapper.selectList(new QueryWrapper<AgentCategory>().orderByAsc("sort_order"));
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (AgentCategory c : cats) {
            Long n = agentMapper.selectCount(new QueryWrapper<Agent>().eq("category_id", c.getId()));
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("id", c.getId());
            m.put("label", c.getLabel());
            m.put("sortOrder", c.getSortOrder());
            m.put("status", c.getStatus());
            m.put("agentCount", n);
            out.add(m);
        }
        return out;
    }

    private String createCategory(Map<String, Object> a, AuthCtx ctx) {
        String name = str(a.get("name"));
        if (name.isEmpty()) throw new IllegalArgumentException("name 必填");
        AgentCategory c = new AgentCategory();
        c.setLabel(name);
        c.setCategoryKey("cat_" + System.currentTimeMillis());
        c.setIcon(str(a.get("icon")).isEmpty() ? "tag" : str(a.get("icon")));
        c.setStatus(1);
        c.setSortOrder((int) (categoryMapper.selectCount(null) + 1));
        categoryMapper.insert(c);
        logOp(ctx, "create_category", "新增分类「" + name + "」#" + c.getId());
        return "已新增分类「" + name + "」#" + c.getId();
    }

    private String updateCategory(Map<String, Object> a, AuthCtx ctx) {
        Long id = argLong(a.get("id"));
        AgentCategory c = categoryMapper.selectById(id);
        if (c == null) throw new IllegalArgumentException("分类不存在 #" + id);
        List<String> changed = new ArrayList<String>();
        if (a.containsKey("name") && !str(a.get("name")).isEmpty() && !str(a.get("name")).equals(c.getLabel())) {
            c.setLabel(str(a.get("name"))); changed.add("name→" + c.getLabel());
        }
        Integer sortOrder = argIntOrNull(a.get("sortOrder"));
        if (sortOrder != null && !sortOrder.equals(c.getSortOrder())) { c.setSortOrder(sortOrder); changed.add("sortOrder→" + sortOrder); }
        Integer status = argIntOrNull(a.get("status"));
        if (status != null && !status.equals(c.getStatus())) { c.setStatus(status); changed.add("status→" + status); }
        if (changed.isEmpty()) throw new IllegalArgumentException("没有提供任何要修改的字段");
        categoryMapper.updateById(c);
        logOp(ctx, "update_category", "分类 #" + id + "「" + c.getLabel() + "」：" + String.join(", ", changed));
        return "已更新分类 #" + id + "「" + c.getLabel() + "」：" + String.join(", ", changed);
    }

    private String deleteCategory(Map<String, Object> a, AuthCtx ctx) {
        if (!Boolean.TRUE.equals(a.get("confirm"))) throw new IllegalArgumentException("删除需要管理员确认后才能执行（confirm=true）");
        Long id = argLong(a.get("id"));
        AgentCategory c = categoryMapper.selectById(id);
        if (c == null) throw new IllegalArgumentException("分类不存在 #" + id);
        Long n = agentMapper.selectCount(new QueryWrapper<Agent>().eq("category_id", id));
        if (n != null && n > 0) throw new IllegalArgumentException("该分类下还有 " + n + " 个智能体，请先转移分类后再删除");
        categoryMapper.deleteById(id);
        logOp(ctx, "delete_category", "删除分类 #" + id + "「" + c.getLabel() + "」");
        return "已删除分类 #" + id + "「" + c.getLabel() + "」";
    }

    // ---------- 用户与权限 ----------

    private Map<String, Object> listUsers(Map<String, Object> a) {
        QueryWrapper<SysUser> qw = new QueryWrapper<SysUser>();
        String kw = str(a.get("keyword"));
        if (!kw.isEmpty()) qw.and(w -> w.like("username", kw).or().like("nickname", kw).or().like("email", kw));
        String role = str(a.get("role"));
        if (!role.isEmpty()) qw.eq("role", role);
        qw.orderByDesc("id");
        List<SysUser> all = userMapper.selectList(qw);
        int page = Math.max(1, (int) longOr(a.get("page"), 1));
        int size = (int) Math.min(PAGE_SIZE_CAP, Math.max(1, longOr(a.get("size"), 20)));
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (int i = (page - 1) * size; i < all.size() && out.size() < size; i++) {
            SysUser x = all.get(i);
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("id", x.getId());
            m.put("username", x.getUsername());
            m.put("nickname", x.getNickname());
            m.put("role", x.getRole());
            m.put("status", x.getStatus());
            m.put("collegeId", x.getCollegeId());
            out.add(m);
        }
        Map<String, Object> r = new LinkedHashMap<String, Object>();
        r.put("total", all.size());
        r.put("page", page);
        r.put("records", out);
        return r;
    }

    private String updateUser(Map<String, Object> a, AuthCtx ctx) {
        Long id = argLong(a.get("id"));
        SysUser x = userMapper.selectById(id);
        if (x == null) throw new IllegalArgumentException("用户不存在 #" + id);
        List<String> changed = new ArrayList<String>();
        SysUser patch = new SysUser();
        patch.setId(id);
        String role = str(a.get("role"));
        if (!role.isEmpty()) {
            if (!Arrays.asList("user", "college_admin", "leader", "admin").contains(role)) {
                throw new IllegalArgumentException("role 只能是 user/college_admin/leader/admin");
            }
            if (id.equals(ctx.userId)) throw new IllegalArgumentException("不能修改当前登录管理员自己的角色");
            if (!role.equals(x.getRole())) { patch.setRole(role); changed.add("role→" + role); }
        }
        Integer status = argIntOrNull(a.get("status"));
        if (status != null) {
            if (status != 0 && status != 1) throw new IllegalArgumentException("status 只能是 0 或 1");
            if (status == 0 && id.equals(ctx.userId)) throw new IllegalArgumentException("不能停用当前登录管理员自己");
            if (status == 0 && !Boolean.TRUE.equals(a.get("confirm"))) {
                throw new IllegalArgumentException("停用用户需管理员确认后才能执行（confirm=true）");
            }
            if (!status.equals(x.getStatus())) { patch.setStatus(status); changed.add("status→" + status); }
        }
        applyStr(a.get("nickname"), "nickname", x.getNickname(), patch::setNickname, changed);
        Integer collegeId = argIntOrNull(a.get("collegeId"));
        if (collegeId != null && !collegeId.equals(x.getCollegeId())) { patch.setCollegeId(collegeId); changed.add("collegeId→" + collegeId); }
        if (changed.isEmpty()) throw new IllegalArgumentException("没有提供任何要修改的字段");
        userMapper.updateById(patch);
        logOp(ctx, "update_user", "用户 #" + id + "「" + x.getUsername() + "」：" + String.join(", ", changed));
        return "已更新用户 #" + id + "「" + x.getUsername() + "」：" + String.join(", ", changed);
    }

    private Map<String, Object> resetUserPassword(Map<String, Object> a, AuthCtx ctx) {
        Long id = argLong(a.get("userId"));
        SysUser x = userMapper.selectById(id);
        if (x == null) throw new IllegalArgumentException("用户不存在 #" + id);
        StringBuilder sb = new StringBuilder("Xx");
        String alphabet = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789";
        for (int i = 0; i < 10; i++) sb.append(alphabet.charAt(RANDOM.nextInt(alphabet.length())));
        String temp = sb.toString();
        userServiceReset(id, temp);
        logOp(ctx, "reset_user_password", "重置用户 #" + id + "「" + x.getUsername() + "」密码");
        Map<String, Object> r = new LinkedHashMap<String, Object>();
        r.put("message", "已重置，请通过安全渠道告知本人并提醒尽快修改");
        r.put("username", x.getUsername());
        r.put("tempPassword", temp);
        return r;
    }

    private void userServiceReset(Long id, String rawPwd) {
        SysUser u = userMapper.selectById(id);
        if (u == null) throw new IllegalArgumentException("用户不存在 #" + id);
        u.setPassword(passwordEncoder.encode(rawPwd));
        userMapper.updateById(u);
    }

    private String setUserPerm(Map<String, Object> a, AuthCtx ctx) {
        Long userId = argLong(a.get("userId"));
        String permKey = str(a.get("permKey"));
        Boolean granted = a.get("granted") instanceof Boolean ? (Boolean) a.get("granted") : null;
        if (granted == null) {
            granted = argIntOrNull(a.get("granted")) != null && argIntOrNull(a.get("granted")) == 1;
        }
        if (permKey.isEmpty() || granted == null) throw new IllegalArgumentException("userId/permKey/granted 必填");
        if (!featureService.grantablePerms().contains(permKey)) throw new IllegalArgumentException("该权限项不支持后台设置：" + permKey);
        SysUser u = userMapper.selectById(userId);
        if (u == null) throw new IllegalArgumentException("用户不存在 #" + userId);
        SysUserPerm existing = permMapper.selectOne(new QueryWrapper<SysUserPerm>().eq("user_id", userId).eq("perm_key", permKey));
        if (existing != null) {
            existing.setGranted(granted ? 1 : 0);
            existing.setSource("manual");
            permMapper.updateById(existing);
        } else {
            SysUserPerm p = new SysUserPerm();
            p.setUserId(userId);
            p.setPermKey(permKey);
            p.setGranted(granted ? 1 : 0);
            p.setSource("manual");
            p.setCreatedAt(LocalDateTime.now());
            permMapper.insert(p);
        }
        logOp(ctx, "set_user_perm", "用户 #" + userId + "「" + u.getUsername() + "」权限 " + permKey + " → " + (granted ? "加授" : "剥夺"));
        return "已" + (granted ? "加授" : "剥夺") + "用户 #" + userId + "「" + u.getUsername() + "」的权限 " + permKey;
    }

    // ---------- 配置 ----------

    private Map<String, Object> getConfig(String key) {
        if (key.isEmpty()) throw new IllegalArgumentException("key 必填");
        SysConfig c = configService.getByKey(key);
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("key", key);
        String v = c == null || c.getConfigValue() == null ? "" : c.getConfigValue();
        m.put("value", isSensitiveKey(key) ? "<敏感值已隐藏>" : v);
        m.put("length", v.length());
        return m;
    }

    private String setConfig(String key, String value, boolean confirm, AuthCtx ctx) {
        if (key.isEmpty()) throw new IllegalArgumentException("key 必填");
        if (!confirm) throw new IllegalArgumentException("修改系统配置需管理员确认后才能执行（confirm=true）");
        configService.updateByKey(key, value);
        logOp(ctx, "set_config", "配置 " + key + " 更新（长度 " + (value == null ? 0 : value.length()) + "）");
        return "已更新配置 " + key;
    }

    private boolean isSensitiveKey(String key) {
        String k = key == null ? "" : key.toLowerCase();
        return k.contains("key") || k.contains("secret") || k.contains("password") || k.contains("token");
    }

    // ---------- 敏感词 ----------

    private List<Map<String, Object>> listSensitiveWords() {
        List<SensitiveWord> all = wordMapper.selectList(new QueryWrapper<SensitiveWord>().orderByDesc("id").last("limit 50"));
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (SensitiveWord x : all) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("id", x.getId());
            m.put("word", x.getWord());
            m.put("category", x.getCategory());
            m.put("enabled", x.getEnabled());
            out.add(m);
        }
        return out;
    }

    private String addSensitiveWord(String word, String category, AuthCtx ctx) {
        if (word.isEmpty()) throw new IllegalArgumentException("word 必填");
        SensitiveWord s = new SensitiveWord();
        s.setWord(word);
        s.setCategory(category.isEmpty() ? null : category);
        s.setEnabled(1);
        s.setCreateTime(LocalDateTime.now());
        wordMapper.insert(s);
        logOp(ctx, "add_sensitive_word", "新增敏感词「" + word + "」");
        return "已新增敏感词「" + word + "」#" + s.getId();
    }

    private String setSensitiveWordEnabled(Long id, boolean enabled, AuthCtx ctx) {
        SensitiveWord s = wordMapper.selectById(id);
        if (s == null) throw new IllegalArgumentException("敏感词不存在 #" + id);
        s.setEnabled(enabled ? 1 : 0);
        wordMapper.updateById(s);
        logOp(ctx, "set_sensitive_word_enabled", "敏感词 #" + id + "「" + s.getWord() + "」→ " + (enabled ? "启用" : "停用"));
        return "已" + (enabled ? "启用" : "停用") + "敏感词 #" + id + "「" + s.getWord() + "」";
    }

    private String deleteSensitiveWord(Long id, boolean confirm, AuthCtx ctx) {
        if (!confirm) throw new IllegalArgumentException("删除需要管理员确认后才能执行（confirm=true）");
        SensitiveWord s = wordMapper.selectById(id);
        if (s == null) throw new IllegalArgumentException("敏感词不存在 #" + id);
        wordMapper.deleteById(id);
        logOp(ctx, "delete_sensitive_word", "删除敏感词 #" + id + "「" + s.getWord() + "」");
        return "已删除敏感词 #" + id + "「" + s.getWord() + "」";
    }

    // ---------- 知识库 / 反馈 / 日志 ----------

    private List<Map<String, Object>> listKbs() {
        List<Kb> all = kbMapper.selectList(new QueryWrapper<Kb>().orderByDesc("updated_at").last("limit 50"));
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (Kb x : all) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("id", x.getId());
            m.put("name", x.getName());
            m.put("visibility", x.getVisibility());
            m.put("status", x.getStatus());
            m.put("fileCount", x.getFileCount());
            m.put("ownerUserId", x.getOwnerUserId());
            out.add(m);
        }
        return out;
    }

    private String auditKb(Long kbId, boolean approve, AuthCtx ctx) {
        Kb kb = kbMapper.selectById(kbId);
        if (kb == null) throw new IllegalArgumentException("知识库不存在 #" + kbId);
        kb.setStatus(approve ? "ok" : "rejected");
        kbMapper.updateById(kb);
        logOp(ctx, "audit_kb", "知识库 #" + kbId + "「" + kb.getName() + "」审核 → " + (approve ? "通过" : "驳回"));
        return "已" + (approve ? "通过" : "驳回") + "知识库 #" + kbId + "「" + kb.getName() + "」";
    }

    private Map<String, Object> listFeedback(Map<String, Object> a) {
        Integer status = argIntOrNull(a.get("status"));
        String q = str(a.get("q"));
        int page = (int) Math.max(1, longOr(a.get("page"), 1));
        int size = (int) Math.min(PAGE_SIZE_CAP, Math.max(1, longOr(a.get("size"), 20)));
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<Object>();
        if (status != null) { where.append(" AND status=?"); args.add(status); }
        if (!q.isEmpty()) { where.append(" AND (content LIKE ? OR contact LIKE ?)"); args.add("%" + q + "%"); args.add("%" + q + "%"); }
        Long total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM sys_feedback" + where, Long.class, args.toArray());
        List<Object> qargs = new ArrayList<Object>(args);
        qargs.add(size);
        qargs.add((long) (page - 1) * size);
        List<Map<String, Object>> records = jdbcTemplate.queryForList(
                "SELECT id, ftype, source, content, contact, status, created_at FROM sys_feedback" + where + " ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?",
                qargs.toArray());
        Map<String, Object> r = new LinkedHashMap<String, Object>();
        r.put("total", total == null ? 0 : total);
        r.put("page", page);
        r.put("records", records);
        return r;
    }

    private String setFeedbackStatus(Long id, Object statusObj, AuthCtx ctx) {
        Integer status = argIntOrNull(statusObj);
        if (status == null || (status != 0 && status != 1)) throw new IllegalArgumentException("status 只能为 0（未处理）或 1（已处理）");
        int n = jdbcTemplate.update("UPDATE sys_feedback SET status=? WHERE id=?", status, id);
        if (n == 0) throw new IllegalArgumentException("反馈不存在 #" + id);
        logOp(ctx, "set_feedback_status", "反馈 #" + id + " 状态 → " + (status == 1 ? "已处理" : "未处理"));
        return "已将反馈 #" + id + " 标记为" + (status == 1 ? "已处理" : "未处理");
    }

    private Map<String, Object> listOperationLogs(Map<String, Object> a) {
        String kw = str(a.get("keyword"));
        int page = (int) Math.max(1, longOr(a.get("page"), 1));
        int size = (int) Math.min(PAGE_SIZE_CAP, Math.max(1, longOr(a.get("size"), 20)));
        QueryWrapper<SysOperationLog> qw = new QueryWrapper<SysOperationLog>();
        if (!kw.isEmpty()) qw.and(w -> w.like("operation", kw).or().like("username", kw).or().like("params", kw));
        qw.orderByDesc("id");
        Page<SysOperationLog> p = opLogMapper.selectPage(new Page<SysOperationLog>(page, size), qw);
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (SysOperationLog x : p.getRecords()) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("id", x.getId());
            m.put("username", x.getUsername());
            m.put("operation", x.getOperation());
            m.put("method", x.getMethod());
            m.put("params", x.getParams());
            m.put("createTime", x.getCreateTime());
            out.add(m);
        }
        Map<String, Object> r = new LinkedHashMap<String, Object>();
        r.put("total", p.getTotal());
        r.put("page", page);
        r.put("records", out);
        return r;
    }

    // ================= 新增：健康/LLM配置/配置清单/角色矩阵 =================

    private List<Map<String, Object>> getHealth() {
        String[][] probes = {
                {"大模型服务", cfg("llm.base_url")},
                {"知识库·嵌入模型", cfg("kb.embed_base_url")},
                {"知识库·重排模型", cfg("kb.rerank_base_url")},
                {"文档解析服务", cfg("pdf.parse_url")},
                {"就业数仓", cfg("employment.warehouse.url")},
                {"MCP 工具网关", cfg("health.mcp_url").isEmpty() ? "http://210.28.144.49:8550" : cfg("health.mcp_url")},
        };
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (String[] p : probes) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("name", p[0]);
            m.put("target", p[1]);
            long t0 = System.currentTimeMillis();
            boolean ok = false;
            String host = null;
            int port = -1;
            try {
                java.util.regex.Matcher mm = java.util.regex.Pattern
                        .compile("(?:jdbc:[a-z]+:)?(?:[a-z]+://|.*@)([A-Za-z0-9.\\-]+):(\\d+)")
                        .matcher(p[1]);
                if (mm.find()) { host = mm.group(1); port = Integer.parseInt(mm.group(2)); }
                if (host != null && port > 0) {
                    try (java.net.Socket s = new java.net.Socket()) {
                        s.connect(new java.net.InetSocketAddress(host, port), 1500);
                        ok = true;
                    }
                } else {
                    ok = false;
                }
            } catch (Exception ignore) { ok = false; }
            m.put("ok", ok);
            m.put("latencyMs", System.currentTimeMillis() - t0);
            out.add(m);
        }
        return out;
    }

    private Map<String, Object> getLlmConfig() {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("base_url", cfg("llm.base_url"));
        m.put("model", cfg("llm.model"));
        m.put("ctx_limit", cfg("llm.ctx_limit"));
        m.put("api_key", cfg("llm.api_key").isEmpty() ? "<未配置>" : "<已配置，已脱敏>");
        String prov = cfg("llm.providers");
        try {
            JsonNode pn = om.readTree(prov.isEmpty() ? "[]" : prov);
            List<String> names = new ArrayList<String>();
            if (pn.isArray()) for (JsonNode x : pn) names.add(x.path("name").asText(""));
            m.put("providers", names);
        } catch (Exception e) { m.put("providers", "解析失败"); }
        String quota = cfg("llm.quota");
        m.put("quota_raw", quota.isEmpty() ? "<未配置>" : quota);
        return m;
    }

    private List<Map<String, Object>> listConfigs(String prefix) {
        if (prefix == null || prefix.isEmpty()) throw new IllegalArgumentException("prefix 必填，如 llm. / v2. / kb.");
        QueryWrapper<SysConfig> qw = new QueryWrapper<SysConfig>();
        qw.likeRight("config_key", prefix).orderByAsc("config_key").last("limit 50");
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (SysConfig c : sysConfigMapper.selectList(qw)) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("key", c.getConfigKey());
            boolean sens = isSensitiveKey(c.getConfigKey());
            String v = c.getConfigValue() == null ? "" : c.getConfigValue();
            m.put("value", sens ? "<敏感值已隐藏 len=" + v.length() + ">" : (v.length() > 200 ? v.substring(0, 200) + "…" : v));
            out.add(m);
        }
        return out;
    }

    private Map<String, Object> getRoleMatrix() {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        String scopeCfg = cfg("rbac.data_scope");
        out.put("data_scope_raw", scopeCfg);
        List<Map<String, Object>> perms = new ArrayList<Map<String, Object>>();
        try {
            JsonNode root = om.readTree(cfg("v2.features").isEmpty() ? "{}" : cfg("v2.features"));
            for (JsonNode f : root.path("features")) {
                String key = f.path("key").asText("");
                String label = f.path("label").asText(key);
                String permKey = f.path("permKey").asText("");
                JsonNode d = f.path("defaults");
                if (d.isObject() && !permKey.isEmpty() && !"admin.".equals(permKey.startsWith("admin.") ? permKey : "")) {
                    Map<String, Object> m = new LinkedHashMap<String, Object>();
                    m.put("key", key);
                    m.put("label", label);
                    m.put("permKey", permKey);
                    m.put("user", d.path("user").asBoolean(false));
                    m.put("college_admin", d.path("college_admin").asBoolean(false));
                    m.put("leader", d.path("leader").asBoolean(false));
                    m.put("admin", d.path("admin").asBoolean(false));
                    perms.add(m);
                }
            }
        } catch (Exception ignore) { }
        out.put("features", perms);
        out.put("note", "完整角色权限矩阵可在后台「角色权限」「前台功能管理」页查看/编辑；data_scope 可经 set_config(rbac.data_scope) 调整");
        return out;
    }

    // ================= 新增：日志/对话/用量/算力 =================

    private Map<String, Object> listLoginLogs(Map<String, Object> a) {
        QueryWrapper<SysLoginLog> qw = new QueryWrapper<SysLoginLog>();
        String kw = str(a.get("keyword"));
        if (!kw.isEmpty()) qw.and(w -> w.like("username", kw).or().like("ip", kw));
        Integer success = argIntOrNull(a.get("success"));
        if (success != null) qw.eq("success", success);
        qw.orderByDesc("id");
        Page<SysLoginLog> p = loginLogMapper2.selectPage(new Page<SysLoginLog>(Math.max(1, (int) longOr(a.get("page"), 1)),
                (int) Math.min(PAGE_SIZE_CAP, Math.max(1, longOr(a.get("size"), 20)))), qw);
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (SysLoginLog x : p.getRecords()) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("id", x.getId());
            m.put("username", x.getUsername());
            m.put("nickname", x.getNickname());
            m.put("ip", x.getIp());
            m.put("method", x.getMethod());
            m.put("success", x.getSuccess());
            m.put("msg", x.getMsg());
            m.put("createTime", x.getCreateTime());
            out.add(m);
        }
        Map<String, Object> r = new LinkedHashMap<String, Object>();
        r.put("total", p.getTotal());
        r.put("page", p.getCurrent());
        r.put("records", out);
        return r;
    }

    private Map<String, Object> listConversations(Map<String, Object> a) {
        String kw = str(a.get("keyword"));
        int page = (int) Math.max(1, longOr(a.get("page"), 1));
        int size = (int) Math.min(PAGE_SIZE_CAP, Math.max(1, longOr(a.get("size"), 20)));
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<Object>();
        if (!kw.isEmpty()) { where.append(" AND (s.title LIKE ? OR u.username LIKE ? OR u.nickname LIKE ?)"); args.add("%" + kw + "%"); args.add("%" + kw + "%"); args.add("%" + kw + "%"); }
        Long total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM chat_session s LEFT JOIN sys_user u ON u.id = s.user_id" + where, Long.class, args.toArray());
        List<Object> q = new ArrayList<Object>(args);
        q.add(size); q.add((long) (page - 1) * size);
        List<Map<String, Object>> records = jdbcTemplate.queryForList(
                "SELECT s.id AS sessionId, s.title, u.username, u.nickname, a.name AS agentName,"
                        + " (SELECT COUNT(*) FROM chat_message m WHERE m.session_id = s.id) AS msgCount, s.created_at, s.updated_at"
                        + " FROM chat_session s LEFT JOIN sys_user u ON u.id = s.user_id LEFT JOIN agent a ON a.id = s.agent_id"
                        + where + " ORDER BY s.updated_at DESC, s.id DESC LIMIT ? OFFSET ?", q.toArray());
        Map<String, Object> r = new LinkedHashMap<String, Object>();
        r.put("total", total == null ? 0 : total);
        r.put("page", page);
        r.put("records", records);
        return r;
    }

    private List<Map<String, Object>> getConversation(Long sessionId) {
        return jdbcTemplate.queryForList(
                "SELECT id, sender, LEFT(content, 300) AS content, created_at FROM chat_message WHERE session_id=? ORDER BY id ASC LIMIT 100", sessionId);
    }

    private Map<String, Object> getUsageStats(String date) {
        String d = date == null || date.isEmpty() ? java.time.LocalDate.now().toString() : date;
        Map<String, Object> r = new LinkedHashMap<String, Object>();
        List<Map<String, Object>> tot = jdbcTemplate.queryForList(
                "SELECT coalesce(sum(requests),0) AS requests, coalesce(sum(prompt_tokens),0) AS promptTokens,"
                        + " coalesce(sum(completion_tokens),0) AS completionTokens, coalesce(sum(total_tokens),0) AS totalTokens,"
                        + " count(DISTINCT user_id) AS users FROM llm_usage_daily WHERE stat_date=?", d);
        r.put("date", d);
        r.put("total", tot.isEmpty() ? null : tot.get(0));
        r.put("topUsers", jdbcTemplate.queryForList(
                "SELECT d.user_id, u.username, u.nickname, sum(d.requests) AS requests, sum(d.total_tokens) AS totalTokens"
                        + " FROM llm_usage_daily d LEFT JOIN sys_user u ON u.id = d.user_id WHERE d.stat_date=?"
                        + " GROUP BY d.user_id, u.username, u.nickname ORDER BY totalTokens DESC LIMIT 10", d));
        return r;
    }

    private Map<String, Object> getGpuOverview() {
        Map<String, Object> r = new LinkedHashMap<String, Object>();
        r.put("gpuLatest", yitiMapper.gpuLatest());
        r.put("todayByModel", yitiMapper.todayByModel());
        return r;
    }

    // ================= 新增：客户端包 / 回收站 =================

    private Object manageClientBuilds(Map<String, Object> a, AuthCtx ctx) {
        String action = str(a.get("action")).isEmpty() ? "list" : str(a.get("action"));
        if ("list".equals(action)) {
            List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
            for (ClientBuild b : clientBuildMapper.selectList(new QueryWrapper<ClientBuild>().orderByDesc("id").last("limit 20"))) {
                Map<String, Object> m = new LinkedHashMap<String, Object>();
                m.put("id", b.getId());
                m.put("version", b.getVersion());
                m.put("platform", b.getPlatform());
                m.put("fileName", b.getFileName());
                m.put("status", b.getStatus());
                m.put("sortOrder", b.getSortOrder());
                m.put("fileSize", b.getFileSize());
                out.add(m);
            }
            return out;
        }
        Long id = argLong(a.get("id"));
        ClientBuild b = clientBuildMapper.selectById(id);
        if (b == null) throw new IllegalArgumentException("安装包不存在 #" + id);
        if ("set_status".equals(action)) {
            Integer status = argIntOrNull(a.get("status"));
            if (status == null || (status != 0 && status != 1)) throw new IllegalArgumentException("status 只能为 1上架 0下架");
            if (status == 0 && !Boolean.TRUE.equals(a.get("confirm"))) throw new IllegalArgumentException("下架安装包需确认（confirm=true）");
            ClientBuild patch = new ClientBuild();
            patch.setId(id);
            patch.setStatus(status);
            clientBuildMapper.updateById(patch);
            logOp(ctx, "client_build_status", "安装包 #" + id + " " + b.getVersion() + " → " + (status == 1 ? "上架" : "下架"));
            return "已" + (status == 1 ? "上架" : "下架") + "安装包 #" + id + " " + b.getVersion();
        }
        if ("set_sort".equals(action)) {
            Integer sortOrder = argIntOrNull(a.get("sortOrder"));
            if (sortOrder == null) throw new IllegalArgumentException("sortOrder 必填");
            ClientBuild patch = new ClientBuild();
            patch.setId(id);
            patch.setSortOrder(sortOrder);
            clientBuildMapper.updateById(patch);
            logOp(ctx, "client_build_sort", "安装包 #" + id + " " + b.getVersion() + " 排序→" + sortOrder);
            return "已更新安装包 #" + id + " 排序为 " + sortOrder;
        }
        throw new IllegalArgumentException("action 只支持 list / set_status / set_sort");
    }

    private Object manageRecycle(Map<String, Object> a, AuthCtx ctx) {
        String action = str(a.get("action")).isEmpty() ? "list" : str(a.get("action"));
        if ("list".equals(action)) {
            List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
            for (Agent x : agentMapper.selectList(new QueryWrapper<Agent>().eq("status", 0).orderByDesc("updated_at").last("limit 50"))) {
                Map<String, Object> m = new LinkedHashMap<String, Object>();
                m.put("id", x.getId());
                m.put("name", x.getName());
                m.put("status", x.getStatus());
                m.put("isBuilding", x.getIsBuilding());
                m.put("updatedAt", x.getUpdatedAt());
                out.add(m);
            }
            return out;
        }
        if ("restore".equals(action)) {
            Long id = argLong(a.get("id"));
            Agent x = agentMapper.selectById(id);
            if (x == null) throw new IllegalArgumentException("智能体不存在 #" + id);
            if (x.getStatus() != null && x.getStatus() == 1) return "智能体 #" + id + "「" + x.getName() + "」已是上架状态，无需恢复";
            Agent patch = new Agent();
            patch.setId(id);
            patch.setStatus(1);
            agentMapper.updateById(patch);
            logOp(ctx, "recycle_restore", "回收站恢复智能体 #" + id + "「" + x.getName() + "」→ 上架");
            return "已恢复智能体 #" + id + "「" + x.getName() + "」为上架";
        }
        if ("purge".equals(action)) {
            if (!Boolean.TRUE.equals(a.get("confirm"))) throw new IllegalArgumentException("彻底删除需确认（confirm=true）");
            Long id = argLong(a.get("id"));
            Agent x = agentMapper.selectById(id);
            if (x == null) throw new IllegalArgumentException("智能体不存在 #" + id);
            if (x.getStatus() == null || x.getStatus() != 0) throw new IllegalArgumentException("仅允许彻底删除「已下架」的智能体");
            agentTagMapper.delete(new QueryWrapper<AgentTag>().eq("agent_id", id));
            agentMapper.deleteById(id);
            logOp(ctx, "recycle_purge", "回收站彻底删除智能体 #" + id + "「" + x.getName() + "」");
            return "已彻底删除智能体 #" + id + "「" + x.getName() + "」（不可恢复）";
        }
        throw new IllegalArgumentException("action 只支持 list / restore / purge");
    }

    // ================= 新增：制度同步 / 质量 / 能力广场 / 企微 / 文件 / KB / 学院 / 功能开关 / 抓取 =================

    private String triggerOaSync(boolean confirm, AuthCtx ctx) {
        if (!confirm) throw new IllegalArgumentException("触发制度同步需确认（confirm=true）");
        Map<String, Object> r = oaSyncService.startAsync("ops-agent", ctx.userId);
        logOp(ctx, "trigger_oa_sync", "触发制度同步异步任务");
        return "已触发制度同步（异步执行，可用 get_oa_sync_status 查看进度）";
    }

    private Object manageSuggestions(Map<String, Object> a, AuthCtx ctx) {
        String action = str(a.get("action")).isEmpty() ? "list" : str(a.get("action"));
        if ("list".equals(action)) {
            QueryWrapper<AgentKbSuggestion> qw = new QueryWrapper<AgentKbSuggestion>();
            String status = str(a.get("status"));
            if (!status.isEmpty()) qw.eq("status", status);
            qw.orderByDesc("id").last("limit 20");
            List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
            for (AgentKbSuggestion x : suggestionMapper.selectList(qw)) {
                Map<String, Object> m = new LinkedHashMap<String, Object>();
                m.put("id", x.getId());
                m.put("agentId", x.getAgentId());
                m.put("question", x.getQuestion());
                m.put("status", x.getStatus());
                m.put("kbId", x.getKbId());
                m.put("createdAt", x.getCreatedAt());
                out.add(m);
            }
            return out;
        }
        if ("set_status".equals(action)) {
            Long id = argLong(a.get("id"));
            String status = str(a.get("newStatus"));
            if (status.isEmpty()) throw new IllegalArgumentException("newStatus 必填（如 pending / done）");
            AgentKbSuggestion x = suggestionMapper.selectById(id);
            if (x == null) throw new IllegalArgumentException("建议不存在 #" + id);
            x.setStatus(status);
            suggestionMapper.updateById(x);
            logOp(ctx, "suggestion_status", "运营建议 #" + id + " 状态→" + status);
            return "已将建议 #" + id + " 状态设为 " + status;
        }
        throw new IllegalArgumentException("action 只支持 list / set_status");
    }

    private Object manageCapTokens(Map<String, Object> a, AuthCtx ctx) {
        String action = str(a.get("action")).isEmpty() ? "list" : str(a.get("action"));
        if ("list".equals(action)) {
            List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
            for (CapToken t : capTokenMapper.selectList(new QueryWrapper<CapToken>().orderByDesc("id").last("limit 20"))) {
                Map<String, Object> m = new LinkedHashMap<String, Object>();
                m.put("id", t.getId());
                m.put("userCid", t.getUserCid());
                m.put("username", t.getUsername());
                m.put("tokenPrefix", t.getTokenPrefix());
                m.put("scopes", t.getScopes());
                m.put("expiresAt", t.getExpiresAt());
                m.put("revokedAt", t.getRevokedAt());
                m.put("lastUsedAt", t.getLastUsedAt());
                out.add(m);
            }
            return out;
        }
        if ("revoke".equals(action)) {
            if (!Boolean.TRUE.equals(a.get("confirm"))) throw new IllegalArgumentException("吊销令牌需确认（confirm=true）");
            String username = str(a.get("username"));
            if (username.isEmpty()) throw new IllegalArgumentException("username 必填（中台账号）");
            capTokenService.revokeToken(username);
            logOp(ctx, "cap_token_revoke", "吊销用户「" + username + "」的个人接入令牌（下次使用自动重建）");
            return "已吊销「" + username + "」的接入令牌；该用户下次访问接入页会自动生成新令牌";
        }
        throw new IllegalArgumentException("action 只支持 list / revoke");
    }

    private List<Map<String, Object>> listCapApplies(Map<String, Object> a) {
        QueryWrapper<CapApply> qw = new QueryWrapper<CapApply>();
        Integer status = argIntOrNull(a.get("status"));
        if (status != null) qw.eq("status", status);
        qw.orderByDesc("id").last("limit 20");
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (CapApply x : capApplyMapper.selectList(qw)) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("id", x.getId());
            try {
                m.put("payload", om.valueToTree(x));
            } catch (Exception ignore) { }
            out.add(m);
        }
        return out;
    }

    private Object manageWecom(Map<String, Object> a, AuthCtx ctx) {
        String action = str(a.get("action")).isEmpty() ? "list" : str(a.get("action"));
        if ("list".equals(action)) {
            List<WecomUserMap> all = wecomUserMapMapper.selectList(new QueryWrapper<WecomUserMap>().orderByDesc("created_at").last("limit 20"));
            List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
            for (WecomUserMap x : all) {
                Map<String, Object> m = new LinkedHashMap<String, Object>();
                m.put("wecomUserid", x.getUserid());
                m.put("wecomUserid", x.getUserid());
                m.put("username", x.getUsername());
                m.put("createdAt", x.getCreatedAt());
                out.add(m);
            }
            return out;
        }
        if ("unbind".equals(action)) {
            if (!Boolean.TRUE.equals(a.get("confirm"))) throw new IllegalArgumentException("解绑需确认（confirm=true）");
            String wecomUserid = str(a.get("wecomUserid"));
            if (wecomUserid.isEmpty()) throw new IllegalArgumentException("wecomUserid 必填（企微UserId）");
            WecomUserMap x = wecomUserMapMapper.selectById(wecomUserid);
            if (x == null) throw new IllegalArgumentException("企微映射不存在：" + wecomUserid);
            wecomUserMapMapper.deleteById(wecomUserid);
            logOp(ctx, "wecom_unbind", "解绑企微映射（" + x.getUserid() + " → " + x.getUsername() + "）");
            return "已解绑企微映射（" + x.getUserid() + " → " + x.getUsername() + "）";
        }
        throw new IllegalArgumentException("action 只支持 list / unbind");
    }

    private Object manageFiles(Map<String, Object> a, AuthCtx ctx) {
        String action = str(a.get("action")).isEmpty() ? "list" : str(a.get("action"));
        if ("list".equals(action)) {
            Page<SysFile> p = sysFileMapper.selectPage(new Page<SysFile>(Math.max(1, (int) longOr(a.get("page"), 1)),
                    (int) Math.min(PAGE_SIZE_CAP, Math.max(1, longOr(a.get("size"), 20)))), new QueryWrapper<SysFile>().orderByDesc("id"));
            List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
            for (SysFile x : p.getRecords()) {
                Map<String, Object> m = new LinkedHashMap<String, Object>();
                m.put("id", x.getId());
                m.put("originalName", x.getOriginalName());
                m.put("fileSize", x.getFileSize());
                m.put("mimeType", x.getMimeType());
                m.put("createdAt", x.getCreatedAt());
                out.add(m);
            }
            Map<String, Object> r = new LinkedHashMap<String, Object>();
            r.put("total", p.getTotal());
            r.put("records", out);
            return r;
        }
        if ("delete".equals(action)) {
            if (!Boolean.TRUE.equals(a.get("confirm"))) throw new IllegalArgumentException("删除文件需确认（confirm=true）");
            Long id = argLong(a.get("id"));
            SysFile x = sysFileMapper.selectById(id);
            if (x == null) throw new IllegalArgumentException("文件不存在 #" + id);
            try { new java.io.File(x.getFilePath()).delete(); } catch (Exception ignore) { }
            sysFileMapper.deleteById(id);
            logOp(ctx, "file_delete", "删除文件 #" + id + "「" + x.getOriginalName() + "」");
            return "已删除文件 #" + id + "「" + x.getOriginalName() + "」";
        }
        throw new IllegalArgumentException("action 只支持 list / delete");
    }

    private Map<String, Object> getKbDetail(Long kbId) {
        Kb k = kbMapper.selectById(kbId);
        if (k == null) throw new IllegalArgumentException("知识库不存在 #" + kbId);
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("id", k.getId());
        m.put("name", k.getName());
        m.put("description", k.getDescription());
        m.put("visibility", k.getVisibility());
        m.put("status", k.getStatus());
        m.put("fileCount", k.getFileCount());
        m.put("chunkCount", k.getChunkCount());
        m.put("qaCount", k.getQaCount());
        m.put("sizeBytes", k.getSizeBytes());
        m.put("ownerUserId", k.getOwnerUserId());
        List<Map<String, Object>> files = new ArrayList<Map<String, Object>>();
        for (KbFile f : kbFileMapper.selectList(new QueryWrapper<KbFile>().eq("kb_id", kbId).orderByDesc("id").last("limit 10"))) {
            Map<String, Object> fm = new LinkedHashMap<String, Object>();
            fm.put("id", f.getId());
            fm.put("name", f.getName());
            fm.put("status", f.getStatus());
            fm.put("chunkCount", f.getChunkCount());
            files.add(fm);
        }
        m.put("recentFiles", files);
        return m;
    }

    private String updateKb(Map<String, Object> a, AuthCtx ctx) {
        Long kbId = argLong(a.get("kbId"));
        Kb k = kbMapper.selectById(kbId);
        if (k == null) throw new IllegalArgumentException("知识库不存在 #" + kbId);
        List<String> changed = new ArrayList<String>();
        applyStr(a.get("name"), "name", k.getName(), k::setName, changed);
        applyStr(a.get("visibility"), "visibility", k.getVisibility(), k::setVisibility, changed);
        if (changed.isEmpty()) throw new IllegalArgumentException("没有提供任何要修改的字段（name / visibility）");
        kbMapper.updateById(k);
        logOp(ctx, "update_kb", "知识库 #" + kbId + "「" + k.getName() + "」：" + String.join(", ", changed));
        return "已更新知识库 #" + kbId + "：" + String.join(", ", changed);
    }

    private List<Map<String, Object>> listColleges() {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (SysCollege c : collegeMapper2.selectList(new QueryWrapper<SysCollege>().orderByAsc("sort"))) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("id", c.getId());
            m.put("code", c.getCode());
            m.put("name", c.getName());
            m.put("scopeAll", c.getScopeAll());
            out.add(m);
        }
        return out;
    }

    private String setFeatureEnabled(String key, boolean enabled, boolean confirm, AuthCtx ctx) throws com.fasterxml.jackson.core.JsonProcessingException {
        if (key.isEmpty()) throw new IllegalArgumentException("key 必填");
        if (!confirm) throw new IllegalArgumentException("修改前台功能开关需确认（confirm=true）");
        String raw = cfg("v2.features");
        if (raw.isEmpty()) throw new IllegalStateException("v2.features 配置为空");
        JsonNode root = om.readTree(raw);
        boolean hit = false;
        for (JsonNode f : root.path("features")) {
            if (key.equals(f.path("key").asText())) {
                ((ObjectNode) f).put("enabled", enabled);
                hit = true;
                break;
            }
        }
        if (!hit) throw new IllegalArgumentException("v2.features 中不存在功能 key：" + key);
        configService.updateByKey("v2.features", root.toString());
        logOp(ctx, "set_feature_enabled", "前台功能 " + key + " → " + (enabled ? "启用" : "停用"));
        return "已" + (enabled ? "启用" : "停用") + "前台功能 " + key + "（约 60 秒内热生效）";
    }

    private String runScraper(String target, boolean confirm, AuthCtx ctx) throws java.io.IOException {
        if (!confirm) throw new IllegalArgumentException("触发抓取任务需确认（confirm=true）");
        String script;
        String log;
        if ("employment".equals(target)) { script = "employment_scraper.py"; log = "/var/log/employment-scraper.log"; }
        else if ("industry".equals(target)) { script = "industry_scraper.py"; log = "/var/log/industry-scraper.log"; }
        else throw new IllegalArgumentException("target 只支持 employment / industry");
        ProcessBuilder pb = new ProcessBuilder("bash", "-lc",
                "cd /opt/gateway && nohup ./venv/bin/python " + script + " >> " + log + " 2>&1 &");
        pb.redirectErrorStream(true);
        pb.start();
        logOp(ctx, "run_scraper", "触发抓取任务 " + target);
        return "已触发 " + target + " 抓取任务（后台执行，日志写入 " + log + "）";
    }

    // ================= LLM 调用 =================

    private ObjectNode callLlm(List<ObjectNode> messages, boolean forbidTools) {
        String base = cfg("llm.base_url");
        String key = cfg("llm.api_key");
        String model = cfg("llm.model");
        if (base.isEmpty() || key.isEmpty() || model.isEmpty()) {
            throw new IllegalStateException("sys_config 缺少 llm.base_url / llm.api_key / llm.model 配置");
        }
        if (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        try {
            ObjectNode body = om.createObjectNode();
            body.put("model", model);
            body.put("temperature", 0.2);
            body.set("messages", om.valueToTree(messages));
            if (!forbidTools) {
                body.set("tools", toolsSchema());
                body.put("tool_choice", "auto");
            }
            byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
            HttpURLConnection conn = (HttpURLConnection) new URL(base + "/chat/completions").openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(180000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("Authorization", "Bearer " + key);
            OutputStream os = conn.getOutputStream();
            os.write(payload);
            os.flush();
            os.close();
            int code = conn.getResponseCode();
            InputStream is = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String resp = readAll(is);
            if (code >= 400) throw new IllegalStateException("上游 HTTP " + code);
            JsonNode root = om.readTree(resp);
            JsonNode msg = root.path("choices").path(0).path("message");
            if (msg.isMissingNode()) throw new IllegalStateException("上游返回缺少 choices.message");
            return (ObjectNode) msg;
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("LLM 请求失败：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }
    }

    private String readAll(InputStream is) throws java.io.IOException {
        if (is == null) return "";
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        is.close();
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    // ================= 工具 Schema =================

    private ArrayNode toolsSchema() {
        ArrayNode tools = om.createArrayNode();
        tool(tools, "platform_stats", "查询平台概况统计（智能体/模型/用户总数、在线数、今日消息数等）", obj());
        tool(tools, "search_platform", "按关键词跨智能体/模型/用户/知识库/敏感词搜索，每类最多5条", props(entry("q", "关键词")));
        tool(tools, "list_agents", "分页查询智能体列表。三种口径：上架(status=1且isBuilding=0，广场可见)、建设中(status=1且isBuilding=1，广场隐藏)、下架(status=0)", props(
                entry("keyword", "名称/描述关键词", "string"), entry("categoryId", "分类ID", "number"),
                entry("status", "1上架口径 0下架", "number"), entry("isBuilding", "1建设中（广场隐藏） 0正式上线", "number"),
                entry("page", "页码，默认1", "number"), entry("size", "每页条数，默认20", "number")));
        tool(tools, "get_agent", "查询单个智能体详情", props(entry("id", "智能体ID", "number")));
        tool(tools, "create_agent", "新增智能体（默认上架）", props(
                entry("name", "名称", "string"), entry("description", "描述", "string"),
                entry("categoryId", "分类ID（必填，可先 list_categories）", "number"),
                entry("icon", "图标名，默认 spark", "string"), entry("externalUrl", "外链地址", "string")),
                "name", "categoryId");
        tool(tools, "update_agent", "修改智能体字段（名称/描述/上下架/建设中/推荐/排序/分类）", props(
                entry("id", "智能体ID", "number"), entry("name", "新名称", "string"),
                entry("description", "新描述", "string"), entry("status", "1上架口径 0下架", "number"),
                entry("isBuilding", "1建设中（广场隐藏） 0正式上线", "number"),
                entry("isRecommended", "1推荐 0取消推荐", "number"), entry("sortOrder", "排序值，越小越靠前", "number"),
                entry("categoryId", "分类ID", "number"), entry("suggest", "推荐语", "string"),
                entry("externalUrl", "外链地址", "string")),
                "id");
        tool(tools, "delete_agent", "删除智能体（需管理员确认后 confirm=true）", props(
                entry("id", "智能体ID", "number"), entry("confirm", "管理员明确确认后传 true", "boolean")), "id");
        tool(tools, "list_models", "分页查询模型列表", props(
                entry("keyword", "名称/供应商关键词", "string"), entry("page", "页码", "number"), entry("size", "每页条数", "number")));
        tool(tools, "create_model", "新增模型", props(
                entry("name", "模型名", "string"), entry("provider", "供应商", "string"),
                entry("type", "类型，默认 general", "string"), entry("description", "描述", "string")),
                "name", "provider");
        tool(tools, "update_model", "修改模型（名称/供应商/描述/启停/排序）", props(
                entry("id", "模型ID", "number"), entry("name", "名称", "string"), entry("provider", "供应商", "string"),
                entry("description", "描述", "string"), entry("status", "1启用 0停用", "number"),
                entry("sortOrder", "排序值", "number")), "id");
        tool(tools, "delete_model", "删除模型（需确认）", props(
                entry("id", "模型ID", "number"), entry("confirm", "确认后 true", "boolean")), "id");
        tool(tools, "list_categories", "查询智能体分类列表（含各分类智能体数）", obj());
        tool(tools, "create_category", "新增分类", props(entry("name", "分类名", "string"), entry("icon", "图标名", "string")), "name");
        tool(tools, "update_category", "修改分类（名称/排序/状态）", props(
                entry("id", "分类ID", "number"), entry("name", "名称", "string"),
                entry("sortOrder", "排序值", "number"), entry("status", "1启用 0停用", "number")), "id");
        tool(tools, "delete_category", "删除空分类（有智能体时拒绝；需确认）", props(
                entry("id", "分类ID", "number"), entry("confirm", "确认后 true", "boolean")), "id");
        tool(tools, "list_users", "分页查询用户（不含密码）", props(
                entry("keyword", "用户名/昵称/邮箱关键词", "string"), entry("role", "user/college_admin/leader/admin", "string"),
                entry("page", "页码", "number"), entry("size", "每页条数", "number")));
        tool(tools, "update_user", "修改用户（角色/状态/昵称/学院）；停用需确认；不能操作当前管理员自己", props(
                entry("id", "用户ID", "number"), entry("role", "user/college_admin/leader/admin", "string"),
                entry("status", "1正常 0停用", "number"), entry("nickname", "昵称", "string"),
                entry("collegeId", "学院ID", "number"), entry("confirm", "停用时的确认标记", "boolean")), "id");
        tool(tools, "reset_user_password", "重置用户密码并返回临时密码", props(entry("userId", "用户ID", "number")), "userId");
        tool(tools, "set_user_perm", "给用户加授/剥夺单项功能权限（如 dev.entry、insight.export）", props(
                entry("userId", "用户ID", "number"), entry("permKey", "权限键", "string"),
                entry("granted", "true加授 false剥夺", "boolean")), "userId", "permKey", "granted");
        tool(tools, "get_config", "读取系统配置值（敏感键自动脱敏）", props(entry("key", "配置键，如 llm.quota、rbac.data_scope、v2.features", "string")), "key");
        tool(tools, "set_config", "修改系统配置（需确认；用于功能开关、数据范围、每日额度等）", props(
                entry("key", "配置键", "string"), entry("value", "新值（完整 JSON/文本）", "string"),
                entry("confirm", "确认后 true", "boolean")), "key", "value");
        tool(tools, "list_sensitive_words", "查询敏感词（最多50条）", obj());
        tool(tools, "add_sensitive_word", "新增敏感词", props(
                entry("word", "敏感词", "string"), entry("category", "分类（可选）", "string")), "word");
        tool(tools, "set_sensitive_word_enabled", "启用/停用敏感词", props(
                entry("id", "敏感词ID", "number"), entry("enabled", "true启用 false停用", "boolean")), "id", "enabled");
        tool(tools, "delete_sensitive_word", "删除敏感词（需确认）", props(
                entry("id", "敏感词ID", "number"), entry("confirm", "确认后 true", "boolean")), "id");
        tool(tools, "list_kbs", "查询知识库列表（含审核状态）", obj());
        tool(tools, "audit_kb", "知识库审核：通过或驳回", props(
                entry("kbId", "知识库ID", "number"), entry("approve", "true通过 false驳回", "boolean")), "kbId", "approve");
        tool(tools, "list_feedback", "分页查询意见反馈", props(
                entry("status", "0未处理 1已处理", "number"), entry("q", "内容/联系方式关键词", "string"), entry("page", "页码", "number")));
        tool(tools, "set_feedback_status", "标记反馈处理状态", props(
                entry("id", "反馈ID", "number"), entry("status", "0未处理 1已处理", "number")), "id", "status");
        tool(tools, "list_operation_logs", "分页查询操作日志", props(
                entry("keyword", "操作/用户名/参数关键词", "string"), entry("page", "页码", "number"), entry("size", "每页条数", "number")));
        tool(tools, "get_health", "服务健康探测：大模型/嵌入/重排/文档解析/就业数仓/MCP 网关 TCP 可达性与延迟", obj());
        tool(tools, "get_llm_config", "查看大模型配置摘要（base_url/模型/上下文/供应商清单/每日额度；密钥脱敏）", obj());
        tool(tools, "list_configs", "按前缀批量浏览系统配置（敏感键自动脱敏）", props(entry("prefix", "配置键前缀，如 llm. / v2. / kb.", "string")), "prefix");
        tool(tools, "get_role_matrix", "查看四角色功能权限矩阵与数据范围（rbac.data_scope）", obj());
        tool(tools, "list_login_logs", "分页查询登录日志", props(
                entry("keyword", "用户名/IP 关键词", "string"), entry("success", "1成功 0失败", "number"),
                entry("page", "页码", "number"), entry("size", "每页条数", "number")));
        tool(tools, "list_conversations", "分页查询对话会话（只读）", props(
                entry("keyword", "标题/用户名关键词", "string"), entry("page", "页码", "number"), entry("size", "每页条数", "number")));
        tool(tools, "get_conversation", "查看某会话的消息流（只读，最多100条）", props(entry("sessionId", "会话ID", "number")), "sessionId");
        tool(tools, "get_usage_stats", "按日期查对话 token 用量统计（总消耗+TOP10 用户）", props(entry("date", "日期 YYYY-MM-DD，默认今天", "string")));
        tool(tools, "get_gpu_overview", "查看一体机 GPU 最新指标与今日各模型调用量", obj());
        tool(tools, "manage_client_builds", "客户端安装包管理：list 列表 / set_status 上下架 / set_sort 排序", props(
                entry("action", "list / set_status / set_sort", "string"), entry("id", "安装包ID", "number"),
                entry("status", "1上架 0下架", "number"), entry("sortOrder", "排序值", "number"),
                entry("confirm", "下架时需确认", "boolean")), "action");
        tool(tools, "manage_recycle", "回收站：list 列已下架智能体 / restore 恢复上架 / purge 彻底删除", props(
                entry("action", "list / restore / purge", "string"), entry("id", "智能体ID", "number"),
                entry("confirm", "purge 时需确认", "boolean")), "action");
        tool(tools, "get_oa_sync_status", "查看制度同步任务状态（开关/周期/上次运行/下次运行）", obj());
        tool(tools, "trigger_oa_sync", "手动触发制度同步（异步；需确认）", props(entry("confirm", "确认后 true", "boolean")), "confirm");
        tool(tools, "manage_suggestions", "运营质量·智能体补全建议：list 列表 / set_status 改状态", props(
                entry("action", "list / set_status", "string"), entry("status", "按状态筛选", "string"),
                entry("page", "页码", "number"), entry("id", "建议ID", "number"),
                entry("newStatus", "新状态（如 pending/done）", "string")), "action");
        tool(tools, "manage_cap_tokens", "能力广场个人接入令牌：list 列表（脱敏）/ revoke 吊销（需确认，用户下次使用自动重建）", props(
                entry("action", "list / revoke", "string"), entry("username", "中台账号（吊销必填）", "string"),
                entry("confirm", "吊销时需确认", "boolean")), "action");
        tool(tools, "list_cap_applies", "查看能力/插件开通申请记录", props(entry("status", "按状态筛选", "number")));
        tool(tools, "manage_wecom", "企微账号映射：list 列表 / unbind 解绑（需确认）", props(
                entry("action", "list / unbind", "string"), entry("wecomUserid", "企微UserId（解绑必填）", "string"),
                entry("confirm", "解绑时需确认", "boolean")), "action");
        tool(tools, "manage_files", "平台文件管理：list 列表 / delete 删除（需确认）", props(
                entry("action", "list / delete", "string"), entry("page", "页码", "number"),
                entry("id", "文件ID", "number"), entry("confirm", "删除时需确认", "boolean")), "action");
        tool(tools, "get_kb_detail", "查看知识库详情（文件数/知识块/近期文件）", props(entry("kbId", "知识库ID", "number")), "kbId");
        tool(tools, "update_kb", "修改知识库名称/可见范围（改可见范围需确认）", props(
                entry("kbId", "知识库ID", "number"), entry("name", "名称", "string"),
                entry("visibility", "private/dept/public", "string"), entry("confirm", "确认标记", "boolean")), "kbId");
        tool(tools, "list_colleges", "查看学院清单（含ID/编码/范围）", obj());
        tool(tools, "set_feature_enabled", "启用/停用前台功能（约60秒热生效；需确认）", props(
                entry("key", "功能键（见 get_role_matrix 的 key 列）", "string"), entry("enabled", "true启用 false停用", "boolean"),
                entry("confirm", "确认后 true", "boolean")), "key", "enabled");
        tool(tools, "run_scraper", "手动触发数据抓取任务（employment 就业 / industry 行业资讯；需确认）", props(
                entry("target", "employment / industry", "string"), entry("confirm", "确认后 true", "boolean")), "target");
        return tools;
    }

    private ObjectNode obj() { return om.createObjectNode(); }

    private ObjectNode props(ObjectNode... entries) {
        ObjectNode props = obj();
        for (ObjectNode e : entries) {
            if (!e.has("paramName")) continue;
            String pn = e.get("paramName").asText();
            String type = e.has("paramType") ? e.get("paramType").asText() : "string";
            String desc = e.has("description") ? e.get("description").asText() : "";
            ObjectNode p = props.putObject(pn);
            p.put("type", type);
            p.put("description", desc);
        }
        return props;
    }

    private ObjectNode entry(String name, String desc) { return entry(name, desc, "string"); }

    private ObjectNode entry(String name, String desc, String type) {
        ObjectNode n = obj();
        n.put("paramName", name);
        n.put("paramType", type);
        n.put("description", desc);
        return n;
    }

    private void tool(ArrayNode tools, String name, String desc, ObjectNode props, String... required) {
        ObjectNode fn = tools.addObject();
        fn.put("type", "function");
        ObjectNode f = fn.putObject("function");
        f.put("name", name);
        f.put("description", desc);
        ObjectNode params = f.putObject("parameters");
        params.put("type", "object");
        if (props.size() > 0) params.set("properties", props); else params.set("properties", obj());
        ArrayNode req = params.putArray("required");
        for (String r : required) req.add(r);
    }

    // ================= 杂项 =================

    private ObjectNode msgNode(String role, String content, ArrayNode toolCalls) {
        ObjectNode n = om.createObjectNode();
        n.put("role", role);
        n.put("content", content == null ? "" : content);
        if (toolCalls != null) n.set("tool_calls", toolCalls);
        return n;
    }

    private Map<String, Object> parseArgs(String json) {
        try {
            JsonNode n = om.readTree(json == null || json.isEmpty() ? "{}" : json);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            Iterator<Map.Entry<String, JsonNode>> it = n.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> e = it.next();
                JsonNode v = e.getValue();
                if (v.isBoolean()) out.put(e.getKey(), v.asBoolean());
                else if (v.isNumber()) out.put(e.getKey(), v.numberValue());
                else out.put(e.getKey(), v.asText(""));
            }
            return out;
        } catch (Exception e) {
            throw new IllegalArgumentException("工具参数不是合法 JSON：" + json);
        }
    }

    private ObjectNode okNode(Object data) {
        ObjectNode n = om.createObjectNode();
        n.put("ok", true);
        n.set("data", om.valueToTree(data == null ? "" : data));
        return n;
    }

    private ObjectNode errNode(String message) {
        ObjectNode n = om.createObjectNode();
        n.put("ok", false);
        n.put("error", message);
        return n;
    }

    private String truncate(String s) {
        if (s == null) return "";
        return s.length() <= MAX_TOOL_RESULT_CHARS ? s : s.substring(0, MAX_TOOL_RESULT_CHARS) + "…(截断)";
    }

    private Object summarizeArgs(String tool, Map<String, Object> args) {
        Map<String, Object> copy = new LinkedHashMap<String, Object>(args);
        if ("set_config".equals(tool) && copy.containsKey("value")) {
            Object v = copy.get("value");
            copy.put("value", "<长度" + String.valueOf(v).length() + ">");
        }
        return copy;
    }

    private void logOp(AuthCtx ctx, String tool, String detail) {
        try {
            SysOperationLog l = new SysOperationLog();
            l.setUsername(ctx.username);
            l.setOperation("运营智能体 · " + tool);
            l.setMethod("OPS-AGENT");
            l.setParams(detail);
            l.setCreateTime(LocalDateTime.now());
            opLogService.save(l);
        } catch (Exception ignore) { }
    }

    private String cfg(String key) {
        try {
            SysConfig c = configService.getByKey(key);
            return c == null || c.getConfigValue() == null ? "" : c.getConfigValue().trim();
        } catch (Exception e) {
            return "";
        }
    }

    private String usernameOf(Authentication auth) {
        try {
            Long uid = userIdOf(auth);
            SysUser u = userMapper.selectById(uid);
            if (u != null && u.getUsername() != null) return u.getUsername();
        } catch (Exception ignore) { }
        return auth == null || auth.getPrincipal() == null ? "" : String.valueOf(auth.getPrincipal());
    }

    private Long userIdOf(Authentication auth) {
        if (auth == null || auth.getPrincipal() == null) return null;
        try { return Long.parseLong(String.valueOf(auth.getPrincipal())); } catch (NumberFormatException e) { return null; }
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o).trim(); }

    private static Long argLong(Object o) {
        Long v = argLongOrNull(o);
        if (v == null) throw new IllegalArgumentException("缺少必填的数字参数");
        return v;
    }

    private static Long argLongOrNull(Object o) {
        if (o == null) return null;
        try { return Long.parseLong(String.valueOf(o).trim()); } catch (NumberFormatException e) { return null; }
    }

    private static Integer argIntOrNull(Object o) {
        Long v = argLongOrNull(o);
        return v == null ? null : v.intValue();
    }

    private static boolean boolOrInt(Object o) {
        if (o instanceof Boolean) return (Boolean) o;
        Integer i = argIntOrNull(o);
        return i != null && i == 1;
    }

    private static long longOr(Object o, long def) {
        Long v = argLongOrNull(o);
        return v == null ? def : v;
    }

    private interface StrSetter { void set(String v); }
    private interface IntSetter { void set(Integer v); }

    private void applyStr(Object nu, String label, String old, StrSetter setter, List<String> changed) {
        String v = str(nu);
        if (!v.isEmpty() && !v.equals(old == null ? "" : old)) { setter.set(v); changed.add(label + "→" + v); }
    }

    private void applyInt(Object nu, String label, Integer old, IntSetter setter, List<String> changed) {
        Integer v = argIntOrNull(nu);
        if (v != null && !v.equals(old)) { setter.set(v); changed.add(label + "→" + v); }
    }

    private static class AuthCtx {
        final String username;
        final Long userId;
        AuthCtx(String username, Long userId) { this.username = username; this.userId = userId; }
    }
}
