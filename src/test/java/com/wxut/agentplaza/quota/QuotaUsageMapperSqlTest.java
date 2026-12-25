package com.wxut.agentplaza.quota;

import com.wxut.agentplaza.mapper.QuotaUsageMapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Select;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.*;

/** 账本 SQL 契约：日期必须走 MySQL CURDATE()，累加必须原子 upsert（并发安全）。 */
class QuotaUsageMapperSqlTest {

    private static String insertSql() throws Exception {
        Method m = QuotaUsageMapper.class.getMethod("upsertUsage", Long.class, long.class, long.class);
        return String.join(" ", m.getAnnotation(Insert.class).value());
    }

    private static String selectSql(String name, Class<?>... params) throws Exception {
        Method m = QuotaUsageMapper.class.getMethod(name, params);
        return String.join(" ", m.getAnnotation(Select.class).value());
    }

    @Test
    void upsertUsesCurdateAndAtomicIncrement() throws Exception {
        String sql = insertSql();
        assertTrue(sql.contains("CURDATE()"), "日期必须用 MySQL CURDATE()");
        assertTrue(sql.contains("ON DUPLICATE KEY UPDATE"));
        assertTrue(sql.contains("prompt_tokens = prompt_tokens + VALUES(prompt_tokens)"));
        assertTrue(sql.contains("completion_tokens = completion_tokens + VALUES(completion_tokens)"));
        assertTrue(sql.contains("total_tokens = total_tokens + VALUES(total_tokens)"));
        assertTrue(sql.contains("requests = requests + 1"));
    }

    @Test
    void todayTotalScopedByCurdate() throws Exception {
        String sql = selectSql("todayTotal", Long.class);
        assertTrue(sql.contains("CURDATE()"));
        assertTrue(sql.contains("user_id = #{userId}"));
        assertTrue(sql.contains("COALESCE"));
    }

    @Test
    void todayByUsersUsesForeachIn() throws Exception {
        String sql = selectSql("todayByUsers", java.util.List.class);
        assertTrue(sql.contains("<foreach"));
        assertTrue(sql.contains("CURDATE()"));
    }

    @Test
    void aggJoinsSysUserAndCollege() throws Exception {
        String sql = selectSql("usageAgg", String.class, String.class, String.class, String.class, int.class, int.class);
        assertTrue(sql.contains("JOIN sys_user u ON u.id = d.user_id"));
        assertTrue(sql.contains("LEFT JOIN sys_college c ON c.id = u.college_id"));
        assertTrue(sql.contains("BETWEEN #{from} AND #{to}"));
        assertTrue(sql.contains("ORDER BY totalTokens DESC, u.id"), "同分必须有 u.id tie-breaker，保证跨页排序稳定");
    }
}
