package com.panjia.ledger.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 每日资金进出账。
 */
@Data
public class DailyFundVO {

    /** yyyy-MM-dd */
    private String date;

    private BigDecimal income;

    private BigDecimal expense;

    /** 当日净流入 */
    private BigDecimal netFlow;

    /** 当日日初余额 */
    private BigDecimal openingBalance;

    /** 按累计净流推算的当日日终资金余额 */
    private BigDecimal closingBalance;

    private Long txCount;
}
