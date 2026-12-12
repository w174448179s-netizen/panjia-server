package com.panjia.ledger.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 报销作废申请参数（F-011，需总监审核）。
 */
@Data
public class ReimburseVoidBo {

    @NotBlank(message = "请填写作废原因")
    private String reason;
}
