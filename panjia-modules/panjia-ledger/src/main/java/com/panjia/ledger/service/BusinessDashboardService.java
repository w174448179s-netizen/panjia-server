package com.panjia.ledger.service;

import com.panjia.common.datascope.PanjiaDataScopeResult;
import com.panjia.ledger.dto.BusinessDashboardVO;
import com.panjia.ledger.dto.DeptRowDTO;
import com.panjia.ledger.mapper.BusinessDashboardMapper;
import com.panjia.ledger.mapper.LedgerEntryMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 业务分析看板：各店单量、业务类型、业绩、人均业绩与经营分析。
 * <p>业绩取新签口径（PERF_EXPECT），单量按业务键去重；人均按当月在职业绩人数计算；
 * 结佣率 = 实收业绩 / 新签业绩。</p>
 */
@Service
@RequiredArgsConstructor
public class BusinessDashboardService {

    private static final BigDecimal ZERO = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
    private static final int TOP_AGENT_LIMIT = 10;

    private final BusinessDashboardMapper mapper;
    private final LedgerEntryMapper entryMapper;

    @Transactional(readOnly = true)
    public BusinessDashboardVO dashboard(String period, PanjiaDataScopeResult scope) {
        YearMonth ym = YearMonth.parse(period);
        LocalDate periodStart = ym.atDay(1);
        LocalDate periodEnd = ym.atEndOfMonth();
        List<String> periods = lastMonths(ym, 6);

        if (scope != null && scope.isSelfOnly()) {
            return empty(period);
        }
        boolean unrestricted = scope == null || scope.isUnrestricted();
        List<Long> deptIds = unrestricted ? null : scope.allowedDeptIdList();
        if (!unrestricted && (deptIds == null || deptIds.isEmpty())) {
            return empty(period);
        }

        BusinessDashboardVO vo = new BusinessDashboardVO();
        vo.setPeriod(period);

        BusinessDashboardVO.StoreStat overall = mapper.overall(period, deptIds);
        BigDecimal performance = money(overall == null ? null : overall.getPerformance());
        long orderCount = overall == null ? 0L : nz(overall.getOrderCount());

        Map<Long, BusinessDashboardVO.StoreStat> storeStatMap = mapper.storeStats(period, deptIds).stream()
            .filter(item -> item.getDeptId() != null)
            .collect(Collectors.toMap(BusinessDashboardVO.StoreStat::getDeptId, item -> item, (a, b) -> a));
        Map<Long, Long> employeeMap = mapper.employeeCounts(periodStart, periodEnd, deptIds).stream()
            .filter(item -> item.getDeptId() != null)
            .collect(Collectors.toMap(BusinessDashboardVO.DeptCount::getDeptId,
                item -> nz(item.getEmployeeCount()), (a, b) -> a));
        Map<Long, BigDecimal> receivedMap = mapper.storeReceived(period, deptIds).stream()
            .filter(item -> item.getDeptId() != null)
            .collect(Collectors.toMap(BusinessDashboardVO.ReceivedStat::getDeptId,
                item -> money(item.getReceivedPerformance()), (a, b) -> a));

        List<DeptRowDTO> depts = entryMapper.selectActiveDepts();
        Map<Long, String> deptNames = depts.stream()
            .collect(Collectors.toMap(DeptRowDTO::getDeptId, DeptRowDTO::getDeptName, (a, b) -> a));

        List<BusinessDashboardVO.StoreStat> stores =
            loadStoreRows(depts, deptIds, storeStatMap, employeeMap, receivedMap);
        BigDecimal receivedTotal = stores.stream()
            .map(BusinessDashboardVO.StoreStat::getReceivedPerformance)
            .reduce(ZERO, BigDecimal::add);
        long employeeTotal = employeeMap.values().stream().mapToLong(Long::longValue).sum();

        vo.setOrderCount(orderCount);
        vo.setPerformance(performance);
        vo.setReceivedPerformance(money(receivedTotal));
        vo.setEmployeeCount(employeeTotal);
        vo.setAvgPerformance(divide(performance, employeeTotal));
        vo.setAvgOrderValue(divide(performance, orderCount));
        vo.setCommissionRate(rate(receivedTotal, performance));
        vo.setStores(stores);
        vo.setBizTypes(buildBizTypes(period, performance, deptIds));
        vo.setTopAgents(buildAgents(period, performance, deptIds, deptNames));
        vo.setTrend(buildTrend(periods, deptIds));
        fillMomentum(vo);
        vo.setInsights(buildInsights(vo));
        return vo;
    }

    private List<BusinessDashboardVO.StoreStat> loadStoreRows(List<DeptRowDTO> depts,
                                                              List<Long> deptIds,
                                                              Map<Long, BusinessDashboardVO.StoreStat> statMap,
                                                              Map<Long, Long> employeeMap,
                                                              Map<Long, BigDecimal> receivedMap) {
        Map<Long, String> nameMap = depts.stream()
            .collect(Collectors.toMap(DeptRowDTO::getDeptId, DeptRowDTO::getDeptName, (a, b) -> a));
        Set<Long> parentIds = depts.stream()
            .map(DeptRowDTO::getParentId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
        Comparator<DeptRowDTO> deptOrder = Comparator
            .comparing((DeptRowDTO d) -> d.getOrderNum() == null ? 0 : d.getOrderNum())
            .thenComparing(DeptRowDTO::getDeptId);

        LinkedHashMap<Long, BusinessDashboardVO.StoreStat> rows = new LinkedHashMap<>();
        depts.stream()
            .filter(d -> !parentIds.contains(d.getDeptId()))
            .filter(d -> deptIds == null || deptIds.contains(d.getDeptId()))
            .sorted(deptOrder)
            .forEach(d -> rows.put(d.getDeptId(), null));

        // 业绩归属到非末级部门（如总监部门）时也补一行，避免金额丢失
        statMap.keySet().stream()
            .filter(id -> deptIds == null || deptIds.contains(id))
            .forEach(id -> rows.putIfAbsent(id, null));

        List<BusinessDashboardVO.StoreStat> result = new ArrayList<>();
        for (Long deptId : rows.keySet()) {
            BusinessDashboardVO.StoreStat stat = statMap.get(deptId);
            if (stat == null) {
                stat = new BusinessDashboardVO.StoreStat();
                stat.setDeptId(deptId);
            }
            stat.setStoreName(nameMap.getOrDefault(deptId, String.valueOf(deptId)));
            stat.setOrderCount(nz(stat.getOrderCount()));
            stat.setSecondHandCount(nz(stat.getSecondHandCount()));
            stat.setRentCount(nz(stat.getRentCount()));
            stat.setFirstHandCount(nz(stat.getFirstHandCount()));
            stat.setPerformance(money(stat.getPerformance()));
            stat.setEmployeeCount(employeeMap.getOrDefault(deptId, 0L));
            stat.setAvgPerformance(divide(stat.getPerformance(), stat.getEmployeeCount()));
            stat.setAvgOrderValue(divide(stat.getPerformance(), stat.getOrderCount()));
            stat.setReceivedPerformance(money(receivedMap.get(deptId)));
            stat.setCommissionRate(rate(stat.getReceivedPerformance(), stat.getPerformance()));
            stat.setEvaluation(evaluate(stat));
            result.add(stat);
        }
        result.sort(Comparator
            .comparing(BusinessDashboardVO.StoreStat::getPerformance, Comparator.reverseOrder())
            .thenComparing(BusinessDashboardVO.StoreStat::getOrderCount, Comparator.reverseOrder()));
        return result;
    }

    private List<BusinessDashboardVO.BizTypeStat> buildBizTypes(String period,
                                                                BigDecimal totalPerformance,
                                                                List<Long> deptIds) {
        List<BusinessDashboardVO.BizTypeStat> list = mapper.bizTypeStats(period, deptIds);
        for (BusinessDashboardVO.BizTypeStat item : list) {
            item.setOrderCount(nz(item.getOrderCount()));
            item.setPerformance(money(item.getPerformance()));
            item.setRatio(totalPerformance.signum() > 0
                ? item.getPerformance().multiply(BigDecimal.valueOf(100))
                    .divide(totalPerformance, 1, RoundingMode.HALF_UP)
                : null);
        }
        return list;
    }

    private List<BusinessDashboardVO.AgentRank> buildAgents(String period,
                                                            BigDecimal totalPerformance,
                                                            List<Long> deptIds,
                                                            Map<Long, String> deptNames) {
        List<BusinessDashboardVO.AgentRank> list = mapper.topAgents(period, deptIds, TOP_AGENT_LIMIT);
        for (BusinessDashboardVO.AgentRank item : list) {
            item.setEmployeeName(item.getEmployeeName() == null ? "-" : item.getEmployeeName());
            item.setDeptName(deptNames.getOrDefault(item.getDeptId(), "-"));
            item.setMainBizType(item.getMainBizType() == null ? "其他" : item.getMainBizType());
            item.setOrderCount(nz(item.getOrderCount()));
            item.setPerformance(money(item.getPerformance()));
            item.setShare(totalPerformance.signum() > 0
                ? item.getPerformance().multiply(BigDecimal.valueOf(100))
                    .divide(totalPerformance, 1, RoundingMode.HALF_UP)
                : null);
        }
        return list;
    }

    private List<BusinessDashboardVO.TrendPoint> buildTrend(List<String> periods, List<Long> deptIds) {
        Map<String, BusinessDashboardVO.TrendPoint> trendMap = mapper.trend(periods, deptIds).stream()
            .collect(Collectors.toMap(BusinessDashboardVO.TrendPoint::getPeriod, item -> item, (a, b) -> a));
        Map<String, Long> employeeMap = mapper.employeeTrend(periods, deptIds).stream()
            .collect(Collectors.toMap(BusinessDashboardVO.TrendPoint::getPeriod,
                item -> nz(item.getEmployeeCount()), (a, b) -> a));
        List<BusinessDashboardVO.TrendPoint> result = new ArrayList<>(periods.size());
        for (String period : periods) {
            BusinessDashboardVO.TrendPoint point = trendMap.get(period);
            if (point == null) {
                point = new BusinessDashboardVO.TrendPoint();
                point.setPeriod(period);
            }
            point.setOrderCount(nz(point.getOrderCount()));
            point.setPerformance(money(point.getPerformance()));
            point.setEmployeeCount(employeeMap.getOrDefault(period, 0L));
            point.setAvgPerformance(divide(point.getPerformance(), point.getEmployeeCount()));
            result.add(point);
        }
        return result;
    }

    private void fillMomentum(BusinessDashboardVO vo) {
        List<BusinessDashboardVO.TrendPoint> trend = vo.getTrend();
        if (trend.size() < 2) {
            return;
        }
        BusinessDashboardVO.TrendPoint current = trend.get(trend.size() - 1);
        BusinessDashboardVO.TrendPoint previous = trend.get(trend.size() - 2);
        vo.setOrderChange(current.getOrderCount() - previous.getOrderCount());
        if (previous.getPerformance().signum() > 0) {
            vo.setPerformanceMom(current.getPerformance().subtract(previous.getPerformance())
                .multiply(BigDecimal.valueOf(100))
                .divide(previous.getPerformance(), 1, RoundingMode.HALF_UP));
        }
    }

    private List<String> buildInsights(BusinessDashboardVO vo) {
        List<String> insights = new ArrayList<>();
        List<BusinessDashboardVO.StoreStat> stores = vo.getStores();
        if (vo.getOrderCount() == 0 && vo.getPerformance().signum() == 0) {
            insights.add("当月暂无新签业绩数据，请确认业绩导入或月份选择。");
            return insights;
        }

        stores.stream()
            .max(Comparator.comparing(BusinessDashboardVO.StoreStat::getOrderCount))
            .filter(item -> nz(item.getOrderCount()) > 0)
            .ifPresent(item -> insights.add(String.format("单量最高门店：%s，本月 %d 单，业绩 %s 元。",
                item.getStoreName(), item.getOrderCount(), yuan(item.getPerformance()))));

        List<BusinessDashboardVO.StoreStat> ranked = stores.stream()
            .filter(item -> nz(item.getEmployeeCount()) > 0)
            .sorted(Comparator.comparing(BusinessDashboardVO.StoreStat::getAvgPerformance).reversed())
            .toList();
        if (!ranked.isEmpty()) {
            BusinessDashboardVO.StoreStat best = ranked.get(0);
            insights.add(String.format("人均业绩最高：%s，%s 元/人。",
                best.getStoreName(), yuan(best.getAvgPerformance())));
        }
        if (ranked.size() > 1) {
            BusinessDashboardVO.StoreStat worst = ranked.get(ranked.size() - 1);
            insights.add(String.format("人均业绩最低：%s，%s 元/人，建议重点复盘。",
                worst.getStoreName(), yuan(worst.getAvgPerformance())));
        }
        if (!vo.getBizTypes().isEmpty()) {
            BusinessDashboardVO.BizTypeStat top = vo.getBizTypes().get(0);
            insights.add(String.format("主力业务：%s，贡献 %s%% 业绩、%d 单。",
                top.getBizType(), plain(top.getRatio()), nz(top.getOrderCount())));
        }
        if (vo.getCommissionRate() != null) {
            insights.add(String.format("当月结佣率 %s%%，单均业绩 %s 元。",
                plain(vo.getCommissionRate()), yuan(vo.getAvgOrderValue())));
        }
        return insights;
    }

    private List<String> lastMonths(YearMonth end, int count) {
        List<String> result = new ArrayList<>(count);
        for (int offset = count - 1; offset >= 0; offset--) {
            result.add(end.minusMonths(offset).toString());
        }
        return result;
    }

    private BusinessDashboardVO empty(String period) {
        BusinessDashboardVO vo = new BusinessDashboardVO();
        vo.setPeriod(period);
        vo.setOrderCount(0L);
        vo.setPerformance(ZERO);
        vo.setReceivedPerformance(ZERO);
        vo.setEmployeeCount(0L);
        vo.setAvgPerformance(ZERO);
        vo.setAvgOrderValue(ZERO);
        vo.setOrderChange(0L);
        vo.setStores(List.of());
        vo.setBizTypes(List.of());
        vo.setTrend(List.of());
        vo.setTopAgents(List.of());
        vo.setInsights(List.of("当前账号无业务数据查看权限。"));
        return vo;
    }

    private String evaluate(BusinessDashboardVO.StoreStat stat) {
        if (nz(stat.getOrderCount()) == 0 && nz(stat.getEmployeeCount()) == 0) {
            return "筹备期";
        }
        if (stat.getCommissionRate() == null) {
            return "待观察";
        }
        if (stat.getCommissionRate().compareTo(BigDecimal.valueOf(90)) >= 0) {
            return "高效";
        }
        if (stat.getCommissionRate().compareTo(BigDecimal.valueOf(85)) >= 0) {
            return "稳定";
        }
        return "待提升";
    }

    private BigDecimal rate(BigDecimal received, BigDecimal performance) {
        if (performance == null || performance.signum() <= 0) {
            return null;
        }
        return received.multiply(BigDecimal.valueOf(100)).divide(performance, 1, RoundingMode.HALF_UP);
    }

    private BigDecimal divide(BigDecimal amount, long divisor) {
        if (divisor <= 0 || amount == null) {
            return ZERO;
        }
        return amount.divide(BigDecimal.valueOf(divisor), 2, RoundingMode.HALF_UP);
    }

    private BigDecimal money(BigDecimal value) {
        return value == null ? ZERO : value.setScale(2, RoundingMode.HALF_UP);
    }

    private long nz(Long value) {
        return value == null ? 0L : value;
    }

    private String yuan(BigDecimal value) {
        return String.format("%,.2f", value == null ? ZERO : value);
    }

    private String plain(BigDecimal value) {
        return value == null ? "-" : value.stripTrailingZeros().toPlainString();
    }
}
