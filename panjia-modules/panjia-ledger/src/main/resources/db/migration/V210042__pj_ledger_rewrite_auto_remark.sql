-- 历史自动落账备注改为业务要求的展示内容：
-- 报销：付款账户 + 交易流水号；推荐奖：付款账户 + 合同号（作废回冲加前缀）。
UPDATE pj_ledger_entry e
SET remark = NULLIF(concat_ws('｜',
        '付款账户 ' || NULLIF(a.payment_account_name, ''),
        '交易流水号 ' || NULLIF(a.transaction_serial_no, '')), ''),
    update_time = now()
FROM pj_reimburse_apply a
WHERE e.source_type = 'REIMBURSE'
  AND e.source_serial_no = a.apply_no;

UPDATE pj_ledger_entry e
SET remark = NULLIF(concat_ws('｜',
        '报销手续费',
        '付款账户 ' || NULLIF(a.payment_account_name, ''),
        '交易流水号 ' || NULLIF(a.transaction_serial_no, '')), ''),
    update_time = now()
FROM pj_reimburse_apply a
WHERE e.source_type = 'REIMBURSE_FEE'
  AND e.source_serial_no = a.apply_no;

UPDATE pj_ledger_entry e
SET remark = NULLIF(concat_ws('｜',
        '报销作废回冲',
        '付款账户 ' || NULLIF(a.payment_account_name, ''),
        '交易流水号 ' || NULLIF(a.transaction_serial_no, '')), ''),
    update_time = now()
FROM pj_reimburse_apply a
WHERE e.source_type = 'REIMBURSE_VOID'
  AND e.source_serial_no = a.apply_no;

UPDATE pj_ledger_entry e
SET remark = NULLIF(concat_ws('｜',
        '付款账户 ' || NULLIF(r.payment_account_name, ''),
        '合同号 ' || NULLIF(r.contract_no, '')), ''),
    update_time = now()
FROM pj_referral_apply r
WHERE e.source_type = 'REFERRAL'
  AND e.source_serial_no = r.apply_no;

UPDATE pj_ledger_entry e
SET remark = NULLIF(concat_ws('｜',
        '老客户推荐奖作废回冲',
        '付款账户 ' || NULLIF(r.payment_account_name, ''),
        '合同号 ' || NULLIF(r.contract_no, '')), ''),
    update_time = now()
FROM pj_referral_apply r
WHERE e.source_type = 'REFERRAL_VOID'
  AND e.source_serial_no = r.apply_no;
