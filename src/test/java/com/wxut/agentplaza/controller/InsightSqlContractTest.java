package com.wxut.agentplaza.controller;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 口径 SQL 契约测试（2026-12-15 精准度核查）：
 * 1) 食堂终端号段必须覆盖全部餐厅（2xxx 二/四餐厅、7xxx 七餐厅、8xxx 八餐厅此前漏算），
 *    同时仍排除段内非餐饮终端；
 * 2) 同学院同年级分位样本 <5 人时 PERCENT_RANK 无意义，档位计算必须带 pn 门槛；
 * 3) 学业成绩按课程去重（补考/重修通过不计挂科、缓考不计），不能按成绩行数计挂科；
 * 4) 成绩明细同样去重，避免同一课程出现两行；学期文案需说明进行中学期成绩未出全。
 */
class InsightSqlContractTest {

    @Test
    void sharedCanteenCoversAllDiningHalls() {
        String p = SceneInsightController.CANTEEN;
        assertTrue(p.contains("1000 AND 8999"), p);
        assertTrue(p.contains("NOT IN (1009,1010,1014,1015,1999)"), p);
    }

    @Test
    void fundingCanteenCoversAllDiningHalls() {
        String p = FundingInsightController.CANTEEN;
        assertTrue(p.contains("1000 AND 8999"), p);
        assertTrue(p.contains("NOT IN (1009,1010,1014,1015,1999)"), p);
        assertFalse(p.contains("5000 AND 6999"), p);
    }

    @Test
    void fundingPercentileMarksPartitionSizeAndGuardsTiny() {
        assertTrue(FundingInsightController.PER_PCT.contains("COUNT(*) OVER (PARTITION BY d.yxmc, d.njmc) AS pn"),
                FundingInsightController.PER_PCT);
        assertEquals("pn >= 5", FundingInsightController.MIN_PART);
    }

    @Test
    void academicAggregatesCourseBestAndSkipsDeferredExams() {
        String cte = SceneInsightController.academicAggCte();
        assertTrue(cte.contains("MAX(zcj)"), cte);
        assertTrue(cte.contains("GROUP BY xh, kcmc"), cte);
        assertTrue(cte.contains("缓考"), cte);
        assertTrue(cte.contains("COALESCE(isdel,'0') <> '1'"), cte);
    }

    @Test
    void academicScoreDetailDedupesCourses() {
        String sql = SceneInsightController.academicScoresSql();
        assertTrue(sql.contains("DISTINCT ON (kcmc)"), sql);
        assertTrue(sql.contains("缓考"), sql);
    }

    @Test
    void academicRangeSaysCurrentTermStillEntering() {
        String t = SceneInsightController.academicRangeText("2025-2026-2");
        assertTrue(t.contains("2025-2026-2"), t);
        assertTrue(t.contains("录入") || t.contains("未出全"), t);
        assertFalse(t.contains("未再同步"), t);
    }

    /**
     * 2026-12-15 黄宇昂（1452532105）核实：请假原因「省外进新兵连」是长期未归的关键背景，
     * 此前 AI 上下文只透传请假类型、丢了原因，导致兵役离校被当成"失联/走宿"线索。
     */
    @Test
    void leaveBackdropCarriesReasonAndMilitaryHint() {
        java.util.Map<String, Object> lv = new java.util.HashMap<>();
        lv.put("start_date", "2026-09-16");
        lv.put("end_date", "2026-11-16");
        lv.put("qjlx", "非常规请假（病假、突发事件等）");
        lv.put("reason", "省外进新兵连");
        String t = SceneInsightController.leaveBackdropText(lv);
        assertTrue(t.contains("进新兵连"), t);
        assertTrue(t.contains("兵役"), t);
    }

    @Test
    void militaryLeaveDetectorAvoidsFalsePositive() {
        assertTrue(SceneInsightController.isMilitaryLeave("积极参加役前训练"));
        assertTrue(SceneInsightController.isMilitaryLeave("省外进新兵连"));
        assertTrue(SceneInsightController.isMilitaryLeave("因征兵入伍 在家等结果"));
        assertFalse(SceneInsightController.isMilitaryLeave("去部队医院看病"));
        assertFalse(SceneInsightController.isMilitaryLeave("周末回家"));
    }

    @Test
    void leaveLineTextKeepsReason() {
        java.util.Map<String, Object> lv = new java.util.HashMap<>();
        lv.put("start_date", "2026-09-16");
        lv.put("qjlx", "非常规请假（病假、突发事件等）");
        lv.put("reason", "省外进新兵连");
        String t = SceneInsightController.leaveLineText(lv);
        assertTrue(t.contains("2026-09-16"), t);
        assertTrue(t.contains("进新兵连"), t);
    }
}
