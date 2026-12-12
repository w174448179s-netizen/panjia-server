-- ============================================================================
-- 流程分类调整（2026-12）：
-- 原所有 Panjia 流程都挂在“薪酬审批”一个分类下。按业务场景拆分为：
--   薪酬审批 / 费用审批 / 业绩审批 / 考勤审批
-- 不再使用“财务”“人事”这类部门维度命名；职级变动通知归入薪酬业务。
-- ============================================================================

BEGIN;

INSERT INTO flow_category (category_id, parent_id, ancestors, category_name, order_num, del_flag,
                           create_dept, create_by, create_time)
SELECT 1762300000000000201, 0, '', '费用审批', 2, '0', 1761000000000000100, 1761100000000000001, NOW()
WHERE NOT EXISTS (SELECT 1 FROM flow_category WHERE category_id = 1762300000000000201);

INSERT INTO flow_category (category_id, parent_id, ancestors, category_name, order_num, del_flag,
                           create_dept, create_by, create_time)
SELECT 1762300000000000202, 0, '', '业绩审批', 3, '0', 1761000000000000100, 1761100000000000001, NOW()
WHERE NOT EXISTS (SELECT 1 FROM flow_category WHERE category_id = 1762300000000000202);

INSERT INTO flow_category (category_id, parent_id, ancestors, category_name, order_num, del_flag,
                           create_dept, create_by, create_time)
SELECT 1762300000000000203, 0, '', '考勤审批', 4, '0', 1761000000000000100, 1761100000000000001, NOW()
WHERE NOT EXISTS (SELECT 1 FROM flow_category WHERE category_id = 1762300000000000203);

-- 费用：报销 / 报销作废 / 推荐奖 / 推荐奖作废 / 收支核对
UPDATE flow_definition
SET category = '1762300000000000201', update_time = NOW()
WHERE flow_code IN ('reimb_apply', 'reimb_void', 'referral_apply', 'referral_void', 'ledger_check');

-- 业绩：新签调整 / 实收调整 / 实收业绩 / 退单
UPDATE flow_definition
SET category = '1762300000000000202', update_time = NOW()
WHERE flow_code IN ('perf_adjust', 'perf_received_adjust', 'perf_received', 'perf_refund');

-- 考勤：考勤月度 / 考勤修改 / 积分月度
UPDATE flow_definition
SET category = '1762300000000000203', update_time = NOW()
WHERE flow_code IN ('attendance_approval', 'attendance_rectify', 'score_approval');

-- 职级变动属于薪酬业务，归入薪酬审批
UPDATE flow_definition
SET category = '1762300000000000200', update_time = NOW()
WHERE flow_code IN ('payroll_promotion');

COMMIT;
