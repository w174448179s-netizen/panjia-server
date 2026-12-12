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
 * 报销单（支出）。
 * <p>流程：发起 → 总监审核 → 出纳确认转账（附图 + 交易流水号）→ 同步部门收支成本（BR-002）。</p>
 */
@Data
@TableName("pj_reimburse_apply")
public class ReimburseApply implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    public static final String STATUS_SUBMITTED = "SUBMITTED";
    public static final String STATUS_APPROVED = "APPROVED";
    public static final String STATUS_PAID = "PAID";
    public static final String STATUS_REJECTED = "REJECTED";
    public static final String STATUS_CANCELLED = "CANCELLED";
    public static final String STATUS_VOID_SUBMITTED = "VOID_SUBMITTED";
    public static final String STATUS_VOIDED = "VOIDED";

    public static final String PAY_ACCOUNT_CORP = "CORP";
    public static final String PAY_ACCOUNT_CCB = "CCB";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private String applyNo;

    private Long applicantId;

    private Long deptId;

    private BigDecimal totalAmount;

    private String payeeName;

    private String payeeAccountNo;

    private String payeeBank;

    /** CORP=对公账户 / CCB=建行私卡 */
    private String paymentAccountType;

    /** 总监审核指定的具体付款账户（花照天街公户 / 建设银行私卡等） */
    private String paymentAccountName;

    private LocalDateTime paymentTime;

    /** 交易流水号（对公流水自动匹配依据） */
    private String transactionSerialNo;

    /** 转账凭证附件（OSS ID，逗号分隔） */
    private String voucherOssIds;

    /** SUBMITTED/APPROVED/PAID/REJECTED/CANCELLED/VOID_SUBMITTED/VOIDED */
    private String status;

    private String processInstanceId;

    private Long approverId;

    private LocalDateTime approveTime;

    private String remark;

    /** 发起作废前的状态（作废驳回时恢复） */
    private String statusBeforeVoid;

    private String voidReason;

    private Long voidApplicantId;

    private String voidProcessInstanceId;

    private LocalDateTime voidTime;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
