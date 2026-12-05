package com.panjia.ledger.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 建行流水人工匹配候选（按金额 + 日期 + 收款方建议报销单）。
 */
@Data
public class BankMatchCandidateVO {

    private Long id;

    private String applyNo;

    private BigDecimal totalAmount;

    private String deptName;

    private String payeeName;

    private String payeeAccountNo;

    private String status;

    private LocalDateTime paymentTime;

    private String transactionSerialNo;

    /** 与流水金额差额绝对值（用于排序展示） */
    private BigDecimal amountDiff;
}
