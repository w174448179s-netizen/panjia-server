package com.panjia.ledger.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 流动资金账户卡片（对公 / 建行 / 理房通）。
 */
@Data
public class WorkingCapitalAccountVO {

    /** CORP=对公（民生银行）/ CCB=建行私卡 / LF=理房通 */
    private String accountType;

    private String accountName;

    /** 当月流入 */
    private BigDecimal income;

    /** 当月流出 */
    private BigDecimal expense;

    /** 当月净流入 = income - expense */
    private BigDecimal netFlow;

    /** 期末余额（月末最后一笔流水余额） */
    private BigDecimal balance;

    /** 当月未匹配流水数 */
    private Long unmatchedCount;

    /** 当月流水笔数 */
    private Long txCount;
}
