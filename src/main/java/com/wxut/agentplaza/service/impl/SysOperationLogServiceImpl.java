package com.wxut.agentplaza.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wxut.agentplaza.common.PageResult;
import com.wxut.agentplaza.entity.SysOperationLog;
import com.wxut.agentplaza.entity.SysUser;
import com.wxut.agentplaza.mapper.SysOperationLogMapper;
import com.wxut.agentplaza.mapper.SysUserMapper;
import com.wxut.agentplaza.service.SysOperationLogService;
import com.wxut.agentplaza.util.UserAgentParser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class SysOperationLogServiceImpl implements SysOperationLogService {

    private final SysOperationLogMapper logMapper;
    private final SysUserMapper userMapper;

    /** user_agent 列是否存在（懒加载缓存）。老库无此列时自动降级，不报错。 */
    private volatile Boolean uaColumnPresent;

    private boolean hasUserAgentColumn() {
        Boolean v = uaColumnPresent;
        if (v == null) {
            try {
                v = logMapper.countUserAgentColumn() > 0;
            } catch (Exception e) {
                v = Boolean.FALSE;
            }
            uaColumnPresent = v;
        }
        return v;
    }

    @Override
    public PageResult<Map<String, Object>> listLogs(String keyword, String from, String to, int page, int size) {
        LambdaQueryWrapper<SysOperationLog> wrapper = new LambdaQueryWrapper<>();
        if (keyword != null && !keyword.isEmpty()) {
            wrapper.and(w -> w.like(SysOperationLog::getUsername, keyword)
                    .or().like(SysOperationLog::getOperation, keyword)
                    .or().like(SysOperationLog::getIp, keyword));
        }
        if (from != null && !from.isEmpty()) wrapper.ge(SysOperationLog::getCreateTime, from + " 00:00:00");
        if (to != null && !to.isEmpty()) wrapper.le(SysOperationLog::getCreateTime, to + " 23:59:59");
        wrapper.orderByDesc(SysOperationLog::getCreateTime);
        Page<SysOperationLog> p = logMapper.selectPage(new Page<>(page, size), wrapper);

        // 操作人显示"姓名（工号）"：批量取本页涉及用户的昵称
        Set<String> names = p.getRecords().stream()
                .map(SysOperationLog::getUsername).filter(u -> u != null && !u.isEmpty())
                .collect(Collectors.toSet());
        Map<String, String> nickOf = new HashMap<>();
        if (!names.isEmpty()) {
            for (SysUser u : userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                    .in(SysUser::getUsername, names).select(SysUser::getUsername, SysUser::getNickname))) {
                nickOf.put(u.getUsername(), u.getNickname() == null ? "" : u.getNickname());
            }
        }
        // 早期日志 username 存的是 sys_user.id（如 1=admin、3=工号），按工号查不到的纯数字补按 id 反查
        java.util.Set<String> missing = names.stream().filter(n -> !nickOf.containsKey(n) && n.matches("\\d+"))
                .collect(Collectors.toSet());
        if (!missing.isEmpty()) {
            for (SysUser u : userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                    .in(SysUser::getId, missing).select(SysUser::getId, SysUser::getUsername, SysUser::getNickname))) {
                if (u.getUsername() != null && !u.getUsername().isEmpty()) {
                    nickOf.put(String.valueOf(u.getId()), u.getUsername() + "·" + (u.getNickname() == null ? "" : u.getNickname()));
                }
            }
        }
        PageResult<Map<String, Object>> out = new PageResult<>();
        out.setTotal(p.getTotal());
        out.setPage(p.getCurrent());
        out.setSize(p.getSize());
        List<Map<String, Object>> records = p.getRecords().stream().map(l -> {
            Map<String, Object> m = new HashMap<>();
            m.put("id", l.getId());
            m.put("username", l.getUsername());
            String nick = nickOf.getOrDefault(l.getUsername(), "");
            if (nick.contains("·")) {
                String[] parts = nick.split("·", 2);
                m.put("operatorName", parts[1] + "（" + parts[0] + "）");
            } else {
                m.put("operatorName", nick.isEmpty() ? l.getUsername() : nick + "（" + l.getUsername() + "）");
            }
            m.put("operation", l.getOperation());
            m.put("method", l.getMethod());
            m.put("params", l.getParams());
            m.put("ip", l.getIp());
            // 浏览器/系统默认空（老数据无 UA 时前端显示「—」），下面按 UA 覆盖
            m.put("browser", "");
            m.put("os", "");
            m.put("createTime", l.getCreateTime());
            return m;
        }).collect(Collectors.toList());

        // 批量补 UA → 解析出浏览器/系统友好名（仅当日志表存在 user_agent 列）
        if (!records.isEmpty() && hasUserAgentColumn()) {
            List<Long> ids = new ArrayList<>();
            for (Map<String, Object> m : records) {
                Object id = m.get("id");
                if (id instanceof Number) ids.add(((Number) id).longValue());
            }
            Map<Long, String> uaById = new HashMap<>();
            if (!ids.isEmpty()) {
                for (Map<String, Object> row : logMapper.selectUserAgentByIds(ids)) {
                    Object id = row.get("id");
                    Object ua = row.get("userAgent");
                    if (id instanceof Number) {
                        uaById.put(((Number) id).longValue(), ua == null ? null : String.valueOf(ua));
                    }
                }
            }
            for (Map<String, Object> m : records) {
                Object id = m.get("id");
                String ua = id instanceof Number ? uaById.get(((Number) id).longValue()) : null;
                m.put("browser", UserAgentParser.parseBrowser(ua));
                m.put("os", UserAgentParser.parseOs(ua));
            }
        }
        out.setRecords(records);
        return out;
    }

    @Override
    public void save(SysOperationLog log) {
        // 列存在则带上 user_agent 落库，否则走通用插入（不含该列），保证老库不报错
        if (hasUserAgentColumn()) {
            logMapper.insertWithUserAgent(log);
        } else {
            logMapper.insert(log);
        }
    }
}
