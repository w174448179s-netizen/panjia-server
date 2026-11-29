-- 清理门店配置同一生效日的重复版本：同一 scope_key + effective_from 仅保留最新一条（id 最大）。
-- 背景：旧保存逻辑在同一天重复保存会追加新版本，历史中显示「同日被新版本替代」；
-- 现保存逻辑已改为同日就地更新，这里清理存量重复数据（批次快照已冻结，不影响历史算薪）。
DELETE FROM pj_payroll_policy_rule p
USING pj_payroll_policy_rule q
WHERE p.scope_type = 'DEPT'
  AND p.scope_key IS NOT NULL
  AND p.effective_from IS NOT NULL
  AND q.scope_type = p.scope_type
  AND q.scope_key = p.scope_key
  AND q.effective_from = p.effective_from
  AND q.id > p.id;
