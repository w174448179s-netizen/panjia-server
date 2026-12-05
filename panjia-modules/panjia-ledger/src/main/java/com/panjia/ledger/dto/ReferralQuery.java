package com.panjia.ledger.dto;

import lombok.Data;

/**
 * 老客户推荐奖列表查询条件。
 */
@Data
public class ReferralQuery {

    private String status;

    private Long deptId;

    /** 创建月份 yyyy-MM */
    private String month;

    /** 推荐奖单号 / 合同号 / 收款方 / 交易流水号 */
    private String keyword;
}
