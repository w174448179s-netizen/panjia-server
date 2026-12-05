package com.panjia.ledger.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 部门收支表金额钻取明细（F-031）：点击金额查看关联的收支登记信息。
 */
@Data
public class LedgerDrilldownVO {

    private Long id;

    private Long subjectId;

    private Long deptId;

    private String deptName;

    private String direction;

    /** 归属本月的分摊金额（房租按月分摊，BR-005） */
    private BigDecimal amount;

    /** 原始录入金额 */
    private BigDecimal originalAmount;

    private LocalDate startDate;

    private LocalDate endDate;

    /** MANUAL / REIMBURSE / REIMBURSE_FEE / REFERRAL / ... */
    private String sourceType;

    private String sourceLabel;

    private String sourceSerialNo;

    private String remark;

    private LocalDateTime createTime;
}
