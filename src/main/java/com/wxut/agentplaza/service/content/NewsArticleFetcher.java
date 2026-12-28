package com.wxut.agentplaza.service.content;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 门户新闻正文抓取：
 * 1) 本站文章直接读 div.v_news_content；
 * 2) 媒体聚焦页正文区通常只有一个外链，跟随外链抽取原文段落；
 * 3) 抽取失败回退 null（由调用方按标题索引入库）。
 */
@Component
public class NewsArticleFetcher {

    private static final int CONNECT_TIMEOUT_MS = 8000;
    private static final int READ_TIMEOUT_MS = 15000;
    private static final String UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36";
    private static final Pattern CHARSET = Pattern.compile("charset\\s*=\\s*[\"']?([\\w-]+)", Pattern.CASE_INSENSITIVE);

    public String fetchBody(String url, String category) {
        if (url == null || url.trim().isEmpty()) return null;
        try {
            Fetched page = get(url.trim());
            if (page == null) return null;
            Document doc = Jsoup.parse(page.html, page.finalUrl);
            Element content = doc.selectFirst("div.v_news_content");
            String text = extractText(content);
            if (good(text)) return text;

            // 媒体聚焦：正文区里是原文外链，跟随抓取
            String external = firstExternalArticleLink(content, page.finalUrl);
            if (external == null && content == null) {
                external = firstExternalArticleLink(doc.selectFirst("#vsb_content"), page.finalUrl);
            }
            if (external == null && !"媒体聚焦".equals(category)) {
                external = firstExternalArticleLink(doc.selectFirst("#vsb_content"), page.finalUrl);
            }
            if (external != null) {
                Fetched ext = get(external);
                if (ext != null) {
                    String extText = extractExternal(ext.html);
                    if (good(extText)) return extText;
                }
            }
            if (content == null) {
                Element fallback = doc.selectFirst("div#vsb_content_2");
                String ft = extractText(fallback);
                if (good(ft)) return ft;
            }
        } catch (Exception ignore) {
            return null;
        }
        return null;
    }

    private boolean good(String text) {
        return text != null && cjkCount(text) >= 50;
    }

    private String extractText(Element el) {
        if (el == null) return null;
        Elements ps = el.select("p");
        List<String> lines = new ArrayList<String>();
        for (Element p : ps) {
            String t = clean(p.text());
            if (t.length() >= 2) lines.add(t);
        }
        String joined = join(lines);
        if (cjkCount(joined) >= 50) return joined;
        return clean(el.text());
    }

    private String extractExternal(String html) {
        Document doc = Jsoup.parse(html);
        doc.select("script,style,nav,header,footer,aside,form,noscript,iframe").remove();
        Element[] candidates = new Element[]{
                doc.selectFirst("article"),
                doc.selectFirst("div.rich_media_content"),
                doc.selectFirst("div#js_content"),
                doc.selectFirst("div.article-content"),
                doc.selectFirst("div.article_content"),
                doc.selectFirst("div.main-content"),
                doc.selectFirst("div.detail-content"),
                doc.selectFirst("div.TRS_Editor"),
                doc.selectFirst("div#artibody"),
                doc.selectFirst("div#content"),
                doc.selectFirst("div.content"),
                doc.selectFirst("div.article"),
                doc.selectFirst("div.paragraph")
        };
        String best = null;
        int bestCjk = 0;
        for (Element c : candidates) {
            if (c == null) continue;
            String t = extractText(c);
            int n = cjkCount(t);
            if (n > bestCjk) { bestCjk = n; best = t; }
        }
        if (bestCjk >= 80) return best;
        // 通用兜底：取全页最长的 <p> 段落集合（限制数量，避免导航污染）
        List<String> lines = new ArrayList<String>();
        int total = 0;
        for (Element p : doc.select("p")) {
            String t = clean(p.text());
            if (t.length() >= 12) {
                lines.add(t);
                total += cjkCount(t);
                if (lines.size() >= 80) break;
            }
        }
        String joined = join(lines);
        return total >= 80 ? joined : null;
    }

    private String firstExternalArticleLink(Element scope, String baseUrl) {
        if (scope == null) return null;
        for (Element a : scope.select("a[href]")) {
            String href = a.attr("href").trim();
            if (!href.startsWith("http://") && !href.startsWith("https://")) continue;
            String lower = href.toLowerCase();
            if (lower.contains("wxut.edu.cn") || lower.contains("beian.miit.gov.cn")
                    || lower.contains("beian.mps.gov.cn") || lower.contains("javascript:")) continue;
            return href;
        }
        return null;
    }

    private static String clean(String s) {
        if (s == null) return "";
        return s.replace('\u00a0', ' ').replaceAll("\\s+", " ").trim();
    }

    private static String join(List<String> lines) {
        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            if (line.isEmpty()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(line);
        }
        return sb.toString();
    }

    private static int cjkCount(String s) {
        if (s == null) return 0;
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '\u4e00' && c <= '\u9fa5') n++;
        }
        return n;
    }

    private static class Fetched {
        String html;
        String finalUrl;
    }

    private Fetched get(String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setInstanceFollowRedirects(true);
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(READ_TIMEOUT_MS);
        conn.setRequestProperty("User-Agent", UA);
        conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,*/*;q=0.8");
        int status = conn.getResponseCode();
        if (status >= 400) { conn.disconnect(); return null; }
        String ct = conn.getContentType();
        InputStream in = conn.getInputStream();
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = in.read(b)) > 0) buf.write(b, 0, n);
        in.close();
        byte[] data = buf.toByteArray();
        String finalUrl = conn.getURL().toString();
        conn.disconnect();
        Charset cs = StandardCharsets.UTF_8;
        String csName = charsetOf(ct);
        if (csName == null) csName = charsetOf(new String(data, 0, Math.min(data.length, 3000), StandardCharsets.ISO_8859_1));
        if (csName != null) {
            try { cs = Charset.forName(csName); } catch (Exception ignore) {}
        }
        Fetched f = new Fetched();
        f.html = new String(data, cs);
        f.finalUrl = finalUrl;
        return f;
    }

    private static String charsetOf(String s) {
        if (s == null) return null;
        Matcher m = CHARSET.matcher(s);
        return m.find() ? m.group(1) : null;
    }
}
