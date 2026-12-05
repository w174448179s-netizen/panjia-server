package com.panjia.ledger.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import lombok.Data;

import java.util.List;

/**
 * 流水人工匹配参数。
 */
@Data
public class BankMatchBo {

    /** CORP / CCB */
    @NotBlank
    private String bankType;

    @NotEmpty
    private List<Long> ids;

    /** REIMBURSE / REFERRAL / SALARY / SOCIAL / TAX / OTHER；为空表示仅标记已匹配 */
    private String bizType;

    /** 关联业务单据 ID（报销为 pj_reimburse_apply.id） */
    private Long bizId;
}
