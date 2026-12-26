package com.wxut.agentplaza.controller;

import com.wxut.agentplaza.common.Result;
import com.wxut.agentplaza.mapper.YitiMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.time.LocalDate;
import java.util.*;

/**
 * 算力（一体机）管理：实时抓取 vLLM /metrics + 快照差分统计 + GPU 指标（二期）。
 * 仅 ROLE_ADMIN。后端主机 186 可直连 245 五端口（实测 8-19ms）。
 */
@Tag(name = "管理后台·算力（一体机）")
@RestController
@RequestMapping("/api/v1/admin/gpu")
@RequiredArgsConstructor
@PreAuthorize("@authz.has('admin.config')")
public class GpuController {

    private final YitiMapper yitiMapper;

    private static final String HOST = "http://210.28.144.245";
    private static final Object[][] MODELS = {
            {8001, "deepseek-r1-70b-int4", "推理"},
            {8012, "bge-m3", "嵌入"},
            {8013, "qwen3-reranker-8b", "重排"},
            {8014, "qwen3-embedding-4b", "嵌入"},
            {8015, "bge-reranker-v2-m3", "重排"},
    };

    // ================= 实时抓取 =================

    private Map<String, Object> scrapeOne(int port, String name, String type) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("port", port);
        m.put("name", name);
        m.put("type", type);
        String text;
        try {
            text = fetch(HOST + ":" + port + "/metrics");
        } catch (Exception e) {
            m.put("online", false);
            return m;
        }
        m.put("online", true);
        m.put("promptTokens", sumMetric(text, "vllm:prompt_tokens_total"));
        m.put("genTokens", sumMetric(text, "vllm:generation_tokens_total"));
        m.put("req", sumMetric(text, "vllm:request_success_total"));
        m.put("running", gaugeMetric(text, "vllm:num_requests_running"));
        m.put("waiting", gaugeMetric(text, "vllm:num_requests_waiting"));
        Double kv = gaugeMetric(text, "vllm:kv_cache_usage_perc");
        if (kv == null) kv = gaugeMetric(text, "vllm:gpu_cache_usage_perc");
        m.put("kv", kv);
        // 时延（vLLM 直方图 sum/count → 平均）
        double dsum = sumMetricD(text, "vllm:e2e_request_latency_seconds_sum");
        double dcnt = sumMetricD(text, "vllm:e2e_request_latency_seconds_count");
        m.put("avgLatencyMs", dcnt > 0 ? Math.round(dsum / dcnt * 1000) : null);
        double tsum = sumMetricD(text, "vllm:time_to_first_token_seconds_sum");
        double tcnt = sumMetricD(text, "vllm:time_to_first_token_seconds_count");
        m.put("avgTtftMs", tcnt > 0 ? Math.round(tsum / tcnt * 1000) : null);
        return m;
    }

    @GetMapping("/overview")
    @Operation(summary = "实时负载（并发/队列/KV-cache/累计tokens）")
    public Result<List<Map<String, Object>>> overview() {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (Object[] mo : MODELS) {
            out.add(scrapeOne((Integer) mo[0], (String) mo[1], (String) mo[2]));
        }
        return Result.success(out);
    }

    @GetMapping("/models")
    @Operation(summary = "一体机模型清单（在线 + 今日 tokens/请求）")
    public Result<List<Map<String, Object>>> models() {
        Map<String, Map<String, Object>> today = new HashMap<String, Map<String, Object>>();
        try {
            for (Map<String, Object> r : yitiMapper.todayByModel()) {
                today.put(String.valueOf(r.get("model")), r);
            }
        } catch (Exception ignore) { }
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (Object[] mo : MODELS) {
            int port = (Integer) mo[0];
            String name = (String) mo[1];
            Map<String, Object> live = scrapeOne(port, name, (String) mo[2]);
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("port", port);
            row.put("name", name);
            row.put("type", mo[2]);
            row.put("online", live.get("online"));
            Map<String, Object> t = today.get(name);
            row.put("todayPrompt", t == null ? 0 : num(t.get("promptTokens")));
            row.put("todayGen", t == null ? 0 : num(t.get("genTokens")));
            row.put("todayReq", t == null ? 0 : num(t.get("reqs")));
            row.put("kv", live.get("kv"));
            row.put("running", live.get("running"));
            out.add(row);
        }
        return Result.success(out);
    }

    @GetMapping("/usage")
    @Operation(summary = "按模型×天的 tokens/请求 用量（快照差分）")
    public Result<Map<String, Object>> usage(@RequestParam(required = false) String from,
                                             @RequestParam(required = false) String to) {
        LocalDate end = to == null || to.isEmpty() ? LocalDate.now() : LocalDate.parse(to);
        LocalDate start = from == null || from.isEmpty() ? end.minusDays(6) : LocalDate.parse(from);
        List<Map<String, Object>> rows;
        try {
            rows = yitiMapper.usageByDay(start.toString(), end.toString());
        } catch (Exception e) {
            rows = new ArrayList<Map<String, Object>>();
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("from", start.toString());
        out.put("to", end.toString());
        out.put("rows", rows);
        long prompt = 0, gen = 0, req = 0;
        for (Map<String, Object> r : rows) {
            prompt += num(r.get("promptTokens"));
            gen += num(r.get("genTokens"));
            req += num(r.get("reqs"));
        }
        out.put("totalPrompt", prompt);
        out.put("totalGen", gen);
        out.put("totalReq", req);
        return Result.success(out);
    }

    @GetMapping("/hardware")
    @Operation(summary = "GPU 硬件指标（容器 nvidia-smi 上报）")
    public Result<Map<String, Object>> gpu() {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        List<Map<String, Object>> list;
        int cnt;
        try {
            list = yitiMapper.gpuLatest();
            cnt = yitiMapper.gpuCount();
        } catch (Exception e) {
            list = new ArrayList<Map<String, Object>>();
            cnt = 0;
        }
        out.put("rows", list);
        out.put("collector", cnt > 0);
        // 各卡进程占用（实时，来自 245 GPU 导出服务的 compute-apps）
        List<?> apps = new ArrayList<Object>();
        try {
            String js = fetch(HOST + ":8021/");
            Map<?, ?> root = new ObjectMapper().readValue(js, Map.class);
            Object ap = root.get("apps");
            if (ap instanceof List) apps = (List<?>) ap;
        } catch (Exception ignore) { }
        out.put("apps", apps);
        return Result.success(out);
    }

    @GetMapping("/trend")
    @Operation(summary = "GPU 利用率/显存历史曲线（近 N 小时，按批次聚平均）")
    public Result<List<Map<String, Object>>> trend(@RequestParam(defaultValue = "24") int hours) {
        int h = hours <= 0 ? 24 : Math.min(hours, 24 * 30);
        List<Map<String, Object>> rows;
        try {
            rows = yitiMapper.gpuTrend(h);
        } catch (Exception e) {
            rows = new ArrayList<Map<String, Object>>();
        }
        return Result.success(rows);
    }

    @PostMapping("/scrape")
    @Operation(summary = "手动触发一次采集")
    public Result<String> scrape() {
        try {
            ProcessBuilder pb = new ProcessBuilder("bash", "-lc",
                    "cd /opt/gateway && nohup ./venv/bin/python yiti_metrics_scraper.py >> /var/log/yiti-metrics.log 2>&1 &");
            pb.start();
            return Result.success("已触发采集（约 5 秒后可见）");
        } catch (Exception e) {
            return Result.error("触发失败：" + e.getMessage());
        }
    }

    // ================= 工具 =================

    private static String fetch(String url) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(5000);
            if (conn.getResponseCode() != 200) throw new RuntimeException("HTTP " + conn.getResponseCode());
            BufferedReader r = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
            r.close();
            return sb.toString();
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static long sumMetric(String text, String name) {
        double tot = 0; boolean hit = false;
        for (String line : text.split("\n")) {
            if (line.startsWith(name + "{") || line.startsWith(name + " ")) {
                int sp = line.lastIndexOf(' ');
                if (sp > 0) {
                    try { tot += Double.parseDouble(line.substring(sp + 1).trim()); hit = true; } catch (Exception ignore) { }
                }
            }
        }
        return hit ? Math.round(tot) : 0;
    }

    private static double sumMetricD(String text, String name) {
        double tot = 0;
        for (String line : text.split("\n")) {
            if (line.startsWith(name + "{") || line.startsWith(name + " ")) {
                int sp = line.lastIndexOf(' ');
                if (sp > 0) { try { tot += Double.parseDouble(line.substring(sp + 1).trim()); } catch (Exception ignore) { } }
            }
        }
        return tot;
    }

    private static Double gaugeMetric(String text, String name) {
        for (String line : text.split("\n")) {
            if (line.startsWith(name + "{") || line.startsWith(name + " ")) {
                int sp = line.lastIndexOf(' ');
                if (sp > 0) {
                    try { return Double.parseDouble(line.substring(sp + 1).trim()); } catch (Exception ignore) { }
                }
            }
        }
        return null;
    }

    private static long num(Object o) {
        if (o == null) return 0;
        try { return Math.round(Double.parseDouble(String.valueOf(o))); } catch (Exception e) { return 0; }
    }
}
