package com.wxut.agentplaza.controller;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 详情 AI 上下文文案口径测试：
 * 1) coverDays 未统计（null）时不得渲染 "null"，也不能把"0 顿"说成事实而不注明数据口径；
 * 2) 消费数据断供（消费最新日早于宿舍观察窗末日）必须注明"数据截至"；
 * 3) 请假匹配只取窗口内记录，窗口前最近一次请假要作为背景提示，避免 AI 说"从未请假"。
 */
class SceneInsightAiContextTest {

    @Test
    void nullCoverDaysNeverRendersNull() {
        String line = SceneInsightController.consumptionLineText(0, 0.0, null, 30, null, null);
        assertFalse(line.contains("null"), "文本中出现 null: " + line);
        assertTrue(line.contains("未统计") || line.contains("暂无"), "未统计覆盖天数需明确口径: " + line);
    }

    @Test
    void staleConsumptionDataIsAnnotated() {
        // 消费数据截至 11-19，宿舍窗口末日 12-08：0 顿是"数据未入库"不能当行为事实
        String line = SceneInsightController.consumptionLineText(0, 0.0, 0, 30, "2026-11-19", "2026-12-08");
        assertTrue(line.contains("截至 2026-11-19"), "断供应注明数据截至日: " + line);
        assertTrue(line.contains("0 顿"), "保留真实计数: " + line);
    }

    @Test
    void freshConsumptionDataHasNoStaleNote() {
        String line = SceneInsightController.consumptionLineText(60, 600.0, 28, 30, "2026-12-08", "2026-12-08");
        assertTrue(line.contains("60 顿"), line);
        assertTrue(line.contains("28/30"), line);
        assertFalse(line.contains("截至"), "数据新鲜时不加断供提示: " + line);
        assertFalse(line.contains("null"), line);
    }

    @Test
    void recentLeaveBeforeWindowBecomesBackdropNote() {
        Map<String, Object> lv = new HashMap<>();
        lv.put("start_date", "2026-10-20");
        lv.put("end_date", "2026-11-10");
        lv.put("qjlx", "长假");
        String note = SceneInsightController.leaveBackdropText(lv);
        assertTrue(note.contains("2026-10-20"), note);
        assertTrue(note.contains("2026-11-10"), note);
        assertTrue(note.contains("长假"), note);
        assertTrue(note.contains("窗口") || note.contains("观察"), note);
    }

    @Test
    void noRecentLeaveYieldsEmptyNote() {
        assertTrue(SceneInsightController.leaveBackdropText(null).isEmpty());
        Map<String, Object> bad = new HashMap<>();
        bad.put("start_date", null);
        bad.put("end_date", "2026-11-10");
        assertTrue(SceneInsightController.leaveBackdropText(bad).isEmpty());
    }

    @Test
    void dormCaveatTextExplainsNoReturnIsNotAbsence() {
        String note = SceneInsightController.dormCaveatText();
        assertTrue(note.contains("请假离校"), "未归口径须说明请假离校同样无刷卡: " + note);
        assertTrue(note.contains("走宿") || note.contains("外住"), "须提示走宿/外住可能: " + note);
        assertTrue(note.contains("食堂消费"), "须提示用消费佐证白天在校: " + note);
    }

    @Test
    void lateNightBuildingEntryIsCountedAsReturnEvidence() {
        // 28 夜 state=6：其中 11-16 凌晨 01:56 进楼、11-18 当晚 19:31 进楼、11-19 无任何记录
        java.util.List<Map<String, Object>> nights = new java.util.ArrayList<>();
        nights.add(night("2026-11-16", false));
        nights.add(night("2026-11-18", false));
        nights.add(night("2026-11-19", false));
        nights.add(night("2026-11-20", true)); // 已请假的不参与
        java.util.Map<String, java.util.List<String>> entries = new java.util.HashMap<>();
        entries.put("2026-11-17", java.util.Arrays.asList("01:56:00")); // 次日凌晨回楼
        entries.put("2026-11-18", java.util.Arrays.asList("19:31:12")); // 当晚 18 点后进楼
        int n = SceneInsightController.countLateReturnNights(nights, entries);
        assertTrue(n == 2, "应识别 2 夜有进楼记录，实际 " + n);
    }

    private static Map<String, Object> night(String date, boolean onLeave) {
        Map<String, Object> m = new HashMap<>();
        m.put("date", date);
        m.put("onLeave", onLeave);
        return m;
    }

    private static Map<String, Object> dormNight(String date, boolean onLeave, String state) {
        Map<String, Object> m = night(date, onLeave);
        m.put("state", state);
        return m;
    }

    @Test
    void gateCoveredNightsAreMarkedAndExcludedFromNet() {
        // 未归夜 4 夜：11-16（次日凌晨 01:56 回楼）、11-18（当晚 19:31 回楼）、11-19（无记录）、11-20（已请假）；
        // 另有一条晚归行（非 state=6）不应参与核销
        java.util.List<Map<String, Object>> nights = new java.util.ArrayList<>();
        nights.add(dormNight("2026-11-16", false, "6"));
        nights.add(dormNight("2026-11-18", false, "6"));
        nights.add(dormNight("2026-11-19", false, "6"));
        nights.add(dormNight("2026-11-20", true, "6"));
        nights.add(dormNight("2026-11-21", false, "1"));
        java.util.Map<String, java.util.List<String>> entries = new java.util.HashMap<>();
        entries.put("2026-11-17", java.util.Arrays.asList("01:56:00"));
        entries.put("2026-11-18", java.util.Arrays.asList("19:31:12"));
        int covered = SceneInsightController.markGateCovered(nights, entries);
        assertTrue(covered == 2, "应核销 2 夜，实际 " + covered);
        assertTrue(Boolean.TRUE.equals(nights.get(0).get("gateCovered")));
        assertTrue(Boolean.TRUE.equals(nights.get(1).get("gateCovered")));
        assertFalse(Boolean.TRUE.equals(nights.get(2).get("gateCovered")));
        assertFalse(Boolean.TRUE.equals(nights.get(3).get("gateCovered")), "请假夜不参与门禁核销");
        assertFalse(Boolean.TRUE.equals(nights.get(4).get("gateCovered")), "晚归行不参与核销");
        // 净未归 = 未归 4 夜 - 请假 1 夜 - 门禁 2 夜 = 1
        assertTrue(SceneInsightController.netUnreturned(nights) == 1,
                "净未归应为 1，实际 " + SceneInsightController.netUnreturned(nights));
    }

    @Test
    void dormRootTakesChinesePrefix() {
        assertTrue("兰园".equals(SceneInsightController.dormRoot("兰园B2楼 5 505")));
        assertTrue(SceneInsightController.dormRoot(null) == null);
    }

    @Test
    void ethnicityCodesMapToNamesOrNull() {
        assertTrue("汉族".equals(SceneInsightController.mzOf("01")));
        assertTrue("维吾尔族".equals(SceneInsightController.mzOf("05")));
        assertTrue("土家族".equals(SceneInsightController.mzOf("15")));
        // 00=未采集/未知、未知代码一律不渲染原始数字
        assertTrue(SceneInsightController.mzOf("00") == null);
        assertTrue(SceneInsightController.mzOf("99") == null);
        assertTrue(SceneInsightController.mzOf(null) == null);
    }

    @Test
    void politicalStatusCodesMapToNames() {
        assertTrue("中共党员".equals(SceneInsightController.zzmmOf("01")));
        assertTrue("共青团员".equals(SceneInsightController.zzmmOf("03")));
        assertTrue("无党派人士".equals(SceneInsightController.zzmmOf("12")));
        assertTrue("群众".equals(SceneInsightController.zzmmOf("13")));
        assertTrue(SceneInsightController.zzmmOf("99") == null);
    }

    @Test
    void dormAnomalyNoteListsExcludedDaysAndReason() {
        java.util.List<String> days = java.util.Arrays.asList("2026-11-19", "2026-11-20");
        String note = SceneInsightController.dormAnomalyNote(days);
        assertTrue(note.contains("2026-11-19"), note);
        assertTrue(note.contains("剔除") || note.contains("未计入"), note);
        assertTrue(note.contains("断供") || note.contains("异常"), note);
        assertTrue(SceneInsightController.dormAnomalyNote(null).isEmpty());
        assertTrue(SceneInsightController.dormAnomalyNote(java.util.Collections.<String>emptyList()).isEmpty());
    }
}
