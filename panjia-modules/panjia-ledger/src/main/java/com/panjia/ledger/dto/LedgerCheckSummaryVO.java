package com.panjia.ledger.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 收支自动复核汇总（F-030）：银行流水与业务单据的双向匹配情况。
 */
@Data
public class LedgerCheckSummaryVO {

    private String period;

    private Corp corp = new Corp();

    private Ccb ccb = new Ccb();

    private PaidDoc reimburse = new PaidDoc();

    private PaidDoc referral = new PaidDoc();

    /** 已转账但未匹配到银行流水的单据数（对公 + 建行） */
    private int missingBankCount;

    @Data
    public static class Corp {
        private int totalCount;
        private BigDecimal incomeAmount = BigDecimal.ZERO;
        private BigDecimal expenseAmount = BigDecimal.ZERO;
        private int matchedCount;
        private int unmatchedCount;
        private BigDecimal unmatchedAmount = BigDecimal.ZERO;
        private List<BankRow> rows = new ArrayList<>();
    }

    @Data
    public static class Ccb {
        private int totalCount;
        private BigDecimal incomeAmount = BigDecimal.ZERO;
        private BigDecimal expenseAmount = BigDecimal.ZERO;
        private int matchedCount;
        private int unmatchedCount;
        private BigDecimal unmatchedAmount = BigDecimal.ZERO;
        private BigDecimal feeAmount = BigDecimal.ZERO;
        private int feeCount;
        private List<BankRow> rows = new ArrayList<>();
    }

    @Data
    public static class PaidDoc {
        private int count;
        private BigDecimal amount = BigDecimal.ZERO;
        private int matchedBankCount;
        private int missingBankCount;
        private List<DocRow> rows = new ArrayList<>();
    }

    @Data
    public static class BankRow {
        private Long id;
        private String serialNo;
        private LocalDateTime transactionTime;
        private String summary;
        private String counterpartyName;
        private BigDecimal incomeAmount;
        private BigDecimal expenseAmount;
        private String payAccountType;
        private Boolean feeFlag;
        private String matchStatus;
        private String matchBizType;
        private Long matchBizId;
        private Boolean amountMatched;
    }

    @Data
    public static class DocRow {
        private Long id;
        private String bizType;
        private String docNo;
        private BigDecimal amount;
        private LocalDateTime paymentTime;
        private String paymentAccountType;
        private String transactionSerialNo;
        private Boolean bankMatched;
        private String bankSerialNo;
    }
}
