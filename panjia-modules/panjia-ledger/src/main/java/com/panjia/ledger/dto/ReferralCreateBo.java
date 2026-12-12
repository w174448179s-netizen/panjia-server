package com.panjia.ledger.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 老客户推荐奖发起参数（F-020）。
 * <p>合同号在新签业绩中不存在时，必须补录新签业绩信息（金额/签约日期/归属门店）后才允许推送总监。</p>
 */
@Data
public class ReferralCreateBo {

    @NotBlank(message = "请填写合同号")
    private String contractNo;

    @NotNull(message = "请填写支出总金额")
    @DecimalMin(value = "0.01", message = "支出总金额必须大于 0")
    private BigDecimal totalAmount;

    @NotBlank(message = "请填写收款方户名")
    private String payeeName;

    @NotBlank(message = "请填写收款方账号")
    private String payeeAccountNo;

    private String payeeBank;

    /** STORE_MANAGER=转给店长（需店长上传转账记录）/ OTHER=其他 */
    @NotBlank(message = "请选择收款对象")
    private String receiverType;

    /** TIME=指定时间 / COMMISSION=结佣审批通过节点 */
    @NotBlank(message = "请选择支付节点")
    private String paymentNodeType;

    /** 指定支付时间（paymentNodeType=TIME 时必填） */
    private LocalDateTime paymentNodeTime;

    /** 补录新签业绩金额（合同不在新签业绩时必填） */
    private BigDecimal newSignAmount;

    /** 补录新签签约日期 */
    private LocalDate newSignDate;

    /** 补录新签业绩归属门店 */
    private Long newSignDeptId;

    private String remark;
}
