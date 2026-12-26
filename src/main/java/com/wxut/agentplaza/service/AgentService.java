package com.wxut.agentplaza.service;

import com.wxut.agentplaza.common.PageResult;
import com.wxut.agentplaza.dto.AgentCreateDTO;
import com.wxut.agentplaza.dto.AgentQueryDTO;
import com.wxut.agentplaza.vo.AgentDetailVO;
import com.wxut.agentplaza.vo.AgentVO;
import java.util.List;
import java.util.Map;

public interface AgentService {
    PageResult<AgentVO> search(AgentQueryDTO dto);
    AgentDetailVO getDetail(Long id, Long viewerId, boolean admin);
    List<AgentVO> listRecommended(Long viewerId, boolean admin);
    Map<String, Object> publicStats();
    void create(AgentCreateDTO dto);
    void update(Long id, AgentCreateDTO dto);
    void delete(Long id);
}
