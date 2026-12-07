-- ============================================================================
-- 老客户推荐奖：总监审核环节指定具体付款账户（与报销口径一致）
-- 账户来源 pj_ledger_pay_account；出纳转账时只能按指定账户付款
-- ============================================================================

ALTER TABLE pj_referral_apply ADD COLUMN IF NOT EXISTS payment_account_name VARCHAR(100);
COMMENT ON COLUMN pj_referral_apply.payment_account_name IS '总监审核指定的具体付款账户（花照天街公户/人居天街公户/……/建设银行私卡）';
