package com.panjia.ledger.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 推荐奖作废申请参数（F-021，需总监审核）。
 */
@Data
public class ReferralVoidBo {

    @NotBlank(message = "请填写作废原因")
    private String reason;
}
