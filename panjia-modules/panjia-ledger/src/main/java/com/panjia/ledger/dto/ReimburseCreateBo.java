package com.panjia.ledger.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/**
 * 报销发起参数（F-010）。
 * <p>每个报销科目独立配置对应承担店组（单选）；收款账户可选本人花名册银行卡或手动填写。</p>
 */
@Data
public class ReimburseCreateBo {

    /** 收款方式：SELF=本人收款（花名册银行卡）/ MANUAL=手动添加 */
    @NotBlank(message = "请选择收款方式")
    private String payeeType;

    /** 报销科目行：每项含科目（末级）、对应承担店组、金额 */
    @NotEmpty(message = "请至少添加一行报销科目")
    @Valid
    private List<SubjectAmount> items;

    /** 收款方户名（payeeType=MANUAL 时必填；SELF 时由后端按花名册填充） */
    private String payeeName;

    /** 收款方账号（MANUAL 时必填） */
    private String payeeAccountNo;

    /** 开户行（MANUAL 时选填） */
    private String payeeBank;

    private String remark;

    @Data
    public static class SubjectAmount {

        /** 末级科目 ID（三级科目） */
        @NotNull(message = "请选择报销科目")
        private Long subjectId;

        /** 费用承担店组（单选，末级门店/组别） */
        @NotNull(message = "请选择费用承担店组")
        private Long deptId;

        @NotNull(message = "请填写科目金额")
        @DecimalMin(value = "0.01", message = "科目金额必须大于 0")
        private BigDecimal amount;

        private String remark;
    }
}
