package com.panjia.ledger.dto;

import lombok.Data;

/**
 * 本人收款账户（来自员工花名册的工资卡）。
 */
@Data
public class MyPayeeCardVO {

    /** 户名（员工姓名） */
    private String employeeName;

    /** 卡号 */
    private String bankCardNo;

    /** 开户银行 */
    private String bankName;

    /** 开户支行 */
    private String bankBranch;
}
