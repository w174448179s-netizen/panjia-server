package com.panjia.ledger.dto;

import lombok.Data;

/**
 * 报销审核可选的付款账户。
 */
@Data
public class ReimbursePayAccountVO {

    private Long id;

    /** CORP=对公账户 / CCB=建行私卡 */
    private String accountType;

    private String accountName;

    /** 是否为申请门店对应的默认账户 */
    private Boolean defaultAccount;
}
