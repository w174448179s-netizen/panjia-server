package com.panjia.ledger.dto;

import com.panjia.ledger.domain.ReimburseItem;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 报销明细展示（科目 + 承担店组 + 金额）。
 */
@Data
@EqualsAndHashCode(callSuper = true)
public class ReimburseItemVO extends ReimburseItem {

    private String subjectName;

    private String subjectPath;

    private String deptName;
}
