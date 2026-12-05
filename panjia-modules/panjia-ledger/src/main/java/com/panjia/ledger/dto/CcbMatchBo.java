package com.panjia.ledger.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 建行流水人工匹配参数（F-030：建行无流水号，人工调整匹配）。
 */
@Data
public class CcbMatchBo {

    @NotNull(message = "请选择建行流水")
    private Long statementId;

    /** REIMBURSE / REFERRAL */
    @NotBlank(message = "请选择业务类型")
    private String bizType;

    @NotNull(message = "请选择业务单据")
    private Long bizId;
}
