package com.panjia.ledger.dto;

import lombok.Data;

/**
 * 银行流水列表查询条件。
 */
@Data
public class BankStatementQuery {

    /** 归属月 yyyy-MM */
    private String period;

    private Long storeDeptId;

    /** 摘要 / 对方户名 / 流水号 / 交易流水号 */
    private String keyword;

    /** UNMATCHED / MATCHED / IGNORED */
    private String matchStatus;

    private String matchBizType;
}
