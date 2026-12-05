package com.panjia.ledger.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 报销单已关联的银行流水（单据 → 流水 追溯）。
 */
@Data
public class MatchedBankRefVO {

    /** CORP / CCB */
    private String bankType;

    private String serialNo;

    private LocalDateTime transactionTime;

    private BigDecimal amount;
}
