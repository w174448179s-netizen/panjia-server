-- 修正“总监工资”科目备注：实际仍沿用原分摊口径（底薪按管辖店组数平摊、店组提成归各组，
-- 个人业绩提成归总监所属部门/天街地产），只是从“工资”行拆出单独成行展示。
UPDATE pj_ledger_subject
SET remark = '底薪按管辖店组数平摊、店组提成归各组，个人业绩提成归总监所属部门（天街地产），单独成行展示',
    update_time = now()
WHERE id = 1761500000000000107
  AND data_source = 'PAYROLL_DIRECTOR';
