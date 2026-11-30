package com.wxut.agentplaza.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wxut.agentplaza.entity.IndNews;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

@Mapper
public interface IndNewsMapper extends BaseMapper<IndNews> {

    @Select("SELECT domain, COUNT(*) AS n FROM ind_news WHERE status='active' AND enrich<>'pending' GROUP BY domain")
    List<Map<String, Object>> countByDomain();

    @Select("SELECT COUNT(*) FROM ind_news WHERE status='active' AND enrich<>'pending' AND DATE(fetched_at)=CURDATE()")
    long todayCount();

    @Select("SELECT COUNT(*) FROM ind_news WHERE enrich='pending' AND status='active'")
    long pendingCount();
}