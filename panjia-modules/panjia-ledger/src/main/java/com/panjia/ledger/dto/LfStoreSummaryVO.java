package com.panjia.ledger.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 理房通门店资金汇总。
 */
@Data
public class LfStoreSummaryVO {

    private Long storeDeptId;

    private String storeName;

    private BigDecimal income;

    private BigDecimal expense;

    private BigDecimal netFlow;

    /** 门店账户期末余额 */
    private BigDecimal balance;

    private Long txCount;
}
