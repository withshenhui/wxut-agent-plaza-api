package com.wxut.agentplaza.service.form;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.wxut.agentplaza.service.SysConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 智能填报-自定义模板解析。
 * docx/xlsx 抽取表格单元格与段落中的字段标签，pdf 抽取文本行标签；
 * 标签经 LLM 映射到规范字段目录（db/ai/need），LLM 不可用时用启发式规则兜底。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FormParseService {

    private final FormLlmService llm;
    private final SysConfigService configService;
    private final ObjectMapper om = new ObjectMapper();

    /** 一体机 PDF 解析服务（后台可配，默认 245:8016；不可达自动回退本地 PDFBox） */
    private String pdfServiceUrl() {
        try {
            String v = configService.getByKey("pdf.parse_url").getConfigValue();
            return v == null ? "" : v.trim();
        } catch (Exception e) { return ""; }
    }

    /**
     * 抽取文档全文（记录解析回填用）。
     * xlsx=逐行合并单元格；docx=表格行 + 段落；pdf=优先一体机解析服务，回退本地 PDFBox。
     */
    public String extractText(byte[] bytes, String fileName) throws Exception {
        String lower = fileName == null ? "" : fileName.toLowerCase();
        if (lower.endsWith(".pdf")) {
            String via = pdfViaAppliance(bytes, fileName);
            if (via != null && !via.trim().isEmpty()) return via;
            try (PDDocument doc = PDDocument.load(bytes)) {
                return new PDFTextStripper().getText(doc);
            }
        }
        if (lower.endsWith(".docx")) {
            StringBuilder sb = new StringBuilder();
            try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(bytes))) {
                for (XWPFTable t : doc.getTables()) {
                    for (XWPFTableRow row : t.getRows()) {
                        StringBuilder line = new StringBuilder();
                        for (XWPFTableCell c : row.getTableCells()) {
                            String tx = c.getText() == null ? "" : c.getText().replaceAll("\\s+", " ").trim();
                            if (!tx.isEmpty()) { if (line.length() > 0) line.append(" | "); line.append(tx); }
                        }
                        if (line.length() > 0) sb.append(line).append('\n');
                    }
                }
                doc.getParagraphs().forEach(p -> {
                    String t = p.getText();
                    if (t != null && !t.trim().isEmpty()) sb.append(t.trim()).append('\n');
                });
            }
            return sb.toString();
        }
        if (lower.endsWith(".xlsx")) {
            StringBuilder sb = new StringBuilder();
            try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
                int sheets = Math.min(wb.getNumberOfSheets(), 3);
                for (int i = 0; i < sheets; i++) {
                    XSSFSheet sheet = wb.getSheetAt(i);
                    int last = Math.min(sheet.getLastRowNum(), 300);
                    for (int r = sheet.getFirstRowNum(); r <= last; r++) {
                        org.apache.poi.ss.usermodel.Row row = sheet.getRow(r);
                        if (row == null) continue;
                        StringBuilder line = new StringBuilder();
                        for (int ci = 0; ci < row.getLastCellNum(); ci++) {
                            String v = cellStr(row.getCell(ci));
                            if (!v.isEmpty()) { if (line.length() > 0) line.append(" | "); line.append(v); }
                        }
                        if (line.length() > 0) sb.append(line).append('\n');
                    }
                }
            }
            return sb.toString();
        }
        throw new IllegalArgumentException("仅支持 .pdf / .xlsx / .docx 文件");
    }

    private static String cellStr(org.apache.poi.ss.usermodel.Cell cell) {
        if (cell == null) return "";
        try {
            if (cell.getCellType() == org.apache.poi.ss.usermodel.CellType.STRING) return cell.getStringCellValue().trim();
            if (cell.getCellType() == org.apache.poi.ss.usermodel.CellType.NUMERIC) {
                double d = cell.getNumericCellValue();
                return d == Math.floor(d) && !Double.isInfinite(d) ? String.valueOf((long) d) : String.valueOf(d);
            }
            if (cell.getCellType() == org.apache.poi.ss.usermodel.CellType.BOOLEAN) return String.valueOf(cell.getBooleanCellValue());
        } catch (Exception ignore) {
        }
        return "";
    }

    /** 调用一体机 PDF 解析服务：POST 原始字节 + X-File-Name 头，响应 {"text": "..."}；失败返回 null */
    private String pdfViaAppliance(byte[] bytes, String fileName) {
        String url = pdfServiceUrl();
        if (url.isEmpty()) return null;
        java.net.HttpURLConnection conn = null;
        try {
            conn = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(2500);
            conn.setReadTimeout(60000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/octet-stream");
            conn.setRequestProperty("X-File-Name",
                    java.net.URLEncoder.encode(fileName == null ? "file.pdf" : fileName, "UTF-8"));
            conn.getOutputStream().write(bytes);
            int code = conn.getResponseCode();
            if (code != 200) {
                log.warn("一体机 PDF 解析返回 {}，回退本地 PDFBox", code);
                return null;
            }
            java.io.InputStream in = conn.getInputStream();
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            com.fasterxml.jackson.databind.JsonNode j = om.readTree(bos.toByteArray());
            String text = j.path("text").asText("");
            return text.trim().isEmpty() ? null : text;
        } catch (Exception e) {
            log.warn("一体机 PDF 解析不可达（{}），回退本地 PDFBox", e.getMessage());
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** 从文档文本抽取目标字段的值（LLM，仅依据文档内容，不编造） */
    public Map<String, String> extractValues(String text, List<Map<String, Object>> fields) throws Exception {
        List<String> want = new ArrayList<>();
        for (Map<String, Object> f : fields) {
            Object label = f.get("label");
            if (label != null && !String.valueOf(label).trim().isEmpty()) want.add(String.valueOf(label));
        }
        if (want.isEmpty() || text == null || text.trim().isEmpty()) return new LinkedHashMap<>();
        String body = text.length() > 6000 ? text.substring(0, 6000) : text;
        String sys = "你是表单信息抽取器。根据给定的文档解析文本，为目标表格的每个字段抽取对应值。"
                + "只依据文档内容，禁止编造推断；文档中没有对应内容的字段不要输出。"
                + "输出严格 JSON 对象：{\"字段名\":\"值\"}，值为原文中的事实（数字只保留数字与单位，日期用原文格式），不要输出任何其他文字。";
        String user = "目标字段：" + om.writeValueAsString(want) + "\n文档文本：\n" + body;
        String out = llm.chat(sys, user);
        String json = out == null ? "" : out.trim();
        int a = json.indexOf('{'), b = json.lastIndexOf('}');
        if (a >= 0 && b > a) json = json.substring(a, b + 1);
        Map<String, String> vals = new LinkedHashMap<>();
        com.fasterxml.jackson.databind.JsonNode node = om.readTree(json);
        java.util.Iterator<Map.Entry<String, com.fasterxml.jackson.databind.JsonNode>> it = node.fields();
        while (it.hasNext()) {
            Map.Entry<String, com.fasterxml.jackson.databind.JsonNode> en = it.next();
            String v = en.getValue().asText("");
            if (!v.trim().isEmpty()) vals.put(en.getKey(), v.trim());
        }
        return vals;
    }

    /** 从文件字节中抽取候选字段标签（保持出现顺序，去重，上限 80） */
    public List<String> extractLabels(byte[] bytes, String fileName) throws Exception {
        String lower = fileName == null ? "" : fileName.toLowerCase();
        List<String> labels = new ArrayList<>();
        if (lower.endsWith(".docx")) {
            try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(bytes))) {
                for (XWPFTable table : doc.getTables()) {
                    for (XWPFTableRow row : table.getRows()) {
                        for (XWPFTableCell cell : row.getTableCells()) {
                            addLabel(labels, cell.getText());
                        }
                    }
                }
                doc.getParagraphs().forEach(p -> addLabel(labels, p.getText()));
            }
        } else if (lower.endsWith(".xlsx")) {
            try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
                int sheets = Math.min(wb.getNumberOfSheets(), 5);
                for (int i = 0; i < sheets; i++) {
                    XSSFSheet sheet = wb.getSheetAt(i);
                    int last = Math.min(sheet.getLastRowNum(), 400);
                    for (int r = sheet.getFirstRowNum(); r <= last; r++) {
                        org.apache.poi.ss.usermodel.Row row = sheet.getRow(r);
                        if (row == null) continue;
                        short lastCell = row.getLastCellNum();
                        for (int cIdx = 0; cIdx < lastCell; cIdx++) {
                            org.apache.poi.ss.usermodel.Cell cell = row.getCell(cIdx);
                            if (cell == null) continue;
                            String v = "";
                            try {
                                if (cell.getCellType() == org.apache.poi.ss.usermodel.CellType.STRING) {
                                    v = cell.getStringCellValue();
                                }
                            } catch (Exception ignore) {
                            }
                            addLabel(labels, v);
                        }
                    }
                }
            }
        } else if (lower.endsWith(".pdf")) {
            // PDF 模板（含扫描版）：统一走 extractText（一体机解析服务，无文字层自动 OCR；不可达回退 PDFBox）
            String text = extractText(bytes, fileName);
            if (text != null) {
                for (String line : text.split("\\r?\\n")) {
                    addLabel(labels, line);
                }
            }
        } else {
            throw new IllegalArgumentException("仅支持 .docx / .xlsx / .pdf 模板文件");
        }
        return labels;
    }

    /** 候选规则：字段标签（含冒号标签 / 章节标题 / 去括注的意见栏），过滤标题、签章、说明等噪声 */
    private void addLabel(List<String> out, String raw) {
        if (raw == null) return;
        String t = raw.replace('\u3000', ' ').replaceAll("\\s+", "").trim();
        if (t.isEmpty()) return;
        if (isNoiseRaw(t)) return;
        boolean colonEnd = t.endsWith("：") || t.endsWith(":");
        boolean section = t.matches("^[一二三四五六七八九十]+[、.．].*");
        String label = t;
        int ci = firstColon(t);
        if (ci > 0) label = t.substring(0, ci);
        // 去掉章节编号、末尾括注（如“（由学院填写并盖章）”）与尾部标点
        label = label.replaceFirst("^[一二三四五六七八九十]+[、.．]", "")
                .replaceAll("[（(][^（）()]*[）)]$", "")
                .replaceAll("[：:，,；;。.、]+$", "").trim();
        if (label.isEmpty()) return;
        // 签章 / 日期 / 填表人之类控制文案不作为填报字段
        if (label.matches(".*(签字|签名|盖章|日期|填表人|填表日期|申请编号|说明|备注栏).*")) return;
        if (isNoiseRaw(label)) return;
        boolean ok;
        if (colonEnd) {
            ok = label.length() >= 1 && label.length() <= 30 && !label.contains("。") && !label.contains("；");
        } else if (section) {
            ok = label.length() >= 2 && label.length() <= 30 && !label.matches(".*[。；，！？].*");
        } else {
            int max = 24;
            ok = label.length() >= 2 && label.length() <= max
                    && !label.matches(".*[。，；、！？].*") && !label.matches("^[0-9].*")
                    && !label.matches("^[A-Za-z0-9 .:/-]+$");
        }
        if (ok && !out.contains(label)) out.add(label);
    }

    private static int firstColon(String t) {
        int a = t.indexOf('：'), b = t.indexOf(':');
        if (a < 0) return b;
        if (b < 0) return a;
        return Math.min(a, b);
    }

    /** 文档标题 / 机构抬头 / 填表说明等非字段噪声 */
    private static boolean isNoiseRaw(String t) {
        if (t.contains("无锡职业技术大学") || t.contains("教师业务表单") || t.contains("请如实填写")) return true;
        if (t.startsWith("注：") || t.startsWith("注:") || t.startsWith("申请编号") || t.startsWith("填表日期")) return true;
        if (t.matches("^日期.*")) return true;
        // 表名标题（如“教师企业实践锻炼申请表（20 年度）”“XX统计表”），不含冒号
        if (!t.contains("：") && !t.contains(":") && t.length() <= 40
                && t.matches("^.+?(申请表|申报表|申报书|审批表|登记表|统计表|采集表|情况表)([（(].*[)）])?$")) return true;
        return false;
    }

    /** 长文本 / 意见类字段：预览占整行，表单展示用多行输入 */
    public static boolean isWideLabel(String label) {
        if (label == null) return false;
        return label.matches(".*(内容|目标|成果|意见|计划|规划|总结|述职|理由|说明|审核|评语|鉴定|情况|经历|简介|综述|概述|建议).*");
    }

    /**
     * 自定义模板上传解析主入口：先 OCR/文本抽取，再由大模型识别栏目并逐个决定处理方式
     * （数仓直填 db / AI 起草 ai / 本人手动填写 need / 相关单位线下填写 review）。
     * 大模型不可用或返回为空时，回退到「规则抽标签 + 目录映射」旧链路。
     */
    public List<Map<String, Object>> analyzeFile(byte[] bytes, String fileName) throws Exception {
        String text = null;
        try {
            text = extractText(bytes, fileName);
        } catch (Exception e) {
            log.warn("智能填报：OCR/文本抽取失败，回退规则解析：{}", e.getMessage());
        }
        if (text != null && !text.trim().isEmpty()) {
            try {
                List<Map<String, Object>> fields = analyzeByLlm(text);
                if (!fields.isEmpty()) return fields;
                log.warn("智能填报：大模型未识别出栏目，回退规则解析");
            } catch (Exception ex) {
                log.warn("智能填报：大模型模板语义分析失败，回退规则解析：{}", ex.getMessage());
            }
        }
        List<String> labels = extractLabels(bytes, fileName);
        if (labels.isEmpty()) return new ArrayList<>();
        return mapFields(labels);
    }

    /**
     * OCR 文本 → 大模型语义分析：识别表格栏目并判断每个栏目的处理方式与填写提示。
     * 输出字段结构与 mapFields 一致，并带 llmAnalyzed=true（启动升级逻辑会尊重模型判断，不再用规则覆盖）。
     */
    private List<Map<String, Object>> analyzeByLlm(String ocrText) throws Exception {
        // 数仓可直填目录（仅 db 项可被标为 db；key 必须来自这里）
        List<Map<String, String>> dbCat = new ArrayList<>();
        Map<String, FormFieldCatalog.Def> dbByKey = new LinkedHashMap<>();
        for (FormFieldCatalog.Def d : FormFieldCatalog.full()) {
            if (!"db".equals(d.src)) continue;
            Map<String, String> m = new LinkedHashMap<>();
            m.put("label", d.label);
            m.put("key", d.key);
            if (d.basis != null && !d.basis.isEmpty()) m.put("desc", d.basis);
            dbCat.add(m);
            dbByKey.put(d.key, d);
        }
        String body = ocrText.length() > 16000 ? ocrText.substring(0, 16000) : ocrText;
        String sys = "你是高校表单结构分析助手。用户上传了一份表单模板，下面是从模板 OCR / 文本解析得到的全文。"
                + "请完成两件事：\n"
                + "1）从文本中识别所有需要填写或生成的表格栏目，保持从上到下、从左到右的原始顺序；去除表名、抬头、填表说明、页眉页脚等噪声；如果一行里有多个并列栏目，请拆成多个独立栏目；同一栏目不要重复。\n"
                + "2）结合『教师数据仓可直填字段目录』判断每个栏目应该如何处理，src 只能取以下四种之一：\n"
                + "- db：该栏目内容可由目录中某个字段从教师数仓直接带出，必须给出目录中对应的 key；语义相近的同义标签也可映射。目录里没有的绝不能标 db。\n"
                + "- ai：适合由大模型结合教师数仓信息与表单已填内容起草或润色的叙述性栏目（例如工作内容、实践内容与目标、预期成果、个人总结、述职、申请理由、计划规划、建议等）。\n"
                + "- need：需要本人手动填写、但数仓没有对应字段的事实栏目（例如单位名称、岗位、联系人、起止时间、天数、数量、地址等）。\n"
                + "- review：由相关单位、部门或负责人填写、审核、评议、签署、盖章的意见类栏目（例如审核意见、所在学院意见、实践企业意见、评语、鉴定等）；系统不生成、也不由本人填写。\n"
                + "补充规则：\n"
                + "- 不要输出“签字、签名、盖章、日期、填表人、填表日期、备注说明”这类控制文案本身的栏目；但“审核意见、学院意见、企业意见”这类有实际意见填写区的栏目要标为 review。\n"
                + "- wide 表示该栏目通常需要多行文本：长文本、意见、总结、内容、目标、成果、计划等为 true，短字段为 false。\n"
                + "- hint 用一句简短中文填写提示：db 填空串；ai 写「可留空由 AI 起草；也可先写要点，AI 会结合润色」；need 写「请按实际情况填写」；review 写「由相关单位/负责人填写并签署，系统不自动生成」。\n"
                + "只输出一个 JSON 数组，不要输出解释、Markdown 代码块或其他文字。每项格式："
                + "{\"label\":\"栏目名\",\"src\":\"db|ai|need|review\",\"key\":\"目录key或空串\",\"wide\":false,\"hint\":\"\"}";
        String user;
        try {
            user = "教师数据仓可直填字段目录（只有以下项可以标为 db）：" + om.writeValueAsString(dbCat)
                    + "\n\n模板 OCR 文本：\n" + body;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        String out = llm.chat(sys, user);
        String json = out == null ? "" : out.trim();
        int a = json.indexOf('['), b = json.lastIndexOf(']');
        if (a >= 0 && b > a) json = json.substring(a, b + 1);
        List<Map<String, Object>> arr = om.readValue(json,
                om.getTypeFactory().constructCollectionType(List.class, Map.class));
        List<Map<String, Object>> fields = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int dbN = 0, aiN = 0, reviewN = 0;
        for (Object item : arr) {
            if (!(item instanceof Map)) continue;
            @SuppressWarnings("unchecked")
            Map<String, Object> m = (Map<String, Object>) item;
            String label = cleanLlmLabel(str2(m.get("label")));
            if (label.isEmpty() || !seen.add(label)) continue;
            if (fields.size() >= 80) break;
            String src = str2(m.get("src")).toLowerCase();
            boolean wide = Boolean.TRUE.equals(m.get("wide")) || "true".equalsIgnoreCase(str2(m.get("wide")));
            String hint = str2(m.get("hint")).trim();
            Map<String, Object> f = new LinkedHashMap<>();
            if ("db".equals(src)) {
                FormFieldCatalog.Def alias = FormFieldCatalog.resolveByAlias(label);
                FormFieldCatalog.Def def = (alias != null && "db".equals(alias.src)) ? alias
                        : dbByKey.get(str2(m.get("key")));
                if (def == null) {
                    // 模型误标 db 但 key 不在目录：降级为人工填写，避免带出错误数据
                    src = "need";
                } else {
                    f = new LinkedHashMap<>(def.toMap());
                    f.put("label", label);
                    f.put("llmAnalyzed", true);
                    fields.add(f);
                    dbN++;
                    continue;
                }
            }
            f.put("g", guessGroup(label));
            f.put("label", label);
            f.put("key", "");
            f.put("llmAnalyzed", true);
            if ("review".equals(src)) {
                f.put("src", "need");
                f.put("role", "review");
                f.put("conf", 0.0);
                f.put("basis", "");
                f.put("hint", "由相关单位/负责人填写并签署，系统不自动生成");
                f.put("wide", true);
                reviewN++;
            } else if ("ai".equals(src)) {
                f.put("src", "ai");
                f.put("conf", 0.82);
                f.put("basis", "大模型结合数仓事实与本人填写内容起草 · 请核对后修改");
                f.put("hint", hint.isEmpty() ? "可留空由 AI 起草；也可先写要点，AI 会结合润色" : hint);
                f.put("wide", true);
                aiN++;
            } else {
                f.put("src", "need");
                f.put("conf", 0.0);
                f.put("basis", "");
                f.put("hint", hint.isEmpty() || "db".equals(str2(m.get("src")).toLowerCase())
                        ? "数仓暂无对应字段，请手动填写" : hint);
                if (wide || isWideLabel(label)) f.put("wide", true);
            }
            fields.add(f);
        }
        log.info("智能填报：大模型语义分析 {} 个栏目（数仓直填 {} / AI 起草 {} / 线下意见 {} / 其余手动）",
                fields.size(), dbN, aiN, reviewN);
        return fields;
    }

    private static String str2(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private static String cleanLlmLabel(String raw) {
        if (raw == null) return "";
        String t = raw.replace('\u3000', ' ').replaceAll("\\s+", " ").trim();
        t = t.replaceFirst("^[一二三四五六七八九十]+[、.．]", "")
                .replaceAll("[：:，,；;。.、]+$", "").trim();
        if (t.length() > 40) t = t.substring(0, 40).trim();
        return t;
    }

    /**
     * 把标签映射为规范字段列表（与预置模板 fields_json 同构）。
     * 优先 LLM 映射；失败时启发式匹配目录标签。
     */
    public List<Map<String, Object>> mapFields(List<String> labels) {
        // 目录标签 → 定义
        Map<String, Map<String, Object>> catalog = new LinkedHashMap<>();
        for (FormFieldCatalog.Def d : FormFieldCatalog.full()) {
            catalog.put(d.label, d.toMap());
        }
        // 目录 key 集合（供 LLM 用）
        List<Map<String, String>> cat = new ArrayList<>();
        for (FormFieldCatalog.Def d : FormFieldCatalog.full()) {
            Map<String, String> m = new LinkedHashMap<>();
            m.put("label", d.label); m.put("src", d.src); m.put("key", d.key);
            cat.add(m);
        }
        Set<String> seen = new HashSet<>();
        List<String> uniq = new ArrayList<>();
        for (String l : labels) if (seen.add(l)) uniq.add(l);
        if (uniq.size() > 80) uniq = uniq.subList(0, 80);

        Map<String, Map<String, String>> mapping = new LinkedHashMap<>(); // 原标签 → {key,src}
        boolean llmOk = false;
        try {
            String sys = "你是高校表格字段映射助手。把用户给出的表格标签映射到规范字段目录："
                    + "能从教师数据仓直填的映射到目录中 src=db 的字段；"
                    + "需要大模型起草的叙述栏位映射到 src=ai 的字段；"
                    + "目录里没有对应项的（联系方式、家庭信息、主观栏位等）标记 src=need、key 留空。"
                    + "只输出 JSON 数组，每项 {\"label\":\"原标签\",\"key\":\"目录key或空串\",\"src\":\"db|ai|need\"}，不要输出其他文字。";
            String user;
            try {
                user = "规范字段目录：" + om.writeValueAsString(cat) + "\n待映射标签：" + om.writeValueAsString(uniq);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            String out = llm.chat(sys, user);
            String json = out.trim();
            int s = json.indexOf('['), e = json.lastIndexOf(']');
            if (s >= 0 && e > s) json = json.substring(s, e + 1);
            List<Map<String, String>> arr = om.readValue(json,
                    om.getTypeFactory().constructCollectionType(List.class, Map.class));
            for (Map<String, String> m : arr) {
                String l = m.get("label");
                if (l != null) mapping.put(l, m);
            }
            llmOk = !mapping.isEmpty();
        } catch (Exception ex) {
            log.warn("智能填报：LLM 字段映射失败，回落启发式规则：{}", ex.getMessage());
        }
        List<Map<String, Object>> fields = new ArrayList<>();
        int dbN = 0, aiN = 0;
        for (String label : uniq) {
            Map<String, Object> f = null;
            // 1) 同义标签精确归一（联系电话/手机号→phone、电子邮箱/邮箱→email、所在学院/部门→college 等）
            FormFieldCatalog.Def alias = FormFieldCatalog.resolveByAlias(label);
            if (alias != null && "db".equals(alias.src)) {
                Map<String, Object> nf = new LinkedHashMap<>(alias.toMap());
                nf.put("label", label);
                f = nf;
            }
            // 2) LLM 映射到规范目录（自定义模板只采纳数仓可直填字段；叙述栏位按标签语义动态判定，不套用考核表/申报书 key）
            Map<String, String> m = mapping.get(label);
            if (f == null && m != null) {
                String key = m.getOrDefault("key", "");
                String src = m.getOrDefault("src", "");
                if ("db".equals(src)) {
                    for (Map<String, Object> def : catalog.values()) {
                        if ("db".equals(def.get("src")) && key.equals(def.get("key"))) {
                            Map<String, Object> nf = new LinkedHashMap<>(def);
                            nf.put("label", label);
                            f = nf;
                            break;
                        }
                    }
                }
            }
            if (f == null) {
                // 3) 启发式：仅目录中的数仓直填字段做精确/包含匹配（意见/签章/叙述栏位不参与，避免“所在学院意见”误映射为“所在学院”）
                Map<String, Object> exact = catalog.get(label);
                if (exact != null && "db".equals(exact.get("src"))) f = exact;
                if (f == null && !FormParseService.isWideLabel(label)
                        && !FormFieldCatalog.isReviewLabel(label) && !FormFieldCatalog.isAiDraftableLabel(label)) {
                    for (Map.Entry<String, Map<String, Object>> en : catalog.entrySet()) {
                        String ck = en.getKey();
                        if (!"db".equals(en.getValue().get("src"))) continue;
                        if (ck.length() >= 2 && (label.contains(ck) || ck.contains(label))) {
                            f = en.getValue();
                            break;
                        }
                    }
                }
            }
            if (f != null) {
                f = new LinkedHashMap<>(f);
                f.put("label", label);
            } else {
                // 4) 未命中数仓字段：按 OCR 标签语义动态归类（意见类人工填写 / 叙述类可 AI 起草 / 其余人工补充）
                Map<String, Object> nf = new LinkedHashMap<>();
                nf.put("g", guessGroup(label));
                nf.put("label", label);
                nf.put("key", "");
                if (FormFieldCatalog.isReviewLabel(label)) {
                    nf.put("src", "need");
                    nf.put("conf", 0.0);
                    nf.put("basis", "");
                    nf.put("hint", "由相关单位/负责人填写并签署，系统不自动生成");
                    nf.put("wide", true);
                } else if (FormFieldCatalog.isAiDraftableLabel(label)) {
                    nf.put("src", "ai");
                    nf.put("conf", .82);
                    nf.put("basis", "大模型结合数仓事实与本人填写内容起草 · 请核对后修改");
                    nf.put("hint", "可留空由 AI 起草；也可先写要点，AI 会结合润色");
                } else {
                    nf.put("src", "need");
                    nf.put("conf", 0.0);
                    nf.put("basis", "");
                    nf.put("hint", "数仓暂无对应字段，请手动填写");
                    if (isWideLabel(label)) nf.put("wide", true);
                }
                f = nf;
            }
            if ("db".equals(f.get("src"))) dbN++;
            if ("ai".equals(f.get("src"))) aiN++;
            fields.add(f);
        }
        log.info("智能填报：模板解析 {} 项字段（数仓直填 {} / AI 起草 {} / 需补充 {}），LLM 映射={}",
                fields.size(), dbN, aiN, fields.size() - dbN - aiN, llmOk ? "成功" : "兜底");
        return fields;
    }

    private static String guessGroup(String label) {
        if (label.contains("论文") || label.contains("专利") || label.contains("项目") || label.contains("经费")) return "g3";
        if (label.contains("评教") || label.contains("评价") || label.contains("教学") || label.contains("课时")) return "g4";
        if (label.contains("考核") || label.contains("荣誉") || label.contains("奖")) return "g5";
        if (label.contains("学历") || label.contains("学位") || label.contains("毕业") || label.contains("专业")) return "g2";
        if (label.contains("述职") || label.contains("规划") || label.contains("理由") || label.contains("总结")) return "g6";
        return "g1";
    }
}
