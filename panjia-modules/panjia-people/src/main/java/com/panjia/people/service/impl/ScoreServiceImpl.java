package com.panjia.people.service.impl;

import cn.hutool.core.bean.BeanUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.panjia.contracts.dto.PointsRuleDTO;
import com.panjia.contracts.dto.ScoreDetailSyncDTO;
import com.panjia.contracts.dto.ScoreFactsDTO;
import com.panjia.common.datascope.PanjiaDataScopeResult;
import com.panjia.common.datascope.PanjiaDataScopeService;
import com.panjia.contracts.dto.ScoreSummarySyncDTO;
import com.panjia.people.domain.Employee;
import com.panjia.people.domain.PerformanceScore;
import com.panjia.people.domain.ScoreDetail;
import com.panjia.people.dto.ScoreDetailVO;
import com.panjia.people.dto.ScoreQuery;
import com.panjia.people.dto.ScoreVO;
import com.panjia.people.mapper.EmployeeMapper;
import com.panjia.people.mapper.PerformanceScoreMapper;
import com.panjia.people.mapper.ScoreDetailMapper;
import com.panjia.people.port.DeptPort;
import com.panjia.people.service.ScoreApprovalService;
import com.panjia.people.service.ScoreAttendDaysResolver;
import com.panjia.people.service.ScoreGradePolicy;
import com.panjia.people.service.ScorePerfSchemeResolver;
import com.panjia.people.service.ScoreService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.core.exception.ServiceException;
import org.dromara.common.core.utils.StringUtils;
import org.dromara.common.mybatis.core.page.PageQuery;
import org.dromara.common.satoken.utils.LoginHelper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 绩效积分月度汇总服务实现（一员工一月一行）。
 * <p>
 * 数据来源为《二手积分日报5.0版》导入同步：总积分 = SUM(今日总积分)，
 * 出勤天数 = 有日报的 DISTINCT 填报日期数。
 * 落库只存原始事实（总积分/出勤天数/晚提交次数）；平均积分、绩效等级、
 * 提成扣点、积分扣款为派生字段，查询时按 {@link ScoreGradePolicy} 实时计算。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ScoreServiceImpl implements ScoreService {

    /** 数据来源：积分日报导入同步 */
    private static final String DATA_SOURCE_IMPORT = "IMPORT";

    /** 钉钉积分同步的固定来源批次号（负值，与导入批次正 ID 区分，便于按整月替换） */
    private static final long DINGTALK_SOURCE_BATCH_ID = -1L;

    private final PerformanceScoreMapper scoreMapper;
    private final ScoreDetailMapper scoreDetailMapper;
    private final EmployeeMapper employeeMapper;
    private final DeptPort deptPort;
    private final ScoreApprovalService approvalService;
    private final ScoreGradePolicy scoreGradePolicy;
    private final ScoreAttendDaysResolver attendDaysResolver;
    private final ScorePerfSchemeResolver scorePerfSchemeResolver;
    /** 角色数据权限解析（完全按 sys_role.data_scope） */
    private final PanjiaDataScopeService dataScopeService;

    // ==================== 导入同步（ScoreArchiveHandler） ====================

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void syncDingTalkScoreDetails(String period, List<ScoreDetailSyncDTO> details) {
        if (details == null || details.isEmpty()) {
            return;
        }
        // 钉钉来源统一打固定批次号：重跑时整月清掉上一轮钉钉明细，导入来源的明细不受影响
        details.forEach(detail -> detail.setSourceBatchId(DINGTALK_SOURCE_BATCH_ID));
        syncScoreDetails(period, details, List.of(DINGTALK_SOURCE_BATCH_ID));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void syncScoreSummaries(String period, List<ScoreSummarySyncDTO> summaries) {
        int synced = doSyncSummaries(period, summaries);
        if (synced > 0) {
            // 数据被导入覆盖，已提交/已通过的审批单失效回待提交，防止按旧审批算薪
            approvalService.invalidateOnDataChange(period);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void syncHistorySummaries(String period, List<ScoreSummarySyncDTO> summaries) {
        int synced = doSyncSummaries(period, summaries);
        if (synced > 0) {
            // 历史补录：审批单直接置 APPROVED 终态（无流程实例），不做失效打回
            approvalService.approveForHistory(period);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void revokeHistoryImport(String period) {
        LocalDate monthStart = parseMonth(period);
        if (monthStart == null) {
            return;
        }
        int rows = scoreMapper.delete(new LambdaQueryWrapper<PerformanceScore>()
            .eq(PerformanceScore::getScoreMonth, monthStart)
            .eq(PerformanceScore::getDataSource, DATA_SOURCE_IMPORT));
        approvalService.deleteHistoryApproval(period);
        log.info("[积分撤销] 历史导入数据已清理：period={}, 删除积分 {} 条", period, rows);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void syncScoreDetails(String period, List<ScoreDetailSyncDTO> details,
                                 List<Long> supersededBatchIds) {
        if (details == null || details.isEmpty()) {
            return;
        }
        LocalDate monthStart = parseMonthStart(period);
        if (monthStart == null) {
            log.warn("[积分明细同步] 期间 {} 格式不合法，跳过", period);
            return;
        }
        List<String> codes = details.stream()
            .map(ScoreDetailSyncDTO::getEmployeeCode)
            .filter(StringUtils::isNotBlank)
            .map(String::trim)
            .distinct()
            .toList();
        if (codes.isEmpty()) {
            return;
        }
        Map<String, Long> codeToEmployeeId = employeeMapper.selectList(new LambdaQueryWrapper<Employee>()
                .in(Employee::getEmployeeCode, codes)
                .select(Employee::getEmployeeId, Employee::getEmployeeCode))
            .stream()
            .collect(Collectors.toMap(Employee::getEmployeeCode, Employee::getEmployeeId, (a, b) -> a));
        if (codeToEmployeeId.isEmpty()) {
            return;
        }

        // 1. 整批替换：被本批替代的旧批次写入的本月明细先清理（其他仍生效的批次不动，
        //    例如同月的租赁批次），否则重导后文件里删掉的行会残留
        if (supersededBatchIds != null && !supersededBatchIds.isEmpty()) {
            int removed = scoreDetailMapper.delete(new LambdaQueryWrapper<ScoreDetail>()
                .in(ScoreDetail::getSourceBatchId, supersededBatchIds)
                .eq(ScoreDetail::getScoreMonth, monthStart));
            log.info("[积分明细同步] 已清理被替代批次明细：期间 {}，旧批次 {}，删除 {} 行",
                period, supersededBatchIds, removed);
        }

        // 2. 按 (员工, 日期) 覆盖写入：同一天只保留提交时间最晚的一条，跨批次自然合并
        Set<Long> employeeIds = new java.util.HashSet<>(codeToEmployeeId.values());
        Map<String, ScoreDetail> existsByKey = scoreDetailMapper.selectList(new LambdaQueryWrapper<ScoreDetail>()
                .in(ScoreDetail::getEmployeeId, employeeIds)
                .eq(ScoreDetail::getScoreMonth, monthStart))
            .stream()
            .collect(Collectors.toMap(d -> detailKey(d.getEmployeeId(), d.getPointDate()),
                d -> d, (a, b) -> a));

        int inserted = 0;
        int updated = 0;
        int skipped = 0;
        for (ScoreDetailSyncDTO dto : details) {
            String code = dto.getEmployeeCode() == null ? null : dto.getEmployeeCode().trim();
            Long employeeId = code == null ? null : codeToEmployeeId.get(code);
            if (employeeId == null || dto.getPointDate() == null) {
                skipped++;
                continue;
            }
            String key = detailKey(employeeId, dto.getPointDate());
            ScoreDetail target = existsByKey.get(key);
            if (target != null && !shouldOverwrite(target.getSubmitTime(), dto.getSubmitTime())) {
                skipped++;
                continue;
            }
            boolean isNew = target == null;
            if (isNew) {
                target = new ScoreDetail();
                target.setEmployeeId(employeeId);
                target.setScoreMonth(monthStart);
                target.setPointDate(dto.getPointDate());
            }
            target.setSubmitTime(dto.getSubmitTime());
            target.setScore(dto.getScore());
            target.setIsValid(dto.isValid());
            target.setIsLateSubmit(dto.isLateSubmit());
            target.setSourceBatchId(dto.getSourceBatchId());
            if (isNew) {
                scoreDetailMapper.insert(target);
                existsByKey.put(key, target);
                inserted++;
            } else {
                target.setUpdateTime(java.time.LocalDateTime.now());
                scoreDetailMapper.updateById(target);
                updated++;
            }
        }
        log.info("[积分明细同步] 期间 {} 完成：新增 {}，覆盖 {}，跳过 {}",
            period, inserted, updated, skipped);

        // 3. 汇总由明细全量重算：跨批次合并后口径一致，撤销后也能自愈
        for (Long employeeId : employeeIds) {
            recomputeSummary(employeeId, monthStart, period);
        }
        // 4. 数据被导入覆盖，审批单失效回待提交，防止按旧审批算薪
        approvalService.invalidateOnDataChange(period);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void revokeScoreBatch(String period, Long batchId) {
        LocalDate monthStart = parseMonthStart(period);
        if (monthStart == null || batchId == null) {
            return;
        }
        Set<Long> employeeIds = scoreDetailMapper.selectList(new LambdaQueryWrapper<ScoreDetail>()
                .select(ScoreDetail::getEmployeeId)
                .eq(ScoreDetail::getSourceBatchId, batchId)
                .eq(ScoreDetail::getScoreMonth, monthStart))
            .stream()
            .map(ScoreDetail::getEmployeeId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
        int removed = scoreDetailMapper.delete(new LambdaQueryWrapper<ScoreDetail>()
            .eq(ScoreDetail::getSourceBatchId, batchId)
            .eq(ScoreDetail::getScoreMonth, monthStart));
        for (Long employeeId : employeeIds) {
            recomputeSummary(employeeId, monthStart, period);
        }
        approvalService.invalidateOnDataChange(period);
        log.info("[积分明细撤销] 期间 {} 批次 {}：删除明细 {} 行，重算 {} 人汇总",
            period, batchId, removed, employeeIds.size());
    }

    /** 明细维度键：员工 + 填报日期 */
    private String detailKey(Long employeeId, LocalDate pointDate) {
        return employeeId + "|" + pointDate;
    }

    /**
     * 同一天重复时覆盖判定：保留提交时间最晚的一条。
     * <p>
     * 任意一方提交时间缺失时按覆盖处理（宁可用新数据，也不保留无法比对的旧值）。
     */
    private boolean shouldOverwrite(java.time.LocalDateTime existing, java.time.LocalDateTime incoming) {
        if (existing == null || incoming == null) {
            return true;
        }
        return !incoming.isBefore(existing);
    }

    /**
     * 由每日明细全量重算月度汇总（一员工一月一行）。
     * <p>
     * 总积分 = 有效行 score 之和；出勤天数 = 有填报的 DISTINCT 日期数；
     * 晚提交次数 = 晚提交的 DISTINCT 日期数。明细清空时删除导入来源的汇总行。
     */
    private void recomputeSummary(Long employeeId, LocalDate monthStart, String period) {
        List<ScoreDetail> rows = scoreDetailMapper.selectList(new LambdaQueryWrapper<ScoreDetail>()
            .eq(ScoreDetail::getEmployeeId, employeeId)
            .eq(ScoreDetail::getScoreMonth, monthStart));
        if (rows.isEmpty()) {
            int removed = scoreMapper.delete(new LambdaQueryWrapper<PerformanceScore>()
                .eq(PerformanceScore::getEmployeeId, employeeId)
                .eq(PerformanceScore::getScoreMonth, monthStart)
                .eq(PerformanceScore::getDataSource, DATA_SOURCE_IMPORT));
            if (removed > 0) {
                log.info("[积分汇总重算] 员工 {} 期间 {} 无明细，删除导入汇总行 {}", employeeId, period, removed);
            }
            return;
        }
        BigDecimal totalPoints = BigDecimal.ZERO;
        Set<LocalDate> attendDates = new java.util.HashSet<>();
        Set<LocalDate> lateDates = new java.util.HashSet<>();
        for (ScoreDetail row : rows) {
            if (Boolean.TRUE.equals(row.getIsValid()) && row.getScore() != null) {
                totalPoints = totalPoints.add(row.getScore());
            }
            if (row.getPointDate() != null) {
                attendDates.add(row.getPointDate());
                if (Boolean.TRUE.equals(row.getIsLateSubmit())) {
                    lateDates.add(row.getPointDate());
                }
            }
        }
        ScoreSummarySyncDTO summary = new ScoreSummarySyncDTO();
        summary.setScoreMonth(monthStart);
        summary.setTotalPoints(totalPoints);
        summary.setAttendDays(attendDates.size());
        summary.setLateSubmitCount(lateDates.size());
        upsertFromImport(employeeId, summary);
    }

    /** 汇总 upsert 公共段：按工号匹配员工后逐条覆盖写入，返回成功条数。 */
    private int doSyncSummaries(String period, List<ScoreSummarySyncDTO> summaries) {
        if (summaries == null || summaries.isEmpty()) {
            return 0;
        }
        List<String> codes = summaries.stream()
            .map(ScoreSummarySyncDTO::getEmployeeCode)
            .filter(StringUtils::isNotBlank)
            .map(String::trim)
            .distinct()
            .toList();
        if (codes.isEmpty()) {
            log.warn("[积分同步] 期间 {} 无有效工号，跳过同步", period);
            return 0;
        }
        Map<String, Long> codeToEmployeeId = employeeMapper.selectList(new LambdaQueryWrapper<Employee>()
                .in(Employee::getEmployeeCode, codes)
                .select(Employee::getEmployeeId, Employee::getEmployeeCode))
            .stream()
            .collect(Collectors.toMap(Employee::getEmployeeCode, Employee::getEmployeeId, (a, b) -> a));

        int synced = 0;
        int skipped = 0;
        for (ScoreSummarySyncDTO summary : summaries) {
            String code = summary.getEmployeeCode() == null ? null : summary.getEmployeeCode().trim();
            Long employeeId = code == null ? null : codeToEmployeeId.get(code);
            if (employeeId == null || summary.getScoreMonth() == null) {
                skipped++;
                log.warn("[积分同步] 工号 {} 未匹配员工档案或缺积分月份，跳过（期间 {}）", code, period);
                continue;
            }
            upsertFromImport(employeeId, summary);
            synced++;
        }
        log.info("[积分同步] 期间 {} 同步完成：成功 {} 条，跳过 {} 条", period, synced, skipped);
        return synced;
    }

    /** 导入行 upsert：同员工同月存在则覆盖更新，否则新增，data_source=IMPORT */
    private void upsertFromImport(Long employeeId, ScoreSummarySyncDTO summary) {
        PerformanceScore existing = scoreMapper.selectOne(new LambdaQueryWrapper<PerformanceScore>()
            .eq(PerformanceScore::getEmployeeId, employeeId)
            .eq(PerformanceScore::getScoreMonth, summary.getScoreMonth()));
        PerformanceScore target = existing;
        if (target == null) {
            target = new PerformanceScore();
            target.setEmployeeId(employeeId);
            target.setScoreMonth(summary.getScoreMonth());
        }
        applyImportMetrics(target, summary);
        target.setDataSource(DATA_SOURCE_IMPORT);
        if (existing == null) {
            try {
                scoreMapper.insert(target);
            } catch (DuplicateKeyException e) {
                // 并发导入撞唯一索引：按最新导入数据覆盖
                PerformanceScore winner = scoreMapper.selectOne(new LambdaQueryWrapper<PerformanceScore>()
                    .eq(PerformanceScore::getEmployeeId, employeeId)
                    .eq(PerformanceScore::getScoreMonth, summary.getScoreMonth()));
                if (winner != null) {
                    applyImportMetrics(winner, summary);
                    winner.setDataSource(DATA_SOURCE_IMPORT);
                    scoreMapper.updateById(winner);
                }
            }
            return;
        }
        if (scoreMapper.updateById(target) == 0) {
            // 乐观锁冲突：导入不覆盖，留待下次导入处理
            log.warn("[积分同步] 员工 {} {} 月积分正被并发修改，本次未覆盖", employeeId, summary.getScoreMonth());
        }
    }

    /** 导入指标回填：只存原始事实，平均积分/等级/扣点/积分扣款查询时实时计算 */
    private void applyImportMetrics(PerformanceScore record, ScoreSummarySyncDTO summary) {
        record.setTotalPoints(summary.getTotalPoints() == null ? BigDecimal.ZERO : summary.getTotalPoints());
        record.setAttendDays(summary.getAttendDays() == null ? 0 : summary.getAttendDays());
        // 晚提交次数为原始事实（免罚由人事在锁定前调整该值，扣款随之实时变化）
        record.setLateSubmitCount(summary.getLateSubmitCount() == null ? 0 : summary.getLateSubmitCount());
    }

    // ==================== 查询 ====================

    @Override
    public PageResult<ScoreVO> page(ScoreQuery query, PageQuery pageQuery) {
        LambdaQueryWrapper<PerformanceScore> wrapper = new LambdaQueryWrapper<>();
        applyMonthRange(wrapper, query);

        wrapper.eq(query.getEmployeeId() != null, PerformanceScore::getEmployeeId, query.getEmployeeId());

        if (StringUtils.isNotBlank(query.getEmployeeName()) || StringUtils.isNotBlank(query.getEmployeeCode())) {
            List<Long> matchedIds = findEmployeeIds(query.getEmployeeName(), query.getEmployeeCode());
            if (matchedIds.isEmpty()) {
                return PageResult.build(List.of(), 0L);
            }
            wrapper.in(PerformanceScore::getEmployeeId, matchedIds);
        }

        // 数据权限完全按角色 sys_role.data_scope：全部→不限；部门范围→角色部门集合；仅本人→本人
        PanjiaDataScopeResult scope = dataScopeService.resolve();
        if (scope.isSelfOnly()) {
            Long myEmployeeId = findEmployeeIdByUserId(LoginHelper.getUserId());
            if (myEmployeeId == null) {
                return PageResult.build(List.of(), 0L);
            }
            wrapper.eq(PerformanceScore::getEmployeeId, myEmployeeId);
        } else {
            List<Long> deptIds = scope.isUnrestricted()
                ? (query.getDeptId() == null ? null : deptPort.findDeptAndChildIds(query.getDeptId()))
                : resolveScopeDeptIds(scope, query.getDeptId(), "评分");
            if (deptIds != null) {
                if (deptIds.isEmpty()) {
                    return PageResult.build(List.of(), 0L);
                }
                List<Long> employeeIds = employeeMapper.selectList(
                        new LambdaQueryWrapper<Employee>().in(Employee::getDeptId, deptIds))
                    .stream().map(Employee::getEmployeeId).toList();
                if (employeeIds.isEmpty()) {
                    return PageResult.build(List.of(), 0L);
                }
                wrapper.in(PerformanceScore::getEmployeeId, employeeIds);
            }
        }

        wrapper.orderByDesc(PerformanceScore::getScoreMonth)
            .orderByDesc(PerformanceScore::getId);

        Page<PerformanceScore> page = scoreMapper.selectPage(pageQuery.build(), wrapper);
        PointsRuleDTO rule = scoreGradePolicy.currentRule();
        Map<String, Integer> attendDaysMap = resolveAttendDays(page.getRecords());
        Map<String, String> schemeTypeMap = resolveSchemeTypes(page.getRecords());
        List<ScoreVO> vos = page.getRecords().stream()
            .map(r -> toVO(r, rule, attendDaysMap, schemeTypeMap)).toList();
        enrich(vos);
        return PageResult.build(vos, page.getTotal());
    }

    @Override
    public ScoreVO getById(Long id) {
        PerformanceScore record = scoreMapper.selectById(id);
        if (record == null) {
            throw new ServiceException("积分记录不存在，id={}", id);
        }
        ScoreVO vo = toVO(record, scoreGradePolicy.currentRule(),
            resolveAttendDays(List.of(record)), resolveSchemeTypes(List.of(record)));
        enrich(List.of(vo));
        return vo;
    }

    // ==================== 本人/组织视角查询（综合查询→积分查询） ====================

    @Override
    public PageResult<ScoreVO> pageMy(Long userId, ScoreQuery query, PageQuery pageQuery) {
        Long myEmployeeId = findEmployeeIdByUserId(userId);
        if (myEmployeeId == null) {
            return PageResult.build(List.of(), 0L);
        }

        LambdaQueryWrapper<PerformanceScore> wrapper = new LambdaQueryWrapper<>();
        applyMonthRange(wrapper, query);

        PanjiaDataScopeResult scope = dataScopeService.resolve();
        if (scope.isUnrestricted()) {
            // 全部数据权限：支持部门/员工/姓名工号筛选
            wrapper.eq(query.getEmployeeId() != null, PerformanceScore::getEmployeeId, query.getEmployeeId());
            if (StringUtils.isNotBlank(query.getEmployeeName()) || StringUtils.isNotBlank(query.getEmployeeCode())) {
                List<Long> matchedIds = findEmployeeIds(query.getEmployeeName(), query.getEmployeeCode());
                if (matchedIds.isEmpty()) {
                    return PageResult.build(List.of(), 0L);
                }
                wrapper.in(PerformanceScore::getEmployeeId, matchedIds);
            }
            if (query.getDeptId() != null) {
                List<Long> deptIds = deptPort.findDeptAndChildIds(query.getDeptId());
                List<Long> employeeIds = employeeMapper.selectList(
                        new LambdaQueryWrapper<Employee>().in(Employee::getDeptId, deptIds))
                    .stream().map(Employee::getEmployeeId).toList();
                if (employeeIds.isEmpty()) {
                    return PageResult.build(List.of(), 0L);
                }
                wrapper.in(PerformanceScore::getEmployeeId, employeeIds);
            }
        } else if (scope.isSelfOnly()) {
            // 仅本人数据权限
            wrapper.eq(PerformanceScore::getEmployeeId, myEmployeeId);
        } else {
            // 部门范围数据权限（本部门 / 本部门及以下 / 自定义多门店）
            List<Long> deptIds = resolveScopeDeptIds(scope, query.getDeptId(), "评分");
            if (deptIds.isEmpty()) {
                return PageResult.build(List.of(), 0L);
            }
            List<Long> employeeIds = employeeMapper.selectList(
                    new LambdaQueryWrapper<Employee>().in(Employee::getDeptId, deptIds))
                .stream().map(Employee::getEmployeeId).toList();
            if (employeeIds.isEmpty()) {
                return PageResult.build(List.of(), 0L);
            }
            wrapper.in(PerformanceScore::getEmployeeId, employeeIds);
            wrapper.eq(query.getEmployeeId() != null, PerformanceScore::getEmployeeId, query.getEmployeeId());
        }

        wrapper.orderByDesc(PerformanceScore::getScoreMonth)
            .orderByDesc(PerformanceScore::getId);

        Page<PerformanceScore> page = scoreMapper.selectPage(pageQuery.build(), wrapper);
        PointsRuleDTO rule = scoreGradePolicy.currentRule();
        Map<String, Integer> attendDaysMap = resolveAttendDays(page.getRecords());
        Map<String, String> schemeTypeMap = resolveSchemeTypes(page.getRecords());
        List<ScoreVO> vos = page.getRecords().stream()
            .map(r -> toVO(r, rule, attendDaysMap, schemeTypeMap)).toList();
        enrich(vos);
        return PageResult.build(vos, page.getTotal());
    }

    /**
     * 按登录用户 ID 解析员工 ID（无员工档案返回 null）。
     */
    private Long findEmployeeIdByUserId(Long loginUserId) {
        if (loginUserId == null) {
            return null;
        }
        Employee employee = employeeMapper.selectOne(new LambdaQueryWrapper<Employee>()
            .eq(Employee::getUserId, loginUserId)
            .select(Employee::getEmployeeId)
            .last("limit 1"));
        return employee == null ? null : employee.getEmployeeId();
    }

    /**
     * 按角色数据权限解析评分查询的部门范围：指定部门时校验越权，否则返回角色允许的部门集合。
     */
    private List<Long> resolveScopeDeptIds(PanjiaDataScopeResult scope, Long requestedDeptId, String bizLabel) {
        if (requestedDeptId != null) {
            if (!scope.getDeptIds().contains(requestedDeptId)) {
                throw new ServiceException("无权访问该部门" + bizLabel + "数据");
            }
            return deptPort.findDeptAndChildIds(requestedDeptId);
        }
        return scope.allowedDeptIdList();
    }

    // ==================== 每日明细查询（综合查询→积分查询→展开行） ====================

    @Override
    public List<ScoreDetailVO> listMyDetails(Long userId, String scoreMonth, Long deptId, Long employeeId) {
        LocalDate monthStart = parseMonthStart(scoreMonth);
        if (monthStart == null) {
            return List.of();
        }
        Long myEmployeeId = findEmployeeIdByUserId(userId);
        if (myEmployeeId == null) {
            return List.of();
        }
        LambdaQueryWrapper<ScoreDetail> wrapper = new LambdaQueryWrapper<ScoreDetail>()
            .eq(ScoreDetail::getScoreMonth, monthStart);

        PanjiaDataScopeResult scope = dataScopeService.resolve();
        if (scope.isUnrestricted()) {
            // 全部数据权限：支持按门店筛选
            if (deptId != null) {
                List<Long> deptIds = deptPort.findDeptAndChildIds(deptId);
                List<Long> employeeIds = employeeMapper.selectList(
                        new LambdaQueryWrapper<Employee>().in(Employee::getDeptId, deptIds))
                    .stream().map(Employee::getEmployeeId).toList();
                if (employeeIds.isEmpty()) {
                    return List.of();
                }
                wrapper.in(ScoreDetail::getEmployeeId, employeeIds);
            }
            wrapper.eq(employeeId != null, ScoreDetail::getEmployeeId, employeeId);
        } else if (scope.isSelfOnly()) {
            // 仅本人数据权限
            wrapper.eq(ScoreDetail::getEmployeeId, myEmployeeId);
        } else {
            // 部门范围数据权限（本部门 / 本部门及以下 / 自定义多门店）
            List<Long> deptIds = resolveScopeDeptIds(scope, deptId, "评分明细");
            if (deptIds.isEmpty()) {
                return List.of();
            }
            List<Long> employeeIds = employeeMapper.selectList(
                    new LambdaQueryWrapper<Employee>().in(Employee::getDeptId, deptIds))
                .stream().map(Employee::getEmployeeId).toList();
            if (employeeIds.isEmpty()) {
                return List.of();
            }
            wrapper.in(ScoreDetail::getEmployeeId, employeeIds);
            wrapper.eq(employeeId != null, ScoreDetail::getEmployeeId, employeeId);
        }

        wrapper.orderByAsc(ScoreDetail::getEmployeeId)
            .orderByAsc(ScoreDetail::getPointDate);

        List<ScoreDetail> details = scoreDetailMapper.selectList(wrapper);
        return enrichDetails(details);
    }

    @Override
    public List<ScoreDetailVO> listDetails(Long employeeId, String scoreMonth) {
        LocalDate monthStart = parseMonthStart(scoreMonth);
        if (employeeId == null || monthStart == null) {
            return List.of();
        }
        List<ScoreDetail> details = scoreDetailMapper.selectList(new LambdaQueryWrapper<ScoreDetail>()
            .eq(ScoreDetail::getEmployeeId, employeeId)
            .eq(ScoreDetail::getScoreMonth, monthStart)
            .orderByAsc(ScoreDetail::getPointDate));
        return enrichDetails(details);
    }

    /** 批量填充工号/姓名 */
    private List<ScoreDetailVO> enrichDetails(List<ScoreDetail> details) {
        if (details.isEmpty()) {
            return List.of();
        }
        Set<Long> employeeIds = details.stream().map(ScoreDetail::getEmployeeId)
            .filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, Employee> employeeMap = employeeIds.isEmpty() ? Map.of()
            : employeeMapper.selectByIds(employeeIds).stream()
                .collect(Collectors.toMap(Employee::getEmployeeId, e -> e, (a, b) -> a));
        return details.stream().map(d -> {
            ScoreDetailVO vo = new ScoreDetailVO();
            BeanUtil.copyProperties(d, vo);
            Employee employee = employeeMap.get(d.getEmployeeId());
            if (employee != null) {
                vo.setEmployeeCode(employee.getEmployeeCode());
                vo.setEmployeeName(employee.getEmployeeName());
            }
            return vo;
        }).toList();
    }

    // ==================== 手工新增 / 删除 ====================

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void create(Long employeeId, YearMonth scoreMonth, BigDecimal totalPoints,
                       Integer attendDays, Integer lateSubmitCount) {
        if (employeeId == null || scoreMonth == null) {
            throw new ServiceException("员工和积分月份不能为空");
        }
        if (totalPoints == null || totalPoints.signum() < 0) {
            throw new ServiceException("总积分不能为空且不能为负数");
        }
        if (attendDays == null || attendDays < 0) {
            throw new ServiceException("出勤天数不能为空且不能为负数");
        }
        if (lateSubmitCount == null || lateSubmitCount < 0) {
            throw new ServiceException("晚提交次数不能为空且不能为负数");
        }
        Employee employee = employeeMapper.selectById(employeeId);
        if (employee == null) {
            throw new ServiceException("员工不存在，请重新选择");
        }
        String period = scoreMonth.toString();
        if (approvalService.isPeriodLocked(period)) {
            throw new ServiceException("该期间积分已提交审批或已通过，无法新增");
        }
        Long existed = scoreMapper.selectList(new LambdaQueryWrapper<PerformanceScore>()
                .eq(PerformanceScore::getEmployeeId, employeeId)
                .eq(PerformanceScore::getScoreMonth, scoreMonth.atDay(1)))
            .stream().findFirst().map(PerformanceScore::getId).orElse(null);
        if (existed != null) {
            throw new ServiceException("该员工当月已有积分记录，请直接修改");
        }
        PerformanceScore record = new PerformanceScore();
        record.setEmployeeId(employeeId);
        record.setScoreMonth(scoreMonth.atDay(1));
        record.setTotalPoints(totalPoints);
        record.setAttendDays(attendDays);
        record.setLateSubmitCount(lateSubmitCount);
        record.setDataSource("MANUAL");
        try {
            scoreMapper.insert(record);
        } catch (DuplicateKeyException e) {
            throw new ServiceException("该员工当月已有积分记录，请直接修改");
        }
        log.info("[积分] 手工新增：员工={}, 月份={}, 总积分={}, 出勤={}天, 晚提交={}次",
            employeeId, period, totalPoints, attendDays, lateSubmitCount);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void delete(Long id) {
        PerformanceScore record = scoreMapper.selectById(id);
        if (record == null) {
            throw new ServiceException("积分记录不存在，id={}", id);
        }
        if (record.getScoreMonth() != null) {
            String period = record.getScoreMonth().toString().substring(0, 7);
            if (approvalService.isPeriodLocked(period)) {
                throw new ServiceException("该期间积分已提交审批或已通过，无法删除");
            }
        }
        scoreMapper.deleteById(id);
        log.info("[积分] 删除：id={}, 员工={}, 月份={}", id, record.getEmployeeId(), record.getScoreMonth());
    }

    // ==================== 修改原始事实（数据修正/晚提交豁免） ====================

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateRawFacts(Long id, BigDecimal totalPoints, Integer attendDays, Integer lateSubmitCount) {
        if (totalPoints == null || totalPoints.signum() < 0) {
            throw new ServiceException("总积分不能为空且不能为负数");
        }
        if (attendDays == null || attendDays < 0) {
            throw new ServiceException("出勤天数不能为空且不能为负数");
        }
        if (lateSubmitCount == null || lateSubmitCount < 0) {
            throw new ServiceException("晚提交次数不能为空且不能为负数");
        }
        PerformanceScore record = scoreMapper.selectById(id);
        if (record == null) {
            throw new ServiceException("积分记录不存在，id={}", id);
        }
        // 期间锁定校验：已提交审批或已通过的期间不允许修改
        if (record.getScoreMonth() != null) {
            String period = record.getScoreMonth().toString().substring(0, 7);
            if (approvalService.isPeriodLocked(period)) {
                throw new ServiceException("该期间积分已提交审批或已通过，无法修改");
            }
        }
        record.setTotalPoints(totalPoints);
        record.setAttendDays(attendDays);
        record.setLateSubmitCount(lateSubmitCount);
        if (scoreMapper.updateById(record) == 0) {
            throw new ServiceException("修改失败，记录已被他人修改，请刷新后重试");
        }
        log.info("[积分] 原始事实修改：id={}, 员工={}, 总积分→{}, 出勤→{}天, 晚提交→{}次, 扣款={}",
            id, record.getEmployeeId(), totalPoints, attendDays, lateSubmitCount,
            scoreGradePolicy.lateFeeOf(scoreGradePolicy.currentRule(), lateSubmitCount));
    }

    // ==================== 算薪绩效事实（PeopleScoreQueryPort） ====================

    /**
     * 仅返回原始事实（总积分/出勤天数/晚提交次数），不做等级判定、不算扣款——
     * 由薪酬引擎按 policy.points 规则推导（参见 SalaryCalculationEngine.resolveGrade/LateFee）。
     * 与 {@code AttendanceMetricsDTO} 同模式：port 只装事实。
     */
    @Override
    public Map<Long, ScoreFactsDTO> scoreFacts(String period) {
        LocalDate monthStart = parseMonthStart(period);
        if (monthStart == null) {
            return Map.of();
        }
        List<PerformanceScore> rows = scoreMapper.selectList(new LambdaQueryWrapper<PerformanceScore>()
            .eq(PerformanceScore::getScoreMonth, monthStart));
        // 出勤天数取考勤汇总（平均积分分母），考勤缺失回退积分填报天数
        Map<String, Integer> attendDaysMap = resolveAttendDays(rows);
        Map<Long, ScoreFactsDTO> result = new HashMap<>();
        for (PerformanceScore row : rows) {
            if (row.getEmployeeId() == null) {
                continue;
            }
            ScoreFactsDTO dto = new ScoreFactsDTO();
            dto.setTotalPoints(row.getTotalPoints());
            Integer attendDays = attendDaysMap.get(ScoreAttendDaysResolver.key(row.getEmployeeId(), monthStart));
            dto.setAttendDays(attendDays != null ? attendDays : row.getAttendDays());
            dto.setLateSubmitCount(row.getLateSubmitCount());
            result.put(row.getEmployeeId(), dto);
        }
        return result;
    }

    // ==================== 内部方法 ====================

    private void applyMonthRange(LambdaQueryWrapper<PerformanceScore> wrapper, ScoreQuery query) {
        LocalDate start = parseMonth(query.getMonthStart());
        LocalDate end = parseMonth(query.getMonthEnd());
        wrapper.ge(start != null, PerformanceScore::getScoreMonth, start)
            .le(end != null, PerformanceScore::getScoreMonth, end);
    }

    private List<Long> findEmployeeIds(String employeeName, String employeeCode) {
        return employeeMapper.selectList(new LambdaQueryWrapper<Employee>()
                .like(StringUtils.isNotBlank(employeeName), Employee::getEmployeeName, employeeName)
                .like(StringUtils.isNotBlank(employeeCode), Employee::getEmployeeCode, employeeCode)
                .select(Employee::getEmployeeId))
            .stream().map(Employee::getEmployeeId).toList();
    }

    /** 解析月份参数（yyyy-MM-dd，前端传当月 1 日） */
    private LocalDate parseMonth(String text) {
        if (StringUtils.isBlank(text)) {
            return null;
        }
        try {
            return LocalDate.parse(text.trim());
        } catch (DateTimeParseException e) {
            throw new ServiceException("月份格式不正确，应为 yyyy-MM-dd：{}", text);
        }
    }

    private LocalDate parseMonthStart(String period) {
        if (StringUtils.isBlank(period)) {
            return null;
        }
        try {
            return java.time.YearMonth.parse(period.trim()).atDay(1);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private ScoreVO toVO(PerformanceScore record, PointsRuleDTO rule,
                         Map<String, Integer> attendDaysMap, Map<String, String> schemeTypeMap) {
        ScoreVO vo = new ScoreVO();
        BeanUtil.copyProperties(record, vo);
        // 出勤天数：优先取考勤汇总（平均积分分母），考勤缺失时回退积分填报天数
        Integer attendDays = attendDaysMap.get(ScoreAttendDaysResolver.key(record.getEmployeeId(), record.getScoreMonth()));
        if (attendDays == null) {
            attendDays = record.getAttendDays();
        }
        vo.setAttendDays(attendDays);
        // 派生字段实时计算（不落库）：平均积分/绩效等级/提成扣点/积分扣款
        BigDecimal avg = scoreGradePolicy.avgPoints(record.getTotalPoints(), attendDays);
        vo.setAvgPoints(avg);
        // 无有效积分（总积分为空/出勤 0 天）默认方案最差档，与算薪引擎扣点口径一致
        vo.setGrade(scoreGradePolicy.grade(rule, record.getTotalPoints(), attendDays));
        vo.setDeductRate(scoreGradePolicy.deductOf(rule, vo.getGrade()));
        // 晚提交扣款：仅积分绩效、店长积分绩效考核，不分绩效等级
        String schemeType = schemeTypeMap.get(
            ScoreAttendDaysResolver.key(record.getEmployeeId(), record.getScoreMonth()));
        vo.setPointsFee(scorePerfSchemeResolver.isLateFeeExempt(schemeType)
            ? BigDecimal.ZERO
            : scoreGradePolicy.lateFeeOf(rule, record.getLateSubmitCount()));
        return vo;
    }

    /** 批量解析考勤出勤天数（key = employeeId|yyyy-MM），平均积分分母 */
    private Map<String, Integer> resolveAttendDays(List<PerformanceScore> records) {
        if (records == null || records.isEmpty()) {
            return Map.of();
        }
        Set<Long> employeeIds = records.stream().map(PerformanceScore::getEmployeeId)
            .filter(Objects::nonNull).collect(Collectors.toSet());
        Set<LocalDate> months = records.stream().map(PerformanceScore::getScoreMonth)
            .filter(Objects::nonNull).collect(Collectors.toSet());
        return attendDaysResolver.resolve(employeeIds, months);
    }

    /**
     * 批量解析员工绩效方案类型（key = employeeId|yyyy-MM）。
     * 按积分月份月末取 PERF_SCHEME 事实；未指派走默认方案。
     */
    private Map<String, String> resolveSchemeTypes(List<PerformanceScore> records) {
        if (records == null || records.isEmpty()) {
            return Map.of();
        }
        Map<LocalDate, List<Long>> employeeIdsByMonth = records.stream()
            .filter(r -> r.getEmployeeId() != null && r.getScoreMonth() != null)
            .collect(Collectors.groupingBy(PerformanceScore::getScoreMonth,
                Collectors.mapping(PerformanceScore::getEmployeeId, Collectors.toList())));
        Map<String, String> result = new HashMap<>();
        employeeIdsByMonth.forEach((month, employeeIds) -> {
            Map<Long, String> schemeTypes = scorePerfSchemeResolver.schemeTypesAt(
                employeeIds, month.withDayOfMonth(month.lengthOfMonth()));
            employeeIds.forEach(employeeId -> result.put(
                ScoreAttendDaysResolver.key(employeeId, month), schemeTypes.get(employeeId)));
        });
        return result;
    }

    /** 批量填充工号/姓名/部门/锁定标记 */
    private void enrich(List<ScoreVO> vos) {
        if (vos.isEmpty()) {
            return;
        }
        Set<Long> employeeIds = vos.stream().map(ScoreVO::getEmployeeId)
            .filter(Objects::nonNull).collect(Collectors.toSet());
        if (employeeIds.isEmpty()) {
            return;
        }
        Map<Long, Employee> employeeMap = employeeMapper.selectByIds(employeeIds).stream()
            .collect(Collectors.toMap(Employee::getEmployeeId, e -> e, (a, b) -> a));

        Set<Long> deptIds = employeeMap.values().stream().map(Employee::getDeptId)
            .filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, String> deptNames = deptIds.isEmpty() ? Map.of() : deptPort.findDeptFullNames(deptIds);

        // 行级锁定标记：命中锁定期间（SUBMITTED/APPROVED）的行前端隐藏提交审批入口
        Set<String> months = vos.stream().map(ScoreVO::getScoreMonth)
            .filter(Objects::nonNull).map(m -> m.toString().substring(0, 7)).collect(Collectors.toSet());
        Set<String> lockedPeriods = approvalService.lockedPeriods(months);

        for (ScoreVO vo : vos) {
            Employee employee = employeeMap.get(vo.getEmployeeId());
            if (employee != null) {
                vo.setEmployeeCode(employee.getEmployeeCode());
                vo.setEmployeeName(employee.getEmployeeName());
                vo.setDeptId(employee.getDeptId());
                if (employee.getDeptId() != null) {
                    vo.setDeptName(deptNames.get(employee.getDeptId()));
                }
            }
            String period = vo.getScoreMonth() == null ? null : vo.getScoreMonth().toString().substring(0, 7);
            vo.setLocked(lockedPeriods.contains(period));
        }
    }
}
