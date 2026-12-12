package com.panjia.ledger.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;

/**
 * 报销明细：科目金额按承担店组均摊后的落账行。
 */
@Data
@TableName("pj_reimburse_item")
public class ReimburseItem implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long applyId;

    private Long subjectId;

    /** 费用承担店组（部门） */
    private Long deptId;

    private BigDecimal amount;

    private Integer sortOrder;

    private String remark;
}
