package com.panjia.ledger.dto;

import jakarta.validation.constraints.NotEmpty;
import lombok.Data;

import java.util.List;

/**
 * 收支核对单批量审核参数（F-032：总监支持批量勾选）。
 */
@Data
public class LedgerCheckAuditBo {

    @NotEmpty(message = "请选择要审核的核对单")
    private List<Long> ids;

    /** true=审核通过 / false=驳回 */
    private Boolean approve;

    private String remark;
}
