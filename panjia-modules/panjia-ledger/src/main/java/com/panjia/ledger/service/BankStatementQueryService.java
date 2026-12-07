package com.panjia.ledger.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.panjia.common.datascope.PanjiaDataScopeResult;
import com.panjia.ledger.domain.BankCcbStatement;
import com.panjia.ledger.domain.BankCorpStatement;
import com.panjia.ledger.domain.LedgerEntry;
import com.panjia.ledger.domain.ReimburseApply;
import com.panjia.ledger.dto.BankFeeLinkBo;
import com.panjia.ledger.dto.BankMatchBo;
import com.panjia.ledger.dto.BankMatchCandidateVO;
import com.panjia.ledger.dto.BankStatementQuery;
import com.panjia.ledger.dto.DeptRowDTO;
import com.panjia.ledger.mapper.BankCcbStatementMapper;
import com.panjia.ledger.mapper.BankCorpStatementMapper;
import com.panjia.ledger.mapper.LedgerEntryMapper;
import com.panjia.ledger.mapper.ReimburseApplyMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.core.exception.ServiceException;
import org.dromara.common.core.utils.StringUtils;
import org.dromara.common.mybatis.core.page.PageQuery;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 银行流水查询与匹配（F-003）：对公按流水号自动匹配、建行人工匹配（按金额+日期+对方户名建议候选）、
 * 收费行关联转账并并入手续费成本（BR-004）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BankStatementQueryService {

    private static final String SOURCE_CORP_FEE = "BANK_CORP_FEE";

    private static final Map<String, String> BIZ_TYPE_LABELS = Map.of(
        "REIMBURSE", "报销",
        "REFERRAL", "老客户推荐奖",
        "SALARY", "工资",
        "SOCIAL", "社保",
        "TAX", "国家税费",
        "DEPT_EXPENSE", "部门费用支出（手续费）",
        "OTHER", "其他收支"
    );

    private final BankCorpStatementMapper corpMapper;
    private final BankCcbStatementMapper ccbMapper;
    private final ReimburseApplyMapper applyMapper;
    private final LedgerEntryMapper ledgerEntryMapper;
    private final ReimburseLedgerService reimburseLedgerService;

    // ==================== 列表 ====================

    public PageResult<BankCorpStatement> corpList(BankStatementQuery query, PageQuery pageQuery,
                                                  PanjiaDataScopeResult scope) {
        LambdaQueryWrapper<BankCorpStatement> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(StringUtils.isNotBlank(query.getPeriod()), BankCorpStatement::getPeriod, query.getPeriod())
            .eq(query.getStoreDeptId() != null, BankCorpStatement::getStoreDeptId, query.getStoreDeptId())
            .eq(StringUtils.isNotBlank(query.getMatchStatus()), BankCorpStatement::getMatchStatus, query.getMatchStatus())
            .eq(StringUtils.isNotBlank(query.getMatchBizType()), BankCorpStatement::getMatchBizType, query.getMatchBizType());
        if (StringUtils.isNotBlank(query.getKeyword())) {
            String kw = query.getKeyword().trim();
            wrapper.and(w -> w.like(BankCorpStatement::getStatementNo, kw)
                .or().like(BankCorpStatement::getSummary, kw)
                .or().like(BankCorpStatement::getRemark, kw));
        }
        if (scope != null) {
            if (scope.isSelfOnly()) {
                return PageResult.build(List.of(), 0L);
            }
            if (!scope.isUnrestricted()) {
                Set<Long> allowed = scope.getDeptIds();
                if (allowed == null || allowed.isEmpty()) {
                    return PageResult.build(List.of(), 0L);
                }
                if (query.getStoreDeptId() != null && !allowed.contains(query.getStoreDeptId())) {
                    return PageResult.build(List.of(), 0L);
                }
                if (query.getStoreDeptId() == null) {
                    wrapper.in(BankCorpStatement::getStoreDeptId, allowed);
                }
            }
        }
        wrapper.orderByDesc(BankCorpStatement::getTransactionTime);
        Page<BankCorpStatement> page = corpMapper.selectPage(pageQuery.build(), wrapper);
        fillCorpBizNames(page.getRecords());
        return PageResult.build(page.getRecords(), page.getTotal());
    }

    public PageResult<BankCcbStatement> ccbList(BankStatementQuery query, PageQuery pageQuery,
                                                PanjiaDataScopeResult scope) {
        // 建行私卡流水无门店归属，仅对全量数据权限（出纳/总监/超管）开放
        if (scope != null && !scope.isUnrestricted()) {
            return PageResult.build(List.of(), 0L);
        }
        LambdaQueryWrapper<BankCcbStatement> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(StringUtils.isNotBlank(query.getPeriod()), BankCcbStatement::getPeriod, query.getPeriod())
            .eq(StringUtils.isNotBlank(query.getMatchStatus()), BankCcbStatement::getMatchStatus, query.getMatchStatus())
            .eq(StringUtils.isNotBlank(query.getMatchBizType()), BankCcbStatement::getMatchBizType, query.getMatchBizType());
        if (StringUtils.isNotBlank(query.getKeyword())) {
            String kw = query.getKeyword().trim();
            wrapper.and(w -> w.like(BankCcbStatement::getSerialNo, kw)
                .or().like(BankCcbStatement::getSummary, kw)
                .or().like(BankCcbStatement::getCounterpartyName, kw)
                .or().like(BankCcbStatement::getCounterpartyAccount, kw));
        }
        wrapper.orderByDesc(BankCcbStatement::getTransactionTime);
        Page<BankCcbStatement> page = ccbMapper.selectPage(pageQuery.build(), wrapper);
        fillCcbBizNames(page.getRecords());
        return PageResult.build(page.getRecords(), page.getTotal());
    }

    // ==================== 人工匹配 ====================

    /** 建行流水候选：按金额差额 + 业务日期邻近推荐已审批/已转账报销单 */
    public List<BankMatchCandidateVO> candidates(BigDecimal amount, LocalDateTime date, String keyword) {
        BigDecimal target = amount == null ? BigDecimal.ZERO : amount;
        LocalDateTime base = date == null ? LocalDateTime.now() : date;
        LambdaQueryWrapper<ReimburseApply> wrapper = new LambdaQueryWrapper<ReimburseApply>()
            .in(ReimburseApply::getStatus, ReimburseApply.STATUS_APPROVED, ReimburseApply.STATUS_PAID)
            .ge(ReimburseApply::getCreateTime, base.minusDays(60))
            .le(ReimburseApply::getCreateTime, base.plusDays(60));
        if (StringUtils.isNotBlank(keyword)) {
            String kw = keyword.trim();
            wrapper.and(w -> w.like(ReimburseApply::getApplyNo, kw)
                .or().like(ReimburseApply::getPayeeName, kw)
                .or().like(ReimburseApply::getTransactionSerialNo, kw));
        }
        wrapper.orderByDesc(ReimburseApply::getCreateTime).last("limit 100");
        List<ReimburseApply> applies = applyMapper.selectList(wrapper);
        Map<Long, String> deptNames = deptNameMap();

        List<BankMatchCandidateVO> result = new ArrayList<>();
        for (ReimburseApply apply : applies) {
            BankMatchCandidateVO vo = new BankMatchCandidateVO();
            vo.setId(apply.getId());
            vo.setApplyNo(apply.getApplyNo());
            vo.setTotalAmount(apply.getTotalAmount());
            vo.setDeptName(deptNames.get(apply.getDeptId()));
            vo.setPayeeName(apply.getPayeeName());
            vo.setPayeeAccountNo(apply.getPayeeAccountNo());
            vo.setStatus(apply.getStatus());
            vo.setPaymentTime(apply.getPaymentTime());
            vo.setTransactionSerialNo(apply.getTransactionSerialNo());
            vo.setAmountDiff(apply.getTotalAmount() == null ? target
                : apply.getTotalAmount().subtract(target).abs().setScale(2, RoundingMode.HALF_UP));
            result.add(vo);
        }
        result.sort((a, b) -> a.getAmountDiff().compareTo(b.getAmountDiff()));
        return result.size() > 20 ? new ArrayList<>(result.subList(0, 20)) : result;
    }

    @Transactional(rollbackFor = Exception.class)
    public void match(BankMatchBo bo) {
        String bizType = StringUtils.isBlank(bo.getBizType()) ? "OTHER" : bo.getBizType().trim();
        if ("REIMBURSE".equals(bizType)) {
            if (bo.getBizId() == null || applyMapper.selectById(bo.getBizId()) == null) {
                throw new ServiceException("关联的报销单不存在");
            }
        }
        LocalDateTime now = LocalDateTime.now();
        if (BankStatementImportService.BANK_CORP.equals(bo.getBankType())) {
            corpMapper.update(null, new LambdaUpdateWrapper<BankCorpStatement>()
                .in(BankCorpStatement::getId, bo.getIds())
                .set(BankCorpStatement::getMatchStatus, BankCorpStatement.MATCH_MATCHED)
                .set(BankCorpStatement::getMatchBizType, bizType)
                .set(BankCorpStatement::getMatchBizId, bo.getBizId())
                .set(BankCorpStatement::getMatchTime, now)
                .set(BankCorpStatement::getUpdateTime, now));
        } else if (BankStatementImportService.BANK_CCB.equals(bo.getBankType())) {
            ccbMapper.update(null, new LambdaUpdateWrapper<BankCcbStatement>()
                .in(BankCcbStatement::getId, bo.getIds())
                .set(BankCcbStatement::getMatchStatus, BankCcbStatement.MATCH_MATCHED)
                .set(BankCcbStatement::getMatchBizType, bizType)
                .set(BankCcbStatement::getMatchBizId, bo.getBizId())
                .set(BankCcbStatement::getMatchTime, now)
                .set(BankCcbStatement::getUpdateTime, now));
        } else {
            throw new ServiceException("不支持的流水类型：" + bo.getBankType());
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public void unmatch(String bankType, List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return;
        }
        if (BankStatementImportService.BANK_CORP.equals(bankType)) {
            List<BankCorpStatement> statements = corpMapper.selectByIds(ids);
            corpMapper.update(null, new LambdaUpdateWrapper<BankCorpStatement>()
                .in(BankCorpStatement::getId, ids)
                .set(BankCorpStatement::getMatchStatus, BankCorpStatement.MATCH_UNMATCHED)
                .set(BankCorpStatement::getMatchBizType, null)
                .set(BankCorpStatement::getMatchBizId, null)
                .set(BankCorpStatement::getMatchTime, null)
                .set(BankCorpStatement::getUpdateTime, LocalDateTime.now()));
            // 取消匹配后同步移除自动归集的部门费用支出（手续费）分录
            for (BankCorpStatement statement : statements) {
                ledgerEntryMapper.delete(new LambdaQueryWrapper<LedgerEntry>()
                    .eq(LedgerEntry::getSourceType, SOURCE_CORP_FEE)
                    .eq(LedgerEntry::getSourceSerialNo,
                        BankStatementImportService.feeEntrySerialNo(statement.getStatementNo(), statement.getSummary())));
            }
        } else if (BankStatementImportService.BANK_CCB.equals(bankType)) {
            ccbMapper.update(null, new LambdaUpdateWrapper<BankCcbStatement>()
                .in(BankCcbStatement::getId, ids)
                .set(BankCcbStatement::getMatchStatus, BankCcbStatement.MATCH_UNMATCHED)
                .set(BankCcbStatement::getMatchBizType, null)
                .set(BankCcbStatement::getMatchBizId, null)
                .set(BankCcbStatement::getMatchTime, null)
                .set(BankCcbStatement::getUpdateTime, LocalDateTime.now()));
        }
    }

    // ==================== 手续费关联（BR-004） ====================

    @Transactional(rollbackFor = Exception.class)
    public void feeLink(BankFeeLinkBo bo) {
        List<BankCcbStatement> fees = ccbMapper.selectByIds(bo.getIds());
        if (fees.isEmpty()) {
            throw new ServiceException("手续费流水不存在");
        }
        String serial = bo.getTransferSerialNo().trim();
        BankCcbStatement targetCcb = ccbMapper.selectBySerialNo(serial);
        BankCorpStatement targetCorp = corpMapper.selectOne(new LambdaQueryWrapper<BankCorpStatement>()
            .eq(BankCorpStatement::getStatementNo, serial).last("limit 1"));
        Long bizId = bo.getReimburseId();
        String bizType = bizId != null ? "REIMBURSE" : null;
        if (bizId == null) {
            if (targetCcb != null && StringUtils.isNotBlank(targetCcb.getMatchBizType())) {
                bizType = targetCcb.getMatchBizType();
                bizId = targetCcb.getMatchBizId();
            } else if (targetCorp != null && StringUtils.isNotBlank(targetCorp.getMatchBizType())) {
                bizType = targetCorp.getMatchBizType();
                bizId = targetCorp.getMatchBizId();
            }
        }
        if (bizId != null && "REIMBURSE".equals(bizType) && applyMapper.selectById(bizId) == null) {
            throw new ServiceException("关联的报销单不存在");
        }

        BigDecimal feeTotal = BigDecimal.ZERO;
        LocalDateTime now = LocalDateTime.now();
        for (BankCcbStatement fee : fees) {
            feeTotal = feeTotal.add(fee.getExpenseAmount() == null ? BigDecimal.ZERO : fee.getExpenseAmount());
            LambdaUpdateWrapper<BankCcbStatement> wrapper = new LambdaUpdateWrapper<BankCcbStatement>()
                .eq(BankCcbStatement::getId, fee.getId())
                .set(BankCcbStatement::getFeeOfSerialNo, serial)
                .set(BankCcbStatement::getUpdateTime, now);
            if (bizId != null) {
                wrapper.set(BankCcbStatement::getMatchStatus, BankCcbStatement.MATCH_MATCHED)
                    .set(BankCcbStatement::getMatchBizType, bizType)
                    .set(BankCcbStatement::getMatchBizId, bizId)
                    .set(BankCcbStatement::getMatchTime, now);
            }
            ccbMapper.update(null, wrapper);
        }
        if (bizId != null && "REIMBURSE".equals(bizType)) {
            reimburseLedgerService.syncFee(bizId, feeTotal.setScale(2, RoundingMode.HALF_UP));
        }
        log.info("[手续费关联] serial={}, feeRows={}, feeTotal={}, bizType={}, bizId={}",
            serial, fees.size(), feeTotal, bizType, bizId);
    }

    // ==================== 回填 ====================

    private void fillCorpBizNames(List<BankCorpStatement> records) {
        if (records == null || records.isEmpty()) {
            return;
        }
        Map<Long, String> reimburseNames = loadReimburseNames(records.stream()
            .filter(r -> "REIMBURSE".equals(r.getMatchBizType()) && r.getMatchBizId() != null)
            .map(BankCorpStatement::getMatchBizId).collect(Collectors.toList()));
        for (BankCorpStatement row : records) {
            row.setMatchBizName(bizName(row.getMatchBizType(), row.getMatchBizId(), reimburseNames));
        }
    }

    private void fillCcbBizNames(List<BankCcbStatement> records) {
        if (records == null || records.isEmpty()) {
            return;
        }
        Map<Long, String> reimburseNames = loadReimburseNames(records.stream()
            .filter(r -> "REIMBURSE".equals(r.getMatchBizType()) && r.getMatchBizId() != null)
            .map(BankCcbStatement::getMatchBizId).collect(Collectors.toList()));
        for (BankCcbStatement row : records) {
            row.setMatchBizName(bizName(row.getMatchBizType(), row.getMatchBizId(), reimburseNames));
        }
    }

    private String bizName(String bizType, Long bizId, Map<Long, String> reimburseNames) {
        if (StringUtils.isBlank(bizType)) {
            return null;
        }
        String label = BIZ_TYPE_LABELS.getOrDefault(bizType, bizType);
        if ("REIMBURSE".equals(bizType) && bizId != null) {
            String no = reimburseNames.get(bizId);
            return no == null ? label : label + " " + no;
        }
        return label;
    }

    private Map<Long, String> loadReimburseNames(List<Long> ids) {
        List<Long> distinct = ids.stream().filter(Objects::nonNull).distinct().collect(Collectors.toList());
        if (distinct.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> result = new HashMap<>();
        for (ReimburseApply apply : applyMapper.selectByIds(distinct)) {
            result.put(apply.getId(), apply.getApplyNo());
        }
        return result;
    }

    private Map<Long, String> deptNameMap() {
        return ledgerEntryMapper.selectActiveDepts().stream()
            .collect(Collectors.toMap(DeptRowDTO::getDeptId, DeptRowDTO::getDeptName, (a, b) -> a));
    }
}
