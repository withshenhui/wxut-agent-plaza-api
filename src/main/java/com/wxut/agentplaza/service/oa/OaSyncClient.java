package com.wxut.agentplaza.service.oa;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 泛微 OA 程序化客户端：CAS 统一身份认证登录 + 分类文档列表 + 正文 PDF 下载。
 * 每次同步/测试新建实例，凭据仅保存在实例内存，close() 清空；不打印任何 cookie/ticket/口令。
 */
public class OaSyncClient {

    private static final String BASE = "https://xtbg.wxut.edu.cn";
    private static final String CAS_LOGIN = "http://ids.wxut.edu.cn/authserver/login";
    private static final String CAS_SERVICE = "https://xtbg.wxut.edu.cn/wui/cas-entrance.jsp?path=https%3A%2F%2Fxtbg.wxut.edu.cn%2Fwui%2Findex.html%23%2Fmain";
    private static final String UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36";
    private static final int CONNECT_TIMEOUT = 15000;
    private static final int READ_TIMEOUT = 60000;
    private static final long MAX_DOWNLOAD = 60L * 1024 * 1024;
    private static final ObjectMapper OM = new ObjectMapper();
    private static final SecureRandom RND = new SecureRandom();
    private static final Pattern DOC_ID_PARAM = Pattern.compile("[?&]id=(\\d+)");
    private static final String ENV_SESSION_COOKIE = "OA_SYNC_SESSION_COOKIE";

    private final Map<String, Map<String, String>> cookies = new LinkedHashMap<String, Map<String, String>>();
    private String username;
    private String password;
    private String userId;

    public static class OaDoc {
        public String docId;
        public String title;
        public String releaseDate;
        public String updateTime;
        public String doctype;
        public String docstatus;
        /** 正文下载参数（探测类型时解析后缓存，避免下载时重复请求 basicInfo）。 */
        public String fileDownloadParams;
        public String fileId;
        public String probeError;
    }

    public static class DownloadResult {
        public String fileId;
        public byte[] bytes;
    }

    private static class HttpResp {
        int status;
        String location;
        String contentType;
        String contentDisposition;
        String finalUrl;
        byte[] body;
    }

    public synchronized void login(String user, String pass) throws Exception {
        this.username = user;
        this.password = pass;
        this.userId = null;
        this.cookies.clear();
        String sessionCookie = configuredSessionCookie();
        if (sessionCookie != null && !sessionCookie.isEmpty()) {
            try {
                applyCookieHeader(sessionCookie);
                String uid = fetchUserId();
                if (uid != null && !uid.isEmpty()) {
                    this.userId = uid;
                    return;
                }
            } catch (Exception ignore) {}
            this.cookies.clear();
            this.userId = null;
        }
        try {
            doLogin();
        } catch (Exception e) {
            this.password = null;
            throw e;
        }
    }

    /** CAS 出现验证码风控时，可通过环境变量/系统属性复用已登录 OA 的浏览器会话 Cookie。 */
    private static String configuredSessionCookie() {
        String v = System.getProperty("oa.sync.session.cookie");
        if (v == null || v.trim().isEmpty()) v = System.getenv(ENV_SESSION_COOKIE);
        return v == null ? null : v.trim();
    }

    private void applyCookieHeader(String header) {
        Map<String, String> jar = parseCookieHeader(header);
        if (jar.isEmpty()) throw new IllegalArgumentException("OA 会话 Cookie 为空");
        cookies.put(hostOf(BASE), jar);
    }

    static Map<String, String> parseCookieHeader(String header) {
        Map<String, String> jar = new LinkedHashMap<String, String>();
        if (header == null) return jar;
        String[] parts = header.split(";");
        for (String part : parts) {
            String p = part.trim();
            int eq = p.indexOf('=');
            if (eq <= 0) continue;
            String k = p.substring(0, eq).trim();
            String v = p.substring(eq + 1).trim();
            if (!k.isEmpty()) jar.put(k, v);
        }
        return jar;
    }

    private void doLogin() throws Exception {
        String loginUrl = CAS_LOGIN + "?service=" + enc(CAS_SERVICE) + "&ssoType=CAS";
        HttpResp page = request("GET", loginUrl, null, null, true);
        if (page.status != 200) throw new IllegalStateException("统一身份认证页面无法访问（HTTP " + page.status + "）");
        String html = new String(page.body, StandardCharsets.UTF_8);
        Document doc = Jsoup.parse(html, page.finalUrl);
        String salt = inputVal(doc, "pwdEncryptSalt");
        String execution = inputVal(doc, "execution");
        String lt = inputVal(doc, "lt");
        if (salt == null || salt.isEmpty()) throw new IllegalStateException("统一身份认证页面结构异常（缺少加密参数）");

        String form = "username=" + enc(username)
                + "&password=" + enc(encryptPassword(password, salt))
                + "&captcha="
                + "&_eventId=submit"
                + "&cllt=userNameLogin"
                + "&lt=" + enc(lt == null ? "" : lt)
                + "&execution=" + enc(execution == null ? "" : execution);
        Map<String, String> headers = new LinkedHashMap<String, String>();
        headers.put("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
        headers.put("Referer", page.finalUrl);
        headers.put("Origin", originOf(page.finalUrl));
        headers.put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
        HttpResp post = request("POST", page.finalUrl, form.getBytes(StandardCharsets.UTF_8), headers, false);
        String loc = post.location;
        if (post.status < 300 || post.status >= 400 || loc == null || loc.isEmpty()) {
            throw new IllegalStateException("统一身份认证登录失败，请核对 OA 账号或密码");
        }
        HttpResp landing = request("GET", absUrl(page.finalUrl, loc), null, null, true);
        if (landing.status != 200 || landing.finalUrl == null || landing.finalUrl.contains("ids.wxut.edu.cn")) {
            throw new IllegalStateException("统一身份认证未完成（可能账号无 OA 权限）");
        }
        String uid = fetchUserId();
        if (uid == null || uid.isEmpty()) throw new IllegalStateException("OA 登录成功但未获取到用户 ID");
        this.userId = uid;
    }

    private String fetchUserId() throws Exception {
        HttpResp r = request("GET", BASE + "/api/hrm/login/getAccountList", null, null, true);
        if (r.status != 200) return null;
        JsonNode n = OM.readTree(r.body);
        JsonNode data = n.path("data");
        String uid = data.path("userid").asText("");
        if (uid.isEmpty()) {
            JsonNode arr = data.path("accountlist");
            if (arr.isArray() && arr.size() > 0) uid = arr.get(0).path("userid").asText("");
        }
        return uid;
    }

    /**
     * 通过 cube 全量查询拉取指定栏目在目标年份的文档（分页 500 条/页，服务器端按日期降序）。
     * customid：129 校级发文 / 139 部门发文 / 101 校级规章制度。
     */
    public synchronized List<OaDoc> listDocs(int customId, String dateField, String year) throws Exception {
        if (userId == null) throw new IllegalStateException("OA 会话未登录");
        String dataKey = cubeDataKey(customId);
        int count = cubeCount(dataKey);
        List<OaDoc> out = new ArrayList<OaDoc>();
        if (count <= 0) return out;
        Map<String, OaDoc> seen = new LinkedHashMap<String, OaDoc>();
        int pageSize = 500;
        int pages = (count + pageSize - 1) / pageSize;
        if (pages > 200) pages = 200;
        for (int p = 1; p <= pages; p++) {
            String body = "dataKey=" + enc(dataKey) + "&current=" + p + "&sortParams=%5B%5D&pageSize=" + pageSize;
            JsonNode root = postForm("/api/ec/dev/table/datas", body);
            JsonNode datas = root.path("datas");
            if (!datas.isArray() || datas.size() == 0) break;
            for (JsonNode row : datas) {
                OaDoc d = parseCubeRow(row, dateField);
                if (d == null) continue;
                if (!isInYear(d.updateTime, year)) continue;
                if (!seen.containsKey(d.docId)) {
                    seen.put(d.docId, d);
                    out.add(d);
                }
            }
        }
        return out;
    }

    private String cubeDataKey(int customId) throws Exception {
        String body = "10313=-5%2C%2C&10320=&customid=" + customId
                + "&guid=search&quickSearchValue=&groupValue=all&isQuickSearch=1"
                + "&displayType=&isTempSearch=&windowWidth=1329&isTreeType=&";
        JsonNode root = postForm("/api/cube/search/getList", body);
        String dataKey = root.path("datas").asText("");
        if (dataKey.isEmpty()) {
            throw new IllegalStateException("OA 全量查询初始化失败（customid " + customId + "）");
        }
        return dataKey;
    }

    private int cubeCount(String dataKey) throws Exception {
        JsonNode root = postForm("/api/ec/dev/table/counts", "dataKey=" + enc(dataKey));
        JsonNode st = root.path("status");
        if (!st.isMissingNode() && !st.isNull() && !st.asBoolean(true)) {
            throw new IllegalStateException("OA 全量查询计数失败");
        }
        return root.path("count").asInt(0);
    }

    private JsonNode postForm(String path, String body) throws Exception {
        return postForm(path, body, true);
    }

    private JsonNode postForm(String path, String body, boolean retryLogin) throws Exception {
        Map<String, String> headers = new LinkedHashMap<String, String>();
        headers.put("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
        headers.put("Accept", "application/json, text/javascript, */*; q=0.01");
        headers.put("X-Requested-With", "XMLHttpRequest");
        headers.put("Referer", BASE + "/wui/index.html");
        HttpResp r = request("POST", BASE + path, body.getBytes(StandardCharsets.UTF_8), headers, true);
        String ct = r.contentType == null ? "" : r.contentType.toLowerCase();
        boolean html = r.body != null && r.body.length > 0 && r.body[0] == '<';
        if (retryLogin && (r.status != 200 || html || (r.finalUrl != null && r.finalUrl.contains("/authserver/login")))) {
            doLogin();
            return postForm(path, body, false);
        }
        if (r.status != 200) throw new IllegalStateException("OA 接口返回 HTTP " + r.status);
        if (html || (!ct.contains("json") && (r.body == null || r.body.length == 0 || r.body[0] != '{'))) {
            throw new IllegalStateException("OA 会话已失效，请重试");
        }
        return OM.readTree(r.body);
    }

    static OaDoc parseCubeRow(JsonNode row, String dateField) {
        if (row == null || !row.isObject()) return null;
        String docId = text(row, "ID");
        if (docId.isEmpty()) docId = text(row, "数据ID");
        if (docId.isEmpty()) docId = extractDocIdFromHref(text(row, "文档标题span"));
        if (docId.isEmpty()) {
            Iterator<Map.Entry<String, JsonNode>> it = row.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> e = it.next();
                String v = e.getValue() == null ? "" : e.getValue().asText("");
                if (v.indexOf("id=") >= 0) {
                    docId = extractDocIdFromHref(v);
                    if (!docId.isEmpty()) break;
                }
            }
        }
        if (docId.isEmpty()) return null;
        String title = text(row, "文档标题");
        if (title.isEmpty()) title = stripTags(text(row, "文档标题span"));
        String date = dateField == null ? "" : text(row, dateField);
        if (date.isEmpty()) {
            String[] fallbacks = {"生效时间", "文档创建时间", "创建日期", "印发时间", "发布时间", "更新时间"};
            for (String f : fallbacks) {
                date = text(row, f);
                if (!date.isEmpty()) break;
            }
        }
        if (date.isEmpty()) date = dateField == null ? "" : text(row, dateField);
        OaDoc d = new OaDoc();
        d.docId = docId;
        d.title = title;
        d.releaseDate = date;
        d.updateTime = date;
        d.docstatus = text(row, "制度状态");
        return d;
    }

    private static String text(JsonNode row, String field) {
        JsonNode n = row == null ? null : row.get(field);
        if (n == null || n.isNull()) return "";
        return n.asText("").trim();
    }

    private static String stripTags(String s) {
        if (s == null) return "";
        String t = s.replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ").trim();
        return t;
    }

    static String extractDocIdFromHref(String s) {
        if (s == null) return "";
        Matcher m = DOC_ID_PARAM.matcher(s);
        return m.find() ? m.group(1) : "";
    }

    static boolean isInYear(String date, String year) {
        if (date == null || year == null || date.trim().isEmpty() || year.trim().isEmpty()) return false;
        return date.trim().startsWith(year.trim() + "-");
    }

    static String detectDocType(String contentType, String contentDisposition) {
        String ct = contentType == null ? "" : contentType.toLowerCase();
        String cd = contentDisposition == null ? "" : contentDisposition.toLowerCase();
        if (ct.contains("pdf") || cd.contains(".pdf")) return "pdf";
        if (cd.contains(".docx")) return "docx";
        if (cd.contains(".doc")) return "doc";
        if (ct.contains("word") || ct.contains("msword") || ct.contains("wordprocessingml")) return "docx";
        if (ct.contains("octet-stream")) return "doc";
        return "other";
    }

    /**
     * 并发探测正文是否为 PDF：basicInfo 取 fileid 后对下载地址发 HEAD，依据 Content-Type/文件名判定。
     */
    public void probeDocTypes(List<OaDoc> docs, int threads) {
        if (docs == null || docs.isEmpty()) return;
        int n = Math.max(1, Math.min(threads, docs.size()));
        ExecutorService pool = Executors.newFixedThreadPool(n);
        List<Future<?>> futures = new ArrayList<Future<?>>();
        try {
            for (final OaDoc d : docs) {
                futures.add(pool.submit(new Callable<Void>() {
                    public Void call() {
                        OaSyncClient worker = fork();
                        try {
                            worker.probeOne(d);
                        } catch (Exception e) {
                            d.probeError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                        } finally {
                            worker.close();
                        }
                        return null;
                    }
                }));
            }
            for (Future<?> f : futures) {
                try { f.get(); } catch (Exception ignore) {}
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private void probeOne(OaDoc d) throws Exception {
        if (d == null || d.docId == null || d.docId.isEmpty()) throw new IllegalStateException("文档缺少 docid");
        String params;
        try {
            params = downloadParams(d.docId);
        } catch (Exception e) {
            if (e.getMessage() != null && e.getMessage().contains("未找到正文下载入口")) {
                d.doctype = "无正文";
                d.probeError = null;
                return;
            }
            throw e;
        }
        d.fileDownloadParams = params;
        d.fileId = extractFileId(params);
        HttpResp r = request("HEAD", BASE + "/weaver/weaver.file.FileDownload?" + params, null, null, true);
        if (r.status != 200) throw new IllegalStateException("探测正文类型失败（HTTP " + r.status + "）");
        d.doctype = detectDocType(r.contentType, r.contentDisposition);
    }

    private static String extractFileId(String params) {
        if (params == null) return null;
        int i = params.indexOf("fileid=");
        if (i < 0) return null;
        String rest = params.substring(i + 7);
        int amp = rest.indexOf('&');
        return amp >= 0 ? rest.substring(0, amp) : rest;
    }

    private synchronized OaSyncClient fork() {
        OaSyncClient c = new OaSyncClient();
        c.username = this.username;
        c.password = this.password;
        c.userId = this.userId;
        for (Map.Entry<String, Map<String, String>> e : cookies.entrySet()) {
            c.cookies.put(e.getKey(), new LinkedHashMap<String, String>(e.getValue()));
        }
        return c;
    }

    /** 通过 basicInfo 的「下载正文」按钮解析 fileid 与下载参数。 */
    public synchronized String downloadParams(String docId) throws Exception {
        JsonNode root = getJson("/api/doc/detail/basicInfo?docid=" + enc(docId), true);
        JsonNode menus = root.path("rightMenus");
        if (menus.isArray()) {
            for (JsonNode m : menus) {
                if ("BTN_DOWNLOAD".equals(m.path("type").asText()) ) {
                    String params = m.path("params").asText("");
                    if (params.contains("fileid=")) return params;
                }
            }
        }
        throw new IllegalStateException("未找到正文下载入口");
    }

    public synchronized DownloadResult download(String params) throws Exception {
        HttpResp r = request("GET", BASE + "/weaver/weaver.file.FileDownload?" + params, null, null, true);
        if (r.status != 200) throw new IllegalStateException("下载正文失败（HTTP " + r.status + "）");
        if (r.body == null || r.body.length < 5) throw new IllegalStateException("下载正文为空");
        if (!(r.body[0] == '%' && r.body[1] == 'P' && r.body[2] == 'D' && r.body[3] == 'F' && r.body[4] == '-')) {
            throw new IllegalStateException("OA 返回的正文不是 PDF 文件");
        }
        DownloadResult dr = new DownloadResult();
        int i = params.indexOf("fileid=");
        if (i >= 0) {
            String rest = params.substring(i + 7);
            int amp = rest.indexOf('&');
            dr.fileId = amp >= 0 ? rest.substring(0, amp) : rest;
        }
        dr.bytes = r.body;
        return dr;
    }

    private JsonNode getJson(String path, boolean retryLogin) throws Exception {
        HttpResp r = request("GET", BASE + path, null, null, true);
        String ct = r.contentType == null ? "" : r.contentType.toLowerCase();
        boolean html = r.body != null && r.body.length > 0 && r.body[0] == '<';
        if (retryLogin && (r.status != 200 || html || (r.finalUrl != null && r.finalUrl.contains("/authserver/login")))) {
            doLogin();
            return getJson(path, false);
        }
        if (r.status != 200) throw new IllegalStateException("OA 接口返回 HTTP " + r.status);
        if (html || !ct.contains("json") && (r.body == null || r.body.length == 0 || r.body[0] != '{')) {
            throw new IllegalStateException("OA 会话已失效，请重试");
        }
        JsonNode root = OM.readTree(r.body);
        if (retryLogin && root.path("result").asInt(0) == 0 && root.path("message").asText("").contains("用户")) {
            doLogin();
            return getJson(path, false);
        }
        return root;
    }

    public synchronized void close() {
        cookies.clear();
        username = null;
        password = null;
        userId = null;
    }

    // ---------- HTTP plumbing (keep Java 8 compatible) ----------

    private HttpResp request(String method, String url, byte[] body, Map<String, String> headers, boolean follow) throws Exception {
        String cur = url;
        String m = method;
        byte[] b = body;
        Map<String, String> h = headers;
        for (int hop = 0; hop < 10; hop++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(cur).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(CONNECT_TIMEOUT);
            conn.setReadTimeout(READ_TIMEOUT);
            conn.setRequestMethod(m);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Accept-Encoding", "identity");
            String cookieHeader = cookieHeaderFor(cur);
            if (!cookieHeader.isEmpty()) conn.setRequestProperty("Cookie", cookieHeader);
            if (h != null) {
                for (Map.Entry<String, String> e : h.entrySet()) conn.setRequestProperty(e.getKey(), e.getValue());
            }
            if (b != null) {
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(b.length);
                OutputStream os = conn.getOutputStream();
                try { os.write(b); } finally { os.close(); }
            }
            int status = conn.getResponseCode();
            storeCookies(cur, conn);
            String location = conn.getHeaderField("Location");
            String contentType = conn.getContentType();
            String contentDisposition = conn.getHeaderField("Content-Disposition");
            if (status >= 300 && status < 400 && location != null && !location.isEmpty()) {
                InputStream es = conn.getErrorStream();
                if (es != null) try { drain(es); } catch (Exception ignore) {}
                conn.disconnect();
                if (!follow) {
                    HttpResp rr = new HttpResp();
                    rr.status = status; rr.location = location; rr.contentType = contentType;
                    rr.contentDisposition = contentDisposition; rr.finalUrl = cur;
                    return rr;
                }
                cur = absUrl(cur, location);
                if (status == 303 || status == 302 || status == 301) { m = "GET"; b = null; h = null; }
                continue;
            }
            InputStream is = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
            byte[] respBody = is == null ? new byte[0] : readCap(is, MAX_DOWNLOAD);
            if (is != null) try { is.close(); } catch (Exception ignore) {}
            conn.disconnect();
            HttpResp rr = new HttpResp();
            rr.status = status; rr.location = location; rr.contentType = contentType;
            rr.contentDisposition = contentDisposition; rr.finalUrl = cur; rr.body = respBody;
            return rr;
        }
        throw new IllegalStateException("OA 请求重定向次数过多");
    }

    private void storeCookies(String url, HttpURLConnection conn) {
        String host = hostOf(url);
        Map<String, List<String>> hf = conn.getHeaderFields();
        if (hf == null) return;
        for (Map.Entry<String, List<String>> e : hf.entrySet()) {
            if (e.getKey() == null || !"Set-Cookie".equalsIgnoreCase(e.getKey()) || e.getValue() == null) continue;
            for (String sc : e.getValue()) {
                if (sc == null) continue;
                int semi = sc.indexOf(';');
                String pair = semi >= 0 ? sc.substring(0, semi) : sc;
                int eq = pair.indexOf('=');
                if (eq <= 0) continue;
                String k = pair.substring(0, eq).trim();
                String v = pair.substring(eq + 1).trim();
                Map<String, String> jar = cookies.get(host);
                if (jar == null) { jar = new LinkedHashMap<String, String>(); cookies.put(host, jar); }
                jar.put(k, v);
            }
        }
    }

    private String cookieHeaderFor(String url) {
        Map<String, String> jar = cookies.get(hostOf(url));
        if (jar == null || jar.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : jar.entrySet()) {
            if (sb.length() > 0) sb.append("; ");
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    private static String hostOf(String url) {
        try { return new URL(url).getHost(); } catch (Exception e) { return ""; }
    }

    private static String originOf(String url) {
        try { URL u = new URL(url); return u.getProtocol() + "://" + u.getHost() + (u.getPort() > 0 ? ":" + u.getPort() : ""); } catch (Exception e) { return "http://ids.wxut.edu.cn"; }
    }

    private static String absUrl(String base, String loc) {
        try { return new URL(new URL(base), loc).toString(); } catch (Exception e) { return loc; }
    }

    private static String inputVal(Document doc, String id) {
        Element e = doc.selectFirst("#" + id);
        if (e == null) e = doc.selectFirst("input[name=" + id + "]");
        return e == null ? null : e.attr("value");
    }

    private static String enc(String s) throws Exception {
        return URLEncoder.encode(s == null ? "" : s, "UTF-8");
    }

    private static String randomString(int len) {
        String chars = "ABCDEFGHJKMNPQRSTWXYZabcdefhijkmnprstwxyz2345678";
        StringBuilder sb = new StringBuilder(len);
        for (int i = 0; i < len; i++) sb.append(chars.charAt(RND.nextInt(chars.length())));
        return sb.toString();
    }

    /** CAS 登录口令加密：random64 + password，AES-128-CBC/PKCS7，key=盐，iv=random16，Base64。 */
    static String encryptPassword(String password, String salt) throws Exception {
        String rnd = randomString(64);
        String iv = randomString(16);
        byte[] keyBytes = new byte[16];
        byte[] sb = salt.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(sb, 0, keyBytes, 0, Math.min(16, sb.length));
        Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(keyBytes, "AES"),
                new IvParameterSpec(iv.getBytes(StandardCharsets.UTF_8)));
        byte[] out = c.doFinal((rnd + password).getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(out);
    }

    private static byte[] readCap(InputStream in, long cap) throws Exception {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        long total = 0;
        int n;
        while ((n = in.read(b)) > 0) {
            total += n;
            if (total > cap) throw new IllegalStateException("OA 文件超过大小上限");
            buf.write(b, 0, n);
        }
        return buf.toByteArray();
    }

    private static void drain(InputStream in) throws Exception {
        byte[] b = new byte[4096];
        while (in.read(b) > 0) { /* discard */ }
    }
}
