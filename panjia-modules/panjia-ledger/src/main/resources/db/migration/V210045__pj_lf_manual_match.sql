-- 理房通合同匹配结果：支持人工匹配（人工确认后不再参与自动匹配）
ALTER TABLE pj_lf_match_result
    ADD COLUMN IF NOT EXISTS auto_match_status VARCHAR(30),
    ADD COLUMN IF NOT EXISTS match_mode        VARCHAR(10) NOT NULL DEFAULT 'AUTO',
    ADD COLUMN IF NOT EXISTS remark            VARCHAR(500),
    ADD COLUMN IF NOT EXISTS operator_id       BIGINT,
    ADD COLUMN IF NOT EXISTS operator_name     VARCHAR(100),
    ADD COLUMN IF NOT EXISTS operate_time      TIMESTAMP;

COMMENT ON COLUMN pj_lf_match_result.auto_match_status IS '最近一次自动匹配状态（人工匹配后保留原自动结果）';
COMMENT ON COLUMN pj_lf_match_result.match_mode IS '匹配方式：AUTO=自动，MANUAL=手工匹配（不再参与自动匹配）';
COMMENT ON COLUMN pj_lf_match_result.remark IS '手工匹配原因';
COMMENT ON COLUMN pj_lf_match_result.operator_id IS '手工匹配操作人ID';
COMMENT ON COLUMN pj_lf_match_result.operator_name IS '手工匹配操作人';
COMMENT ON COLUMN pj_lf_match_result.operate_time IS '手工匹配时间';
