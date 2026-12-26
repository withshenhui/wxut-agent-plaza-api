-- 能力广场（公开 MCP / Skills 目录 + 个人接入令牌 + 审计）
-- 只新增表，不修改任何现有表。MySQL 8 / agent_plaza。
-- 幂等：重复执行安全（IF NOT EXISTS）。

CREATE TABLE IF NOT EXISTS cap_item (
  id              VARCHAR(64)   NOT NULL COMMENT '能力标识（如 campus-news）',
  kind            VARCHAR(16)   NOT NULL DEFAULT 'mcp' COMMENT 'mcp | skill',
  name            VARCHAR(128)  NOT NULL,
  category        VARCHAR(64)   NOT NULL DEFAULT '',
  level           VARCHAR(16)   NOT NULL DEFAULT 'public' COMMENT 'public | campus',
  status          VARCHAR(16)   NOT NULL DEFAULT 'live' COMMENT 'live | building',
  version         VARCHAR(32)   DEFAULT NULL,
  updated_at      DATE          DEFAULT NULL COMMENT '版本/数据更新日期',
  provider        VARCHAR(128)  DEFAULT NULL,
  icon            VARCHAR(32)   DEFAULT NULL,
  tint            VARCHAR(32)   DEFAULT NULL,
  clients         JSON          DEFAULT NULL COMMENT '可接入客户端 key 数组',
  endpoint        VARCHAR(255)  DEFAULT NULL,
  tagline         VARCHAR(512)  DEFAULT NULL,
  description     TEXT          DEFAULT NULL,
  visibility      VARCHAR(16)   NOT NULL DEFAULT 'public',
  auth_mode       VARCHAR(16)   NOT NULL DEFAULT 'token' COMMENT 'token | public',
  enabled         TINYINT(1)    NOT NULL DEFAULT 1,
  sort_no         INT           NOT NULL DEFAULT 100,
  detail_json     JSON          DEFAULT NULL COMMENT 'tools / dataSources / exclusions / notes / example / skill / dep / toolCountLabel / accessNote',
  created_at      DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  modified_at     DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_cap_item_kind (kind),
  KEY idx_cap_item_level (level),
  KEY idx_cap_item_category (category),
  KEY idx_cap_item_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='能力广场条目（MCP / Skill）';

CREATE TABLE IF NOT EXISTS cap_apply (
  id           BIGINT       NOT NULL AUTO_INCREMENT,
  user_id      BIGINT       DEFAULT NULL,
  user_cid     VARCHAR(64)  DEFAULT NULL,
  username     VARCHAR(128) DEFAULT NULL,
  kind         VARCHAR(16)  NOT NULL DEFAULT 'mcp',
  name         VARCHAR(128) NOT NULL,
  category     VARCHAR(64)  DEFAULT NULL,
  level        VARCHAR(16)  NOT NULL DEFAULT 'public',
  description  TEXT         DEFAULT NULL,
  status       VARCHAR(16)  NOT NULL DEFAULT 'pending' COMMENT 'pending | approved | rejected',
  handle_note  VARCHAR(512) DEFAULT NULL,
  handled_at   DATETIME     DEFAULT NULL,
  created_at   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_cap_apply_user (user_id),
  KEY idx_cap_apply_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='能力上架申请';

CREATE TABLE IF NOT EXISTS cap_token (
  id            BIGINT       NOT NULL AUTO_INCREMENT,
  token_prefix  VARCHAR(16)  NOT NULL COMMENT '令牌前 8 位（wxut_cap_ 之后）用于展示与日志',
  token_hash    CHAR(64)     NOT NULL COMMENT 'SHA-256(raw token)',
  token_cipher  VARCHAR(255) NOT NULL COMMENT 'AES-GCM 密文（服务端密钥派生），仅用于本人详情页再次展示，不存明文',
  user_id       BIGINT       DEFAULT NULL,
  user_cid      VARCHAR(64)  NOT NULL COMMENT '统一身份 cid（CAS 账号）',
  username      VARCHAR(128) DEFAULT NULL,
  display_name  VARCHAR(128) DEFAULT NULL,
  scopes        VARCHAR(128) NOT NULL DEFAULT 'mcp:public',
  expires_at    DATETIME     NOT NULL,
  revoked_at    DATETIME     DEFAULT NULL,
  last_used_at  DATETIME     DEFAULT NULL,
  created_at    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_cap_token_hash (token_hash),
  KEY idx_cap_token_user (user_cid, scopes),
  KEY idx_cap_token_prefix (token_prefix)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='能力广场个人接入令牌（PAT）';

CREATE TABLE IF NOT EXISTS cap_audit (
  id           BIGINT       NOT NULL AUTO_INCREMENT,
  token_id     BIGINT       DEFAULT NULL,
  user_cid     VARCHAR(64)  DEFAULT NULL,
  cap_id       VARCHAR(64)  DEFAULT NULL,
  tool         VARCHAR(64)  DEFAULT NULL,
  duration_ms  INT          DEFAULT NULL,
  `rows`       INT          DEFAULT NULL,
  ip           VARCHAR(64)  DEFAULT NULL,
  ua           VARCHAR(255) DEFAULT NULL,
  ok           TINYINT(1)   NOT NULL DEFAULT 1,
  err_code     VARCHAR(32)  DEFAULT NULL,
  created_at   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_cap_audit_token (token_id),
  KEY idx_cap_audit_cap (cap_id, created_at),
  KEY idx_cap_audit_time (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='能力广场调用审计（不含查询结果正文）';
