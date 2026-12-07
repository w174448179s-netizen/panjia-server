package com.panjia.ledger.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 老客户推荐奖（支出项，F-020 发起 / F-021 作废）。
 * <p>流程：发起（校验合同/补录新签业绩）→ 总监审核（选择付款账户）→ 支付节点到达系统推送 →
 * 出纳转账附图并确认 → 同步部门收支（不计入成本 BR-003）→ 转给店长的由店长上传转账记录。</p>
 */
@Data
@TableName("pj_referral_apply")
public class ReferralApply implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    public static final String STATUS_SUBMITTED = "SUBMITTED";
    /** 总监已通过，等待支付节点（指定时间 / 结佣审批通过） */
    public static final String STATUS_WAIT_PAY_NODE = "WAIT_PAY_NODE";
    /** 支付节点已到，等待出纳转账 */
    public static final String STATUS_APPROVED = "APPROVED";
    public static final String STATUS_PAID = "PAID";
    public static final String STATUS_REJECTED = "REJECTED";
    public static final String STATUS_CANCELLED = "CANCELLED";
    public static final String STATUS_VOID_SUBMITTED = "VOID_SUBMITTED";
    public static final String STATUS_VOIDED = "VOIDED";

    public static final String PAY_ACCOUNT_CORP = "CORP";
    public static final String PAY_ACCOUNT_CCB = "CCB";

    /** 支付节点：指定时间 */
    public static final String NODE_TIME = "TIME";
    /** 支付节点：结佣审批通过 */
    public static final String NODE_COMMISSION = "COMMISSION";

    /** 收款对象：店长（需上传转账记录） */
    public static final String RECEIVER_STORE_MANAGER = "STORE_MANAGER";
    /** 收款对象：其他 */
    public static final String RECEIVER_OTHER = "OTHER";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private String applyNo;

    private Long applicantId;

    private Long deptId;

    /** 合同号（须存在于新签业绩，否则需补录新签业绩信息） */
    private String contractNo;

    private BigDecimal totalAmount;

    private String payeeName;

    private String payeeAccountNo;

    private String payeeBank;

    /** STORE_MANAGER=转给店长（店长需上传转账记录）/ OTHER=其他 */
    private String receiverType;

    /** TIME=指定时间 / COMMISSION=结佣审批通过节点 */
    private String paymentNodeType;

    /** 指定支付时间（paymentNodeType=TIME 时必填） */
    private LocalDateTime paymentNodeTime;

    /** 系统判定支付节点到达时间 */
    private LocalDateTime nodeReachedTime;

    /** 补录新签业绩金额（合同不存在时必填） */
    private BigDecimal newSignAmount;

    /** 补录新签签约日期 */
    private LocalDate newSignDate;

    /** 补录新签业绩归属门店 */
    private Long newSignDeptId;

    /** 总监审核选择：CORP=对公账户 / CCB=建行私卡 */
    private String paymentAccountType;

    /** 总监审核选择的具体付款账户名称（如 花照天街公户 / 建设银行私卡） */
    private String paymentAccountName;

    private LocalDateTime paymentTime;

    /** 转账交易流水号（对公流水自动匹配依据） */
    private String transactionSerialNo;

    /** 出纳转账凭证（OSS ID，逗号分隔） */
    private String voucherOssIds;

    /** 店长上传的转账记录（OSS ID，逗号分隔） */
    private String receiptOssIds;

    private LocalDateTime receiptTime;

    /** SUBMITTED/WAIT_PAY_NODE/APPROVED/PAID/REJECTED/CANCELLED/VOID_SUBMITTED/VOIDED */
    private String status;

    private String processInstanceId;

    private Long approverId;

    private LocalDateTime approveTime;

    private String remark;

    private String statusBeforeVoid;

    private String voidReason;

    private Long voidApplicantId;

    private String voidProcessInstanceId;

    private LocalDateTime voidTime;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
