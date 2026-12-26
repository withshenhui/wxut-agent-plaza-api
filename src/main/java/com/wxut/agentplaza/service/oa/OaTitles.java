package com.wxut.agentplaza.service.oa;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** OA 标题规范化：取《》核心制度名、去重键、制度类判定。 */
public final class OaTitles {

    private static final Pattern BOOK = Pattern.compile("《([^》]{4,200})》");
    private static final Pattern INST = Pattern.compile(
            "办法|规定|制度|规则|细则|章程|方案|实施意见|指导意见|意见|标准|指南|规范|条例|守则|流程|职责|清单|手册|政策|纲要|准则|工作规程|工作机制|实施细则|暂行规定|管理规定");

    private OaTitles() {}

    /** 核心制度名：优先取第一个《》内标题（去掉书名号），无则用原题。 */
    public static String coreTitle(String title) {
        if (title == null) return "";
        String t = title.trim().replaceAll("\\s+", " ");
        Matcher m = BOOK.matcher(t);
        if (m.find()) {
            String inner = m.group(1).trim();
            if (!inner.isEmpty()) return inner;
        }
        return t;
    }

    /** 文件名安全化（保留中文/字母数字/常见标点，去掉路径分隔符与控制字符），限制长度。 */
    public static String safeFileBase(String core) {
        String s = core == null ? "" : core.trim();
        s = s.replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]", " ");
        s = s.replaceAll("\\s+", " ").trim();
        if (s.length() > 160) s = s.substring(0, 160).trim();
        return s;
    }

    /** 同名去重键：去扩展名、空白与各类中英文标点，去掉常见版本尾缀（试行/修订/暂行）。 */
    public static String normKey(String name) {
        if (name == null) return "";
        String s = name.trim();
        int dot = s.lastIndexOf('.');
        if (dot > 0 && s.length() - dot <= 6) s = s.substring(0, dot);
        s = s.toLowerCase();
        s = s.replaceAll("[\\s\\u3000《》〈〉“”‘’\"'()（）\\[\\]【】、，,。.·—\\-_:：;；/\\\\]", "");
        s = s.replaceAll("(试行|修订|暂行)$", "");
        return s;
    }

    /** 是否“制度类”（用于 rules 口径自动入库；通知/表彰/名单等归待确认）。 */
    public static boolean isInstitutional(String title, String core) {
        String combined = (core == null ? "" : core) + " " + (title == null ? "" : title);
        return INST.matcher(combined).find();
    }
}
