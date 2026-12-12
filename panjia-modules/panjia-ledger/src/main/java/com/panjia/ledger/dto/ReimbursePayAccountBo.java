package com.panjia.ledger.dto;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 工作流待办中总监审核前选择付款账户。
 */
@Data
public class ReimbursePayAccountBo {

    @NotNull(message = "请选择付款账户")
    private Long payAccountId;
}
