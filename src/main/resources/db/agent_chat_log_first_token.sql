-- 质量中心时延口径调整（2026-12-28）
-- 新增「首字响应耗时」：提问到首个正文可见字；latency_ms 继续保留为完整回答总耗时。
-- 生产库 agent_plaza 手工执行；旧数据 first_token_ms 为 NULL（不参与首字时延平均）。

ALTER TABLE agent_chat_log
  ADD COLUMN first_token_ms INT DEFAULT NULL COMMENT '首字响应耗时(ms)：提问到首个正文可见字' AFTER latency_ms;
