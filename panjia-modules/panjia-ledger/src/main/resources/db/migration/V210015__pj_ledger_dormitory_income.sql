-- 部门收支：新增“宿舍收入”自动收入科目。
-- 金额 = 除总监所属部门（天街地产）外，其他部门的宿舍支出合计；
-- 与“员工宿舍费用”支出对冲后，公司整体净额为 0，费用实际由门店承担、收入归天街地产。
INSERT INTO pj_ledger_subject (
    id, direction, parent_id, subject_code, subject_name, level, sort_order,
    data_source, status, remark, create_time, update_time
)
VALUES (
    1761500000000000011, 'INCOME', 1761500000000000001, 'SR0105', '宿舍收入', 2, 4,
    'PAYROLL_DORMITORY_INCOME', '0',
    '其他部门员工宿舍支出汇总到天街地产（总监所属部门）',
    now(), now()
)
ON CONFLICT (id) DO NOTHING;

-- 门店成本下的自动宿舍费科目若仍名为“宿舍收入”，更名为“员工宿舍费用”，避免与收入科目重名。
UPDATE pj_ledger_subject
SET subject_name = '员工宿舍费用', update_time = now()
WHERE data_source = 'PAYROLL_DORMITORY'
  AND subject_name = '宿舍收入';

COMMENT ON COLUMN pj_ledger_subject.data_source IS '数据来源：MANUAL/RECEIVED_DETAIL/PAYROLL_GROSS/PAYROLL_SOCIAL/PAYROLL_COMMERCIAL_INSURANCE/PAYROLL_DORMITORY/PAYROLL_DORMITORY_INCOME';
