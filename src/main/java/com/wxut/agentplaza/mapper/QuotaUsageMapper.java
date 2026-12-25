package com.wxut.agentplaza.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wxut.agentplaza.entity.LlmUsageDaily;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

/**
 * token 每日账本：原子 upsert 累加（并发安全）；日期一律 MySQL CURDATE()，
 * 后端与网关同一时钟，避免 JVM/Python 时区漂移。
 */
@Mapper
public interface QuotaUsageMapper extends BaseMapper<LlmUsageDaily> {

    @Insert("INSERT INTO llm_usage_daily (user_id, stat_date, prompt_tokens, completion_tokens, total_tokens, requests) "
            + "VALUES (#{userId}, CURDATE(), #{prompt}, #{completion}, #{prompt} + #{completion}, 1) "
            + "ON DUPLICATE KEY UPDATE prompt_tokens = prompt_tokens + VALUES(prompt_tokens), "
            + "completion_tokens = completion_tokens + VALUES(completion_tokens), "
            + "total_tokens = total_tokens + VALUES(total_tokens), requests = requests + 1")
    int upsertUsage(@Param("userId") Long userId, @Param("prompt") long prompt, @Param("completion") long completion);

    @Select("SELECT COALESCE(SUM(total_tokens), 0) FROM llm_usage_daily WHERE user_id = #{userId} AND stat_date = CURDATE()")
    long todayTotal(@Param("userId") Long userId);

    @Select("<script>SELECT user_id AS userId, total_tokens AS totalTokens, requests FROM llm_usage_daily "
            + "WHERE stat_date = CURDATE() AND user_id IN "
            + "<foreach item='id' collection='ids' open='(' separator=',' close=')'>#{id}</foreach></script>")
    List<Map<String, Object>> todayByUsers(@Param("ids") List<Long> ids);

    /** 聚合公共 WHERE（接口常量 = 编译期常量，可拼进注解）。 */
    String AGG_WHERE = " FROM llm_usage_daily d JOIN sys_user u ON u.id = d.user_id "
            + "LEFT JOIN sys_college c ON c.id = u.college_id "
            + "WHERE d.stat_date BETWEEN #{from} AND #{to} "
            + "<if test='q != null and q != \"\"'> AND (u.username LIKE CONCAT('%', #{q}, '%') OR u.nickname LIKE CONCAT('%', #{q}, '%'))</if>"
            + "<if test='role != null and role != \"\"'> AND u.role = #{role}</if>";

    @Select("<script>SELECT u.id AS userId, u.username, u.nickname, u.role, u.college_id AS collegeId, c.name AS collegeName, "
            + "COALESCE(SUM(d.prompt_tokens), 0) AS promptTokens, COALESCE(SUM(d.completion_tokens), 0) AS completionTokens, "
            + "COALESCE(SUM(d.total_tokens), 0) AS totalTokens, COALESCE(SUM(d.requests), 0) AS requests"
            + AGG_WHERE
            + " GROUP BY u.id, u.username, u.nickname, u.role, u.college_id, c.name ORDER BY totalTokens DESC, u.id LIMIT #{offset}, #{size}</script>")
    List<Map<String, Object>> usageAgg(@Param("from") String from, @Param("to") String to, @Param("q") String q,
                                       @Param("role") String role, @Param("offset") int offset, @Param("size") int size);

    @Select("<script>SELECT COUNT(DISTINCT d.user_id)" + AGG_WHERE + "</script>")
    long usageCount(@Param("from") String from, @Param("to") String to, @Param("q") String q, @Param("role") String role);

    @Select("<script>SELECT COALESCE(SUM(d.prompt_tokens), 0) AS promptTokens, COALESCE(SUM(d.completion_tokens), 0) AS completionTokens, "
            + "COALESCE(SUM(d.total_tokens), 0) AS totalTokens, COALESCE(SUM(d.requests), 0) AS requests" + AGG_WHERE + "</script>")
    Map<String, Object> usageSum(@Param("from") String from, @Param("to") String to, @Param("q") String q, @Param("role") String role);
}
