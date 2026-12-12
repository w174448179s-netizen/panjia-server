-- 对公账户流水（民生银行）：补充真实导出列
ALTER TABLE pj_bank_corp_statement
    ADD COLUMN IF NOT EXISTS voucher_no VARCHAR(60),
    ADD COLUMN IF NOT EXISTS counterparty_account VARCHAR(60),
    ADD COLUMN IF NOT EXISTS counterparty_name VARCHAR(200),
    ADD COLUMN IF NOT EXISTS counterparty_bank VARCHAR(200);

COMMENT ON COLUMN pj_bank_corp_statement.voucher_no IS '凭证号';
COMMENT ON COLUMN pj_bank_corp_statement.counterparty_account IS '对方账号';
COMMENT ON COLUMN pj_bank_corp_statement.counterparty_name IS '对方账号名称';
COMMENT ON COLUMN pj_bank_corp_statement.counterparty_bank IS '对方开户行';
