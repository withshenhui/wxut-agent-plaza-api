package com.wxut.agentplaza.service.dataset;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 清洗通用规则的纯函数 / 正则单测（无 DB、无 Spring 上下文）。
 * 覆盖：全角转半角、邮箱脱敏、合并空白、去重复标点。
 */
class DatasetCleanRulesTest {

    @Test
    void fullwidthToHalfwidth() {
        // 全角 ASCII 段（\uFF01-\uFF5E）→ 对应 ASCII
        assertEquals("ABC123@!?", DatasetService.toHalfWidth("ＡＢＣ１２３＠！？"));
        // 全角空格 \u3000 → 半角空格
        assertEquals("a b", DatasetService.toHalfWidth("a\u3000b"));
        // 中文等非该区段字符原样保留
        assertEquals("中文 ok", DatasetService.toHalfWidth("中文 ok"));
    }

    @Test
    void maskEmailKeepsFirstCharAndDomain() {
        assertEquals("z***@example.com", DatasetService.maskEmail("zhang.san@example.com"));
        assertEquals("a***@b.cn", DatasetService.maskEmail("a@b.cn"));
        // 文本中的邮箱被替换，其余内容不动
        assertEquals("联系 u***@qq.com 谢谢", DatasetService.maskEmail("联系 user@qq.com 谢谢"));
        // 无邮箱时原样返回
        assertEquals("no-email-here", DatasetService.maskEmail("no-email-here"));
    }

    @Test
    void collapseWhitespaceToSingleSpace() {
        assertEquals("a b", DatasetService.RE_WS.matcher("  a \t\n b  ").replaceAll(" ").trim());
        assertEquals("中文 空格", DatasetService.RE_WS.matcher("中文\u3000\u3000空格").replaceAll(" ").trim());
    }

    @Test
    void stripRepeatedPunctuation() {
        assertEquals("好！", DatasetService.RE_REPEAT_PUNCT.matcher("好！！！").replaceAll("$1"));
        assertEquals("等等。好的", DatasetService.RE_REPEAT_PUNCT.matcher("等等。。。好的").replaceAll("$1"));
        // 不同标点不算重复，保持不变
        assertEquals("真的？！", DatasetService.RE_REPEAT_PUNCT.matcher("真的？！").replaceAll("$1"));
        // ASCII 重复标点同样收敛
        assertEquals("wow!", DatasetService.RE_REPEAT_PUNCT.matcher("wow!!!").replaceAll("$1"));
    }

    @Test
    void stripControlChars() {
        assertEquals("abc", DatasetService.RE_CONTROL.matcher("a\u0001b\u001Fc").replaceAll(""));
        assertEquals("保留中文", DatasetService.RE_CONTROL.matcher("保留\u0000中文").replaceAll(""));
    }
}
