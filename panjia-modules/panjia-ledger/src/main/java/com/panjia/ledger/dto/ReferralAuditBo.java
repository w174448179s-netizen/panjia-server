package com.panjia.ledger.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 总监审核参数：审核通过时必须选择付款账户（F-020-E）。
 */
@Data
public class ReferralAuditBo {

    /** PASS=通过 / REJECT=驳回 */
    @NotBlank(message = "请选择审核结果")
    private String action;

    /** CORP=对公账户 / CCB=建行私卡（通过时必填） */
    private String paymentAccountType;

    private String comment;
}
