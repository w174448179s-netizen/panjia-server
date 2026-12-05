package com.panjia.ledger.dto;

import com.panjia.ledger.domain.LedgerPayAccount;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 付款账户配置列表项。
 */
@Data
@EqualsAndHashCode(callSuper = true)
public class LedgerPayAccountVO extends LedgerPayAccount {

    /** 归属门店名称；为空表示全部门店可选 */
    private String deptName;
}
