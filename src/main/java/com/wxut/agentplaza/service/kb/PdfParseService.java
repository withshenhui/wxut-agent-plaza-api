package com.wxut.agentplaza.service.kb;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wxut.agentplaza.service.SysConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;

/**
 * 一体机 PDF 解析服务客户端（sys_config: pdf.parse_url，默认 245:8016）。
 * POST 原始 PDF 字节 + X-File-Name 头，响应 JSON {"text": "..."}；无文字层（扫描件）由一体机 OCR。
 * 不可达/失败返回 null，由调用方决定是否回退本地 PDFBox。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PdfParseService {

    private final SysConfigService configService;
    private final ObjectMapper om = new ObjectMapper();

    /** 返回解析文本；服务未配置/不可达/空文本时返回 null */
    public String parse(byte[] bytes, String fileName) {
        if (bytes == null || bytes.length == 0) return null;
        String url = parseUrl();
        if (url.isEmpty()) return null;
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(120000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/octet-stream");
            conn.setRequestProperty("X-File-Name",
                    URLEncoder.encode(fileName == null || fileName.isEmpty() ? "file.pdf" : fileName, "UTF-8"));
            conn.getOutputStream().write(bytes);
            int code = conn.getResponseCode();
            if (code != 200) {
                log.warn("[pdf-parse] 一体机解析返回 {}（{}），回退本地解析", code, fileName);
                return null;
            }
            InputStream in = conn.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            JsonNode j = om.readTree(bos.toByteArray());
            String text = j.path("text").asText("");
            text = text == null ? "" : text.trim();
            if (text.isEmpty()) {
                log.warn("[pdf-parse] 一体机解析结果为空（{}），回退本地解析", fileName);
                return null;
            }
            log.info("[pdf-parse] 一体机解析成功：{} ({} chars)", fileName, text.length());
            return text;
        } catch (Exception e) {
            log.warn("[pdf-parse] 一体机解析不可达（{}），回退本地解析: {}", fileName, e.getMessage());
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private String parseUrl() {
        try {
            String v = configService.getByKey("pdf.parse_url").getConfigValue();
            return v == null ? "" : v.trim();
        } catch (Exception e) {
            return "";
        }
    }
}
