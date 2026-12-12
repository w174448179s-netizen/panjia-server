package com.panjia.performance.domain.vo;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 业绩汇总合计（与分页行同口径、同筛选条件，跨全部行合计）。
 */
@Data
public class PerformanceSummaryTotalVo {

    /** 新签业绩金额合计（PERF_EXPECT ACTIVE） */
    private BigDecimal totalAmount;

    /** 合同数（去重合同号/订单号） */
    private Long contractCount;

    /** 涉及员工数 */
    private Long employeeCount;
}
