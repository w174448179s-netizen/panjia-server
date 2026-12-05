package com.panjia.ledger.dto;

import lombok.Data;

/**
 * 报销列表查询条件。
 */
@Data
public class ReimburseQuery {

    private String status;

    private Long deptId;

    /** 创建月份 yyyy-MM */
    private String month;

    /** 报销单号 / 收款方 / 交易流水号 */
    private String keyword;
}
