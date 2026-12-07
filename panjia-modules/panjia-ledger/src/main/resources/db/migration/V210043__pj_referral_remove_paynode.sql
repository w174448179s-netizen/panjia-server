-- ============================================================================
-- 推荐奖流程去掉「支付节点」等待节点（2026-12）：
--   总监审核通过后直接进入出纳转账，不再经过 rfa_paynode。
-- 背景：V210037 早期版本已在部分环境创建了 rfa_paynode 节点及连线，
--       后续内容调整为直连 rfa_cashier，这里对已应用旧版本的环境做幂等修正。
-- ============================================================================

BEGIN;

-- 总监审核 → 出纳转账（替代原 rfa_paynode 等待节点）
UPDATE flow_skip
SET next_node_code = 'rfa_cashier', next_node_type = 1,
    skip_name = '审核通过', coordinate = '590,200;680,200'
WHERE id = 1762400000000001323 AND next_node_code = 'rfa_paynode';

-- 删除支付节点相关连线与节点（不存在时为空操作）
DELETE FROM flow_skip WHERE id = 1762400000000001325;
DELETE FROM flow_skip WHERE now_node_code = 'rfa_paynode' OR next_node_code = 'rfa_paynode';
DELETE FROM flow_node WHERE node_code = 'rfa_paynode' AND definition_id = 1762400000000001301;

COMMIT;
