package com.wxut.agentplaza.service.oa;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** OA cube 全量列表解析、年份过滤与正文类型判定。 */
class OaSyncClientTest {

    private static final ObjectMapper OM = new ObjectMapper();

    @Test
    void parses_cube_row_with_id_and_date_field() throws Exception {
        JsonNode row = OM.readTree("{\"ID\":\"90582\",\"生效时间\":\"2026-12-24 14:09:12\","
                + "\"文档标题\":\"关于表彰2026年无锡职业技术大学“三好标兵”的决定\",\"制度状态\":\"0\"}");
        OaSyncClient.OaDoc d = OaSyncClient.parseCubeRow(row, "生效时间");
        assertNotNull(d);
        assertEquals("90582", d.docId);
        assertEquals("关于表彰2026年无锡职业技术大学“三好标兵”的决定", d.title);
        assertEquals("2026-12-24 14:09:12", d.updateTime);
        assertEquals("2026-12-24 14:09:12", d.releaseDate);
    }

    @Test
    void falls_back_to_span_href_when_row_has_no_id_field() throws Exception {
        JsonNode row = OM.readTree("{\"文档创建时间\":\"2026-12-10 14:00:32\","
                + "\"文档标题\":\"关于印发《无锡职业技术大学高层次人才校企双聘工作实施方案》的通知\","
                + "\"文档标题span\":\"<a href=javascript:void(0) onclick='javascript:cubeOpenHref(\\\"https://xtbg.wxut.edu.cn/spa/document/index.jsp?id=89426\\\");'>x</a>\"}");
        OaSyncClient.OaDoc d = OaSyncClient.parseCubeRow(row, "文档创建时间");
        assertNotNull(d);
        assertEquals("89426", d.docId);
        assertEquals("2026-12-10 14:00:32", d.updateTime);
        assertEquals("89426", OaSyncClient.extractDocIdFromHref("...index.jsp?id=89426"));
        assertEquals("", OaSyncClient.extractDocIdFromHref("no link"));
    }

    @Test
    void filters_by_year_prefix() {
        assertTrue(OaSyncClient.isInYear("2026-01-01 00:00:00", "2026"));
        assertTrue(OaSyncClient.isInYear("2026-12-24 14:09:12", "2026"));
        assertFalse(OaSyncClient.isInYear("2025-12-31 23:59:59", "2026"));
        assertFalse(OaSyncClient.isInYear("", "2026"));
        assertFalse(OaSyncClient.isInYear(null, "2026"));
    }

    @Test
    void detects_pdf_and_non_pdf_from_download_headers() {
        assertEquals("pdf", OaSyncClient.detectDocType("application/pdf", ""));
        assertEquals("pdf", OaSyncClient.detectDocType("application/octet-stream", "attachment;filename=\"a.pdf\""));
        assertEquals("docx", OaSyncClient.detectDocType("application/octet-stream", "attachment;filename=\"a.docx\""));
        assertEquals("doc", OaSyncClient.detectDocType("application/octet-stream", ""));
        assertFalse("pdf".equals(OaSyncClient.detectDocType("application/octet-stream", "")));
    }

    @Test
    void parses_cookie_header_into_pairs() {
        Map<String, String> jar = OaSyncClient.parseCookieHeader("a=1; b=two=2;  c=3");
        assertEquals("1", jar.get("a"));
        assertEquals("two=2", jar.get("b"));
        assertEquals("3", jar.get("c"));
        assertEquals(3, jar.size());
    }

    @Test
    void sources_map_three_tabs_to_cube_ids_and_date_fields() {
        assertEquals(3, OaSyncService.SOURCES.size());
        OaSyncService.Source s31 = OaSyncService.SOURCES.get(0);
        assertEquals(31, s31.categoryId);
        assertEquals(129, s31.customId);
        assertEquals("生效时间", s31.dateField);
        OaSyncService.Source s33 = OaSyncService.SOURCES.get(1);
        assertEquals(33, s33.categoryId);
        assertEquals(139, s33.customId);
        assertEquals("文档创建时间", s33.dateField);
        OaSyncService.Source s7 = OaSyncService.SOURCES.get(2);
        assertEquals(7, s7.categoryId);
        assertEquals(101, s7.customId);
        assertEquals("文档创建时间", s7.dateField);
    }
}
