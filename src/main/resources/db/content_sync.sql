-- 内容定时同步（门户新闻 / 校内通知）台账与运行记录
CREATE TABLE IF NOT EXISTS content_sync_doc (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  job VARCHAR(20) NOT NULL COMMENT 'news | notice',
  doc_id VARCHAR(64) NOT NULL COMMENT '源库文档 id',
  title VARCHAR(500) DEFAULT NULL,
  category VARCHAR(120) DEFAULT NULL,
  release_time VARCHAR(40) DEFAULT NULL,
  doc_hash VARCHAR(64) DEFAULT NULL,
  kb_id BIGINT DEFAULT NULL,
  kb_file_id BIGINT DEFAULT NULL,
  state VARCHAR(20) NOT NULL DEFAULT 'done' COMMENT 'done | failed',
  error_msg VARCHAR(500) DEFAULT NULL,
  synced_at DATETIME DEFAULT NULL,
  created_at DATETIME DEFAULT NULL,
  updated_at DATETIME DEFAULT NULL,
  UNIQUE KEY uk_job_doc (job, doc_id),
  KEY idx_job_state (job, state),
  KEY idx_kb_file (kb_file_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='门户新闻/校内通知同步台账';

CREATE TABLE IF NOT EXISTS content_sync_run (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  job VARCHAR(20) NOT NULL COMMENT 'all | news | notice',
  trigger_type VARCHAR(20) DEFAULT NULL COMMENT 'manual | schedule | preview',
  mode VARCHAR(20) DEFAULT NULL COMMENT 'preview | sync',
  status VARCHAR(20) DEFAULT NULL COMMENT 'running | success | partial | failed',
  total_count INT DEFAULT 0,
  new_count INT DEFAULT 0,
  updated_count INT DEFAULT 0,
  unchanged_count INT DEFAULT 0,
  skipped_count INT DEFAULT 0,
  failed_count INT DEFAULT 0,
  summary VARCHAR(1000) DEFAULT NULL,
  detail_json MEDIUMTEXT,
  started_at DATETIME DEFAULT NULL,
  finished_at DATETIME DEFAULT NULL,
  KEY idx_started (started_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='门户新闻/校内通知同步运行记录';
