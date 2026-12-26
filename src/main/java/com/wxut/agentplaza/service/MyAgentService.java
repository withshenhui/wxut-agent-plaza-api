package com.wxut.agentplaza.service;

import com.wxut.agentplaza.dto.MyAgentDTO;
import com.wxut.agentplaza.vo.AgentVO;

import java.util.List;
import java.util.Map;

public interface MyAgentService {
    List<AgentVO> listMine(Long userId);
    AgentVO create(Long userId, MyAgentDTO dto);
    AgentVO update(Long userId, Long id, MyAgentDTO dto);
    void delete(Long userId, Long id);
    AgentVO submit(Long userId, Long id, com.wxut.agentplaza.dto.AgentSubmitDTO dto);
    AgentVO withdraw(Long userId, Long id);
    List<Map<String, Object>> kbOptions(Long userId, String scope);
    AgentVO review(Long id, com.wxut.agentplaza.dto.AgentReviewDTO dto);
}
