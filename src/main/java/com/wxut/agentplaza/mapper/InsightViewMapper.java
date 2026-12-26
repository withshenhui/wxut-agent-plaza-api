package com.wxut.agentplaza.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wxut.agentplaza.entity.InsightView;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

@Mapper
public interface InsightViewMapper extends BaseMapper<InsightView> {

    /** 各工作台访问量（真实统计，按访问次数降序） */
    @Select("SELECT workbench, COUNT(*) AS n, MAX(stat_date) AS lastDate FROM insight_view GROUP BY workbench ORDER BY n DESC")
    List<Map<String, Object>> byWorkbench();

    /** 总访问量 */
    @Select("SELECT COUNT(*) FROM insight_view")
    long total();
}
