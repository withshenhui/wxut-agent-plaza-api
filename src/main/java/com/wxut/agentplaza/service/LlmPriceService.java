package com.wxut.agentplaza.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wxut.agentplaza.common.PageResult;
import com.wxut.agentplaza.entity.LlmPriceModel;
import com.wxut.agentplaza.entity.LlmPriceSnapshot;
import com.wxut.agentplaza.mapper.LlmPriceModelMapper;
import com.wxut.agentplaza.mapper.LlmPriceSnapshotMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 大模型价格雷达：当前价格库 + 每日快照。
 * 前台 /llm-price/data、/llm-price/history 实时读库；后台维护价格后前台即刻生效；
 * 每日 02:10 自动把当前价格库写入快照表，趋势图随快照积累成形。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LlmPriceService {

    private final LlmPriceModelMapper modelMapper;
    private final LlmPriceSnapshotMapper snapshotMapper;

    private static final DateTimeFormatter D = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    /** 快照日期与定时任务一律按北京时间，避免服务器 JVM 时区（UTC）导致日期/触发点偏移 */
    private static final ZoneId CN = ZoneId.of("Asia/Shanghai");

    /** 雷达页当前数据（结构与原单文件 __INLINE_DATA__ 一致） */
    public Map<String, Object> data() {
        List<LlmPriceModel> ms = activeModels();
        List<Map<String, Object>> models = new ArrayList<>();
        LinkedHashSet<String> vendors = new LinkedHashSet<>();
        LocalDate updated = null;
        for (LlmPriceModel m : ms) {
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("id", m.getModelKey());
            o.put("name", m.getName());
            o.put("vendor", m.getVendor());
            o.put("input", m.getInput());
            o.put("output", m.getOutput());
            o.put("cacheInput", m.getCacheInput());
            o.put("context", m.getContext());
            o.put("scenarios", splitScenarios(m.getScenarios()));
            o.put("bestFor", m.getBestFor());
            o.put("note", m.getNote());
            models.add(o);
            vendors.add(m.getVendor());
            if (m.getUpdatedAt() != null) {
                LocalDate d = m.getUpdatedAt().toLocalDate();
                if (updated == null || d.isAfter(updated)) updated = d;
            }
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("updated", updated == null ? LocalDate.now(CN).format(D) : updated.format(D));
        r.put("currency", "CNY");
        r.put("unit", "元/百万 tokens");
        r.put("source", "后台价格库维护 · 官方定价页人工核实");
        r.put("disclaimer", "价格为人工核实的公开标价，可能存在时段/活动差异，请以官方最新公布为准。");
        r.put("vendors", new ArrayList<>(vendors));
        r.put("models", models);
        return r;
    }

    /** 趋势图历史快照（近 days 天） */
    public Map<String, Object> history(int days) {
        LocalDate from = LocalDate.now(CN).minusDays(Math.max(1, days));
        List<LlmPriceSnapshot> ss = snapshotMapper.selectList(new LambdaQueryWrapper<LlmPriceSnapshot>()
                .ge(LlmPriceSnapshot::getSnapDate, from)
                .orderByAsc(LlmPriceSnapshot::getSnapDate)
                .orderByAsc(LlmPriceSnapshot::getId));
        Map<LocalDate, List<Map<String, Object>>> byDate = new LinkedHashMap<>();
        for (LlmPriceSnapshot s : ss) {
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("id", s.getModelKey());
            o.put("name", s.getName());
            o.put("vendor", s.getVendor());
            o.put("input", s.getInput());
            o.put("output", s.getOutput());
            o.put("cacheInput", s.getCacheInput());
            byDate.computeIfAbsent(s.getSnapDate(), k -> new ArrayList<>()).add(o);
        }
        List<Map<String, Object>> snaps = new ArrayList<>();
        for (Map.Entry<LocalDate, List<Map<String, Object>>> e : byDate.entrySet()) {
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("date", e.getKey().format(D));
            o.put("models", e.getValue());
            snaps.add(o);
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("unit", "元/百万 tokens");
        r.put("snapshots", snaps);
        r.put("updated", snaps.isEmpty() ? null : snaps.get(snaps.size() - 1).get("date"));
        return r;
    }

    public PageResult<LlmPriceModel> adminPage(int page, int size, String keyword) {
        LambdaQueryWrapper<LlmPriceModel> w = new LambdaQueryWrapper<>();
        if (keyword != null && !keyword.trim().isEmpty()) {
            String k = keyword.trim();
            w.and(q -> q.like(LlmPriceModel::getName, k)
                    .or().like(LlmPriceModel::getVendor, k)
                    .or().like(LlmPriceModel::getModelKey, k));
        }
        w.orderByAsc(LlmPriceModel::getSortOrder).orderByAsc(LlmPriceModel::getId);
        return PageResult.of(modelMapper.selectPage(new Page<>(page, size), w));
    }

    /** 后台改价：仅白名单字段；updated_at 由 DB 自动刷新 → 前台数据日期即刻变化 */
    @Transactional
    public LlmPriceModel update(Long id, LlmPriceModel dto) {
        LlmPriceModel cur = modelMapper.selectById(id);
        if (cur == null) throw new IllegalArgumentException("价格条目不存在: " + id);
        if (dto.getName() != null) cur.setName(dto.getName());
        if (dto.getVendor() != null) cur.setVendor(dto.getVendor());
        if (dto.getInput() != null) cur.setInput(dto.getInput());
        if (dto.getOutput() != null) cur.setOutput(dto.getOutput());
        cur.setCacheInput(dto.getCacheInput());
        if (dto.getContext() != null) cur.setContext(dto.getContext());
        if (dto.getScenarios() != null) cur.setScenarios(dto.getScenarios());
        if (dto.getBestFor() != null) cur.setBestFor(dto.getBestFor());
        if (dto.getNote() != null) cur.setNote(dto.getNote());
        if (dto.getStatus() != null) cur.setStatus(dto.getStatus());
        // 置空让 MyBatis-Plus 跳过该列，交由 DB ON UPDATE CURRENT_TIMESTAMP 刷新（否则旧值被写回、数据日期不变）
        cur.setUpdatedAt(null);
        modelMapper.updateById(cur);
        return modelMapper.selectById(id);
    }

    /** 把当前价格库写入今日快照（同日重复调用幂等） */
    @Transactional
    public int snapshotToday() {
        LocalDate today = LocalDate.now(CN);
        int n = 0;
        for (LlmPriceModel m : activeModels()) {
            Long exists = snapshotMapper.selectCount(new LambdaQueryWrapper<LlmPriceSnapshot>()
                    .eq(LlmPriceSnapshot::getSnapDate, today)
                    .eq(LlmPriceSnapshot::getModelKey, m.getModelKey()));
            if (exists != null && exists > 0) continue;
            LlmPriceSnapshot s = new LlmPriceSnapshot();
            s.setSnapDate(today);
            s.setModelKey(m.getModelKey());
            s.setName(m.getName());
            s.setVendor(m.getVendor());
            s.setInput(m.getInput());
            s.setOutput(m.getOutput());
            s.setCacheInput(m.getCacheInput());
            snapshotMapper.insert(s);
            n++;
        }
        log.info("[llm-price] 今日快照写入 {} 条 ({})", n, today);
        return n;
    }

    /** 快照概览：日期 + 条数（倒序） */
    public List<Map<String, Object>> snapshotSummary() {
        List<LlmPriceSnapshot> ss = snapshotMapper.selectList(new LambdaQueryWrapper<LlmPriceSnapshot>()
                .orderByDesc(LlmPriceSnapshot::getSnapDate));
        Map<LocalDate, Integer> cnt = new LinkedHashMap<>();
        for (LlmPriceSnapshot s : ss) cnt.merge(s.getSnapDate(), 1, Integer::sum);
        List<Map<String, Object>> r = new ArrayList<>();
        for (Map.Entry<LocalDate, Integer> e : cnt.entrySet()) {
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("date", e.getKey().format(D));
            o.put("count", e.getValue());
            r.add(o);
        }
        return r;
    }

    /** 每日 02:10 自动快照，趋势线随天数积累 */
    @Scheduled(cron = "0 10 2 * * ?", zone = "Asia/Shanghai")
    public void dailySnapshot() {
        try {
            snapshotToday();
        } catch (Exception e) {
            log.error("[llm-price] 每日快照失败", e);
        }
    }

    private List<LlmPriceModel> activeModels() {
        return modelMapper.selectList(new LambdaQueryWrapper<LlmPriceModel>()
                .eq(LlmPriceModel::getStatus, 1)
                .orderByAsc(LlmPriceModel::getSortOrder)
                .orderByAsc(LlmPriceModel::getId));
    }

    private List<String> splitScenarios(String s) {
        if (s == null || s.trim().isEmpty()) return new ArrayList<>();
        return Arrays.stream(s.split(",")).map(String::trim).filter(x -> !x.isEmpty()).collect(Collectors.toList());
    }
}