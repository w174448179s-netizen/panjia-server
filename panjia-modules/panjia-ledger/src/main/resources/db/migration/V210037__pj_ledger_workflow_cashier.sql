-- ============================================================================
-- 审批统一走工作流（2026-12）：
--   1) 报销：申请人 → 总监审核 → 出纳转账（附图 + 交易流水号）→ 结束
--   2) 推荐奖：申请人 → 总监审核 → 出纳转账 → 结束
--   3) 收支核对：出纳提交 → 总监审核 → 结束
--   4) 移除「收支信息管理」页面上的“总监批量审核”按钮权限（审批改走待办）
-- 说明：直接修改已发布定义的节点/连线，应用重启后 Warm-Flow 重新加载定义即可生效。
-- ============================================================================

BEGIN;

-- ---------- 一、报销：总监审核后增加“出纳转账”节点 ----------
INSERT INTO flow_node (id, node_type, definition_id, node_code, node_name, permission_flag, node_ratio,
                      coordinate, any_node_skip, listener_type, listener_path, form_custom, form_path,
                      "version", ext, del_flag, tenant_id, create_time, create_by)
SELECT 1762400000000001114, 1, 1762400000000001101, 'rbi_cashier', '出纳转账', 'role:1761300000000000012', '0.000',
       '660,200|660,200', NULL, '', '', 'N', NULL, '1',
       '[{"code":"ButtonPermissionEnum","value":"file"}]', '0', '000000', NOW(), '1761100000000000001'
WHERE NOT EXISTS (SELECT 1 FROM flow_node WHERE id = 1762400000000001114);

-- 总监审核通过 → 出纳转账（原为直接到结束）
UPDATE flow_skip
SET next_node_code = 'rbi_cashier', next_node_type = 1, skip_name = '审核通过', coordinate = '590,200;630,200'
WHERE id = 1762400000000001123 AND next_node_code = 'rbi_end';

-- 出纳转账 → 结束
INSERT INTO flow_skip (id, definition_id, now_node_code, now_node_type, next_node_code, next_node_type,
                       skip_name, skip_type, skip_condition, coordinate, create_time, create_by, del_flag, tenant_id)
SELECT 1762400000000001125, 1762400000000001101, 'rbi_cashier', 1, 'rbi_end', 2, '已转账', 'PASS', NULL, '690,200;700,200', NOW(), '1761100000000000001', '0', '000000'
WHERE NOT EXISTS (SELECT 1 FROM flow_skip WHERE id = 1762400000000001125);

-- ---------- 二、推荐奖：总监审核 → 出纳转账 ----------
INSERT INTO flow_node (id, node_type, definition_id, node_code, node_name, permission_flag, node_ratio,
                      coordinate, any_node_skip, listener_type, listener_path, form_custom, form_path,
                      "version", ext, del_flag, tenant_id, create_time, create_by)
SELECT 1762400000000001315, 1, 1762400000000001301, 'rfa_cashier', '出纳转账', 'role:1761300000000000012', '0.000',
       '700,200|700,200', NULL, '', '', 'N', NULL, '1',
       '[{"code":"ButtonPermissionEnum","value":"file"}]', '0', '000000', NOW(), '1761100000000000001'
WHERE NOT EXISTS (SELECT 1 FROM flow_node WHERE id = 1762400000000001315);

-- 总监审核通过 → 出纳转账（原为直接到结束）
UPDATE flow_skip
SET next_node_code = 'rfa_cashier', next_node_type = 1, skip_name = '审核通过', coordinate = '590,200;680,200'
WHERE id = 1762400000000001323 AND next_node_code = 'rfa_end';

-- 出纳转账 → 结束
INSERT INTO flow_skip (id, definition_id, now_node_code, now_node_type, next_node_code, next_node_type,
                       skip_name, skip_type, skip_condition, coordinate, create_time, create_by, del_flag, tenant_id)
SELECT 1762400000000001326, 1762400000000001301, 'rfa_cashier', 1, 'rfa_end', 2, '已转账', 'PASS', NULL, '730,200;760,200', NOW(), '1761100000000000001', '0', '000000'
WHERE NOT EXISTS (SELECT 1 FROM flow_skip WHERE id = 1762400000000001326);

-- ---------- 三、收支核对：出纳提交 → 总监审核 ----------
INSERT INTO flow_definition (id, flow_code, flow_name, model_value, category, "version", is_publish,
                            form_custom, form_path, activity_status, listener_type, listener_path, ext,
                            create_time, create_by, update_time, update_by, del_flag, tenant_id)
SELECT 1762400000000001501, 'ledger_check', '收支核对审批', 'CLASSICS', '1762300000000000200', '1', 1,
       'N', '/ledger/check', 1, NULL, NULL, NULL,
       NOW(), '1761100000000000001', NULL, NULL, '0', '000000'
WHERE NOT EXISTS (SELECT 1 FROM flow_definition WHERE flow_code = 'ledger_check');

INSERT INTO flow_node (id, node_type, definition_id, node_code, node_name, permission_flag, node_ratio,
                      coordinate, any_node_skip, listener_type, listener_path, form_custom, form_path,
                      "version", ext, del_flag, tenant_id, create_time, create_by)
SELECT 1762400000000001510, 0, 1762400000000001501, 'lck_start', '开始', NULL, '0.000',
       '200,200|200,200', NULL, NULL, NULL, 'N', NULL, '1', '[]', '0', '000000', NOW(), '1761100000000000001'
WHERE NOT EXISTS (SELECT 1 FROM flow_node WHERE id = 1762400000000001510);

INSERT INTO flow_node (id, node_type, definition_id, node_code, node_name, permission_flag, node_ratio,
                      coordinate, any_node_skip, listener_type, listener_path, form_custom, form_path,
                      "version", ext, del_flag, tenant_id, create_time, create_by)
SELECT 1762400000000001511, 1, 1762400000000001501, 'lck_applicant', '出纳提交', '${initiator}', '0.000',
       '360,200|360,200', NULL, '', '', 'N', NULL, '1',
       '[{"code":"ButtonPermissionEnum","value":"back,termination,file,copy"}]', '0', '000000', NOW(), '1761100000000000001'
WHERE NOT EXISTS (SELECT 1 FROM flow_node WHERE id = 1762400000000001511);

INSERT INTO flow_node (id, node_type, definition_id, node_code, node_name, permission_flag, node_ratio,
                      coordinate, any_node_skip, listener_type, listener_path, form_custom, form_path,
                      "version", ext, del_flag, tenant_id, create_time, create_by)
SELECT 1762400000000001512, 1, 1762400000000001501, 'lck_director', '总监审核', 'role:1761300000000000010', '0.000',
       '540,200|540,200', NULL, '', '', 'N', NULL, '1',
       '[{"code":"ButtonPermissionEnum","value":"back,termination,copy,transfer,trust,file"}]', '0', '000000', NOW(), '1761100000000000001'
WHERE NOT EXISTS (SELECT 1 FROM flow_node WHERE id = 1762400000000001512);

INSERT INTO flow_node (id, node_type, definition_id, node_code, node_name, permission_flag, node_ratio,
                      coordinate, any_node_skip, listener_type, listener_path, form_custom, form_path,
                      "version", ext, del_flag, tenant_id, create_time, create_by)
SELECT 1762400000000001513, 2, 1762400000000001501, 'lck_end', '结束', NULL, '0.000',
       '760,200|760,200', NULL, NULL, NULL, 'N', NULL, '1', '[]', '0', '000000', NOW(), '1761100000000000001'
WHERE NOT EXISTS (SELECT 1 FROM flow_node WHERE id = 1762400000000001513);

INSERT INTO flow_skip (id, definition_id, now_node_code, now_node_type, next_node_code, next_node_type,
                       skip_name, skip_type, skip_condition, coordinate, create_time, create_by, del_flag, tenant_id)
SELECT 1762400000000001520, 1762400000000001501, 'lck_start', 0, 'lck_applicant', 1, NULL, 'PASS', NULL, '220,200;310,200', NOW(), '1761100000000000001', '0', '000000'
WHERE NOT EXISTS (SELECT 1 FROM flow_skip WHERE id = 1762400000000001520);

INSERT INTO flow_skip (id, definition_id, now_node_code, now_node_type, next_node_code, next_node_type,
                       skip_name, skip_type, skip_condition, coordinate, create_time, create_by, del_flag, tenant_id)
SELECT 1762400000000001521, 1762400000000001501, 'lck_applicant', 1, 'lck_director', 1, NULL, 'PASS', NULL, '410,200;490,200', NOW(), '1761100000000000001', '0', '000000'
WHERE NOT EXISTS (SELECT 1 FROM flow_skip WHERE id = 1762400000000001521);

INSERT INTO flow_skip (id, definition_id, now_node_code, now_node_type, next_node_code, next_node_type,
                       skip_name, skip_type, skip_condition, coordinate, create_time, create_by, del_flag, tenant_id)
SELECT 1762400000000001523, 1762400000000001501, 'lck_director', 1, 'lck_end', 2, '审核通过', 'PASS', NULL, '590,200;700,200', NOW(), '1761100000000000001', '0', '000000'
WHERE NOT EXISTS (SELECT 1 FROM flow_skip WHERE id = 1762400000000001523);

INSERT INTO flow_skip (id, definition_id, now_node_code, now_node_type, next_node_code, next_node_type,
                       skip_name, skip_type, skip_condition, coordinate, create_time, create_by, del_flag, tenant_id)
SELECT 1762400000000001524, 1762400000000001501, 'lck_director', 1, 'lck_applicant', 1, '驳回', 'REJECT', NULL, '540,320;360,320', NOW(), '1761100000000000001', '0', '000000'
WHERE NOT EXISTS (SELECT 1 FROM flow_skip WHERE id = 1762400000000001524);

-- ---------- 四、移除“总监批量审核”按钮权限（审批走工作流待办） ----------
DELETE FROM sys_role_menu WHERE menu_id = 1761400000000002563;
DELETE FROM sys_menu WHERE menu_id = 1761400000000002563;

COMMIT;
