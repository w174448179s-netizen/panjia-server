-- 对公账户流水：手续费行与主交易共用同一「主机交易流水号」，流水号不再唯一。
-- 去掉原唯一索引，改为普通索引，保留按流水号查询/匹配的性能。
DROP INDEX IF EXISTS uk_bank_corp_statement_no;
CREATE INDEX IF NOT EXISTS idx_bank_corp_statement_no ON pj_bank_corp_statement(statement_no);

COMMENT ON TABLE pj_bank_corp_statement IS '对公账户流水（民生银行；同一交易流水号可含主交易与手续费多行）';
COMMENT ON COLUMN pj_bank_corp_statement.statement_no IS '主机交易流水号（同一流水号可对应主交易与手续费多行，非唯一）';
