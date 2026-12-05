package com.panjia.ledger.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 出纳「已转账」确认参数。
 */
@Data
public class ReimbursePaidBo {

    /** CORP=对公账户 / CCB=建行私卡 */
    @NotBlank(message = "请选择付款账户类型")
    private String paymentAccountType;

    private LocalDateTime paymentTime;

    /** 交易流水号（对公转账必填，用于流水自动匹配） */
    private String transactionSerialNo;

    /** 转账凭证附件 OSS ID，逗号分隔 */
    private String voucherOssIds;

    private String remark;
}
