package com.panjia.ledger.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/**
 * 业务分析看板：新签单量、业绩、业务类型、门店与人均分析。
 * <p>业绩口径为 pj_perf_fact 的 PERF_EXPECT（新签/应收）；结佣率 = 实收业绩 / 新签业绩。</p>
 */
@Data
public class BusinessDashboardVO {

    private String period;

    /** 成交单量（按业务键去重） */
    private Long orderCount;

    /** 新签业绩 */
    private BigDecimal performance;

    /** 实收业绩 */
    private BigDecimal receivedPerformance;

    /** 在职员工数 */
    private Long employeeCount;

    /** 人均业绩 */
    private BigDecimal avgPerformance;

    /** 单均业绩（客单价） */
    private BigDecimal avgOrderValue;

    /** 结佣率（实收 / 新签，百分比） */
    private BigDecimal commissionRate;

    /** 业绩环比（百分比，上月为 0 时为空） */
    private BigDecimal performanceMom;

    /** 单量环比变化（单） */
    private Long orderChange;

    private List<StoreStat> stores;

    private List<BizTypeStat> bizTypes;

    private List<TrendPoint> trend;

    private List<AgentRank> topAgents;

    /** 经营分析结论 */
    private List<String> insights;

    @Data
    public static class StoreStat {
        private Long deptId;
        private String storeName;
        private Long orderCount;
        private Long secondHandCount;
        private Long rentCount;
        private Long firstHandCount;
        private BigDecimal performance;
        private Long employeeCount;
        private BigDecimal avgPerformance;
        private BigDecimal avgOrderValue;
        private BigDecimal receivedPerformance;
        private BigDecimal commissionRate;
        /** 高效 / 稳定 / 待提升 / 待观察 / 筹备期 */
        private String evaluation;
    }

    @Data
    public static class BizTypeStat {
        private String bizType;
        private Long orderCount;
        private BigDecimal performance;
        /** 业绩占比（百分比） */
        private BigDecimal ratio;
    }

    @Data
    public static class TrendPoint {
        private String period;
        private Long orderCount;
        private BigDecimal performance;
        private Long employeeCount;
        private BigDecimal avgPerformance;
    }

    @Data
    public static class AgentRank {
        private Long employeeId;
        private String employeeName;
        private Long deptId;
        private String deptName;
        private String mainBizType;
        private Long orderCount;
        private BigDecimal performance;
        /** 个人业绩占比（百分比） */
        private BigDecimal share;
    }

    @Data
    public static class DeptCount {
        private Long deptId;
        private Long employeeCount;
    }

    @Data
    public static class ReceivedStat {
        private Long deptId;
        private BigDecimal receivedPerformance;
    }
}
