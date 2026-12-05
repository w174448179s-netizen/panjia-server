package com.panjia.ledger.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 合同号新签业绩校验结果（发起页联动：未命中则要求补录新签业绩信息）。
 */
@Data
public class ReferralContractCheckVO {

    private String contractNo;

    /** 是否已存在新签业绩 */
    private Boolean exists;

    private BigDecimal amount;

    private Long deptId;

    private String deptName;

    private LocalDate signDate;
}
