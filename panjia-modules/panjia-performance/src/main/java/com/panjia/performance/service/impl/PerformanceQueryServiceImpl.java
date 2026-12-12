package com.panjia.performance.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.panjia.common.datascope.PanjiaDataScopeResult;
import com.panjia.common.datascope.PanjiaDataScopeService;
import com.panjia.common.util.DeptScopeUtils;
import com.panjia.contracts.dto.EmployeeMainDataDTO;
import com.panjia.contracts.dto.PerformanceFactSummaryDTO;
import com.panjia.contracts.port.ConversionFactorPort;
import com.panjia.contracts.port.EmployeeMainDataQueryPort;
import com.panjia.performance.domain.FactStatus;
import com.panjia.performance.domain.FactType;
import com.panjia.performance.domain.PerformanceFact;
import com.panjia.performance.domain.PerformancePeriodClose;
import com.panjia.performance.domain.PerformanceSource;
import com.panjia.performance.domain.PeriodCloseStatus;
import com.panjia.performance.domain.bo.AddMemberPayload;
import com.panjia.performance.domain.bo.ManualOffsetBo;
import com.panjia.performance.domain.bo.ManualOffsetItem;
import com.panjia.performance.domain.bo.PerformanceFactBo;
import com.panjia.performance.domain.bo.PerformanceManageContractDetailBo;
import com.panjia.performance.domain.bo.PerformanceManageContractBo;
import com.panjia.performance.domain.bo.PerformanceRankBo;
import com.panjia.performance.domain.bo.PerformanceSummaryBo;
import com.panjia.performance.domain.vo.PerformanceFactVo;
import com.panjia.performance.domain.vo.PerformanceFactSearchVo;
import com.panjia.performance.domain.vo.PerformanceManageContractVo;
import com.panjia.performance.domain.vo.PerformanceManageVo;
import com.panjia.performance.domain.vo.PerformanceManagePageVo;
import com.panjia.performance.domain.vo.PerformanceRankVo;
import com.panjia.performance.domain.vo.PerformanceSearchDetailVo;
import com.panjia.performance.domain.vo.PerformanceSummaryTotalVo;
import com.panjia.performance.domain.vo.PerformanceSummaryVo;
import com.panjia.performance.domain.bo.PerformanceSearchBo;
import com.panjia.performance.domain.bo.PerformanceSearchBizTypesBo;
import com.panjia.performance.domain.bo.PerformanceSearchEmployeeOptionsBo;
import com.panjia.performance.mapper.PerfRefundMapper;
import com.panjia.performance.mapper.PerformanceAdjustMapper;
import com.panjia.performance.util.MoneyUtil;
import com.panjia.performance.mapper.PerformanceFactMapper;
import com.panjia.performance.mapper.PerformancePeriodCloseMapper;
import com.panjia.performance.service.FactConversionResolver;
import com.panjia.performance.service.IPerformanceQueryService;
import com.panjia.performance.service.PerformanceViewLogService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.core.exception.ServiceException;
import org.dromara.common.mybatis.core.page.PageQuery;
import org.dromara.common.core.utils.StringUtils;
import org.dromara.common.json.utils.JsonUtils;
import org.dromara.common.satoken.utils.LoginHelper;
import org.dromara.system.api.DeptService;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 业绩查询服务实现。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PerformanceQueryServiceImpl implements IPerformanceQueryService {

    /** 经纪人角色键（sys_role.role_key，跨环境稳定标识；登录时写入 LoginUser.roles） */
    private static final String ROLE_KEY_AGENT = "agent";

    /** 总监角色键（全量数据权限，汇总/排行不限制部门） */
    private static final String ROLE_KEY_DIRECTOR = "director";

    /** 超级管理员角色键（全量数据权限） */
    private static final String ROLE_KEY_SUPERADMIN = "superadmin";

    /** 员工下拉选项单次最大返回条数 */
    private static final int EMPLOYEE_OPTION_LIMIT = 20;

    private final PerformanceFactMapper factMapper;
    private final PerformanceAdjustMapper adjustMapper;
    /** 退单表 pj_perf_refund（合同退单状态源：存在 EXECUTED 退单即合同「已退单」） */
    private final PerfRefundMapper perfRefundMapper;
    /**
     * 实收调整单 Mapper（pj_perf_received_adjust，2026-10-12 拆表）：
     * PERF_REAL 的「调整审批中」标记/预演必须查实收调整表，新签调整表已不再含 RECEIVED_AMOUNT 单。
     */
    private final com.panjia.performance.mapper.ReceivedAdjustMapper receivedAdjustMapper;
    /** 双键未命中退化合同号匹配的安全闸门（同合同多订单禁退化、订单误填唯一订单才退化） */
    private final com.panjia.performance.service.BizKeyMatchGuard bizKeyMatchGuard;
    private final PerformancePeriodCloseMapper periodCloseMapper;
    private final EmployeeMainDataQueryPort employeeMainDataQueryPort;
    private final PerformanceViewLogService viewLogService;
    /** 折算因子公共方法（取比例 / 金额乘算的唯一入口，规则表读取在薪酬域实现） */
    private final ConversionFactorPort conversionFactorPort;
    /** 业绩域自有标识 → bizType 的解析（factId / 合同号反查） */
    private final FactConversionResolver factConversionResolver;
    /** 部门子树查询（部门数据权限：校验所选部门是否在本人部门范围内） */
    private final DeptService deptService;
    private final com.panjia.contracts.port.ReceivedApplyPort receivedApplyPort;
    /** 角色数据权限解析（完全按 sys_role.data_scope） */
    private final PanjiaDataScopeService dataScopeService;

    @Override
    public PageResult<PerformanceFactVo> listFacts(PerformanceFactBo query, PageQuery pageQuery) {
        // 数据权限完全按角色 sys_role.data_scope：全部→不限；部门范围→按角色部门；仅本人→本人
        PanjiaDataScopeResult scope = dataScopeService.resolve();
        Long currentEmployeeId = resolveCurrentEmployeeId();
        List<Long> effectiveDeptIds;
        Long filterEmployeeId;
        if (scope.isSelfOnly()) {
            effectiveDeptIds = null;
            filterEmployeeId = currentEmployeeId;
            if (filterEmployeeId == null) {
                return new PageResult<>(List.of(), 0);
            }
        } else {
            // 未选门店=角色数据权限内全部门店合并；选了门店=该门店及其下级
            effectiveDeptIds = DeptScopeUtils.resolveQueryDeptIds(
                query.getDeptId(), deptService::selectDeptAndChildById, "业绩明细");
            filterEmployeeId = query.getEmployeeId();
        }
        LambdaQueryWrapper<PerformanceFact> wrapper = buildQueryWrapper(query, filterEmployeeId, effectiveDeptIds);
        wrapper.orderByDesc(PerformanceFact::getCreateTime);

        Page<PerformanceFact> page = factMapper.selectPage(pageQuery.build(), wrapper);
        List<PerformanceFactVo> dtoList = page.getRecords().stream()
            .map(this::toDTO)
            .toList();
        fillEmployeeInfo(dtoList);
        return PageResult.build(dtoList, page.getTotal());
    }

    /**
     * 批量补齐员工姓名/部门名（列表页展示）。
     * <p>
     * 统一按 employee_code 关联（历史事实行 employee_id/dept_id 为空也能补上），
     * 一次 IN 查询 + 一次部门名批量查询，无 N+1。
     */
    private void fillEmployeeInfo(List<PerformanceFactVo> dtoList) {
        if (dtoList == null || dtoList.isEmpty()) {
            return;
        }
        Set<String> codes = dtoList.stream()
            .map(PerformanceFactVo::getEmployeeCode)
            .filter(StringUtils::isNotBlank)
            .collect(Collectors.toSet());
        if (codes.isEmpty()) {
            return;
        }
        Map<String, EmployeeMainDataDTO> mainMap = employeeMainDataQueryPort.listByCodes(codes);
        for (PerformanceFactVo dto : dtoList) {
            EmployeeMainDataDTO main = mainMap.get(dto.getEmployeeCode());
            if (main == null) {
                continue;
            }
            dto.setEmployeeName(main.getEmployeeName());
            if (dto.getDeptName() == null) {
                dto.setDeptName(main.getDeptName());
            }
            if (dto.getEmployeeId() == null) {
                dto.setEmployeeId(main.getEmployeeId());
            }
            if (dto.getDeptId() == null) {
                dto.setDeptId(main.getDeptId());
            }
        }
    }

    @Override
    public List<PerformanceFactVo> listByEmployeeAndPeriod(Long employeeId, String period, String factType) {
        LambdaQueryWrapper<PerformanceFact> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(PerformanceFact::getEmployeeId, employeeId)
            .eq(PerformanceFact::getPeriod, period)
            .eq(StringUtils.isNotBlank(factType), PerformanceFact::getFactType, FactType.fromCode(factType))
            .eq(PerformanceFact::getFactStatus, FactStatus.ACTIVE)
            .orderByDesc(PerformanceFact::getCreateTime);

        List<PerformanceFact> facts = factMapper.selectList(wrapper);
        return facts.stream().map(this::toDTO).toList();
    }

    @Override
    public boolean isPeriodClosed(String period) {
        if (StringUtils.isBlank(period)) {
            return false;
        }
        PerformancePeriodClose record = periodCloseMapper.selectOne(
            new LambdaQueryWrapper<PerformancePeriodClose>()
                .eq(PerformancePeriodClose::getPeriod, period));
        return record != null && record.getStatus() == PeriodCloseStatus.CLOSED;
    }

    @Override
    public PerformanceManagePageVo<PerformanceManageContractVo> pageManageByContract(PerformanceManageContractBo query, PageQuery pageQuery) {
        String period = query.getPeriod();
        String factType = query.getFactType();
        List<Long> deptIds = query.getDeptId() == null ? null
            : deptService.selectDeptAndChildById(query.getDeptId());
        Long employeeId = query.getEmployeeId();
        String bizType = query.getBizType();
        String keyword = query.getKeyword();
        String factStatus = query.getFactStatus();
        int pageNum = pageQuery.getPageNum() == null ? 1 : pageQuery.getPageNum();
        int pageSize = pageQuery.getPageSize() == null ? 20 : pageQuery.getPageSize();
        String kw = StringUtils.trimToNull(keyword);
        PerformanceManagePageVo<PerformanceManageContractVo> vo = new PerformanceManagePageVo<>();
        // factType 必填（决定查新签/实收表）；其余条件可任意组合，period 可空时跨期间查询
        if (StringUtils.isBlank(factType)) {
            vo.setTotal(0);
            vo.setRows(List.of());
            PerformanceManagePageVo.Summary empty = new PerformanceManagePageVo.Summary();
            empty.setTotalAmount(BigDecimal.ZERO);
            vo.setSummary(empty);
            return vo;
        }
        int page = Math.max(pageNum, 1);
        int size = Math.min(Math.max(pageSize, 1), 200);
        // §3.6 数据级行级权限：完全按角色 data_scope。
        // 仅本人→按本人 employeeId 过滤；部门范围→角色部门集合（未选门店=合并，选了=该门店及下级）。
        PanjiaDataScopeResult scope = dataScopeService.resolve();
        Long selfEmployeeId = null;
        if (scope.isSelfOnly()) {
            selfEmployeeId = resolveCurrentEmployeeId();
            deptIds = null;
            if (selfEmployeeId == null) {
                vo.setTotal(0);
                vo.setRows(List.of());
                PerformanceManagePageVo.Summary empty = new PerformanceManagePageVo.Summary();
                empty.setTotalAmount(BigDecimal.ZERO);
                vo.setSummary(empty);
                return vo;
            }
        } else {
            deptIds = DeptScopeUtils.resolveQueryDeptIds(
                query.getDeptId(), deptService::selectDeptAndChildById, "业绩");
        }

        long total = factMapper.countManageContracts(period, factType, deptIds, employeeId, bizType, kw, factStatus,
            query.getRefundFilter(), selfEmployeeId);
        vo.setTotal(total);

        List<PerformanceManageContractVo> contracts = List.of();
        if (total > 0) {
            long offset = (long) (page - 1) * size;
            contracts = factMapper.selectManagePageContracts(
                period, factType, deptIds, employeeId, bizType, kw, factStatus, query.getRefundFilter(), selfEmployeeId, offset, size);
            fillContractOriginalAmount(contracts, period, factType);
            fillContractPendingAdjust(contracts, period, factType);
            fillContractConversion(contracts);
            fillContractRefund(contracts);
        }
        vo.setRows(contracts);
        vo.setBizTypes(factMapper.selectManageBizTypes(period, factType));

        // 全局汇总 + 按业务类型分组一次取回（GROUPING SETS 单条 SQL，只扫一遍事实表）
        List<Map<String, Object>> summaryGroups = factMapper.selectManageSummaryWithGroups(
            period, factType, deptIds, employeeId, bizType, kw, factStatus, query.getRefundFilter(), selfEmployeeId);
        Map<String, Object> stat = summaryGroups.stream()
            .filter(g -> toLong(g.get("isTotal")) == 1L)
            .findFirst()
            .orElse(Map.of());
        PerformanceManagePageVo.Summary summary = new PerformanceManagePageVo.Summary();
        summary.setEmployeeCount(toLong(stat.get("employeeCount")));
        summary.setContractCount(toLong(stat.get("contractCount")));
        summary.setDetailCount(toLong(stat.get("detailCount")));
        Object sum = stat.get("totalAmount");
        summary.setTotalAmount(sum == null ? BigDecimal.ZERO : new BigDecimal(sum.toString()));
        // 折算后合计：按业务类型分组金额 × 该类型系数累加（口径与列表行 convertedAmount 一致）
        List<Map<String, Object>> bizGroups = summaryGroups.stream()
            .filter(g -> toLong(g.get("isTotal")) == 0L)
            .toList();
        Map<String, BigDecimal> factorMap = conversionFactorPort.factorsOf(bizGroups.stream()
            .map(g -> (String) g.get("bizType"))
            .filter(Objects::nonNull)
            .collect(Collectors.toSet()));
        BigDecimal totalConverted = BigDecimal.ZERO;
        for (Map<String, Object> g : bizGroups) {
            BigDecimal amt = g.get("totalAmount") == null ? BigDecimal.ZERO : new BigDecimal(g.get("totalAmount").toString());
            totalConverted = totalConverted.add(
                conversionFactorPort.convert(amt, conversionFactorPort.factorOf(factorMap, (String) g.get("bizType"))));
        }
        summary.setTotalConvertedAmount(totalConverted);
        vo.setSummary(summary);
        return vo;
    }

    @Override
    public List<PerformanceManageVo> listManageDetailsByContractNos(PerformanceManageContractDetailBo query) {
        String period = query.getPeriod();
        String factType = query.getFactType();
        List<String> contractNos = query.getContractNos();
        // period 可空：跨期合同号搜索后展开明细不限定期间
        if (StringUtils.isBlank(factType) || contractNos == null || contractNos.isEmpty()) {
            return List.of();
        }
        // 拆表后 PERF_REAL 物理落在实收域 rd/rc：结佣业绩口径走实收明细表，
        // 其余填充（员工/部门、结佣状态、折算）按 rd.id 与 rc.biz_type 同样适用
        List<PerformanceManageVo> rows = "PERF_REAL".equals(factType)
            ? factMapper.selectReceivedManageListByContractNos(period, contractNos, query.getOrderNos(), query.getOnlyEffective())
            : factMapper.selectManageListByContractNos(period, factType, contractNos, query.getOrderNos());
        fillManageDetailEmployeeAndDept(rows);
        fillManageDetailOriginalAmount(rows, period, factType, contractNos);
        fillManageDetailPendingAdjust(rows, period, factType, contractNos);
        fillManageDetailSettled(rows);
        fillManageDetailConversion(rows);

        // 经纪人只能展开自己参与的合同：须存在本人员工行，防止传任意合同号越权查看他人业绩
        assertManageDetailInScope(rows);

        // §3.6 查看留痕：经纪人打开含他人业绩的合同 → 异步写 view_log
        // 触发条件：当前登录用户是经纪人 + 单合同展开（contractNos.size()==1）
        // 店长/总监/算薪属职权查看不记（resolveSelfEmployeeId 返回 null 即非经纪人）
        if (contractNos.size() == 1) {
            Long viewerId = resolveSelfEmployeeId();
            if (viewerId != null) {
                List<Long> viewedEmployeeIds = rows.stream()
                    .map(PerformanceManageVo::getEmployeeId)
                    .filter(Objects::nonNull)
                    .distinct()
                    .toList();
                viewLogService.recordViewAsync(
                    null,  // contractId 在事实表无显式合同实体，留 null；按需可后续接入合同域 ID
                    contractNos.get(0),
                    viewerId,
                    viewedEmployeeIds,
                    "MY_PERF_DRILLDOWN");
            }
        }
        return rows;
    }

    /**
     * 业绩管理明细展开的数据权限校验：经纪人所查合同明细中须存在本人员工行，
     * 否则拒绝；非经纪人角色（店长/总监/财务等）维持原有权责范围。
     */
    private void assertManageDetailInScope(List<PerformanceManageVo> rows) {
        // 空结果不做权限拒绝：无数据 != 越权。
        // 业绩调整弹窗会并行拉取新签(PERF_EXPECT)与实收(PERF_REAL)两份明细，
        // 合同仅有新签、尚未产生实收时，实收那份为空；旧逻辑会误抛
        // 「无权查看该合同业绩明细」导致该单无法调整（冲正只查新签，故不受影响）。
        if (rows == null || rows.isEmpty()) {
            return;
        }
        try {
            PanjiaDataScopeResult scope = dataScopeService.resolve();
            if (scope.isUnrestricted()) {
                return;
            }
            if (scope.isSelfOnly()) {
                Long selfEmployeeId = resolveCurrentEmployeeId();
                boolean hit = selfEmployeeId != null
                    && rows.stream().anyMatch(r -> selfEmployeeId.equals(r.getEmployeeId()));
                if (!hit) {
                    throw new ServiceException("无权查看该合同业绩明细");
                }
                return;
            }
            List<Long> scopeDeptIds = scope.allowedDeptIdList();
            Set<String> codes = rows.stream()
                .map(PerformanceManageVo::getEmployeeCode)
                .filter(StringUtils::isNotBlank)
                .collect(Collectors.toSet());
            Map<String, EmployeeMainDataDTO> mainMap = codes.isEmpty()
                ? Map.of() : employeeMainDataQueryPort.listByCodes(codes);
            boolean hit = !scopeDeptIds.isEmpty() && mainMap.values().stream()
                .map(EmployeeMainDataDTO::getDeptId)
                .filter(Objects::nonNull)
                .anyMatch(scopeDeptIds::contains);
            if (!hit) {
                throw new ServiceException("无权查看该合同业绩明细");
            }
        } catch (ServiceException e) {
            throw e;
        } catch (Exception e) {
            log.warn("[performance] 业绩管理明细展开权限校验失败，默认拒绝", e);
            throw new ServiceException("数据权限校验失败");
        }
    }

    private long toLong(Object v) {
        return v == null ? 0L : ((Number) v).longValue();
    }

    private BigDecimal toDecimal(Object v) {
        return v == null ? BigDecimal.ZERO : new BigDecimal(v.toString());
    }

    /**
     * 数据权限：经纪人角色只能查看本人业绩。
     * <p>
     * 返回当前登录用户对应的员工 ID；非经纪人角色返回 null（不限制）。
     * 经纪人在合同列表中只看到自己参与的合同，但展开合同后可见该合同下所有人的分成
     * （{@link #listManageDetailsByContractNos} 不传 selfEmployeeId）。
     * <p>
     * 角色判定用 {@code LoginUser.roles} 的 roleKey（登录时已填充），不依赖
     * {@code LoginUser.roleId}（"当前角色"字段在登录流程未赋值，恒为 null）。
     */
    private Long resolveSelfEmployeeId() {
        try {
            var loginUser = LoginHelper.getLoginUser();
            if (loginUser == null || loginUser.getRoles() == null || loginUser.getRoles().isEmpty()) {
                return null;
            }
            boolean isAgent = loginUser.getRoles().stream()
                .anyMatch(r -> ROLE_KEY_AGENT.equals(r.getRoleKey()));
            if (!isAgent) {
                return null;
            }
            EmployeeMainDataDTO emp = employeeMainDataQueryPort.getByUserId(loginUser.getUserId());
            return emp == null ? null : emp.getEmployeeId();
        } catch (Exception e) {
            log.warn("[performance] 解析经纪人数据权限失败，默认不限制", e);
            return null;
        }
    }

    @Override
    public List<String> listManagePeriods() {
        return factMapper.selectManagePeriods();
    }

    // ==================== 内部方法 ====================

    /**
     * 构建查询条件。
     */
    private LambdaQueryWrapper<PerformanceFact> buildQueryWrapper(PerformanceFactBo query, Long employeeId, List<Long> deptIds) {
        LambdaQueryWrapper<PerformanceFact> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(StringUtils.isNotBlank(query.getPeriod()),
            PerformanceFact::getPeriod, query.getPeriod());
        wrapper.eq(StringUtils.isNotBlank(query.getFactType()),
            PerformanceFact::getFactType, FactType.fromCode(query.getFactType()));
        wrapper.eq(employeeId != null, PerformanceFact::getEmployeeId, employeeId);
        if (deptIds != null) {
            if (deptIds.isEmpty()) {
                wrapper.eq(PerformanceFact::getId, -1L);
            } else {
                wrapper.in(PerformanceFact::getDeptId, deptIds);
            }
        }
        wrapper.eq(StringUtils.isNotBlank(query.getBizType()),
            PerformanceFact::getBizType, query.getBizType());
        wrapper.eq(StringUtils.isNotBlank(query.getFactStatus()),
            PerformanceFact::getFactStatus, FactStatus.fromCode(query.getFactStatus()));
        wrapper.eq(StringUtils.isNotBlank(query.getSource()),
            PerformanceFact::getSource, PerformanceSource.fromCode(query.getSource()));
        return wrapper;
    }

    /**
     * 将 Entity 转换为 DTO。
     * <p>
     * 员工姓名/部门名等关联字段后续补充（先留空或直接从 fact 中能取到的字段）。
     *
     * @param fact 业绩事实实体
     * @return 业绩事实 DTO
     */
    private PerformanceFactVo toDTO(PerformanceFact fact) {
        PerformanceFactVo dto = new PerformanceFactVo();
        dto.setId(fact.getId());
        dto.setFactType(fact.getFactType() != null ? fact.getFactType().getCode() : null);
        dto.setPeriod(fact.getPeriod());
        dto.setBusinessDate(fact.getBusinessDate());
        dto.setEmployeeId(fact.getEmployeeId());
        dto.setEmployeeCode(fact.getEmployeeExternalCode());
        // employeeName 后续补充
        dto.setDeptId(fact.getDeptId());
        // deptName 后续补充
        dto.setBizType(fact.getBizType());
        dto.setSourceKey(fact.getSourceKey());
        dto.setContractNo(fact.getContractNo());
        dto.setOrderNo(fact.getOrderNo());
        dto.setShareRatio(fact.getShareRatio());
        dto.setPerformanceAmount(fact.getPerformanceAmount());
        dto.setFactStatus(fact.getFactStatus() != null ? fact.getFactStatus().getCode() : null);
        dto.setSource(fact.getSource() != null ? fact.getSource().getCode() : null);
        dto.setCreateTime(fact.getCreateTime());
        return dto;
    }

    @Override
    public PageResult<PerformanceFactSearchVo> searchByContract(PerformanceSearchBo query, PageQuery pageQuery) {
        String period = query.getPeriod();
        Long deptId = query.getDeptId();
        String bizType = query.getBizType();
        String keyword = query.getKeyword();
        Long employeeId = query.getEmployeeId();
        int pageNum = pageQuery.getPageNum() == null || pageQuery.getPageNum() < 1 ? 1 : pageQuery.getPageNum();
        int pageSize = pageQuery.getPageSize() == null || pageQuery.getPageSize() < 1 ? 20 : pageQuery.getPageSize();
        long offset = (long) (pageNum - 1) * pageSize;

        // 数据权限：完全按角色 data_scope。仅本人→本人；部门范围→角色部门集合，越权指定他部门直接拒绝
        PanjiaDataScopeResult scope = dataScopeService.resolve();
        Long selfEmployeeId = null;
        List<Long> effectiveDeptIds;
        if (scope.isSelfOnly()) {
            selfEmployeeId = resolveCurrentEmployeeId();
            effectiveDeptIds = null;
            if (selfEmployeeId == null) {
                return new PageResult<>(List.of(), 0);
            }
        } else {
            // 未选门店=角色数据权限内全部门店合并；选了门店=该门店及其下级
            effectiveDeptIds = DeptScopeUtils.resolveQueryDeptIds(deptId, deptService::selectDeptAndChildById, "业绩");
        }
        // 员工筛选：仅本人强制本人；其他角色所传 employeeId 必须落在数据权限部门范围内
        Long filterEmployeeId = resolveSearchEmployeeId(selfEmployeeId, employeeId, effectiveDeptIds);

        // 时间维度：SIGN=按新签月（金额看合同全周期），COMMISSION=按结佣月（金额只看该结佣月）
        // 未选择期间时 SIGN 退化为全期间合同汇总：否则行会固定在新签月，其他月份入账的实收恒为 0
        boolean commissionMode = "COMMISSION".equalsIgnoreCase(StringUtils.trimToNull(query.getDateType()));
        boolean signMonthMode = "SIGN".equalsIgnoreCase(StringUtils.trimToNull(query.getDateType()))
            && StringUtils.isNotBlank(period);
        String normalizedBizType = StringUtils.trimToNull(bizType);
        long total;
        List<PerformanceFactSearchVo> rows;
        if (commissionMode) {
            total = factMapper.countCommissionSearchByContract(period, effectiveDeptIds,
                normalizedBizType, keyword, filterEmployeeId, query.getSettled(), query.getRefundFilter());
            rows = total == 0
                ? List.of()
                : factMapper.selectCommissionSearchByContract(period, effectiveDeptIds,
                    normalizedBizType, keyword, filterEmployeeId, query.getSettled(), query.getRefundFilter(),
                    offset, pageSize);
        } else {
            total = factMapper.countFactSearchByContract(period, effectiveDeptIds,
                normalizedBizType, keyword, filterEmployeeId, query.getSettled(), query.getRefundFilter(),
                signMonthMode);
            rows = total == 0
                ? List.of()
                : factMapper.selectFactSearchByContract(period, effectiveDeptIds,
                    normalizedBizType, keyword, filterEmployeeId, query.getSettled(), query.getRefundFilter(),
                    signMonthMode, offset, pageSize);
        }
        fillSearchConversion(rows);

        // 实收金额权限：仅总监/超管可见，经纪人/店长等角色返回空值
        boolean seeReal = canSeeRealAmount();
        if (!seeReal) {
            for (PerformanceFactSearchVo row : rows) {
                row.setRealAmount(null);
            }
        }
        PageResult<PerformanceFactSearchVo> result = new PageResult<>(rows, total);
        // 汇总口径随时间维度变化：
        // - SIGN（按新签月）：与列表同源，按「业务键 + 新签月」汇总，严格等于列表卡片金额之和；
        // - COMMISSION（按结佣月）：只汇总所选结佣月，不跨月合并；
        // - 未传 dateType（PC 旧口径）：保持各指标按自身归属月统计。
        result.setSummary(signMonthMode
            ? buildSearchSummaryBySignMonth(period, effectiveDeptIds, bizType, keyword, filterEmployeeId,
                query.getSettled(), query.getRefundFilter(), seeReal, total)
            : buildSearchSummary(period, effectiveDeptIds, bizType, keyword, filterEmployeeId,
                query.getSettled(), query.getRefundFilter(), seeReal, total));
        return result;
    }

    /**
     * 按新签月查询的汇总条：按「业务键 + 新签月」聚合，与列表卡片严格同源。
     * 期间/部门/员工/类型/关键字只决定哪些合同入选；合同数取列表 total。
     * 无实收查看权限时不返回实收汇总（与行数据置空一致）。
     */
    private Map<String, Object> buildSearchSummaryBySignMonth(String period, List<Long> deptIds, String bizType,
                                                              String keyword, Long employeeId, Boolean settled,
                                                              String refundFilter, boolean seeReal, long contractCount) {
        List<Map<String, Object>> groups = factMapper.selectFactSearchSummaryBySignMonth(period, deptIds,
            StringUtils.trimToNull(bizType), keyword, employeeId, settled, refundFilter);
        Map<String, BigDecimal> factorMap = conversionFactorPort.factorsOf(groups.stream()
            .map(g -> (String) g.get("bizType"))
            .filter(Objects::nonNull)
            .collect(Collectors.toSet()));
        BigDecimal totalExpect = BigDecimal.ZERO;
        BigDecimal totalExpectConverted = BigDecimal.ZERO;
        BigDecimal totalReal = BigDecimal.ZERO;
        for (Map<String, Object> g : groups) {
            BigDecimal factor = conversionFactorPort.factorOf(factorMap, (String) g.get("bizType"));
            BigDecimal expect = toDecimal(g.get("totalExpectAmount"));
            BigDecimal real = toDecimal(g.get("totalRealAmount"));
            totalExpect = totalExpect.add(expect);
            totalExpectConverted = totalExpectConverted.add(conversionFactorPort.convert(expect, factor));
            totalReal = totalReal.add(real);
        }
        Map<String, Object> summary = new HashMap<>();
        summary.put("contractCount", contractCount);
        summary.put("totalExpectAmount", totalExpect);
        summary.put("totalExpectConvertedAmount", totalExpectConverted);
        if (seeReal) {
            summary.put("totalRealAmount", totalReal);
        }
        return summary;
    }

    /**
     * 业绩查询汇总条：按业务类型分组聚合后按类型系数折算累加。
     * 三个指标各按自身归属月独立统计（新签＝新签月、实收＝实收月、结佣＝结佣月），
     * 与列表行（合同全周期）不同源，故合同数直接取列表 total 传入。
     * 无实收查看权限时不返回实收汇总（与行数据置空一致）。
     */
    private Map<String, Object> buildSearchSummary(String period, List<Long> deptIds, String bizType, String keyword,
                                                   Long employeeId, Boolean settled, String refundFilter,
                                                   boolean seeReal, long contractCount) {
        List<Map<String, Object>> groups = factMapper.selectFactSearchSummary(period, deptIds,
            StringUtils.trimToNull(bizType), keyword, employeeId, settled, refundFilter);
        Map<String, BigDecimal> factorMap = conversionFactorPort.factorsOf(groups.stream()
            .map(g -> (String) g.get("bizType"))
            .filter(Objects::nonNull)
            .collect(Collectors.toSet()));
        BigDecimal totalExpect = BigDecimal.ZERO;
        BigDecimal totalExpectConverted = BigDecimal.ZERO;
        BigDecimal totalReal = BigDecimal.ZERO;
        BigDecimal totalCommission = BigDecimal.ZERO;
        BigDecimal totalCommissionConverted = BigDecimal.ZERO;
        for (Map<String, Object> g : groups) {
            BigDecimal factor = conversionFactorPort.factorOf(factorMap, (String) g.get("bizType"));
            BigDecimal expect = toDecimal(g.get("totalExpectAmount"));
            BigDecimal real = toDecimal(g.get("totalRealAmount"));
            BigDecimal commission = toDecimal(g.get("totalCommissionAmount"));
            totalExpect = totalExpect.add(expect);
            totalExpectConverted = totalExpectConverted.add(conversionFactorPort.convert(expect, factor));
            totalReal = totalReal.add(real);
            totalCommission = totalCommission.add(commission);
            totalCommissionConverted = totalCommissionConverted.add(conversionFactorPort.convert(commission, factor));
        }
        Map<String, Object> summary = new HashMap<>();
        summary.put("contractCount", contractCount);
        summary.put("totalExpectAmount", totalExpect);
        summary.put("totalExpectConvertedAmount", totalExpectConverted);
        summary.put("totalCommissionAmount", totalCommission);
        summary.put("totalCommissionConvertedAmount", totalCommissionConverted);
        if (seeReal) {
            summary.put("totalRealAmount", totalReal);
        }
        return summary;
    }

    @Override
    public List<String> searchBizTypes(PerformanceSearchBizTypesBo query) {
        String period = query.getPeriod();
        Long deptId = query.getDeptId();
        Long employeeId = query.getEmployeeId();
        // 与 searchByContract 完全相同的数据权限口径，保证下拉选项即当前用户可见的类型
        PanjiaDataScopeResult scope = dataScopeService.resolve();
        Long selfEmployeeId = null;
        List<Long> effectiveDeptIds;
        if (scope.isSelfOnly()) {
            selfEmployeeId = resolveCurrentEmployeeId();
            effectiveDeptIds = null;
            if (selfEmployeeId == null) {
                return List.of();
            }
        } else {
            effectiveDeptIds = DeptScopeUtils.resolveQueryDeptIds(deptId, deptService::selectDeptAndChildById, "业绩");
        }
        Long filterEmployeeId = resolveSearchEmployeeId(selfEmployeeId, employeeId, effectiveDeptIds);
        return factMapper.selectSearchBizTypes(StringUtils.trimToNull(period), effectiveDeptIds, filterEmployeeId);
    }

    @Override
    public List<EmployeeMainDataDTO> searchEmployeeOptions(PerformanceSearchEmployeeOptionsBo query) {
        String keyword = query.getKeyword();
        Long deptId = query.getDeptId();
        String kw = StringUtils.trimToNull(keyword);
        if (kw == null) {
            return List.of();
        }
        if (dataScopeService.resolve().isSelfOnly()) {
            // 仅本人数据权限：只能选择本人，关键字不匹配本人时返回空（前端同时隐藏选择框，此处为后端兜底）
            Long selfEmployeeId = resolveCurrentEmployeeId();
            if (selfEmployeeId == null) {
                return List.of();
            }
            EmployeeMainDataDTO self = employeeMainDataQueryPort.getByEmployeeId(selfEmployeeId);
            if (self == null || !matchesEmployeeKeyword(self, kw)) {
                return List.of();
            }
            return List.of(self);
        }
        // 与列表查询同一口径：越权指定他部门直接拒绝；超管/无归属部门系统账号为 null 不限制
        List<Long> deptIds = DeptScopeUtils.resolveQueryDeptIds(
            deptId, deptService::selectDeptAndChildById, "业绩");
        if (deptIds != null && deptIds.isEmpty()) {
            return List.of();
        }
        return employeeMainDataQueryPort.searchOptions(kw, deptIds, EMPLOYEE_OPTION_LIMIT);
    }

    /**
     * 解析业绩查询实际生效的员工筛选 ID。
     * <ul>
     *   <li>经纪人：强制本人，外部传入的 employeeId 一律忽略；</li>
     *   <li>其他角色：传入 employeeId 时校验该员工当前归属部门在数据权限部门集合内，否则拒绝；</li>
     *   <li>不限制（scopeDeptIds=null）：直接使用传入值。</li>
     * </ul>
     * 传入非法 employeeId（员工不存在）同样拒绝，避免被探测。
     */
    private Long resolveSearchEmployeeId(Long selfEmployeeId, Long requestedEmployeeId, List<Long> scopeDeptIds) {
        if (selfEmployeeId != null) {
            return selfEmployeeId;
        }
        if (requestedEmployeeId == null) {
            return null;
        }
        EmployeeMainDataDTO employee = employeeMainDataQueryPort.getByEmployeeId(requestedEmployeeId);
        if (employee == null) {
            throw new ServiceException("所选员工不存在");
        }
        if (scopeDeptIds != null) {
            if (employee.getDeptId() == null || !scopeDeptIds.contains(employee.getDeptId())) {
                throw new ServiceException("无权查询该员工的业绩");
            }
        }
        return requestedEmployeeId;
    }

    /** 员工选项关键字匹配（与 SQL ILIKE 同语义：姓名或工号包含关键字，忽略大小写）。 */
    private boolean matchesEmployeeKeyword(EmployeeMainDataDTO employee, String keyword) {
        String kw = keyword.toLowerCase();
        return (employee.getEmployeeName() != null
                && employee.getEmployeeName().toLowerCase().contains(kw))
            || (employee.getEmployeeCode() != null
                && employee.getEmployeeCode().toLowerCase().contains(kw));
    }

    /**
     * 完整业绩查询·按业务键查询合同下明细。
     * <p>
     * 业务键口径见 {@link IPerformanceQueryService#searchDetails}：一手房、房产金融、
     * 家装荐客为订单号，其余为合同号（空回退订单号）。period 为空时覆盖该业务键全部期间；
     * 按新签月查询时传入该行归属月，明细与列表卡片同月同口径。
     */
    @Override
    public List<PerformanceSearchDetailVo> searchDetails(String bizNo, String period) {
        if (StringUtils.isBlank(bizNo)) {
            return List.of();
        }
        List<PerformanceSearchDetailVo> rows = factMapper.selectSearchDetailRows(bizNo.trim(),
            StringUtils.trimToNull(period));
        // 钻取防越权：经纪人仅能打开本人参与的合同；店长/总监仅能打开本部门（含下级）的合同。
        // 命中后仍返回该合同下全部分成行（与合同业绩页「展开可见同合同他人分成」口径一致）。
        assertSearchDetailInScope(rows);
        fillSearchDetailConversion(rows);
        // 同一合同/订单、期间、员工、角色的多个费用项新签（如贷款 + 居间）合并为一行：
        // 实收 SQL 已按该组合计并复制到组内每行，直接累加会让实收合计翻倍
        rows = mergeFeeItemRows(rows);

        // 实收金额权限：仅总监/超管可见，经纪人/店长等角色返回空值
        if (!canSeeRealAmount()) {
            for (PerformanceSearchDetailVo row : rows) {
                row.setRealAmount(null);
            }
        }
        return rows;
    }

    /**
     * 同组费用项新签合并（业绩查询详情弹窗）。
     * <p>
     * 分组键：合同号 + 订单号 + 期间 + 员工 + 角色。同组内新签/折算金额求和，
     * 实收金额取一次（SQL 已按该组汇总并原样复制到每行，重复累加会翻倍）；
     * 「未匹配新签角色」的实收行本身一行一条实收，不参与合并。
     */
    private List<PerformanceSearchDetailVo> mergeFeeItemRows(List<PerformanceSearchDetailVo> rows) {
        Map<String, PerformanceSearchDetailVo> merged = new LinkedHashMap<>();
        for (PerformanceSearchDetailVo row : rows) {
            if (Boolean.TRUE.equals(row.getUnmatchedReal())) {
                merged.put("unmatched:" + merged.size(), row);
                continue;
            }
            String key = String.join("|",
                nullToEmpty(row.getContractNo()),
                nullToEmpty(row.getOrderNo()),
                nullToEmpty(row.getPeriod()),
                row.getEmployeeId() != null ? "id:" + row.getEmployeeId() : "code:" + nullToEmpty(row.getEmployeeCode()),
                nullToEmpty(row.getRoleType()),
                nullToEmpty(row.getRoleName()));
            PerformanceSearchDetailVo target = merged.get(key);
            if (target == null) {
                merged.put(key, row);
                continue;
            }
            target.setExpectAmount(add(target.getExpectAmount(), row.getExpectAmount()));
            target.setOriginalExpectAmount(add(target.getOriginalExpectAmount(), row.getOriginalExpectAmount()));
            target.setExpectConvertedAmount(add(target.getExpectConvertedAmount(), row.getExpectConvertedAmount()));
            target.setOriginalExpectConvertedAmount(
                add(target.getOriginalExpectConvertedAmount(), row.getOriginalExpectConvertedAmount()));
            if (target.getRealAmount() == null) {
                target.setRealAmount(row.getRealAmount());
            }
            if (target.getOriginalRealAmount() == null) {
                target.setOriginalRealAmount(row.getOriginalRealAmount());
            }
            target.setManualAdjust(Boolean.TRUE.equals(target.getManualAdjust())
                || Boolean.TRUE.equals(row.getManualAdjust()));
            target.setSettled(Boolean.TRUE.equals(target.getSettled()) || Boolean.TRUE.equals(row.getSettled()));
            if (target.getSettleDate() == null) {
                target.setSettleDate(row.getSettleDate());
            }
        }
        return new ArrayList<>(merged.values());
    }

    private static BigDecimal add(BigDecimal a, BigDecimal b) {
        return (a == null ? BigDecimal.ZERO : a).add(b == null ? BigDecimal.ZERO : b);
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    /**
     * 业绩汇总报表：按期间维度（月/季/年）+ 员工聚合新签业绩。
     * <p>
     * 数据权限：经纪人仅本人（selfEmployeeId）；总监不限制；店长/财务限本部门子树；超管不限制。
     */
    @Override
    public PageResult<PerformanceSummaryVo> pageSummary(PerformanceSummaryBo query, PageQuery pageQuery) {
        String periodType = query.getPeriodType();
        String year = query.getYear();
        if (StringUtils.isBlank(periodType) || StringUtils.isBlank(year)) {
            return new PageResult<>(List.of(), 0);
        }
        int pageNum = pageQuery.getPageNum() == null || pageQuery.getPageNum() < 1 ? 1 : pageQuery.getPageNum();
        int pageSize = pageQuery.getPageSize() == null || pageQuery.getPageSize() < 1 ? 20 : pageQuery.getPageSize();
        long offset = (long) (pageNum - 1) * pageSize;

        // 数据权限完全按角色 sys_role.data_scope：全部→不限；部门范围→按角色部门；仅本人→本人
        PanjiaDataScopeResult scope = dataScopeService.resolve();
        Long currentEmployeeId = resolveCurrentEmployeeId();
        List<Long> effectiveDeptIds;
        Long filterEmployeeId;
        if (scope.isSelfOnly()) {
            effectiveDeptIds = null;
            filterEmployeeId = currentEmployeeId;
            if (filterEmployeeId == null) {
                return new PageResult<>(List.of(), 0);
            }
        } else {
            // 未选门店=角色数据权限内全部门店合并；选了门店=该门店及其下级
            effectiveDeptIds = DeptScopeUtils.resolveQueryDeptIds(
                query.getDeptId(), deptService::selectDeptAndChildById, "业绩汇总");
            filterEmployeeId = query.getEmployeeId();
        }

        String bizType = StringUtils.trimToNull(query.getBizType());
        // 门店维度：非「仅本人」权限、未筛选员工时，总监等可按门店汇总（不展示个人）
        boolean deptDimension = !scope.isSelfOnly()
            && filterEmployeeId == null
            && "DEPT".equalsIgnoreCase(StringUtils.trimToNull(query.getSummaryDimension()));
        if (deptDimension) {
            Long singleDeptId = query.getDeptId();
            long deptTotal = factMapper.countDeptSummary(
                periodType, year, query.getQuarter(), effectiveDeptIds, bizType, singleDeptId);
            List<PerformanceSummaryVo> deptRows = deptTotal == 0
                ? List.of()
                : factMapper.selectDeptSummaryPage(
                    periodType, year, query.getQuarter(), effectiveDeptIds, bizType,
                    singleDeptId, offset, pageSize);
            return new PageResult<>(deptRows, deptTotal);
        }
        long total = factMapper.countSummary(periodType, year, query.getQuarter(), effectiveDeptIds, filterEmployeeId, bizType);
        List<PerformanceSummaryVo> rows = total == 0
            ? List.of()
            : factMapper.selectSummaryPage(periodType, year, query.getQuarter(), effectiveDeptIds, filterEmployeeId, bizType, offset, pageSize);
        return new PageResult<>(rows, total);
    }

    /**
     * 业绩汇总合计：与分页行同口径、同数据权限与筛选条件，跨全部行合计。
     */
    @Override
    public PerformanceSummaryTotalVo summaryTotals(PerformanceSummaryBo query) {
        PerformanceSummaryTotalVo result = new PerformanceSummaryTotalVo();
        result.setTotalAmount(BigDecimal.ZERO);
        result.setContractCount(0L);
        result.setEmployeeCount(0L);
        String periodType = query.getPeriodType();
        String year = query.getYear();
        if (StringUtils.isBlank(periodType) || StringUtils.isBlank(year)) {
            return result;
        }
        PanjiaDataScopeResult scope = dataScopeService.resolve();
        Long currentEmployeeId = resolveCurrentEmployeeId();
        List<Long> effectiveDeptIds;
        Long filterEmployeeId;
        if (scope.isSelfOnly()) {
            if (currentEmployeeId == null) {
                return result;
            }
            effectiveDeptIds = null;
            filterEmployeeId = currentEmployeeId;
        } else {
            // 未选门店=角色数据权限内全部门店合并；选了门店=该门店及其下级
            effectiveDeptIds = DeptScopeUtils.resolveQueryDeptIds(
                query.getDeptId(), deptService::selectDeptAndChildById, "业绩汇总");
            filterEmployeeId = query.getEmployeeId();
        }
        PerformanceSummaryTotalVo total = factMapper.selectSummaryTotal(
            year, query.getQuarter(), effectiveDeptIds, filterEmployeeId,
            StringUtils.trimToNull(query.getBizType()));
        return total == null ? result : total;
    }

    /**
     * 业绩排行：按员工聚合「导入的新签原始业绩」金额降序，分页返回。
     * <p>
     * 排行榜面向全员公开（所有员工都能看到全量排名，仅作激励展示）；部门条件仅作筛选，不做数据权限裁剪。
     * 口径：只统计导入生成的新签业绩（含导入负金额），不计人为业绩调整（调整覆盖后按调整前的原始金额计入）。
     * rank 字段按分页起始序号填充（offset + 1 起）。
     */
    @Override
    public PageResult<PerformanceRankVo> pageRank(PerformanceRankBo query, PageQuery pageQuery) {
        String periodType = query.getPeriodType();
        String year = query.getYear();
        if (StringUtils.isBlank(periodType) || StringUtils.isBlank(year)) {
            return new PageResult<>(List.of(), 0);
        }
        int pageNum = pageQuery.getPageNum() == null || pageQuery.getPageNum() < 1 ? 1 : pageQuery.getPageNum();
        int pageSize = pageQuery.getPageSize() == null || pageQuery.getPageSize() < 1 ? 20 : pageQuery.getPageSize();
        long offset = (long) (pageNum - 1) * pageSize;

        // 排行榜为筛选（非权限裁剪）：选了门店即该门店及下级合并
        List<Long> effectiveDeptIds = query.getDeptId() == null ? null
            : deptService.selectDeptAndChildById(query.getDeptId());
        Long filterEmployeeId = null;

        String bizType = StringUtils.trimToNull(query.getBizType());
        // 月份仅在「按月」维度生效，防止其他维度误带月份参数；范围非法（非 1-12）忽略
        Integer month = "MONTH".equals(periodType) && query.getMonth() != null
            && query.getMonth() >= 1 && query.getMonth() <= 12 ? query.getMonth() : null;
        long total = factMapper.countRank(year, query.getQuarter(), month, effectiveDeptIds, bizType, filterEmployeeId);
        List<PerformanceRankVo> rows = total == 0
            ? List.of()
            : factMapper.selectRankPage(year, query.getQuarter(), month, effectiveDeptIds, bizType, filterEmployeeId, offset, pageSize);
        // rank 按当前页序号填充（跨页连续排名 = offset + 行号）
        long seq = offset + 1;
        for (PerformanceRankVo row : rows) {
            row.setRank(seq++);
        }
        return new PageResult<>(rows, total);
    }

    @Override
    public int createManualOffset(ManualOffsetBo bo, Long operatorId) {
        // 按订单号+合同号双键跨期查 ACTIVE PERF_EXPECT 事实作为模板（同合同号挂多订单防串单）；
        // 双键未命中经闸门判定：合同事实订单维度唯一才退化合同号（兼容新签 order_no 误填合同号），
        // 多订单禁止退化；orderNo 为空直接合同号旧口径。模板决定新事实归属的 contract_no/order_no
        List<PerformanceFact> templates;
        if (StringUtils.isNotBlank(bo.getOrderNo())) {
            templates = factMapper.selectActiveFactsByOrderAndContract(
                null, FactType.PERF_EXPECT.getCode(), bo.getOrderNo(), bo.getContractNo());
            if (templates == null || templates.isEmpty()) {
                if (bizKeyMatchGuard.canDegradeActiveExpect(null, bo.getContractNo())) {
                    log.warn("[手工冲正] 双键未命中且合同事实订单唯一，退化合同号匹配：orderNo={}, contractNo={}",
                        bo.getOrderNo(), bo.getContractNo());
                    templates = factMapper.selectActiveFactsByContractNo(
                        null, FactType.PERF_EXPECT.getCode(), bo.getContractNo());
                } else {
                    log.warn("[手工冲正] 双键未命中且该合同存在多个订单，禁止退化：orderNo={}, contractNo={}",
                        bo.getOrderNo(), bo.getContractNo());
                }
            }
        } else {
            templates = factMapper.selectActiveFactsByContractNo(
                null, FactType.PERF_EXPECT.getCode(), bo.getContractNo());
        }
        if (templates == null || templates.isEmpty()) {
            throw new ServiceException("合同下未找到有效业绩事实");
        }
        PerformanceFact template = templates.get(0);
        String targetPeriod = bo.getPeriod();
        java.time.LocalDate periodStart = YearMonth.parse(targetPeriod).atDay(1);
        long tsBase = System.currentTimeMillis();
        int count = 0;
        for (ManualOffsetItem item : bo.getItems()) {
            PerformanceFact fact = new PerformanceFact();
            fact.setFactType(FactType.PERF_EXPECT);
            fact.setFactStatus(FactStatus.ACTIVE);
            fact.setSource(PerformanceSource.MANUAL);
            fact.setSourceKey(template.getSourceKey() + "|MANUAL-OFFSET-" + tsBase + "-" + count);
            fact.setPeriod(targetPeriod);
            fact.setBusinessDate(periodStart.atStartOfDay());
            fact.setEffectiveDate(periodStart);
            fact.setBatchId(null);
            fact.setPerformanceAmount(item.getAmount());
            // 其他字段从模板复制
            fact.setBizType(template.getBizType());
            fact.setPropertyAddress(template.getPropertyAddress());
            fact.setOrderNo(template.getOrderNo());
            fact.setContractNo(template.getContractNo());
            fact.setFeeItem(template.getFeeItem());
            fact.setDeptId(template.getDeptId());
            // 入参覆盖
            fact.setEmployeeId(item.getEmployeeId());
            fact.setRoleType(item.getRoleType());
            fact.setRoleName(item.getRoleName());
            fact.setOperatorId(operatorId);
            factMapper.insert(fact);
            count++;
        }
        return count;
    }

    @Override
    public int createExpectSupplement(com.panjia.performance.domain.bo.ExpectSupplementBo bo, Long operatorId) {
        // 生成唯一 sourceKey 前缀：orderNo|contractNo|MANUAL-SUPPLEMENT|ts
        String orderNo = bo.getOrderNo();
        String contractNo = bo.getContractNo();
        String keyBase = (orderNo != null ? orderNo : contractNo) + "|MANUAL-SUPPLEMENT|" + System.currentTimeMillis();
        java.time.LocalDate periodStart = java.time.YearMonth.parse(bo.getPeriod()).atDay(1);
        // 签约时间从实收行继承（含时分秒），实收单无签约时间时回退为新签结算月 1 号 00:00:00
        java.time.LocalDateTime businessDateTime = bo.getBusinessDate() != null
            ? bo.getBusinessDate() : periodStart.atStartOfDay();
        // 批量预加载员工主数据：部门归属/工号/姓名以主数据为准（实收明细可能缺 dept_id，
        // 而业绩查询按事实 dept_id 做数据权限过滤，为空会被过滤掉导致「保存成功却查不到」）
        java.util.List<Long> empIds = bo.getItems().stream()
            .map(com.panjia.performance.domain.bo.ExpectSupplementItem::getEmployeeId)
            .filter(java.util.Objects::nonNull)
            .distinct()
            .toList();
        Map<Long, EmployeeMainDataDTO> empMap = empIds.isEmpty()
            ? Map.of() : employeeMainDataQueryPort.listByIds(empIds);
        int count = 0;
        for (com.panjia.performance.domain.bo.ExpectSupplementItem item : bo.getItems()) {
            if (item.getAmount() == null || item.getAmount().signum() == 0) {
                continue; // 零金额不生成事实（与导入口径一致）
            }
            EmployeeMainDataDTO emp = empMap.get(item.getEmployeeId());
            if (emp == null && item.getEmployeeExternalCode() != null && !item.getEmployeeExternalCode().isBlank()) {
                // 兜底：前端 JS Number 对超 2^53 的 Long 精度截断导致 ID 查不到时，按工号取主数据
                emp = employeeMainDataQueryPort.getByEmployeeCode(item.getEmployeeExternalCode().trim());
            }
            if (emp == null) {
                throw new ServiceException("员工不存在或已离职：employeeId=" + item.getEmployeeId());
            }
            PerformanceFact fact = new PerformanceFact();
            fact.setFactType(FactType.PERF_EXPECT);
            fact.setFactStatus(FactStatus.ACTIVE);
            fact.setSource(PerformanceSource.MANUAL);
            fact.setSourceKey(keyBase + "-" + count);
            fact.setPeriod(bo.getPeriod());
            fact.setBusinessDate(businessDateTime);
            fact.setEffectiveDate(periodStart);
            fact.setPerformanceAmount(item.getAmount());
            // 从实收继承
            fact.setOrderNo(orderNo);
            fact.setContractNo(contractNo);
            fact.setBizType(bo.getBizType());
            fact.setPropertyAddress(bo.getPropertyAddress());
            fact.setFeeItem(bo.getFeeItem());
            // 身份归属以员工主数据为权威（item 可覆盖角色展示名）
            fact.setEmployeeId(emp.getEmployeeId());
            fact.setEmployeeExternalCode(emp.getEmployeeCode());
            fact.setRoleType(item.getRoleType());
            fact.setRoleName(item.getRoleName() != null ? item.getRoleName() : emp.getEmployeeName());
            fact.setDeptId(item.getDeptId() != null ? item.getDeptId()
                : (bo.getDeptId() != null ? bo.getDeptId() : emp.getDeptId()));
            fact.setShareRatio(item.getShareRatio());
            fact.setOperatorId(operatorId);
            factMapper.insert(fact);
            count++;
        }
        if (count == 0) {
            throw new ServiceException("未录入有效新签金额（全部为零）");
        }
        // 触发实收补建单：按实收月取「未绑定审批单」的到账，有新签则建单（达标自动通过/否则人工审批）
        // （新签结算月 ≤ 实收月时历史回退能查到；> 实收月时当月查不到，明细保持未绑定，需手工处理）
        try {
            receivedApplyPort.resolvePendingAfterNewSign(bo.getReceivedPeriod(), contractNo, orderNo, operatorId, null);
        } catch (Exception e) {
            log.warn("[新签补录] 触发实收补建单失败（事实已落库）：receivedPeriod={}, period={}, orderNo={}, contractNo={}, 原因={}",
                bo.getReceivedPeriod(), bo.getPeriod(), orderNo, contractNo, e.getMessage());
        }
        log.info("[新签补录] 完成：period={}, receivedPeriod={}, orderNo={}, contractNo={}, 新增事实={}, operator={}",
            bo.getPeriod(), bo.getReceivedPeriod(), orderNo, contractNo, count, operatorId);
        return count;
    }

    /**
     * 判断当前登录用户是否拥有指定角色键。
     */
    private boolean hasRole(String roleKey) {
        try {
            var loginUser = LoginHelper.getLoginUser();
            if (loginUser == null || loginUser.getRoles() == null) {
                return false;
            }
            return loginUser.getRoles().stream().anyMatch(r -> roleKey.equals(r.getRoleKey()));
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 实收金额可见权限：超管/总监可见；经纪人/店长/其他角色不可见。
     * <p>
     * 与前端 canSeeRealAmount 口径一致，防止通过接口直接获取实收金额。
     */
    private boolean canSeeRealAmount() {
        return hasRole(ROLE_KEY_SUPERADMIN) || hasRole(ROLE_KEY_DIRECTOR)
            || hasRole("admin") || hasRole("finance") || hasRole("finance_supervisor");
    }

    /**
     * 解析当前登录用户关联的员工 ID（不限角色，任意登录用户均可解析）。
     * <p>
     * 用于汇总/排行数据权限：非管理角色（员工/经纪人/财务/人事等）仅查本人业绩。
     * 解析失败返回 null（调用方应按"无数据"处理，防止越权）。
     */
    private Long resolveCurrentEmployeeId() {
        try {
            var loginUser = LoginHelper.getLoginUser();
            if (loginUser == null || loginUser.getUserId() == null) {
                return null;
            }
            EmployeeMainDataDTO emp = employeeMainDataQueryPort.getByUserId(loginUser.getUserId());
            return emp == null ? null : emp.getEmployeeId();
        } catch (Exception e) {
            log.warn("[performance] 解析当前用户员工ID失败", e);
            return null;
        }
    }

    /**
     * 业绩查询钻取明细的数据权限校验：
     * <ul>
     *   <li>经纪人：明细中须存在本人员工行，否则拒绝；</li>
     *   <li>店长/总监：明细中须存在本部门（含下级）行，否则拒绝；</li>
     *   <li>财务/超管及其它角色：不限制。</li>
     * </ul>
     */
    private void assertSearchDetailInScope(List<PerformanceSearchDetailVo> rows) {
        try {
            PanjiaDataScopeResult scope = dataScopeService.resolve();
            if (scope.isUnrestricted()) {
                return;
            }
            if (scope.isSelfOnly()) {
                Long selfEmployeeId = resolveCurrentEmployeeId();
                boolean hit = selfEmployeeId != null
                    && rows.stream().anyMatch(r -> selfEmployeeId.equals(r.getEmployeeId()));
                if (!hit) {
                    throw new ServiceException("无权查看该合同业绩明细");
                }
                return;
            }
            // 部门范围：明细行 deptId 须落在角色数据权限部门集合内
            List<Long> scopeDeptIds = scope.allowedDeptIdList();
            boolean hit = !scopeDeptIds.isEmpty() && rows.stream()
                .map(PerformanceSearchDetailVo::getDeptId)
                .filter(Objects::nonNull)
                .anyMatch(scopeDeptIds::contains);
            if (!hit) {
                throw new ServiceException("无权查看该合同业绩明细");
            }
        } catch (ServiceException e) {
            throw e;
        } catch (Exception e) {
            log.warn("[performance] 业绩查询钻取权限校验失败，默认拒绝", e);
            throw new ServiceException("数据权限校验失败");
        }
    }

    // ==================== 折算填充（统一入口） ====================

    /**
     * 调整单与列表行的订单号感知匹配（同合同号挂多订单时精确区分，防跨订单串标记/串快照）：
     * <ul>
     *   <li>调整单 order_no 非空：行的订单号必须相等（行的合同号命中 bizKey 或业务键=订单号均可）；</li>
     *   <li>调整单 order_no 为空（历史单回填失败等）：退化按 bizKey 命中行合同号/订单号任一（旧口径）。</li>
     * </ul>
     *
     * @param adj           调整单行（含 bizKey=调整单 contract_no / orderNo）
     * @param rowContractNo 列表行合同号
     * @param rowOrderNo    列表行订单号（可空）
     */
    private boolean matchesBizRow(Map<String, Object> adj, String rowContractNo, String rowOrderNo) {
        String adjContract = adj.get("bizKey") == null ? null : adj.get("bizKey").toString();
        String adjOrder = adj.get("orderNo") == null ? null : adj.get("orderNo").toString();
        if (StringUtils.isNotBlank(adjOrder)) {
            if (StringUtils.isBlank(rowOrderNo) || !adjOrder.equals(rowOrderNo)) {
                return false;
            }
            return adjContract != null
                && (adjContract.equals(rowContractNo) || adjContract.equals(rowOrderNo));
        }
        if (adjContract == null) {
            return false;
        }
        return adjContract.equals(rowContractNo)
            || (StringUtils.isNotBlank(rowOrderNo) && adjContract.equals(rowOrderNo));
    }

    /**
     * 合同管理列表：批量查调整前金额（originalAmount），直接查调整表的 original_amount 快照。
     * <p>
     * 调整单 contract_no 存的是提交时的展示键（合同号或订单号，随入口而异），
     * 按订单号感知匹配（同合同号多订单时只命中本订单的在途/已执行单）；
     * 无调整的合同 originalAmount 为 null，前端据此只显示单值。
     */
    private void fillContractOriginalAmount(List<PerformanceManageContractVo> rows,
                                            String period, String factType) {
        if (rows == null || rows.isEmpty()) {
            return;
        }
        Set<String> keys = new HashSet<>();
        for (PerformanceManageContractVo row : rows) {
            if (row.getContractNo() != null) {
                keys.add(row.getContractNo());
            }
            if (row.getOrderNo() != null) {
                keys.add(row.getOrderNo());
            }
        }
        if (keys.isEmpty()) {
            return;
        }
        List<Map<String, Object>> originals = adjustMapper.doSelectOriginalAmounts(period, factType, keys);
        for (PerformanceManageContractVo row : rows) {
            for (Map<String, Object> original : originals) {
                if (!matchesBizRow(original, row.getContractNo(), row.getOrderNo())) {
                    continue;
                }
                Object val = original.get("originalAmount");
                if (val != null) {
                    row.setOriginalAmount(new BigDecimal(val.toString()));
                }
                break;
            }
        }
    }

    /**
     * 合同管理列表：批量填充审批中的合同级调整单（SUBMITTED/APPROVED，执行前金额未变）。
     * <p>
     * 调整单 contract_no 存的是提交时的展示键（合同号或订单号，随入口而异），
     * 按订单号感知匹配（同合同号多订单时只命中本订单的在途单），防跨订单串「调整审批中」标记；
     * 前端据此显示「调整审批中」标记 + 目标金额。
     */
    private void fillContractPendingAdjust(List<PerformanceManageContractVo> rows,
                                           String period, String factType) {
        if (rows == null || rows.isEmpty()) {
            return;
        }
        Set<String> keys = new HashSet<>();
        for (PerformanceManageContractVo row : rows) {
            if (row.getContractNo() != null) {
                keys.add(row.getContractNo());
            }
            if (row.getOrderNo() != null) {
                keys.add(row.getOrderNo());
            }
        }
        if (keys.isEmpty()) {
            return;
        }
        // PERF_REAL 在途实收调整单已拆至 pj_perf_received_adjust（2026-10-12），按口径分表查询
        List<Map<String, Object>> pendings = "PERF_REAL".equals(factType)
            ? receivedAdjustMapper.doSelectPendingByBizKeys(period, keys)
            : adjustMapper.doSelectPendingByBizKeys(period, factType, keys);
        if (pendings.isEmpty()) {
            return;
        }
        for (PerformanceManageContractVo row : rows) {
            Map<String, Object> pending = null;
            for (Map<String, Object> p : pendings) {
                if (matchesBizRow(p, row.getContractNo(), row.getOrderNo())) {
                    pending = p;
                    break;
                }
            }
            if (pending != null) {
                row.setAdjustPending(true);
                Object type = pending.get("adjustType");
                row.setAdjustPendingType(type == null ? null : type.toString());
                Object target = pending.get("targetAmount");
                row.setAdjustPendingAmount(target == null ? null : new BigDecimal(target.toString()));
            }
        }
    }

    /**
     * 合同管理明细：批量填充审批中的调整单（SUBMITTED/APPROVED，执行前金额未变）。
     * <p>
     * 合同级调整（contract_no 定位）：按各明细金额占比分摊总变动额
     * （{@link MoneyUtil#allocateByAmount}，与执行落库共用同一算法），
     * 审批前即可看到每人分摊的调整金额与调整后业绩。
     */
    private void fillManageDetailPendingAdjust(List<PerformanceManageVo> rows,
                                               String period, String factType,
                                               List<String> contractNos) {
        if (rows == null || rows.isEmpty()) {
            return;
        }
        // 合同级：按业务键查，delta 按金额占比分摊到各明细行；
        //    同合同号多订单时按订单号过滤，只应用本订单的在途单（防跨订单串分摊）
        if (contractNos == null || contractNos.isEmpty()) {
            return;
        }
        // PERF_REAL 在途实收调整单查实收调整表（2026-10-12 拆表）。
        // 2026-10-14 三类型重构后新签/实收在途单均为 AMOUNT/DEDUCT/INCREASE + payload 指定值快照，
        // 统一走 applyPendingTargets 逐人预演（含新人虚拟行）；历史 ADD_MEMBER 与等比 AMOUNT 旧单走旧分支。
        List<Map<String, Object>> contractPendings = "PERF_REAL".equals(factType)
            ? receivedAdjustMapper.doSelectPendingByBizKeys(period, new HashSet<>(contractNos))
            : adjustMapper.doSelectPendingByBizKeys(period, factType, new HashSet<>(contractNos));
        String rowOrderNo = rows.get(0).getOrderNo();
        String rowContractNo = rows.get(0).getContractNo();
        contractPendings = contractPendings.stream()
            .filter(p -> matchesBizRow(p, rowContractNo, rowOrderNo))
            .toList();
        if (contractPendings.size() != 1) {
            // 明细弹窗单合同场景应恰好命中 1 单；0 单无需分摊，多单口径不明跳过
            return;
        }
        Map<String, Object> pending = contractPendings.get(0);
        Object type = pending.get("adjustType");
        String adjustType = type == null ? null : type.toString();
        AddMemberPayload targetsPayload = parseAddMemberPayload(pending.get("payloadJson"));
        boolean targetsMode = targetsPayload != null && (
            (targetsPayload.getDetailTargets() != null && !targetsPayload.getDetailTargets().isEmpty())
                || !targetsPayload.effectiveMembers().isEmpty());
        // 三类型指定值/加人单（2026-10-14 起，新签与实收同构）：按 payload 快照逐人预演
        if (targetsMode) {
            applyPendingTargets(rows, period, factType, adjustType, targetsPayload);
            return;
        }
        // 增加角色人（ADD_MEMBER）：合同总额不变，按发起时 payload 快照逐人预演（含新人 0→X 虚拟行）
        if ("ADD_MEMBER".equals(adjustType)) {
            applyPendingAddMember(rows, period, factType, pending);
            return;
        }
        if (!"AMOUNT".equals(adjustType)) {
            return;
        }
        Object targetObj = pending.get("targetAmount");
        Object originalObj = pending.get("originalAmount");
        if (targetObj == null || originalObj == null) {
            return;
        }
        BigDecimal delta = MoneyUtil.round2(
            new BigDecimal(targetObj.toString()).subtract(new BigDecimal(originalObj.toString())));
        List<BigDecimal> amounts = rows.stream()
            .map(r -> r.getAmount() != null ? r.getAmount() : BigDecimal.ZERO)
            .toList();
        BigDecimal[] parts = MoneyUtil.allocateByAmount(amounts, delta);
        for (int i = 0; i < rows.size(); i++) {
            PerformanceManageVo row = rows.get(i);
            BigDecimal amt = amounts.get(i);
            row.setAdjustPending(true);
            row.setAdjustPendingType("AMOUNT");
            row.setAdjustPendingDelta(parts[i]);
            row.setAdjustPendingAmount(MoneyUtil.round2(amt.add(parts[i])));
        }
    }

    /**
     * 合同管理明细：在途「增加角色人」单（SUBMITTED/APPROVED）逐行预演。
     * <p>
     * 执行前既有事实未被替代，payload.allocations.factId 可直接命中当前 ACTIVE 行
     * （兜底按员工匹配）：回填每人 adjustPendingDelta / adjustPendingAmount；
     * 新角色人此时尚无事实行，按 payload 合成虚拟行（amount=null，0 → X，审批中标记）。
     * 2026-10-11 起一张单可含多个新角色人，逐个合成虚拟行（旧快照回退顶层单新人字段）。
     */
    private void applyPendingAddMember(List<PerformanceManageVo> rows, String period, String factType,
                                       Map<String, Object> pending) {
        AddMemberPayload payload = parseAddMemberPayload(pending.get("payloadJson"));
        List<AddMemberPayload.NewMember> members = payload == null
            ? List.of() : payload.effectiveMembers();
        if (payload == null || payload.getAllocations() == null || members.isEmpty()) {
            return;
        }
        Map<Long, AddMemberPayload.Alloc> allocByFact = new HashMap<>();
        Map<Long, AddMemberPayload.Alloc> allocByEmployee = new HashMap<>();
        for (AddMemberPayload.Alloc a : payload.getAllocations()) {
            if (a.getFactId() != null) {
                allocByFact.put(a.getFactId(), a);
            }
            if (a.getEmployeeId() != null) {
                allocByEmployee.putIfAbsent(a.getEmployeeId(), a);
            }
        }
        for (PerformanceManageVo row : rows) {
            AddMemberPayload.Alloc alloc = row.getId() != null ? allocByFact.get(row.getId()) : null;
            if (alloc == null && row.getEmployeeId() != null) {
                alloc = allocByEmployee.get(row.getEmployeeId());
            }
            if (alloc == null) {
                continue;
            }
            BigDecimal amt = row.getAmount() != null ? row.getAmount() : BigDecimal.ZERO;
            BigDecimal delta = alloc.getDelta() != null ? alloc.getDelta() : BigDecimal.ZERO;
            row.setAdjustPending(true);
            row.setAdjustPendingType("ADD_MEMBER");
            row.setAdjustPendingDelta(delta);
            row.setAdjustPendingAmount(MoneyUtil.round2(amt.add(delta)));
        }
        // 新角色人虚拟行：合同字段从既有行复制，保证后续折算填充（按 bizType）口径一致；逐个新人各加一行
        PerformanceManageVo sample = rows.get(0);
        for (AddMemberPayload.NewMember nm : members) {
            BigDecimal newAmount = nm.getAmount() != null
                ? MoneyUtil.round2(nm.getAmount()) : BigDecimal.ZERO;
            PerformanceManageVo member = new PerformanceManageVo();
            member.setFactType(factType);
            member.setPeriod(period);
            member.setFactStatus("ACTIVE");
            member.setOrderNo(sample.getOrderNo());
            member.setContractNo(sample.getContractNo());
            member.setBizType(sample.getBizType());
            member.setFeeItem(sample.getFeeItem());
            member.setPropertyAddress(sample.getPropertyAddress());
            member.setBusinessDate(sample.getBusinessDate());
            member.setEmployeeId(nm.getEmployeeId());
            member.setEmployeeCode(nm.getEmployeeCode());
            member.setEmployeeName(nm.getEmployeeName());
            member.setDeptPath(nm.getDeptName());
            member.setRoleType(nm.getRoleType());
            member.setRoleName(nm.getRoleType());
            member.setShareRatio(nm.getNewShareRatio());
            member.setAmount(null);
            member.setOriginalAmount(null);
            member.setAdjustPending(true);
            member.setAdjustPendingType("ADD_MEMBER");
            member.setAdjustPendingAmount(newAmount);
            member.setAdjustPendingDelta(newAmount);
            member.setSettled(false);
            rows.add(member);
        }
    }

    /**
     * 合同管理明细：三类型在途单（AMOUNT/DEDUCT/INCREASE，2026-10-14 起新签/实收同构）逐行预演。
     * <p>
     * 与 {@link #applyPendingAddMember} 同口径：既有行按 payload.allocations 快照
     * （factId 优先、employeeId 兜底）回填 adjustPendingDelta/Amount；新角色人尚无事实行，
     * 按 payload.members 合成虚拟行（amount=null，0 → X）。区别仅在标记类型取单据真实 adjustType。
     */
    private void applyPendingTargets(List<PerformanceManageVo> rows, String period, String factType,
                                     String adjustType, AddMemberPayload payload) {
        List<AddMemberPayload.NewMember> members = payload.effectiveMembers();
        if (payload.getAllocations() == null) {
            return;
        }
        Map<Long, AddMemberPayload.Alloc> allocByFact = new HashMap<>();
        Map<Long, AddMemberPayload.Alloc> allocByEmployee = new HashMap<>();
        for (AddMemberPayload.Alloc a : payload.getAllocations()) {
            if (a.getFactId() != null) {
                allocByFact.put(a.getFactId(), a);
            }
            if (a.getEmployeeId() != null) {
                allocByEmployee.putIfAbsent(a.getEmployeeId(), a);
            }
        }
        for (PerformanceManageVo row : rows) {
            AddMemberPayload.Alloc alloc = row.getId() != null ? allocByFact.get(row.getId()) : null;
            if (alloc == null && row.getEmployeeId() != null) {
                alloc = allocByEmployee.get(row.getEmployeeId());
            }
            if (alloc == null) {
                continue;
            }
            BigDecimal amt = row.getAmount() != null ? row.getAmount() : BigDecimal.ZERO;
            BigDecimal delta = alloc.getDelta() != null ? alloc.getDelta() : BigDecimal.ZERO;
            row.setAdjustPending(true);
            row.setAdjustPendingType(adjustType);
            row.setAdjustPendingDelta(delta);
            row.setAdjustPendingAmount(MoneyUtil.round2(amt.add(delta)));
        }
        // 新角色人虚拟行：合同字段从既有行复制，保证后续折算填充（按 bizType）口径一致
        PerformanceManageVo sample = rows.get(0);
        for (AddMemberPayload.NewMember nm : members) {
            BigDecimal newAmount = nm.getAmount() != null
                ? MoneyUtil.round2(nm.getAmount()) : BigDecimal.ZERO;
            PerformanceManageVo member = new PerformanceManageVo();
            member.setFactType(factType);
            member.setPeriod(period);
            member.setFactStatus("ACTIVE");
            member.setOrderNo(sample.getOrderNo());
            member.setContractNo(sample.getContractNo());
            member.setBizType(sample.getBizType());
            member.setFeeItem(sample.getFeeItem());
            member.setPropertyAddress(sample.getPropertyAddress());
            member.setBusinessDate(sample.getBusinessDate());
            member.setEmployeeId(nm.getEmployeeId());
            member.setEmployeeCode(nm.getEmployeeCode());
            member.setEmployeeName(nm.getEmployeeName());
            member.setDeptPath(nm.getDeptName());
            member.setRoleType(nm.getRoleType());
            member.setRoleName(nm.getRoleType());
            member.setShareRatio(nm.getNewShareRatio());
            member.setAmount(null);
            member.setOriginalAmount(null);
            member.setAdjustPending(true);
            member.setAdjustPendingType(adjustType);
            member.setAdjustPendingAmount(newAmount);
            member.setAdjustPendingDelta(newAmount);
            member.setSettled(false);
            rows.add(member);
        }
    }

    /**
     * 解析增加角色人/三类型指定值快照（payload_json），解析失败返回 null（跳过逐行预演/还原，不影响主流程）。
     */
    private AddMemberPayload parseAddMemberPayload(Object payloadJson) {
        if (payloadJson == null || StringUtils.isBlank(payloadJson.toString())) {
            return null;
        }
        try {
            return JsonUtils.parseObject(payloadJson.toString(), AddMemberPayload.class);
        } catch (Exception e) {
            log.warn("[业绩查询] 增加角色人快照解析失败，跳过逐行还原：payload={}", payloadJson, e);
            return null;
        }
    }

    /**
     * 合同管理列表：按 bizType 批量取因子，填充 convertedAmount / originalConvertedAmount。
     */
    private void fillContractConversion(List<PerformanceManageContractVo> rows) {
        if (rows == null || rows.isEmpty()) {
            return;
        }
        Map<String, BigDecimal> factorMap = conversionFactorPort.factorsOf(rows.stream()
            .map(PerformanceManageContractVo::getBizType)
            .collect(Collectors.toSet()));
        for (PerformanceManageContractVo row : rows) {
            BigDecimal factor = conversionFactorPort.factorOf(factorMap, row.getBizType());
            row.setConvertedAmount(conversionFactorPort.convert(row.getAmount(), factor));
            row.setOriginalConvertedAmount(conversionFactorPort.convert(row.getOriginalAmount(), factor));
            // 带出折算系数：调整弹窗录入业绩后前端自动算折算金额（折算列不可编辑）
            row.setConversionFactor(factor);
        }
    }

    /**
     * 合同管理列表：回填合同退单状态（退单表即合同退单状态源）。
     * <p>
     * 合同无独立主表，存在状态为 EXECUTED 的退单即视为合同「已退单」，
     * 并带出最近一次退单的落账月；一次 IN 查询覆盖本页合同，避免逐行查询。
     */
    private void fillContractRefund(List<PerformanceManageContractVo> rows) {
        if (rows == null || rows.isEmpty()) {
            return;
        }
        List<String> contractNos = rows.stream()
            .map(PerformanceManageContractVo::getContractNo)
            .filter(StringUtils::isNotBlank)
            .distinct()
            .toList();
        Map<String, String> refundedMap = new HashMap<>();
        if (!contractNos.isEmpty()) {
            for (Map<String, Object> row : perfRefundMapper.selectRefundedPeriods(contractNos)) {
                Object contractNo = row.get("contractNo");
                Object refundPeriod = row.get("refundPeriod");
                if (contractNo != null && refundPeriod != null) {
                    refundedMap.put(contractNo.toString(), refundPeriod.toString());
                }
            }
        }
        for (PerformanceManageContractVo row : rows) {
            String refundPeriod = row.getContractNo() == null ? null : refundedMap.get(row.getContractNo());
            row.setRefundPeriod(refundPeriod);
            row.setRefunded(refundPeriod != null);
        }
    }

    /**
     * 合同管理明细：批量填充员工姓名/工号/部门路径（一次 IN 查询，避免 N+1）。
     */
    private void fillManageDetailEmployeeAndDept(List<PerformanceManageVo> rows) {
        if (rows == null || rows.isEmpty()) {
            return;
        }
        Set<Long> employeeIds = rows.stream()
            .map(PerformanceManageVo::getEmployeeId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
        if (employeeIds.isEmpty()) {
            return;
        }
        Map<Long, EmployeeMainDataDTO> empMap = employeeMainDataQueryPort.listByIds(employeeIds);
        for (PerformanceManageVo row : rows) {
            EmployeeMainDataDTO emp = empMap.get(row.getEmployeeId());
            if (emp == null) {
                continue;
            }
            row.setEmployeeName(emp.getEmployeeName());
            row.setEmployeeCode(emp.getEmployeeCode());
            row.setDeptPath(emp.getDeptName());
        }
    }

    /**
     * 合同管理明细：批量查调整前金额（直接查调整表 original_amount 快照，无调整为 null）。
     */
    private void fillManageDetailOriginalAmount(List<PerformanceManageVo> rows,
                                                String period, String factType,
                                                List<String> contractNos) {
        if (rows == null || rows.isEmpty()) {
            return;
        }
        // 1. 明细级已执行调整：调整单上有 fact_id，直接回填 originalAmount 与调整金额
        Set<Long> factIds = rows.stream()
            .map(PerformanceManageVo::getId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
        if (!factIds.isEmpty()) {
            Map<Long, BigDecimal> originalMap = new HashMap<>();
            for (Map<String, Object> row : adjustMapper.selectOriginalAmountsByFactIds(factIds)) {
                Object key = row.get("factId");
                Object val = row.get("originalAmount");
                if (key != null && val != null) {
                    originalMap.put(((Number) key).longValue(), new BigDecimal(val.toString()));
                }
            }
            for (PerformanceManageVo row : rows) {
                BigDecimal original = originalMap.get(row.getId());
                if (original != null) {
                    row.setOriginalAmount(original);
                    BigDecimal amt = row.getAmount() != null ? row.getAmount() : BigDecimal.ZERO;
                    BigDecimal changed = MoneyUtil.round2(amt.subtract(original));
                    if (changed.signum() != 0) {
                        row.setAdjustDelta(changed);
                    }
                }
            }
        }
        // 2. 合同级已执行调整（多单链式调整按 id 倒序逐单逆向回退）：
        //    有 allocations 快照的单（ADD_MEMBER 与三类型 AMOUNT/DEDUCT/INCREASE）按快照逐人反转——
        //    既有行加回 −delta，新角色人行工作值归零（0→X 的原口径为 0）；
        //    执行后既有事实已被替代（新 id、同 source_key），故 payload.factId 不能与当前行等值，
        //    须经旧事实 source_key / 员工+角色 映射；
        //    旧 AMOUNT 单（无快照）按等比不变性用当前金额逆向分摊（与执行时按原始金额分摊结果一致）。
        //    实收口径（PERF_REAL）的调整落在 pj_perf_received_adjust，其原值已由明细 SQL 沿 rd 链算出，此处跳过。
        if ("PERF_REAL".equals(factType)) {
            return;
        }
        if (contractNos == null || contractNos.size() != 1) {
            return; // 多合同混合场景键无法区分，不做还原（明细弹窗为单合同）
        }
        List<Map<String, Object>> executed =
            adjustMapper.doSelectExecutedContractAdjusts(period, factType, contractNos);
        // 同合同号多订单：按订单号过滤只还原本订单的已执行单（历史单 order_no 为空时退化按合同号）
        String rowOrderNo = rows.isEmpty() ? null : rows.get(0).getOrderNo();
        String rowContractNo = rows.isEmpty() ? null : rows.get(0).getContractNo();
        executed = executed.stream()
            .filter(adj -> matchesBizRow(adj, rowContractNo, rowOrderNo))
            .toList();
        if (executed.isEmpty()) {
            return;
        }
        // 预取各快照中的旧事实（执行后多为 REVERSED）：factId → sourceKey/员工/角色。
        // ADD_MEMBER 与三类型 AMOUNT/DEDUCT/INCREASE 均带 allocations 快照，统一预取。
        Set<Long> payloadFactIds = new HashSet<>();
        for (Map<String, Object> adj : executed) {
            AddMemberPayload payload = parseAddMemberPayload(adj.get("payloadJson"));
            if (payload == null || payload.getAllocations() == null) {
                continue;
            }
            for (AddMemberPayload.Alloc a : payload.getAllocations()) {
                if (a.getFactId() != null) {
                    payloadFactIds.add(a.getFactId());
                }
            }
        }
        Map<Long, PerformanceFactSummaryDTO> oldFactById = new HashMap<>();
        if (!payloadFactIds.isEmpty()) {
            for (PerformanceFactSummaryDTO f : factMapper.selectFactSummariesByIds(payloadFactIds)) {
                oldFactById.put(f.getFactId(), f);
            }
        }
        int n = rows.size();
        BigDecimal[] working = new BigDecimal[n];
        for (int i = 0; i < n; i++) {
            BigDecimal amt = rows.get(i).getAmount();
            working[i] = amt != null ? amt : BigDecimal.ZERO;
        }
        for (Map<String, Object> adj : executed) {
            String adjustType = String.valueOf(adj.get("adjustType"));
            AddMemberPayload payload = parseAddMemberPayload(adj.get("payloadJson"));
            boolean hasAllocations = payload != null && payload.getAllocations() != null
                && !payload.getAllocations().isEmpty();
            if (hasAllocations) {
                // 三类型（AMOUNT 指定值/DEDUCT/INCREASE）与 ADD_MEMBER 统一按快照逐行反转
                reverseAddMemberAdjust(rows, working, payload, oldFactById);
            } else if ("AMOUNT".equals(adjustType)) {
                // 旧 AMOUNT 单（无快照）：按占比等比分摊执行，逆推按当前金额等比逆向分摊还原
                Object targetObj = adj.get("targetAmount");
                Object originalObj = adj.get("originalAmount");
                if (targetObj == null || originalObj == null) {
                    continue;
                }
                BigDecimal delta = MoneyUtil.round2(
                    new BigDecimal(targetObj.toString()).subtract(new BigDecimal(originalObj.toString())));
                BigDecimal[] parts = MoneyUtil.allocateByAmount(java.util.Arrays.asList(working), delta);
                for (int i = 0; i < n; i++) {
                    working[i] = MoneyUtil.round2(working[i].subtract(parts[i]));
                }
            }
        }
        for (int i = 0; i < n; i++) {
            PerformanceManageVo row = rows.get(i);
            if (row.getOriginalAmount() == null) {
                row.setOriginalAmount(working[i]);
            }
            BigDecimal amt = row.getAmount() != null ? row.getAmount() : BigDecimal.ZERO;
            BigDecimal changed = MoneyUtil.round2(amt.subtract(working[i]));
            if (changed.signum() != 0) {
                row.setAdjustDelta(changed);
            }
        }
    }

    /**
     * 逆向回退一单已执行的「增加角色人」调整（工作数组原地修改）：
     * <ul>
     *   <li>新角色人行（员工 + 角色命中 payload 快照成员，支持一张单多个新人）：调整前不存在，工作值置 0；</li>
     *   <li>既有行：按 source_key（首选；执行后事实 id 已变但 source_key 沿用）
     *       或员工+角色 / 员工（兜底）命中快照分摊，工作值回加 −delta（扣减额被加回）。</li>
     * </ul>
     */
    private void reverseAddMemberAdjust(List<PerformanceManageVo> rows, BigDecimal[] working,
                                        AddMemberPayload payload,
                                        Map<Long, PerformanceFactSummaryDTO> oldFactById) {
        if (payload == null || payload.getAllocations() == null) {
            return;
        }
        List<AddMemberPayload.NewMember> members = payload.effectiveMembers();
        Map<String, AddMemberPayload.Alloc> allocBySourceKey = new HashMap<>();
        Map<String, AddMemberPayload.Alloc> allocByEmpRole = new HashMap<>();
        Map<Long, AddMemberPayload.Alloc> allocByEmployee = new HashMap<>();
        for (AddMemberPayload.Alloc a : payload.getAllocations()) {
            PerformanceFactSummaryDTO oldFact = a.getFactId() != null ? oldFactById.get(a.getFactId()) : null;
            if (oldFact != null && StringUtils.isNotBlank(oldFact.getSourceKey())) {
                allocBySourceKey.put(oldFact.getSourceKey(), a);
            }
            Long employeeId = oldFact != null ? oldFact.getEmployeeId() : a.getEmployeeId();
            if (employeeId != null) {
                allocByEmployee.putIfAbsent(employeeId, a);
                if (oldFact != null && StringUtils.isNotBlank(oldFact.getRoleType())) {
                    allocByEmpRole.putIfAbsent(employeeId + "|" + oldFact.getRoleType(), a);
                }
            }
        }
        for (int i = 0; i < rows.size(); i++) {
            PerformanceManageVo row = rows.get(i);
            // 新角色人行：还原为 0（0 → X 的调整前口径），逐个快照成员按 员工+角色 命中
            boolean isNewMemberRow = false;
            for (AddMemberPayload.NewMember m : members) {
                if (m.getEmployeeId() != null
                    && m.getEmployeeId().equals(row.getEmployeeId())
                    && (StringUtils.isBlank(m.getRoleType()) || m.getRoleType().equals(row.getRoleType()))) {
                    isNewMemberRow = true;
                    break;
                }
            }
            if (isNewMemberRow) {
                working[i] = BigDecimal.ZERO;
                continue;
            }
            AddMemberPayload.Alloc alloc = null;
            if (StringUtils.isNotBlank(row.getSourceKey())) {
                alloc = allocBySourceKey.get(row.getSourceKey());
            }
            if (alloc == null && row.getEmployeeId() != null && StringUtils.isNotBlank(row.getRoleType())) {
                alloc = allocByEmpRole.get(row.getEmployeeId() + "|" + row.getRoleType());
            }
            if (alloc == null && row.getEmployeeId() != null) {
                alloc = allocByEmployee.get(row.getEmployeeId());
            }
            if (alloc != null && alloc.getDelta() != null) {
                working[i] = MoneyUtil.round2(working[i].subtract(alloc.getDelta()));
            }
        }
    }

    /**
     * 合同管理明细：批量查结佣状态（settled / settleDate）。
     */
    private void fillManageDetailSettled(List<PerformanceManageVo> rows) {
        if (rows == null || rows.isEmpty()) {
            return;
        }
        Set<Long> factIds = rows.stream()
            .map(PerformanceManageVo::getId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
        if (factIds.isEmpty()) {
            return;
        }
        Map<Long, java.time.LocalDateTime> settleMap = new HashMap<>();
        for (Map<String, Object> row : factMapper.selectSettledInfoByFactIds(factIds)) {
            Object key = row.get("factId");
            Object val = row.get("settleDate");
            if (key != null) {
                java.time.LocalDateTime settleDate = null;
                if (val instanceof java.sql.Timestamp ts) {
                    settleDate = ts.toLocalDateTime();
                } else if (val instanceof java.time.LocalDateTime ldt) {
                    settleDate = ldt;
                }
                settleMap.put(((Number) key).longValue(), settleDate);
            }
        }
        for (PerformanceManageVo row : rows) {
            if (settleMap.containsKey(row.getId())) {
                row.setSettled(true);
                row.setSettleDate(settleMap.get(row.getId()));
            } else {
                row.setSettled(false);
            }
        }
    }

    /**
     * 合同管理明细：按 bizType 批量取因子，填充 convertedAmount / originalConvertedAmount。
     */
    private void fillManageDetailConversion(List<PerformanceManageVo> rows) {
        if (rows == null || rows.isEmpty()) {
            return;
        }
        Map<String, BigDecimal> factorMap = conversionFactorPort.factorsOf(rows.stream()
            .map(PerformanceManageVo::getBizType)
            .collect(Collectors.toSet()));
        for (PerformanceManageVo row : rows) {
            BigDecimal factor = conversionFactorPort.factorOf(factorMap, row.getBizType());
            row.setConvertedAmount(conversionFactorPort.convert(row.getAmount(), factor));
            row.setOriginalConvertedAmount(conversionFactorPort.convert(row.getOriginalAmount(), factor));
            // 带出折算系数：调整弹窗录入业绩后前端自动算折算金额（折算列不可编辑）
            row.setConversionFactor(factor);
        }
    }

    /**
     * 业绩查询列表：按 bizType 批量取因子，填充所有折算后金额。
     */
    private void fillSearchConversion(List<PerformanceFactSearchVo> rows) {
        if (rows == null || rows.isEmpty()) {
            return;
        }
        Map<String, BigDecimal> factorMap = conversionFactorPort.factorsOf(rows.stream()
            .map(PerformanceFactSearchVo::getBizType)
            .collect(Collectors.toSet()));
        for (PerformanceFactSearchVo row : rows) {
            BigDecimal factor = conversionFactorPort.factorOf(factorMap, row.getBizType());
            // 新签业绩两列：expectConvertedAmount = 当前值折算，originalExpectConvertedAmount = 调整前折算；
            // 前端按 expectAmount 与 expectOriginalAmount 是否相等决定单值展示还是「原值 → 调整后值」
            row.setExpectConvertedAmount(conversionFactorPort.convert(row.getExpectAmount(), factor));
            row.setOriginalExpectConvertedAmount(
                conversionFactorPort.convert(row.getExpectOriginalAmount(), factor));
            row.setCommissionConvertedAmount(conversionFactorPort.convert(row.getCommissionAmount(), factor));
        }
    }

    /**
     * 业绩查明细：按 factId 批量解析因子，填充所有折算后金额。
     * <p>
     * 同一行的新签业绩（应收）与实收业绩（实收）共用本行因子，取值与乘算都走公共方法。
     */
    private void fillSearchDetailConversion(List<PerformanceSearchDetailVo> rows) {
        if (rows == null || rows.isEmpty()) {
            return;
        }
        Set<Long> factIds = rows.stream()
            .map(PerformanceSearchDetailVo::getFactId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
        Map<Long, BigDecimal> factorMap = factConversionResolver.factorByFactIds(factIds);
        for (PerformanceSearchDetailVo row : rows) {
            BigDecimal factor = conversionFactorPort.factorOf(factorMap, row.getFactId());
            row.setOriginalExpectConvertedAmount(conversionFactorPort.convert(row.getOriginalExpectAmount(), factor));
            row.setExpectConvertedAmount(conversionFactorPort.convert(row.getExpectAmount(), factor));
        }
    }
}
