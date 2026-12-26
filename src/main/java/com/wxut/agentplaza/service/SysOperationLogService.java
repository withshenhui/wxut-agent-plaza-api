package com.wxut.agentplaza.service;

import com.wxut.agentplaza.common.PageResult;
import com.wxut.agentplaza.entity.SysOperationLog;

public interface SysOperationLogService {
    PageResult<java.util.Map<String, Object>> listLogs(String keyword, String from, String to, int page, int size);
    void save(SysOperationLog log);
}
