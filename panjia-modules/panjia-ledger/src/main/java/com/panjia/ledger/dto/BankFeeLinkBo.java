package com.panjia.ledger.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import lombok.Data;

import java.util.List;

/**
 * 建行手续费行关联目标转账流水号（BR-004：手续费并入该笔转账成本）。
 */
@Data
public class BankFeeLinkBo {

    @NotEmpty
    private List<Long> ids;

    /** 目标转账流水号（建行流水号 或 对公交易流水号） */
    @NotBlank
    private String transferSerialNo;

    /** 可选：直接指定手续费归属的报销单，落一笔手续费成本 */
    private Long reimburseId;
}
