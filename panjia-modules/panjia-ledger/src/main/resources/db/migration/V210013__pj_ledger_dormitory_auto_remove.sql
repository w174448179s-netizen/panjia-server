-- 员工宿舍费用：沿用客户已建在门店成本下的科目（ZC0209），仅把数据来源改为系统自动，
-- 名称/编码/所属层级保持不变，无需改动代码。
-- 先移除 V210012 在人工成本下新增的自动科目。
DELETE FROM pj_ledger_entry WHERE subject_id = 1761500000000000107;
DELETE FROM pj_ledger_subject WHERE id = 1761500000000000107;

-- 客户已建科目改为自动取数
UPDATE pj_ledger_subject
SET data_source = 'PAYROLL_DORMITORY',
    remark = '住宿舍员工宿舍费合计：个人自定义金额优先，未配置取门店 dormStandard，再回退全局 dormitoryFee',
    update_time = now()
WHERE subject_code = 'ZC0209'
  AND parent_id = 1761500000000000201;

-- 客户未建该科目时兜底新建（编码/名称/层级与门店成本下其他科目一致）
INSERT INTO pj_ledger_subject (
    id, direction, parent_id, subject_code, subject_name, level, sort_order,
    data_source, status, remark, create_time, update_time
)
SELECT 1761500000000000107, 'EXPENSE', 1761500000000000201, 'ZC0209', '员工宿舍费用', 2, 6,
       'PAYROLL_DORMITORY', '0',
       '住宿舍员工宿舍费合计：个人自定义金额优先，未配置取门店 dormStandard，再回退全局 dormitoryFee',
       now(), now()
WHERE NOT EXISTS (
    SELECT 1 FROM pj_ledger_subject
    WHERE subject_code = 'ZC0209' AND parent_id = 1761500000000000201
);

-- 人工成本下原科目排序恢复（撤销 V210012 的顺延，回到 V210010 后的顺序）
UPDATE pj_ledger_subject SET sort_order = 4, update_time = now() WHERE id = 1761500000000000104;
UPDATE pj_ledger_subject SET sort_order = 5, update_time = now() WHERE id = 1761500000000000105;

COMMENT ON COLUMN pj_ledger_subject.data_source IS '数据来源：MANUAL/RECEIVED_DETAIL/PAYROLL_GROSS/PAYROLL_SOCIAL/PAYROLL_COMMERCIAL_INSURANCE/PAYROLL_DORMITORY';
