-- 部门收支：将系统“宿舍收入”科目（PAYROLL_DORMITORY_INCOME）从“营业收入”下移到客户建立的“其他收入”下，
-- 并删除客户在“其他收入”下手工新增的重复“宿舍收入”（MANUAL）。
-- 报表按 data_source 匹配金额（LedgerReportService），与科目层级/位置无关，故仅需调整数据，无需改代码。
-- 注意：其他收入为客户手工建立，其 id 在各环境不同，故一律按 subject_name 定位，不得硬编码 id。

-- 1) 删除客户在“其他收入”下手工新增的重复“宿舍收入”（MANUAL，无任何凭证/流水引用）。
DELETE FROM pj_ledger_subject
WHERE direction = 'INCOME'
  AND data_source = 'MANUAL'
  AND subject_name = '宿舍收入'
  AND parent_id IN (
      SELECT id FROM pj_ledger_subject
      WHERE direction = 'INCOME' AND subject_name = '其他收入'
  );

-- 2) 将系统“宿舍收入”（固定 id 1761500000000000011，PAYROLL_DORMITORY_INCOME）挂到“其他收入”下。
--    level 升为 3，sort_order 排在“银行利息”(sort 1) 之后取 2；已挂到目标父级下则跳过（幂等）。
UPDATE pj_ledger_subject s
SET parent_id = o.id,
    level = 3,
    sort_order = 2,
    update_time = now()
FROM (
    SELECT id FROM pj_ledger_subject
    WHERE direction = 'INCOME' AND subject_name = '其他收入'
    LIMIT 1
) o
WHERE s.id = 1761500000000000011
  AND s.data_source = 'PAYROLL_DORMITORY_INCOME'
  AND s.parent_id <> o.id;
