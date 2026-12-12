package com.panjia.ledger.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 店长上传转账记录参数（转给店长的推荐奖）。
 */
@Data
public class ReferralReceiptBo {

    /** 转账记录附件 OSS ID，逗号分隔 */
    @NotBlank(message = "请上传转账记录")
    private String receiptOssIds;
}
