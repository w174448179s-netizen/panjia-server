package com.panjia.performance.domain.bo;

import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 完整业绩查询（合同维度）条件。
 */
@Data
@NoArgsConstructor
public class PerformanceSearchBo {

    /** 归属期间（可选，为空时查全部期间）；含义由 dateType 决定（新签月 / 结佣月） */
    private String period;

    /**
     * 时间维度（period 的含义）。
     * <ul>
     *   <li>SIGN=按新签月（默认，返回该月有新签事实的合同，金额为该月归属金额）；</li>
     *   <li>COMMISSION=按结佣月（返回该月有结佣明细的合同，金额为该月结佣金额）。</li>
     * </ul>
     */
    private String dateType;

    /** 部门 ID（可选，含子部门） */
    private Long deptId;

    /** 业务类型（可选，精确匹配） */
    private String bizType;

    /** 关键字（可选：合同号/订单号/物业地址） */
    private String keyword;

    /** 员工 ID（可选：员工筛选） */
    private Long employeeId;

    /**
     * 是否结佣（可选：结佣状态筛选）。
     * <ul>
     *   <li>true=已结佣（存在 status IN APPROVED/LOCKED/CLOSED 的结佣申请单）；</li>
     *   <li>false=未结佣；</li>
     *   <li>null=不过滤。</li>
     * </ul>
     */
    private Boolean settled;

    /**
     * 退单三态筛选（合同级已退单口径）。
     * <ul>
     *   <li>REFUND=仅退单（存在已执行退单）；</li>
     *   <li>NORMAL=仅正常（排除已退单）；</li>
     *   <li>空=全部。</li>
     * </ul>
     */
    private String refundFilter;
}
