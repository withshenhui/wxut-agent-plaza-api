package com.wxut.agentplaza.controller;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.wxut.agentplaza.common.Result;
import com.wxut.agentplaza.entity.Kb;
import com.wxut.agentplaza.entity.KbChunk;
import com.wxut.agentplaza.entity.KbFile;
import com.wxut.agentplaza.entity.OaSyncDoc;
import com.wxut.agentplaza.entity.SysUser;
import com.wxut.agentplaza.mapper.KbChunkMapper;
import com.wxut.agentplaza.mapper.KbFileMapper;
import com.wxut.agentplaza.mapper.KbMapper;
import com.wxut.agentplaza.mapper.OaSyncDocMapper;
import com.wxut.agentplaza.mapper.SysUserMapper;
import com.wxut.agentplaza.service.PermissionService;
import com.wxut.agentplaza.service.SysConfigService;
import com.wxut.agentplaza.service.kb.KbPipelineService;
import com.wxut.agentplaza.service.kb.KbSearchService;
import com.wxut.agentplaza.service.kb.VectorCache;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Knowledge base center APIs. JWT-protected except inter-service search (X-Kb-Token). */
@RestController
@RequestMapping("/api/v1/kb")
public class KbController {

    private static final String STORE_ROOT = "/app/aicenter-kb";
    private static final long MAX_FILE = 50L * 1024 * 1024;

    private final KbMapper kbMapper;
    private final KbFileMapper fileMapper;
    private final KbChunkMapper chunkMapper;
    private final SysUserMapper userMapper;
    private final KbPipelineService pipeline;
    private final KbSearchService searchService;
    private final SysConfigService configService;
    private final PermissionService permissionService;
    private final OaSyncDocMapper oaSyncDocMapper;

    /** 共享知识库维护权限（配置于 v2.features 权限点 kb.manage，角色默认 + 个人授权） */
    private static final String KB_MANAGE_PERM = "kb.manage";

    public KbController(KbMapper kbMapper, KbFileMapper fileMapper, KbChunkMapper chunkMapper,
                        SysUserMapper userMapper, KbPipelineService pipeline,
                        KbSearchService searchService, SysConfigService configService,
                        PermissionService permissionService, OaSyncDocMapper oaSyncDocMapper) {
        this.kbMapper = kbMapper; this.fileMapper = fileMapper;
        this.chunkMapper = chunkMapper; this.userMapper = userMapper;
        this.pipeline = pipeline; this.searchService = searchService;
        this.configService = configService;
        this.permissionService = permissionService;
        this.oaSyncDocMapper = oaSyncDocMapper;
    }

    /** 由 OA 制度同步自动抓取入库的 kb_file（前端静默处理：不显示处理过程与全局完成提示） */
    private java.util.Set<Long> oaSyncedFileIds() {
        return oaSyncedAtByFileId().keySet();
    }

    /** OA 台账中每个 kb_file 的实际入库时间（同步完成时间）；同名覆盖也会刷新为本次覆盖后的完成时间 */
    private Map<Long, java.time.LocalDateTime> oaSyncedAtByFileId() {
        Map<Long, java.time.LocalDateTime> out = new HashMap<Long, java.time.LocalDateTime>();
        try {
            for (OaSyncDoc d : oaSyncDocMapper.selectList(new QueryWrapper<OaSyncDoc>().isNotNull("kb_file_id"))) {
                if (d.getKbFileId() == null) continue;
                java.time.LocalDateTime t = d.getSyncedAt();
                if (t == null) t = d.getUpdatedAt();
                if (t == null) t = d.getCreatedAt();
                java.time.LocalDateTime old = out.get(d.getKbFileId());
                if (!out.containsKey(d.getKbFileId()) || (t != null && (old == null || t.isAfter(old)))) {
                    out.put(d.getKbFileId(), t);
                }
            }
        } catch (Exception ignore) {}
        return out;
    }

    // ================= helpers =================

    private SysUser userOf(Authentication auth) {
        return auth == null ? null : userMapper.selectById((Long) auth.getPrincipal());
    }

    /** 共享知识库维护权限：由权限点 kb.manage 控制（默认仅平台管理员，可在「前台功能管理/角色权限/用户管理」配置）。 */
    private boolean canManage(SysUser u) {
        return u != null && permissionService.has(u.getId(), KB_MANAGE_PERM);
    }

    /** 读权限：public=登录可读；dept=本部门可读（具备 kb.manage 可跨部门治理）；private=仅创建人；未知可见范围拒绝。 */
    private boolean canRead(Kb kb, SysUser u, Authentication auth) {
        if (kb == null || u == null) return false;
        if (kb.getOwnerUserId() != null && kb.getOwnerUserId().equals(u.getId())) return true;
        if ("public".equals(kb.getVisibility())) return true;
        if ("dept".equals(kb.getVisibility())) {
            return canManage(u) || (kb.getDeptId() != null && kb.getDeptId().equals(u.getCollegeId()));
        }
        return false;
    }

    /** 写权限：个人库仅本人；公开库/部门库一律只认 kb.manage 权限（创建人也不再例外，防普通用户修改/添加/删除公开库内容）。 */
    private boolean canWrite(Kb kb, SysUser u, Authentication auth) {
        if (kb == null || u == null) return false;
        if ("public".equals(kb.getVisibility()) || "dept".equals(kb.getVisibility())) return canManage(u);
        return kb.getOwnerUserId() != null && kb.getOwnerUserId().equals(u.getId());
    }

    private String serviceToken() {
        try {
            String v = configService.getByKey("kb.service_token").getConfigValue();
            if (v != null && !v.isEmpty()) return v;
        } catch (Exception ignore) {}
        return "";
    }

    /** 上传大小上限（字节）：读 sys_config upload_max_size(MB)；缺省回退内置 50MB */
    private long uploadMaxBytes() {
        try {
            String v = configService.getByKey("upload_max_size").getConfigValue();
            if (v != null && !v.trim().isEmpty()) {
                long mb = Long.parseLong(v.trim());
                if (mb > 0) return mb * 1024 * 1024;
            }
        } catch (Exception ignore) { }
        return MAX_FILE;
    }

    /** 单库容量上限（字节）：按可见范围读 kb.max_size_mb.<visibility>，缺省回退 kb.max_size_mb，再回退 500MB */
    private long kbMaxBytes(Kb kb) {
        Long mb = cfgMb("kb.max_size_mb." + (kb == null ? "" : kb.getVisibility()));
        if (mb == null) mb = cfgMb("kb.max_size_mb");
        if (mb == null) mb = 500L;
        return mb * 1024 * 1024;
    }

    private Long cfgMb(String key) {
        try {
            String v = configService.getByKey(key).getConfigValue();
            if (v != null && !v.trim().isEmpty()) { long mb = Long.parseLong(v.trim()); if (mb > 0) return mb; }
        } catch (Exception ignore) { }
        return null;
    }

    // ================= kb CRUD =================

    @GetMapping("/list")
    public Result<List<Map<String, Object>>> list(@RequestParam String tab, Authentication auth) {
        SysUser u = userOf(auth);
        if (u == null) return Result.error(401, "未登录");
        QueryWrapper<Kb> w = new QueryWrapper<Kb>();
        if ("mine".equals(tab)) {
            w.eq("owner_user_id", u.getId());
        } else if ("dept".equals(tab)) {
            w.eq("visibility", "dept")
             .eq("dept_id", u.getCollegeId() == null ? -1 : u.getCollegeId());
        } else {
            w.eq("visibility", "public").eq("status", "ok");
        }
        w.orderByDesc("updated_at");
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (Kb kb : kbMapper.selectList(w)) {
            out.add(kbSummary(kb, u, auth));
        }
        return Result.success(out);
    }

    private Map<String, Object> kbSummary(Kb kb, SysUser u, Authentication auth) {
        Map<String, Object> m = new HashMap<String, Object>();
        m.put("id", kb.getId());
        m.put("name", kb.getName());
        m.put("description", kb.getDescription());
        m.put("visibility", kb.getVisibility());
        m.put("status", kb.getStatus());
        m.put("fileCount", kb.getFileCount());
        m.put("chunkCount", kb.getChunkCount());
        m.put("qaCount", kb.getQaCount());
        m.put("sizeBytes", kb.getSizeBytes());
        m.put("canWrite", canWrite(kb, u, auth));
        return m;
    }

    @PostMapping
    public Result<Long> create(@RequestBody Map<String, String> body, Authentication auth) {
        SysUser u = userOf(auth);
        if (u == null) return Result.error(401, "未登录");
        String name = body.get("name") == null ? "" : body.get("name").trim();
        String visibility = body.get("visibility");
        if (name.isEmpty()) return Result.error(400, "库名称不能为空");
        if (!"private".equals(visibility) && !"dept".equals(visibility) && !"public".equals(visibility)) {
            return Result.error(400, "可见范围非法");
        }
        // 公开库/部门库受权限点 kb.manage 控制（部门库单个部门内全员可读，未授权用户不得投放共享内容）
        if (!"private".equals(visibility) && !canManage(u)) {
            return Result.error(403, "无创建共享库权限（需「知识库管理」权限）");
        }
        if ("dept".equals(visibility) && u.getCollegeId() == null) {
            return Result.error(400, "当前账号无学院归属，无法创建部门库");
        }
        Kb kb = new Kb();
        kb.setName(name);
        kb.setDescription(body.get("description") == null ? "" : body.get("description"));
        kb.setOwnerUserId(u.getId());
        kb.setVisibility(visibility);
        if ("dept".equals(visibility)) kb.setDeptId(u.getCollegeId());
        kb.setStatus("public".equals(visibility) ? "pending" : "ok");
        kb.setFileCount(0); kb.setChunkCount(0); kb.setQaCount(0); kb.setSizeBytes(0L);
        kbMapper.insert(kb);
        return Result.success(kb.getId());
    }

    // ================= files =================

    @PostMapping("/{kbId}/files")
    public Result<Long> upload(@PathVariable Long kbId, @RequestParam("file") MultipartFile file,
                               Authentication auth) throws Exception {
        SysUser u = userOf(auth);
        if (u == null) return Result.error(401, "未登录");
        Kb kb = kbMapper.selectById(kbId);
        if (kb == null) return Result.error(404, "知识库不存在");
        if (!canWrite(kb, u, auth)) return Result.error(403, "无上传权限");

        String name = file.getOriginalFilename() == null ? "untitled" : file.getOriginalFilename();
        String ext = name.contains(".") ? name.substring(name.lastIndexOf('.') + 1).toLowerCase() : "";
        if (!"pdf".equals(ext) && !"docx".equals(ext) && !"txt".equals(ext) && !"md".equals(ext)) {
            return Result.error(400, "仅支持 PDF/DOCX/TXT/MD");
        }
        long maxBytes = uploadMaxBytes();
        if (maxBytes > 0 && file.getSize() > maxBytes) return Result.error(413, "文件超过上传大小上限（" + (maxBytes / 1024 / 1024) + " MB）");
        long maxKb = kbMaxBytes(kb);
        if ((kb.getSizeBytes() == null ? 0 : kb.getSizeBytes()) + file.getSize() > maxKb) {
            return Result.error(400, "库容量已达上限（" + (maxKb / 1024 / 1024) + " MB）");
        }

        KbFile f = new KbFile();
        f.setKbId(kbId);
        f.setName(name);
        f.setExt(ext);
        f.setSizeBytes(file.getSize());
        f.setStatus("pending");
        f.setStage("upload");
        f.setChunkCount(0); f.setQaCount(0);
        f.setUploadedBy(u.getId());
        fileMapper.insert(f);

        Path dir = Paths.get(STORE_ROOT, String.valueOf(kbId));
        Files.createDirectories(dir);
        Path target = dir.resolve(f.getId() + "." + ext);
        try (java.io.InputStream in = file.getInputStream()) {
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        }
        f.setPath(target.toString());
        fileMapper.updateById(f);

        kb.setFileCount((kb.getFileCount() == null ? 0 : kb.getFileCount()) + 1);
        kb.setSizeBytes((kb.getSizeBytes() == null ? 0 : kb.getSizeBytes()) + file.getSize());
        kbMapper.updateById(kb);

        pipeline.enqueue(f.getId());
        return Result.success(f.getId());
    }

    /** XixiBuddy 目录（服务令牌）：① 无参=全部分类库目录（含文件清单与问答数）
     *  ② kbId+doc=指定制度的完整问答 —— XixiBuddy 作为中台上层应用统一从中台取知识 */
    @GetMapping("/public-catalog")
    public Result<Map<String, Object>> publicCatalog(
            @RequestHeader(value = "X-Kb-Token", required = false) String kbToken,
            @RequestParam(value = "kbId", required = false) Long kbId,
            @RequestParam(value = "doc", required = false) String doc) {
        String expected = serviceToken();
        if (expected == null || expected.isEmpty() || !expected.equals(kbToken)) {
            return Result.error(403, "服务令牌无效");
        }
        if (kbId != null && doc != null && !doc.trim().isEmpty()) {
            // 指定制度文档的完整问答
            String dn = doc.trim().toLowerCase();
            KbFile target = null;
            for (KbFile f : fileMapper.selectList(new QueryWrapper<KbFile>().eq("kb_id", kbId))) {
                String fn = f.getName() == null ? "" : f.getName().toLowerCase();
                if (fn.equals(dn) || fn.contains(dn) || dn.contains(stripExt(fn))) { target = f; break; }
            }
            if (target == null) return Result.error(404, "未找到制度文档：" + doc);
            List<Map<String, Object>> qas = new ArrayList<Map<String, Object>>();
            for (KbChunk c : chunkMapper.selectList(new QueryWrapper<KbChunk>()
                    .eq("file_id", target.getId()).eq("chunk_type", "qa").orderByAsc("seq").last("LIMIT 60"))) {
                String q = c.getQaQuestion() == null ? "" : c.getQaQuestion();
                String content = c.getContent() == null ? "" : c.getContent();
                String a = content.startsWith(q) && content.length() > q.length()
                        ? content.substring(q.length()).trim() : content;
                Map<String, Object> m = new HashMap<String, Object>();
                m.put("q", q); m.put("a", a);
                qas.add(m);
            }
            Map<String, Object> out = new HashMap<String, Object>();
            out.put("doc", stripExt(target.getName()));
            out.put("qaCount", qas.size());
            out.put("qa", qas);
            return Result.success(out);
        }
        // 目录：分类库 + 文件清单
        List<Map<String, Object>> cats = new ArrayList<Map<String, Object>>();
        for (Kb kb : kbMapper.selectList(new QueryWrapper<Kb>().eq("xixi_visible", 1).orderByAsc("id"))) {
            List<Map<String, Object>> docs = new ArrayList<Map<String, Object>>();
            for (KbFile f : fileMapper.selectList(new QueryWrapper<KbFile>().eq("kb_id", kb.getId()))) {
                Map<String, Object> fm = new HashMap<String, Object>();
                fm.put("name", stripExt(f.getName()));
                fm.put("qaCount", f.getQaCount() == null ? 0 : f.getQaCount());
                fm.put("status", f.getStatus());
                docs.add(fm);
            }
            Map<String, Object> cm = new HashMap<String, Object>();
            cm.put("kbId", kb.getId());
            cm.put("name", kb.getName());
            cm.put("docCount", docs.size());
            cm.put("qaCount", kb.getQaCount() == null ? 0 : kb.getQaCount());
            cm.put("docs", docs);
            cats.add(cm);
        }
        Map<String, Object> out = new HashMap<String, Object>();
        out.put("categories", cats);
        return Result.success(out);
    }

    private static String stripExt(String name) {
        if (name == null) return "";
        return name.replaceAll("\\.(txt|md|docx|pdf|DOCX|PDF|TXT|MD)$", "");
    }

    /** 我可见各库中处理中的文件（异步处理追踪：前端跨页面轮询 + 完成提示） */
    @GetMapping("/processing")
    public Result<List<Map<String, Object>>> processing(Authentication auth) {
        SysUser u = userOf(auth);
        if (u == null) return Result.error(401, "未登录");
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        java.util.Set<Long> synced = oaSyncedFileIds();
        for (Kb kb : kbMapper.selectList(new QueryWrapper<Kb>())) {
            if (!canRead(kb, u, auth)) continue;
            for (KbFile f : fileMapper.selectList(new QueryWrapper<KbFile>()
                    .eq("kb_id", kb.getId()).in("status", "pending", "processing"))) {
                if (synced.contains(f.getId())) continue;
                Map<String, Object> m = new HashMap<String, Object>();
                m.put("kbId", kb.getId());
                m.put("kbName", kb.getName());
                m.put("fileId", f.getId());
                m.put("name", f.getName());
                m.put("status", f.getStatus());
                m.put("stage", f.getStage());
                out.add(m);
            }
        }
        return Result.success(out);
    }

    @GetMapping("/{kbId}/files")
    public Result<List<Map<String, Object>>> files(@PathVariable Long kbId, Authentication auth) {
        SysUser u = userOf(auth);
        if (u == null) return Result.error(401, "未登录");
        Kb kb = kbMapper.selectById(kbId);
        if (kb == null || !canRead(kb, u, auth)) return Result.error(403, "无权访问");
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        Map<Long, java.time.LocalDateTime> syncedAt = oaSyncedAtByFileId();
        java.time.format.DateTimeFormatter tf = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
        for (KbFile f : fileMapper.selectList(new QueryWrapper<KbFile>()
                .eq("kb_id", kbId).orderByDesc("created_at"))) {
            Map<String, Object> m = new HashMap<String, Object>();
            boolean oaSync = syncedAt.containsKey(f.getId());
            m.put("oaSync", oaSync);
            m.put("id", f.getId());
            m.put("name", f.getName());
            m.put("ext", f.getExt());
            m.put("sizeBytes", f.getSizeBytes());
            m.put("status", f.getStatus());
            m.put("stage", f.getStage());
            m.put("chunkCount", f.getChunkCount());
            m.put("qaCount", f.getQaCount());
            m.put("errorMsg", f.getErrorMsg());
            m.put("createdAt", f.getCreatedAt() == null ? "" : f.getCreatedAt().toString());
            java.time.LocalDateTime joinAt = f.getCreatedAt();
            if (oaSync && syncedAt.get(f.getId()) != null) joinAt = syncedAt.get(f.getId());
            m.put("joinAt", joinAt == null ? "" : joinAt.format(tf));
            out.add(m);
        }
        // 列表按实际入库时间倒序：新入库与同名覆盖更新的文件排在最上面
        out.sort((a, b) -> {
            String ta = String.valueOf(a.get("joinAt") == null ? "" : a.get("joinAt"));
            String tb = String.valueOf(b.get("joinAt") == null ? "" : b.get("joinAt"));
            int c = tb.compareTo(ta);
            if (c != 0) return c;
            Long ia = a.get("id") == null ? 0L : ((Number) a.get("id")).longValue();
            Long ib = b.get("id") == null ? 0L : ((Number) b.get("id")).longValue();
            return ib.compareTo(ia);
        });
        return Result.success(out);
    }

    @DeleteMapping("/{kbId}/files/{fileId}")
    public Result<Void> deleteFile(@PathVariable Long kbId, @PathVariable Long fileId, Authentication auth) {
        SysUser u = userOf(auth);
        if (u == null) return Result.error(401, "未登录");
        Kb kb = kbMapper.selectById(kbId);
        if (kb == null || !canWrite(kb, u, auth)) return Result.error(403, "无删除权限");
        KbFile f = fileMapper.selectById(fileId);
        if (f == null || !kbId.equals(f.getKbId())) return Result.error(404, "文件不存在");

        chunkMapper.delete(new QueryWrapper<KbChunk>().eq("file_id", fileId));
        fileMapper.deleteById(fileId);
        try { Files.deleteIfExists(Paths.get(f.getPath())); } catch (Exception ignore) {}

        kb.setFileCount(Math.max(0, (kb.getFileCount() == null ? 0 : kb.getFileCount()) - 1));
        kb.setChunkCount(Math.max(0, (kb.getChunkCount() == null ? 0 : kb.getChunkCount())
                - (f.getChunkCount() == null ? 0 : f.getChunkCount())));
        kb.setQaCount(Math.max(0, (kb.getQaCount() == null ? 0 : kb.getQaCount())
                - (f.getQaCount() == null ? 0 : f.getQaCount())));
        kb.setSizeBytes(Math.max(0L, (kb.getSizeBytes() == null ? 0 : kb.getSizeBytes())
                - (f.getSizeBytes() == null ? 0 : f.getSizeBytes())));
        kbMapper.updateById(kb);
        VectorCache.invalidate(kbId);
        return Result.success(null);
    }

    /** 文件预览：流式返回原文件（inline），前端按类型渲染（pdf=iframe / docx=mammoth / txt,md=pre） */
    @org.springframework.web.bind.annotation.GetMapping("/{kbId}/files/{fileId}/preview")
    public void preview(@PathVariable Long kbId, @PathVariable Long fileId,
                        Authentication auth, javax.servlet.http.HttpServletResponse response) throws Exception {
        SysUser u = userOf(auth);
        if (u == null) { jsonError(response, 401, "未登录或登录已过期，请重新登录后再预览"); return; }
        Kb kb = kbMapper.selectById(kbId);
        if (kb == null || !canRead(kb, u, auth)) { jsonError(response, 403, "无权访问该知识库"); return; }
        KbFile f = fileMapper.selectById(fileId);
        if (f == null || !kbId.equals(f.getKbId())) { jsonError(response, 404, "文件不存在或已删除"); return; }
        java.io.File disk = f.getPath() == null ? null : new java.io.File(f.getPath());
        if (disk == null || !disk.exists()) { jsonError(response, 404, "存量迁移文件无原始副本，暂不支持预览；新上传的文件可预览"); return; }
        String ext = f.getExt() == null ? "" : f.getExt().toLowerCase();
        String mime = "pdf".equals(ext) ? "application/pdf"
                : "docx".equals(ext) ? "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                : "txt".equals(ext) ? "text/plain;charset=UTF-8"
                : "text/markdown;charset=UTF-8";
        response.setContentType(mime);
        response.setHeader("Content-Disposition", "inline; filename*=UTF-8''" + java.net.URLEncoder.encode(f.getName(), "UTF-8"));
        response.setContentLengthLong(disk.length());
        try (java.io.InputStream in = new java.io.FileInputStream(disk);
             java.io.OutputStream out = response.getOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    /** 文件问答对预览：该文件流水线生成的 QA 对列表（文件表"问答对"列的预览入口） */
    @GetMapping("/{kbId}/files/{fileId}/qa")
    public Result<List<Map<String, Object>>> fileQa(@PathVariable Long kbId, @PathVariable Long fileId,
                                                    Authentication auth) {
        SysUser u = userOf(auth);
        if (u == null) return Result.error(401, "未登录");
        Kb kb = kbMapper.selectById(kbId);
        if (kb == null || !canRead(kb, u, auth)) return Result.error(403, "无权访问该知识库");
        KbFile f = fileMapper.selectById(fileId);
        if (f == null || !kbId.equals(f.getKbId())) return Result.error(404, "文件不存在或已删除");
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (KbChunk c : chunkMapper.selectList(new QueryWrapper<KbChunk>()
                .eq("file_id", fileId).eq("chunk_type", "qa").orderByAsc("seq").last("LIMIT 1000"))) {
            String q = c.getQaQuestion() == null ? "" : c.getQaQuestion();
            String content = c.getContent() == null ? "" : c.getContent();
            String a = content.startsWith(q) && content.length() > q.length()
                    ? content.substring(q.length()).trim() : content;
            Map<String, Object> m = new HashMap<String, Object>();
            m.put("q", q);
            m.put("a", a);
            m.put("clause", c.getClauseNo() == null ? "" : c.getClauseNo());
            out.add(m);
        }
        return Result.success(out);
    }

    /** sendError 会被 Spring Boot 错误页吞掉 message，前端拿不到原因——直接写 JSON */
    private void jsonError(javax.servlet.http.HttpServletResponse response, int code, String msg) throws Exception {
        response.setStatus(code);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"code\":" + code + ",\"message\":\"" + msg + "\"}");
    }

    @PostMapping("/{kbId}/files/{fileId}/rebuild")
    public Result<Void> rebuild(@PathVariable Long kbId, @PathVariable Long fileId, Authentication auth) {
        SysUser u = userOf(auth);
        Kb kb = kbMapper.selectById(kbId);
        if (kb == null || !canWrite(kb, u, auth)) return Result.error(403, "无权限");
        KbFile f = fileMapper.selectById(fileId);
        if (f == null || !kbId.equals(f.getKbId())) return Result.error(404, "文件不存在");
        f.setStatus("pending");
        f.setStage("upload");
        f.setErrorMsg(null);
        fileMapper.updateById(f);
        pipeline.enqueue(fileId);
        return Result.success(null);
    }

    // ================= search =================

    /** In-library search (query test panel). */
    @GetMapping("/{kbId}/search")
    public Result<Map<String, Object>> searchInKb(@PathVariable Long kbId, @RequestParam String q,
                                                  Authentication auth) throws Exception {
        SysUser u = userOf(auth);
        if (u == null) return Result.error(401, "未登录");
        Kb kb = kbMapper.selectById(kbId);
        if (kb == null || !canRead(kb, u, auth)) return Result.error(403, "无权访问");
        Map<String, Object> out = searchService.searchResult(java.util.Collections.singletonList(kbId), q, 6);
        return Result.success(out);
    }

    /**
     * Unified search. Two auth paths:
     *  - JWT (browser): scope=kb uses body kbIds (visibility checked); scope=personal auto-attaches own private KBs.
     *  - X-Kb-Token header (inter-service, e.g. 49 MCP): scope=kb with kbIds; scope=personal requires X-User-Id.
     */
    @PostMapping("/search")
    public Result<Map<String, Object>> search(@RequestHeader(value = "X-Kb-Token", required = false) String kbToken,
                                              @RequestHeader(value = "X-User-Id", required = false) Long xUserId,
                                              @RequestBody Map<String, Object> body,
                                              Authentication auth) throws Exception {
        String q = body.get("q") == null ? "" : body.get("q").toString().trim();
        String scope = body.get("scope") == null ? "kb" : body.get("scope").toString();
        int topK = 6;
        try { topK = Integer.parseInt(String.valueOf(body.get("topK"))); } catch (Exception ignore) {}
        if (q.isEmpty()) return Result.error(400, "q 不能为空");

        Long userId = null;
        Integer deptId = null;
        boolean viaService = false;
        String expected = serviceToken();
        if (expected != null && !expected.isEmpty() && expected.equals(kbToken)) {
            viaService = true;
            userId = xUserId;
        } else {
            SysUser u = userOf(auth);
            if (u == null) return Result.error(401, "未授权");
            userId = u.getId();
            deptId = u.getCollegeId();
        }

        List<Long> kbIds = new ArrayList<Long>();
        if ("public".equals(scope)) {
            // 公共知识库（is_shared）：跨智能体共享的常识内容（学校简介等）
            for (Kb kb : kbMapper.selectList(new QueryWrapper<Kb>().eq("is_shared", 1))) {
                kbIds.add(kb.getId());
            }
        } else if ("personal".equals(scope)) {
            if (userId == null) return Result.error(401, "personal scope 需要 X-User-Id");
            for (Kb kb : kbMapper.selectList(new QueryWrapper<Kb>()
                    .eq("owner_user_id", userId).eq("visibility", "private"))) {
                kbIds.add(kb.getId());
            }
        } else {
            Object raw = body.get("kbIds");
            if (raw instanceof List) {
                for (Object o : (List<?>) raw) {
                    try { kbIds.add(Long.parseLong(String.valueOf(o))); } catch (Exception ignore) {}
                }
            }
            if (!viaService) {
                // visibility check per kb
                List<Long> allowed = new ArrayList<Long>();
                for (Long id : kbIds) {
                    Kb kb = kbMapper.selectById(id);
                    if (kb != null && canRead(kb, userOf(auth), auth)) allowed.add(id);
                }
                kbIds = allowed;
            }
        }
        if (kbIds.isEmpty()) return Result.success(emptyResult());

        Map<String, Object> out = searchService.searchResult(kbIds, q, topK);
        return Result.success(out);
    }

    private Map<String, Object> emptyResult() {
        Map<String, Object> m = new HashMap<String, Object>();
        m.put("hits", new ArrayList<Object>());
        Map<String, Object> s = new HashMap<String, Object>();
        s.put("total", 0); s.put("qa", 0); s.put("raw", 0);
        m.put("summary", s);
        return m;
    }

    // ================= admin =================

    /** Approve a pending public KB (admin only). */
    @PostMapping("/admin/{kbId}/audit")
    public Result<Void> audit(@PathVariable Long kbId, @RequestParam boolean approve, Authentication auth) {
        if (!canManage(userOf(auth))) return Result.error(403, "无知识库管理权限");
        Kb kb = kbMapper.selectById(kbId);
        if (kb == null) return Result.error(404, "知识库不存在");
        kb.setStatus(approve ? "ok" : "rejected");
        kbMapper.updateById(kb);
        return Result.success(null);
    }

    /** 全部知识库总览（管理员治理视图：含归属、可见范围、处理状态）。 */
    @GetMapping("/admin/list")
    public Result<List<Map<String, Object>>> adminList(Authentication auth) {
        if (!canManage(userOf(auth))) return Result.error(403, "无知识库管理权限");
        List<Kb> all = kbMapper.selectList(new QueryWrapper<Kb>().orderByDesc("updated_at"));
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        SysUser admin = userOf(auth);
        for (Kb kb : all) {
            Map<String, Object> m = kbSummary(kb, admin, auth);
            m.put("ownerUserId", kb.getOwnerUserId());
            m.put("deptId", kb.getDeptId());
            m.put("updatedAt", kb.getUpdatedAt());
            out.add(m);
        }
        return Result.success(out);
    }

    /** 修改知识库信息（管理员）：名称 / 描述 / 可见范围。改公开库→重新待审核，改非公开→直接上线。 */
    @PutMapping("/admin/{kbId}")
    public Result<Void> adminUpdate(@PathVariable Long kbId, @RequestBody Map<String, String> body, Authentication auth) {
        if (!canManage(userOf(auth))) return Result.error(403, "无知识库管理权限");
        Kb kb = kbMapper.selectById(kbId);
        if (kb == null) return Result.error(404, "知识库不存在");
        String name = body.get("name");
        if (name != null) { name = name.trim(); if (name.isEmpty()) return Result.error(400, "库名称不能为空"); kb.setName(name); }
        if (body.get("description") != null) kb.setDescription(body.get("description"));
        String vis = body.get("visibility");
        if (vis != null && !vis.equals(kb.getVisibility())) {
            if (!"private".equals(vis) && !"dept".equals(vis) && !"public".equals(vis)) return Result.error(400, "可见范围非法");
            if ("dept".equals(vis) && kb.getDeptId() == null) return Result.error(400, "该库无部门归属，无法改为部门库");
            kb.setVisibility(vis);
            kb.setStatus("public".equals(vis) ? "pending" : "ok");
        }
        kbMapper.updateById(kb);
        return Result.success(null);
    }

    /** 删除知识库（管理员）：连带删除文件、知识块与向量。 */
    @DeleteMapping("/admin/{kbId}")
    public Result<Void> adminDelete(@PathVariable Long kbId, Authentication auth) {
        if (!canManage(userOf(auth))) return Result.error(403, "无知识库管理权限");
        Kb kb = kbMapper.selectById(kbId);
        if (kb == null) return Result.error(404, "知识库不存在");
        List<KbFile> files = fileMapper.selectList(new QueryWrapper<KbFile>().eq("kb_id", kbId));
        for (KbFile f : files) {
            chunkMapper.delete(new QueryWrapper<KbChunk>().eq("file_id", f.getId()));
            try { if (f.getPath() != null) java.nio.file.Files.deleteIfExists(java.nio.file.Paths.get(f.getPath())); } catch (Exception ignore) { }
            fileMapper.deleteById(f.getId());
        }
        kbMapper.deleteById(kbId);
        return Result.success();
    }
}
