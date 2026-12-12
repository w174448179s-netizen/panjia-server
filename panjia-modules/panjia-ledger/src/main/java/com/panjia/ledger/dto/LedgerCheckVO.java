package com.panjia.ledger.dto;

import com.panjia.ledger.domain.LedgerCheck;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 收支核对单展示。
 */
@Data
@EqualsAndHashCode(callSuper = true)
public class LedgerCheckVO extends LedgerCheck {

    private String submitterName;

    private String auditorName;
}
