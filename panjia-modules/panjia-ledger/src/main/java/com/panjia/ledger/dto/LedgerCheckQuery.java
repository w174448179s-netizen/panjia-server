package com.panjia.ledger.dto;

import lombok.Data;

/**
 * 收支核对单列表查询。
 */
@Data
public class LedgerCheckQuery {

    private String period;

    private String status;
}
