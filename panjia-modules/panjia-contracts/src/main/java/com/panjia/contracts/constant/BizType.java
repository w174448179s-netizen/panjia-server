package com.panjia.contracts.constant;

/**
 * 审批业务类型常量。业务域经 {@link com.panjia.contracts.port.ApprovalPort} 调用审批能力时，
 * 以本常量标识业务单据类型；适配器据此映射到具体流程定义编码（flowCode）。
 * <p>
 * 换引擎时只需改适配器内的 bizType → flowCode 映射，业务域无感。
 */
public final class BizType {

    /** 实收业绩确认 */
    public static final String REAL_CONFIRM = "REAL_CONFIRM";
    /** 结佣申请 */
    public static final String COMMISSION = "COMMISSION";
    /** 业绩调整 */
    public static final String PERF_ADJUST = "PERF_ADJUST";
    /** 实收调整（pj_perf_received_adjust，2026-10-12 与新签调整物理拆表） */
    public static final String PERF_RECEIVED_ADJUST = "PERF_RECEIVED_ADJUST";
    /** 薪酬批次 */
    public static final String PAYROLL_BATCH = "PAYROLL_BATCH";
    /** 职级变动通知（算薪自动晋升/降级，财务/总监知会） */
    public static final String PAYROLL_PROMOTION = "PAYROLL_PROMOTION";
    /** 考勤月度审批 */
    public static final String ATTENDANCE_APPROVAL = "ATTENDANCE_APPROVAL";
    /** 积分月度审批 */
    public static final String SCORE_APPROVAL = "SCORE_APPROVAL";
    /** 提成点调整（员工业绩扣点，总监审批） */
    public static final String RATE_ADJUST = "RATE_ADJUST";
    /** 考勤修改申请（经纪人发起，人事审批） */
    public static final String ATTENDANCE_RECTIFY = "ATTENDANCE_RECTIFY";

    /** 退单申请（合同退单，负新签 + 负实收联动，2026-10-23） */
    public static final String PERF_REFUND = "PERF_REFUND";
    /** 自购单提成（经纪人自购，总监审批后该合同号结佣提点额外加成） */
    public static final String SELF_PURCHASE = "SELF_PURCHASE";

    /** 报销申请（总监审核，通过后出纳转账并计入部门收支成本） */
    public static final String REIMBURSE = "REIMBURSE";
    /** 报销作废申请（总监审核，通过后回冲已计入成本） */
    public static final String REIMBURSE_VOID = "REIMBURSE_VOID";

    /** 老客户推荐奖申请（总监审核，支付节点到达后出纳转账） */
    public static final String REFERRAL = "REFERRAL";
    /** 老客户推荐奖作废申请（总监审核，通过后回冲） */
    public static final String REFERRAL_VOID = "REFERRAL_VOID";

    /** 收支核对单（出纳提交，总监审核，通过后补齐部门收支成本） */
    public static final String LEDGER_CHECK = "LEDGER_CHECK";

    private BizType() {
    }
}
