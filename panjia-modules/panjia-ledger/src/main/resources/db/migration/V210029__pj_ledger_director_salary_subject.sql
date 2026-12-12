-- 部门收支：人工成本下新增“总监工资”自动支出科目。
-- 口径：总监底薪 + 各店组提成 + 个人业绩提成合计后统一归集到总监所属部门（天街地产），
-- 不再按管辖店组分摊到各门店；报表中单独成行，与普通“工资”行区分。
INSERT INTO pj_ledger_subject (
    id, direction, parent_id, subject_code, subject_name, level, sort_order,
    data_source, status, remark, create_time, update_time
)
VALUES (
    1761500000000000107, 'EXPENSE', 1761500000000000101, 'ZC0106', '总监工资', 2, 2,
    'PAYROLL_DIRECTOR', '0',
    '总监底薪+店组提成+个人业绩提成，统一归集到总监所属部门（天街地产），不再分摊到门店',
    now(), now()
)
ON CONFLICT (id) DO NOTHING;

-- 总监工资紧随“工资”，原科目顺延，保持现有科目编码不变。
UPDATE pj_ledger_subject
SET sort_order = CASE id
    WHEN 1761500000000000103 THEN 3
    WHEN 1761500000000000106 THEN 4
    WHEN 1761500000000000104 THEN 5
    WHEN 1761500000000000105 THEN 6
END,
update_time = now()
WHERE id IN (1761500000000000103, 1761500000000000104, 1761500000000000105, 1761500000000000106);

COMMENT ON COLUMN pj_ledger_subject.data_source IS '数据来源：MANUAL/RECEIVED_DETAIL/PAYROLL_GROSS/PAYROLL_DIRECTOR/PAYROLL_SOCIAL/PAYROLL_COMMERCIAL_INSURANCE/PAYROLL_DORMITORY/PAYROLL_DORMITORY_INCOME';
