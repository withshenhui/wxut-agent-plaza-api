package com.wxut.agentplaza.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

@Mapper
public interface YitiMapper {

    /** 按模型×天 的累计值差分（tokens/请求）。 */
    @Select("SELECT model_name AS model, DATE(ts) AS d, "
            + " (MAX(prompt_tokens)-MIN(prompt_tokens)) AS promptTokens, "
            + " (MAX(gen_tokens)-MIN(gen_tokens)) AS genTokens, "
            + " (MAX(req_success)-MIN(req_success)) AS reqs, COUNT(*) AS snaps "
            + "FROM llm_metric_snapshot WHERE DATE(ts) BETWEEN #{from} AND #{to} "
            + "GROUP BY model_name, DATE(ts) ORDER BY d, model_name")
    List<Map<String, Object>> usageByDay(@Param("from") String from, @Param("to") String to);

    /** 今日各模型 tokens/请求（差分）。 */
    @Select("SELECT model_name AS model, "
            + " (MAX(prompt_tokens)-MIN(prompt_tokens)) AS promptTokens, "
            + " (MAX(gen_tokens)-MIN(gen_tokens)) AS genTokens, "
            + " (MAX(req_success)-MIN(req_success)) AS reqs, MAX(ts) AS lastTs "
            + "FROM llm_metric_snapshot WHERE DATE(ts)=CURRENT_DATE GROUP BY model_name")
    List<Map<String, Object>> todayByModel();

    /** GPU 利用率/显存% 历史曲线（按采集批次聚平均）。 */
    @Select("SELECT ts, AVG(util) AS util, AVG(mem_used * 100.0 / mem_total) AS memPct "
            + "FROM gpu_metric_snapshot WHERE ts >= NOW() - INTERVAL #{hours} HOUR "
            + "GROUP BY ts ORDER BY ts")
    List<Map<String, Object>> gpuTrend(@Param("hours") int hours);

    /** 每张 GPU 的最新一条指标（避免同批多次采集造成的重复展示）。 */
    @Select("SELECT g.gpu_index AS gpuIndex, g.name, g.util, g.mem_used AS memUsed, g.mem_total AS memTotal, g.temp, g.power, g.ts "
            + "FROM gpu_metric_snapshot g JOIN (SELECT gpu_index, MAX(ts) AS mt FROM gpu_metric_snapshot GROUP BY gpu_index) x "
            + "ON g.gpu_index = x.gpu_index AND g.ts = x.mt ORDER BY g.gpu_index")
    List<Map<String, Object>> gpuLatest();

    @Select("SELECT COUNT(*) FROM gpu_metric_snapshot")
    int gpuCount();
}
