package com.panjia.ledger.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 报销总监审核参数：通过时必须选择具体付款账户。
 */
@Data
public class ReimburseAuditBo {

    /** PASS=通过 / REJECT=驳回 */
    @NotBlank(message = "请选择审核结果")
    private String action;

    /** 付款账户 ID（通过时必填） */
    private Long payAccountId;

    private String comment;
}
