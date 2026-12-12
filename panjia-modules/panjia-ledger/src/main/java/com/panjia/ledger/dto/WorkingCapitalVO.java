package com.panjia.ledger.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/**
 * 流动资金管理表：对公 / 建行 / 理房通三类账户的资金流入流出、期末余额及每日进出账。
 */
@Data
public class WorkingCapitalVO {

    private String period;

    /** 月初资金 = 期末 - 当月净流入 */
    private BigDecimal openingBalance;

    /** 期末资金合计 */
    private BigDecimal closingBalance;

    private BigDecimal incomeTotal;

    private BigDecimal expenseTotal;

    /** 当月净流入 */
    private BigDecimal netFlow;

    /** 三类账户未匹配流水合计 */
    private Long unmatchedCount;

    private List<WorkingCapitalAccountVO> accounts;

    /** 当月每日进出账（无流水的日期补 0） */
    private List<DailyFundVO> daily;

    /** 理房通门店资金汇总 */
    private List<LfStoreSummaryVO> lfStores;
}
