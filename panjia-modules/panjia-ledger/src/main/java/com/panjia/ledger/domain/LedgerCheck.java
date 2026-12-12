package com.panjia.ledger.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 收支核对单（F-030 自动复核 / F-032 核对审核流）。
 * <p>出纳按月生成核对单并提交，总监可批量审核；审核通过后补齐报销成本汇总到部门收支表。</p>
 */
@Data
@TableName("pj_ledger_check")
public class LedgerCheck implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    public static final String STATUS_DRAFT = "DRAFT";
    public static final String STATUS_SUBMITTED = "SUBMITTED";
    public static final String STATUS_APPROVED = "APPROVED";
    public static final String STATUS_REJECTED = "REJECTED";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private String checkNo;

    /** 归属月 yyyy-MM */
    private String period;

    /** DRAFT/SUBMITTED/APPROVED/REJECTED */
    private String status;

    private BigDecimal corpIncome;

    private BigDecimal corpExpense;

    private Integer corpMatchedCount;

    private Integer corpUnmatchedCount;

    private BigDecimal corpUnmatchedAmount;

    private BigDecimal ccbIncome;

    private BigDecimal ccbExpense;

    private Integer ccbMatchedCount;

    private Integer ccbUnmatchedCount;

    private BigDecimal ccbUnmatchedAmount;

    /** 建行手续费合计（BR-004 并入对应转账成本） */
    private BigDecimal ccbFeeAmount;

    private Integer reimburseCount;

    private BigDecimal reimburseAmount;

    private Integer referralCount;

    private BigDecimal referralAmount;

    /** 已转账但未匹配到银行流水的业务单据数 */
    private Integer missingBankCount;

    private Long submitterId;

    private LocalDateTime submitTime;

    private Long auditorId;

    private LocalDateTime auditTime;

    private String auditRemark;

    private String remark;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
