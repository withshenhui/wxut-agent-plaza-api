-- AI 办事回答反馈与运营后台改进闭环（2026-12）
-- 生产库 agent_plaza 手工执行，幂等。历史库如列已存在可跳过对应 ALTER。

ALTER TABLE office_guide
  ADD COLUMN feedback TINYINT DEFAULT NULL COMMENT '回答反馈：1 有帮助 -1 没帮助',
  ADD COLUMN feedback_reason VARCHAR(120) DEFAULT NULL COMMENT '点踩原因标签',
  ADD COLUMN feedback_note VARCHAR(1000) DEFAULT NULL COMMENT '点踩补充说明',
  ADD COLUMN feedback_at DATETIME DEFAULT NULL COMMENT '反馈时间',
  ADD COLUMN feedback_handled TINYINT NOT NULL DEFAULT 0 COMMENT '差评处理闭环：0 待处理 1 已处理',
  ADD COLUMN feedback_handle_note VARCHAR(1000) DEFAULT NULL COMMENT '处理说明/改进要求，用于优化后续同类回答',
  ADD COLUMN feedback_handled_by BIGINT DEFAULT NULL,
  ADD COLUMN feedback_handled_at DATETIME DEFAULT NULL;
