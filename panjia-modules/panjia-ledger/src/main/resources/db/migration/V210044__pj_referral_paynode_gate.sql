-- ============================================================================
-- 推荐奖恢复「支付节点」等待环节（2026-12）：
--   申请人 → 总监审核 → 支付节点（系统等待）→ 出纳转账 → 结束
--   总监审核通过后流程停留在支付节点，业务状态为「待支付节点」；
--   支付节点到达（指定时间已到 / 结佣审批通过）后，定时任务以系统身份办理该节点，
--   工作流进入出纳转账，业务状态变为「待转账」。
-- 说明：payment_flag = '0' 指向不存在的用户，表示该节点无人工办理人，仅由系统办理。
--       直接修改已发布定义的节点/连线，应用重启后 Warm-Flow 重新加载定义即可生效。
-- ============================================================================

BEGIN;

-- ---------- 支付节点（系统自动等待节点） ----------
INSERT INTO flow_node (id, node_type, definition_id, node_code, node_name, permission_flag, node_ratio,
                      coordinate, any_node_skip, listener_type, listener_path, form_custom, form_path,
                      "version", ext, del_flag, tenant_id, create_time, create_by)
SELECT 1762400000000001316, 1, 1762400000000001301, 'rfa_paynode', '支付节点', '0', '0.000',
       '620,200|620,200', NULL, '', '', 'N', NULL, '1', '[]', '0', '000000', NOW(), '1761100000000000001'
WHERE NOT EXISTS (SELECT 1 FROM flow_node
                  WHERE definition_id = 1762400000000001301 AND node_code = 'rfa_paynode');

-- ---------- 总监审核 → 支付节点 ----------
UPDATE flow_skip
SET next_node_code = 'rfa_paynode', next_node_type = 1,
    skip_name = '审核通过', coordinate = '590,200;610,200'
WHERE id = 1762400000000001323;

-- ---------- 支付节点 → 出纳转账 ----------
INSERT INTO flow_skip (id, definition_id, now_node_code, now_node_type, next_node_code, next_node_type,
                       skip_name, skip_type, skip_condition, coordinate, create_time, create_by, del_flag, tenant_id)
SELECT 1762400000000001327, 1762400000000001301, 'rfa_paynode', 1, 'rfa_cashier', 1, '节点到达', 'PASS', NULL, '650,200;680,200', NOW(), '1761100000000000001', '0', '000000'
WHERE NOT EXISTS (SELECT 1 FROM flow_skip WHERE id = 1762400000000001327);

COMMIT;
