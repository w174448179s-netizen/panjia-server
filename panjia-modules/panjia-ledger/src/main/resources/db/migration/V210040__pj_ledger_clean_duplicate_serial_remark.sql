-- 清理历史自动落账分录备注中重复出现的流水号（报销/推荐奖单号）。
-- 报表钻取已单独展示“记账流水号”列，备注不再重复该单号。
UPDATE pj_ledger_entry
SET remark = NULLIF(TRIM(REGEXP_REPLACE(
        REPLACE(REPLACE(remark, source_serial_no, ''), '｜', ' '),
        '\s{2,}', ' ', 'g')), ''),
    update_time = now()
WHERE source_type IN ('REIMBURSE', 'REIMBURSE_FEE', 'REIMBURSE_VOID', 'REFERRAL', 'REFERRAL_VOID')
  AND source_serial_no IS NOT NULL
  AND remark LIKE '%' || source_serial_no || '%';
