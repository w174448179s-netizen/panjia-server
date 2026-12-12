-- 社保自动取数口径统一为门店社保基数 baseSocial（原「社保扣减标准」字段下线）
UPDATE pj_ledger_subject
SET remark = '取薪酬配置门店社保基数 × 该部门在职/兼职人数',
    update_time = now()
WHERE data_source = 'PAYROLL_SOCIAL';
