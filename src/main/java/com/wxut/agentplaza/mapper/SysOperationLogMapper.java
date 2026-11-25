package com.wxut.agentplaza.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wxut.agentplaza.entity.SysOperationLog;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

@Mapper
public interface SysOperationLogMapper extends BaseMapper<SysOperationLog> {

    /**
     * 带 user_agent 的插入（仅当日志表存在 user_agent 列时调用）。
     * 不含 create_time，交给 DB 默认值 CURRENT_TIMESTAMP。
     */
    @Insert("INSERT INTO sys_operation_log (user_id, username, operation, method, params, ip, user_agent) "
            + "VALUES (#{userId}, #{username}, #{operation}, #{method}, #{params}, #{ip}, #{userAgent})")
    int insertWithUserAgent(SysOperationLog log);

    /**
     * 按 id 批量取 user_agent（仅当日志表存在 user_agent 列时调用）。
     * 返回列：id、userAgent（camelCase 别名）。
     */
    @Select("<script>SELECT id AS id, user_agent AS userAgent FROM sys_operation_log WHERE id IN "
            + "<foreach collection='ids' item='i' open='(' separator=',' close=')'>#{i}</foreach></script>")
    List<Map<String, Object>> selectUserAgentByIds(@Param("ids") List<Long> ids);

    /** user_agent 列是否存在（1/0），用于「列存在即用、不存在不报错」的兼容判断。 */
    @Select("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = DATABASE() "
            + "AND table_name = 'sys_operation_log' AND column_name = 'user_agent'")
    int countUserAgentColumn();
}
