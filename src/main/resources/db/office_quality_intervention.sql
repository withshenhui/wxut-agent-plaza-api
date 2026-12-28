-- AI 办事流 / 智能体运营质量中心（2026-12）
-- 生产库 agent_plaza 手工执行，幂等。

CREATE TABLE IF NOT EXISTS office_guide (
  id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  user_name VARCHAR(100) DEFAULT NULL,
  scenario_key VARCHAR(64) DEFAULT NULL,
  question VARCHAR(1000) NOT NULL,
  guide_json MEDIUMTEXT,
  citations_json MEDIUMTEXT,
  template_id BIGINT DEFAULT NULL,
  template_name VARCHAR(255) DEFAULT NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'generated',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_office_user_time (user_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='AI 办事流办理指引记录';

CREATE TABLE IF NOT EXISTS agent_chat_log (
  id BIGINT NOT NULL AUTO_INCREMENT,
  agent_id BIGINT NOT NULL,
  user_id BIGINT DEFAULT NULL,
  question VARCHAR(1000) DEFAULT NULL,
  hit_count INT NOT NULL DEFAULT 0,
  citation_count INT NOT NULL DEFAULT 0,
  answer_chars INT NOT NULL DEFAULT 0,
  latency_ms INT NOT NULL DEFAULT 0,
  first_token_ms INT DEFAULT NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'ok',
  miss TINYINT NOT NULL DEFAULT 0,
  handled TINYINT NOT NULL DEFAULT 0,
  handled_by BIGINT DEFAULT NULL,
  handled_at DATETIME DEFAULT NULL,
  handle_note VARCHAR(500) DEFAULT NULL,
  feedback TINYINT DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_acl_agent_time (agent_id, created_at),
  KEY idx_acl_time (created_at),
  KEY idx_acl_miss (miss, handled, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='智能体对话质量日志（命中/引用/耗时/反馈/未命中）';

CREATE TABLE IF NOT EXISTS agent_kb_suggestion (
  id BIGINT NOT NULL AUTO_INCREMENT,
  agent_id BIGINT DEFAULT NULL,
  log_id BIGINT DEFAULT NULL,
  question VARCHAR(1000) NOT NULL,
  draft_answer MEDIUMTEXT,
  kb_id BIGINT DEFAULT NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'pending',
  created_by BIGINT DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_aks_status_time (status, created_at),
  KEY idx_aks_log (log_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='未命中问题转知识库补充任务';
