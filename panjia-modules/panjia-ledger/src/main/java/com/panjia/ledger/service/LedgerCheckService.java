package com.panjia.ledger.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.panjia.contracts.constant.BizType;
import com.panjia.contracts.port.ApprovalAction;
import com.panjia.contracts.port.ApprovalPort;
import com.panjia.contracts.port.ApprovalStartCmd;
import com.panjia.ledger.domain.BankCcbStatement;
import com.panjia.ledger.domain.BankCorpStatement;
import com.panjia.ledger.domain.LedgerCheck;
import com.panjia.ledger.domain.ReimburseApply;
import com.panjia.ledger.domain.ReferralApply;
import com.panjia.ledger.dto.CcbMatchBo;
import com.panjia.ledger.dto.LedgerCheckQuery;
import com.panjia.ledger.dto.LedgerCheckSummaryVO;
import com.panjia.ledger.dto.LedgerCheckVO;
import com.panjia.ledger.dto.UserNameDTO;
import com.panjia.ledger.mapper.BankCcbStatementMapper;
import com.panjia.ledger.mapper.BankCorpStatementMapper;
import com.panjia.ledger.mapper.LedgerCheckMapper;
import com.panjia.ledger.mapper.ReimburseApplyMapper;
import com.panjia.ledger.mapper.ReferralApplyMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.core.exception.ServiceException;
import org.dromara.common.core.utils.StringUtils;
import org.dromara.common.mybatis.core.page.PageQuery;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 收支信息管理服务（F-030 自动复核 / F-032 核对审核流）。
 * <p>按月汇总对公/建行流水与已转账报销、推荐奖的双向匹配情况；出纳核对并提交后进入
 * 工作流（出纳提交 → 总监审核），总监在待办中审批；审核通过后补齐报销成本到部门收支表
 * （幂等，不重复计入）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LedgerCheckService {

    private static final String CHECK_NO_PREFIX = "HZ";
    private static final String NODE_APPLICANT = "lck_applicant";
    private static final String WF_FINISH = "finish";
    private static final String WF_BACK = "back";
    private static final String WF_INVALID = "invalid";
    private static final String WF_TERMINATION = "termination";
    private static final String WF_CANCEL = "cancel";

    private final LedgerCheckMapper checkMapper;
    private final BankCorpStatementMapper corpMapper;
    private final BankCcbStatementMapper ccbMapper;
    private final ReimburseApplyMapper reimburseMapper;
    private final ReferralApplyMapper referralMapper;
    private final ReimburseLedgerService reimburseLedgerService;
    private final ReferralLedgerService referralLedgerService;
    private final ApprovalPort approvalPort;

    // ==================== 自动复核汇总 ====================

    public LedgerCheckSummaryVO summary(String period) {
        YearMonth ym = LedgerEntryService.parsePeriod(period);
        LocalDateTime start = ym.atDay(1).atStartOfDay();
        LocalDateTime end = ym.plusMonths(1).atDay(1).atStartOfDay();

        List<BankCorpStatement> corpList = corpMapper.selectList(new LambdaQueryWrapper<BankCorpStatement>()
            .eq(BankCorpStatement::getPeriod, period)
            .orderByAsc(BankCorpStatement::getTransactionTime)
            .orderByAsc(BankCorpStatement::getId));
        List<BankCcbStatement> ccbList = ccbMapper.selectList(new LambdaQueryWrapper<BankCcbStatement>()
            .eq(BankCcbStatement::getPeriod, period)
            .orderByAsc(BankCcbStatement::getTransactionTime)
            .orderByAsc(BankCcbStatement::getId));
        List<ReimburseApply> reimburseList = reimburseMapper.selectList(new LambdaQueryWrapper<ReimburseApply>()
            .eq(ReimburseApply::getStatus, ReimburseApply.STATUS_PAID)
            .ge(ReimburseApply::getPaymentTime, start)
            .lt(ReimburseApply::getPaymentTime, end)
            .orderByDesc(ReimburseApply::getPaymentTime));
        List<ReferralApply> referralList = referralMapper.selectList(new LambdaQueryWrapper<ReferralApply>()
            .eq(ReferralApply::getStatus, ReferralApply.STATUS_PAID)
            .ge(ReferralApply::getPaymentTime, start)
            .lt(ReferralApply::getPaymentTime, end)
            .orderByDesc(ReferralApply::getPaymentTime));

        LedgerCheckSummaryVO vo = new LedgerCheckSummaryVO();
        vo.setPeriod(period);
        fillCorp(vo.getCorp(), corpList);
        fillCcb(vo.getCcb(), ccbList);
        fillDocs(vo.getReimburse(), "REIMBURSE", reimburseList, corpList, ccbList);
        fillDocs(vo.getReferral(), "REFERRAL", referralList, corpList, ccbList);
        vo.setMissingBankCount(vo.getReimburse().getMissingBankCount() + vo.getReferral().getMissingBankCount());
        return vo;
    }

    private void fillCorp(LedgerCheckSummaryVO.Corp corp, List<BankCorpStatement> rows) {
        for (BankCorpStatement st : rows) {
            corp.setTotalCount(corp.getTotalCount() + 1);
            corp.setIncomeAmount(corp.getIncomeAmount().add(nz(st.getIncomeAmount())));
            corp.setExpenseAmount(corp.getExpenseAmount().add(nz(st.getExpenseAmount())));
            if (BankCorpStatement.MATCH_MATCHED.equals(st.getMatchStatus())) {
                corp.setMatchedCount(corp.getMatchedCount() + 1);
            } else if (BankCorpStatement.MATCH_UNMATCHED.equals(st.getMatchStatus())) {
                corp.setUnmatchedCount(corp.getUnmatchedCount() + 1);
                corp.setUnmatchedAmount(corp.getUnmatchedAmount().add(nz(st.getExpenseAmount())));
            }
            corp.getRows().add(bankRow(st.getId(), st.getStatementNo(), st.getTransactionTime(),
                st.getSummary(), st.getCounterpartyName(), st.getIncomeAmount(), st.getExpenseAmount(),
                "CORP", false, st.getMatchStatus(), st.getMatchBizType(), st.getMatchBizId(), null));
        }
    }

    private void fillCcb(LedgerCheckSummaryVO.Ccb ccb, List<BankCcbStatement> rows) {
        for (BankCcbStatement st : rows) {
            ccb.setTotalCount(ccb.getTotalCount() + 1);
            ccb.setIncomeAmount(ccb.getIncomeAmount().add(nz(st.getIncomeAmount())));
            ccb.setExpenseAmount(ccb.getExpenseAmount().add(nz(st.getExpenseAmount())));
            if (Boolean.TRUE.equals(st.getFeeFlag())) {
                ccb.setFeeCount(ccb.getFeeCount() + 1);
                ccb.setFeeAmount(ccb.getFeeAmount().add(nz(st.getExpenseAmount())));
            }
            if (BankCcbStatement.MATCH_MATCHED.equals(st.getMatchStatus())) {
                ccb.setMatchedCount(ccb.getMatchedCount() + 1);
            } else if (BankCcbStatement.MATCH_UNMATCHED.equals(st.getMatchStatus())) {
                ccb.setUnmatchedCount(ccb.getUnmatchedCount() + 1);
                ccb.setUnmatchedAmount(ccb.getUnmatchedAmount().add(nz(st.getExpenseAmount())));
            }
            ccb.getRows().add(bankRow(st.getId(), st.getSerialNo(), st.getTransactionTime(),
                st.getSummary(), st.getCounterpartyName(), st.getIncomeAmount(), st.getExpenseAmount(),
                "CCB", Boolean.TRUE.equals(st.getFeeFlag()), st.getMatchStatus(),
                st.getMatchBizType(), st.getMatchBizId(), null));
        }
    }

    private void fillDocs(LedgerCheckSummaryVO.PaidDoc target, String bizType, List<?> docs,
                          List<BankCorpStatement> corpList, List<BankCcbStatement> ccbList) {
        for (Object item : docs) {
            LedgerCheckSummaryVO.DocRow row = new LedgerCheckSummaryVO.DocRow();
            row.setBizType(bizType);
            BigDecimal amount;
            Long id;
            LocalDateTime paymentTime;
            String accountType;
            String serialNo;
            if (item instanceof ReimburseApply apply) {
                id = apply.getId();
                row.setDocNo(apply.getApplyNo());
                amount = apply.getTotalAmount();
                paymentTime = apply.getPaymentTime();
                accountType = apply.getPaymentAccountType();
                serialNo = apply.getTransactionSerialNo();
            } else {
                ReferralApply apply = (ReferralApply) item;
                id = apply.getId();
                row.setDocNo(apply.getApplyNo());
                amount = apply.getTotalAmount();
                paymentTime = apply.getPaymentTime();
                accountType = apply.getPaymentAccountType();
                serialNo = apply.getTransactionSerialNo();
            }
            row.setId(id);
            row.setAmount(nz(amount));
            row.setPaymentTime(paymentTime);
            row.setPaymentAccountType(accountType);
            row.setTransactionSerialNo(serialNo);
            boolean matched = isDocMatched(bizType, id, accountType, serialNo, corpList, ccbList);
            row.setBankMatched(matched);
            if (matched) {
                target.setMatchedBankCount(target.getMatchedBankCount() + 1);
            } else {
                target.setMissingBankCount(target.getMissingBankCount() + 1);
            }
            target.setCount(target.getCount() + 1);
            target.setAmount(target.getAmount().add(nz(amount)));
            target.getRows().add(row);
        }
    }

    private boolean isDocMatched(String bizType, Long bizId, String accountType, String serialNo,
                                 List<BankCorpStatement> corpList, List<BankCcbStatement> ccbList) {
        if (ReimburseApply.PAY_ACCOUNT_CORP.equals(accountType)
            || ReferralApply.PAY_ACCOUNT_CORP.equals(accountType)) {
            if (StringUtils.isBlank(serialNo)) {
                return false;
            }
            return corpList.stream().anyMatch(st -> serialNo.equals(st.getStatementNo())
                && (st.getMatchBizId() == null || st.getMatchBizId().equals(bizId)));
        }
        return ccbList.stream().anyMatch(st -> bizType.equals(st.getMatchBizType())
            && bizId.equals(st.getMatchBizId()));
    }

    private LedgerCheckSummaryVO.BankRow bankRow(Long id, String serialNo, LocalDateTime time, String summary,
                                                 String counterparty, BigDecimal income, BigDecimal expense,
                                                 String accountType, Boolean feeFlag, String matchStatus,
                                                 String matchBizType, Long matchBizId, Boolean amountMatched) {
        LedgerCheckSummaryVO.BankRow row = new LedgerCheckSummaryVO.BankRow();
        row.setId(id);
        row.setSerialNo(serialNo);
        row.setTransactionTime(time);
        row.setSummary(summary);
        row.setCounterpartyName(counterparty);
        row.setIncomeAmount(nz(income));
        row.setExpenseAmount(nz(expense));
        row.setPayAccountType(accountType);
        row.setFeeFlag(feeFlag);
        row.setMatchStatus(matchStatus);
        row.setMatchBizType(matchBizType);
        row.setMatchBizId(matchBizId);
        row.setAmountMatched(amountMatched);
        return row;
    }

    // ==================== F-030 自动匹配 ====================

    /**
     * 对公流水自动复核：按交易流水号 + 金额匹配已转账报销/推荐奖。
     * @return 本次自动匹配成功的流水行数
     */
    @Transactional(rollbackFor = Exception.class)
    public int autoMatchCorp(String period) {
        YearMonth ym = LedgerEntryService.parsePeriod(period);
        LocalDateTime start = ym.atDay(1).atStartOfDay();
        LocalDateTime end = ym.plusMonths(1).atDay(1).atStartOfDay();

        List<BankCorpStatement> corpList = corpMapper.selectList(new LambdaQueryWrapper<BankCorpStatement>()
            .eq(BankCorpStatement::getPeriod, period)
            .eq(BankCorpStatement::getMatchStatus, BankCorpStatement.MATCH_UNMATCHED));
        Map<String, ReimburseApply> reimburseBySerial = new HashMap<>();
        for (ReimburseApply apply : reimburseMapper.selectList(new LambdaQueryWrapper<ReimburseApply>()
            .eq(ReimburseApply::getStatus, ReimburseApply.STATUS_PAID)
            .eq(ReimburseApply::getPaymentAccountType, ReimburseApply.PAY_ACCOUNT_CORP)
            .ge(ReimburseApply::getPaymentTime, start)
            .lt(ReimburseApply::getPaymentTime, end))) {
            if (StringUtils.isNotBlank(apply.getTransactionSerialNo())) {
                reimburseBySerial.putIfAbsent(apply.getTransactionSerialNo().trim(), apply);
            }
        }
        Map<String, ReferralApply> referralBySerial = new HashMap<>();
        for (ReferralApply apply : referralMapper.selectList(new LambdaQueryWrapper<ReferralApply>()
            .eq(ReferralApply::getStatus, ReferralApply.STATUS_PAID)
            .eq(ReferralApply::getPaymentAccountType, ReferralApply.PAY_ACCOUNT_CORP)
            .ge(ReferralApply::getPaymentTime, start)
            .lt(ReferralApply::getPaymentTime, end))) {
            if (StringUtils.isNotBlank(apply.getTransactionSerialNo())) {
                referralBySerial.putIfAbsent(apply.getTransactionSerialNo().trim(), apply);
            }
        }

        int matched = 0;
        for (BankCorpStatement st : corpList) {
            String serialNo = StringUtils.trimToNull(st.getStatementNo());
            if (serialNo == null) {
                continue;
            }
            ReimburseApply reimburse = reimburseBySerial.get(serialNo);
            if (reimburse != null && amountEquals(st.getExpenseAmount(), reimburse.getTotalAmount())) {
                corpMapper.markMatchedBySerialAndBiz(serialNo, "REIMBURSE", reimburse.getId(), LocalDateTime.now());
                matched++;
                continue;
            }
            ReferralApply referral = referralBySerial.get(serialNo);
            if (referral != null && amountEquals(st.getExpenseAmount(), referral.getTotalAmount())) {
                corpMapper.markMatchedBySerialAndBiz(serialNo, "REFERRAL", referral.getId(), LocalDateTime.now());
                matched++;
            }
        }
        log.info("[收支复核] 对公流水自动匹配：period={}, 成功 {} 行", period, matched);
        return matched;
    }

    /** 建行流水人工匹配候选：同月份、金额一致、已转账且付款账户为建行私卡的业务单据 */
    public List<LedgerCheckSummaryVO.DocRow> ccbCandidates(Long statementId) {
        BankCcbStatement statement = ccbMapper.selectById(statementId);
        if (statement == null) {
            throw new ServiceException("建行流水不存在");
        }
        YearMonth ym = resolvePeriod(statement);
        LocalDateTime start = ym.atDay(1).atStartOfDay();
        LocalDateTime end = ym.plusMonths(1).atDay(1).atStartOfDay();
        List<LedgerCheckSummaryVO.DocRow> result = new ArrayList<>();
        for (ReimburseApply apply : reimburseMapper.selectList(new LambdaQueryWrapper<ReimburseApply>()
            .eq(ReimburseApply::getStatus, ReimburseApply.STATUS_PAID)
            .eq(ReimburseApply::getPaymentAccountType, ReimburseApply.PAY_ACCOUNT_CCB)
            .ge(ReimburseApply::getPaymentTime, start)
            .lt(ReimburseApply::getPaymentTime, end))) {
            if (amountEquals(statement.getExpenseAmount(), apply.getTotalAmount())) {
                result.add(docRow("REIMBURSE", apply.getId(), apply.getApplyNo(), apply.getTotalAmount(),
                    apply.getPaymentTime(), apply.getTransactionSerialNo()));
            }
        }
        for (ReferralApply apply : referralMapper.selectList(new LambdaQueryWrapper<ReferralApply>()
            .eq(ReferralApply::getStatus, ReferralApply.STATUS_PAID)
            .eq(ReferralApply::getPaymentAccountType, ReferralApply.PAY_ACCOUNT_CCB)
            .ge(ReferralApply::getPaymentTime, start)
            .lt(ReferralApply::getPaymentTime, end))) {
            if (amountEquals(statement.getExpenseAmount(), apply.getTotalAmount())) {
                result.add(docRow("REFERRAL", apply.getId(), apply.getApplyNo(), apply.getTotalAmount(),
                    apply.getPaymentTime(), apply.getTransactionSerialNo()));
            }
        }
        result.sort(Comparator.comparing(LedgerCheckSummaryVO.DocRow::getPaymentTime,
            Comparator.nullsLast(Comparator.reverseOrder())));
        return result;
    }

    /** 建行流水人工匹配（F-030） */
    @Transactional(rollbackFor = Exception.class)
    public void manualMatchCcb(CcbMatchBo bo) {
        BankCcbStatement statement = ccbMapper.selectById(bo.getStatementId());
        if (statement == null) {
            throw new ServiceException("建行流水不存在");
        }
        if (!BankCcbStatement.MATCH_UNMATCHED.equals(statement.getMatchStatus())) {
            throw new ServiceException("该建行流水已匹配或已忽略");
        }
        String bizType = bo.getBizType();
        BigDecimal amount;
        if ("REIMBURSE".equals(bizType)) {
            ReimburseApply apply = reimburseMapper.selectById(bo.getBizId());
            if (apply == null || !ReimburseApply.STATUS_PAID.equals(apply.getStatus())) {
                throw new ServiceException("报销单不存在或未转账");
            }
            if (!ReimburseApply.PAY_ACCOUNT_CCB.equals(apply.getPaymentAccountType())) {
                throw new ServiceException("报销单付款账户不是建行私卡");
            }
            amount = apply.getTotalAmount();
        } else if ("REFERRAL".equals(bizType)) {
            ReferralApply apply = referralMapper.selectById(bo.getBizId());
            if (apply == null || !ReferralApply.STATUS_PAID.equals(apply.getStatus())) {
                throw new ServiceException("推荐奖单不存在或未转账");
            }
            if (!ReferralApply.PAY_ACCOUNT_CCB.equals(apply.getPaymentAccountType())) {
                throw new ServiceException("推荐奖单付款账户不是建行私卡");
            }
            amount = apply.getTotalAmount();
        } else {
            throw new ServiceException("业务类型不正确");
        }
        if (!amountEquals(statement.getExpenseAmount(), amount)) {
            throw new ServiceException("流水金额与业务单据金额不一致，无法匹配");
        }
        statement.setMatchStatus(BankCcbStatement.MATCH_MATCHED);
        statement.setMatchBizType(bizType);
        statement.setMatchBizId(bo.getBizId());
        statement.setMatchTime(LocalDateTime.now());
        statement.setUpdateTime(LocalDateTime.now());
        ccbMapper.updateById(statement);
        log.info("[收支复核] 建行流水人工匹配：serialNo={}, bizType={}, bizId={}",
            statement.getSerialNo(), bizType, bo.getBizId());
    }

    // ==================== F-032 核对单与审核流 ====================

    public PageResult<LedgerCheckVO> list(LedgerCheckQuery query, PageQuery pageQuery) {
        LambdaQueryWrapper<LedgerCheck> wrapper = new LambdaQueryWrapper<>();
        if (query != null) {
            wrapper.eq(StringUtils.isNotBlank(query.getPeriod()), LedgerCheck::getPeriod, query.getPeriod());
            wrapper.eq(StringUtils.isNotBlank(query.getStatus()), LedgerCheck::getStatus, query.getStatus());
        }
        wrapper.orderByDesc(LedgerCheck::getPeriod).orderByDesc(LedgerCheck::getCreateTime);
        Page<LedgerCheck> page = checkMapper.selectPage(pageQuery.build(), wrapper);
        return PageResult.build(toVOList(page.getRecords()), page.getTotal());
    }

    /** 生成或刷新指定月份的核对单（草稿/驳回状态可刷新） */
    @Transactional(rollbackFor = Exception.class)
    public Long createOrRefresh(String period, Long userId) {
        LedgerEntryService.parsePeriod(period);
        LedgerCheck check = checkMapper.selectOne(new LambdaQueryWrapper<LedgerCheck>()
            .eq(LedgerCheck::getPeriod, period).last("limit 1"));
        if (check == null) {
            check = new LedgerCheck();
            check.setCheckNo(CHECK_NO_PREFIX + period.replace("-", ""));
            check.setPeriod(period);
            check.setStatus(LedgerCheck.STATUS_DRAFT);
            check.setCreateTime(LocalDateTime.now());
            applySummary(check, summary(period));
            check.setUpdateTime(LocalDateTime.now());
            checkMapper.insert(check);
            log.info("[收支核对] 生成核对单：period={}, checkNo={}, operatorId={}",
                period, check.getCheckNo(), userId);
            return check.getId();
        }
        if (!LedgerCheck.STATUS_DRAFT.equals(check.getStatus())
            && !LedgerCheck.STATUS_REJECTED.equals(check.getStatus())) {
            throw new ServiceException("该月份核对单已提交或已审核，不能重新生成");
        }
        check.setStatus(LedgerCheck.STATUS_DRAFT);
        applySummary(check, summary(period));
        check.setUpdateTime(LocalDateTime.now());
        checkMapper.updateById(check);
        log.info("[收支核对] 刷新核对单：period={}, checkNo={}, operatorId={}",
            period, check.getCheckNo(), userId);
        return check.getId();
    }

    /** 收支核对单详情 */
    public LedgerCheckVO detail(Long id) {
        return toVOList(List.of(requireCheck(id))).get(0);
    }

    /** 出纳核对完成并提交总监（进入工作流：出纳提交 → 总监审核） */
    @Transactional(rollbackFor = Exception.class)
    public void submit(Long id, Long userId) {
        LedgerCheck check = requireCheck(id);
        if (!LedgerCheck.STATUS_DRAFT.equals(check.getStatus())
            && !LedgerCheck.STATUS_REJECTED.equals(check.getStatus())) {
            throw new ServiceException("仅草稿或已驳回的核对单可提交");
        }
        applySummary(check, summary(check.getPeriod()));
        check.setStatus(LedgerCheck.STATUS_SUBMITTED);
        check.setSubmitterId(userId);
        check.setSubmitTime(LocalDateTime.now());
        check.setAuditorId(null);
        check.setAuditTime(null);
        check.setAuditRemark(null);
        check.setUpdateTime(LocalDateTime.now());
        checkMapper.updateById(check);
        startApproval(check);
        log.info("[收支核对] 出纳提交：checkNo={}, period={}, operatorId={}",
            check.getCheckNo(), check.getPeriod(), userId);
    }

    /** 发起（或驳回后重新发起）总监审核工作流。 */
    private void startApproval(LedgerCheck check) {
        String current = approvalPort.currentNodeCode(BizType.LEDGER_CHECK, check.getId());
        if (current == null) {
            ApprovalStartCmd cmd = ApprovalStartCmd.of(
                check.getCheckNo(), "收支核对｜" + check.getCheckNo());
            boolean started;
            try {
                started = approvalPort.startAndCompleteFirst(BizType.LEDGER_CHECK, check.getId(), cmd);
            } catch (Exception e) {
                log.error("[收支核对] 审批流程发起异常：checkId={}", check.getId(), e);
                throw new ServiceException("核对单审批流程发起失败：{}", e.getMessage());
            }
            if (!started) {
                throw new ServiceException("核对单审批流程发起失败");
            }
            return;
        }
        if (NODE_APPLICANT.equals(current)) {
            boolean completed = approvalPort.completeAsSys(
                BizType.LEDGER_CHECK, check.getId(), ApprovalAction.PASS, "出纳重新提交");
            if (!completed) {
                throw new ServiceException("核对单重新提交失败，请稍后重试");
            }
            return;
        }
        throw new ServiceException("核对单存在进行中的审批，无法重复提交");
    }

    /** 工作流回调：总监审核通过补齐成本，驳回恢复为已驳回。 */
    @Transactional(rollbackFor = Exception.class)
    public void handleWorkflowEvent(Long id, String status, String handler, String message) {
        LedgerCheck check = requireCheck(id);
        if (WF_FINISH.equals(status)) {
            if (LedgerCheck.STATUS_APPROVED.equals(check.getStatus())) {
                return;
            }
            if (!LedgerCheck.STATUS_SUBMITTED.equals(check.getStatus())) {
                log.warn("[收支核对] 非审批中状态收到 finish，跳过：checkNo={}, status={}",
                    check.getCheckNo(), check.getStatus());
                return;
            }
            check.setStatus(LedgerCheck.STATUS_APPROVED);
            check.setAuditorId(parseUserId(handler));
            check.setAuditTime(LocalDateTime.now());
            if (StringUtils.isNotBlank(message)) {
                check.setAuditRemark(limit(message, 500));
            }
            check.setUpdateTime(LocalDateTime.now());
            checkMapper.updateById(check);
            ensureReimburseCosts(check.getPeriod());
            log.info("[收支核对] 总监审核通过：checkNo={}, period={}", check.getCheckNo(), check.getPeriod());
            return;
        }
        if (isRejectStatus(status)) {
            if (!LedgerCheck.STATUS_SUBMITTED.equals(check.getStatus())) {
                return;
            }
            check.setStatus(LedgerCheck.STATUS_REJECTED);
            check.setAuditorId(parseUserId(handler));
            check.setAuditTime(LocalDateTime.now());
            if (StringUtils.isNotBlank(message)) {
                check.setAuditRemark(limit(message, 500));
            }
            check.setUpdateTime(LocalDateTime.now());
            checkMapper.updateById(check);
            log.info("[收支核对] 总监审核驳回：checkNo={}, wfStatus={}", check.getCheckNo(), status);
        }
    }

    /**
     * 审核通过后汇总报销成本到部门收支表（幂等：已落账的跳过，避免重复计入）。
     */
    private void ensureReimburseCosts(String period) {
        YearMonth ym = LedgerEntryService.parsePeriod(period);
        LocalDateTime start = ym.atDay(1).atStartOfDay();
        LocalDateTime end = ym.plusMonths(1).atDay(1).atStartOfDay();
        List<ReimburseApply> applies = reimburseMapper.selectList(new LambdaQueryWrapper<ReimburseApply>()
            .eq(ReimburseApply::getStatus, ReimburseApply.STATUS_PAID)
            .ge(ReimburseApply::getPaymentTime, start)
            .lt(ReimburseApply::getPaymentTime, end));
        int posted = 0;
        for (ReimburseApply apply : applies) {
            if (!reimburseLedgerService.isCostPosted(apply.getApplyNo())) {
                reimburseLedgerService.syncCost(apply);
                posted++;
            }
        }
        List<ReferralApply> referrals = referralMapper.selectList(new LambdaQueryWrapper<ReferralApply>()
            .eq(ReferralApply::getStatus, ReferralApply.STATUS_PAID)
            .ge(ReferralApply::getPaymentTime, start)
            .lt(ReferralApply::getPaymentTime, end));
        for (ReferralApply apply : referrals) {
            referralLedgerService.syncExpense(apply);
        }
        log.info("[收支核对] 审核通过汇总：period={}, 补齐报销 {} 笔, 推荐奖 {} 笔",
            period, posted, referrals.size());
    }

    private void applySummary(LedgerCheck check, LedgerCheckSummaryVO s) {
        check.setCorpIncome(s.getCorp().getIncomeAmount());
        check.setCorpExpense(s.getCorp().getExpenseAmount());
        check.setCorpMatchedCount(s.getCorp().getMatchedCount());
        check.setCorpUnmatchedCount(s.getCorp().getUnmatchedCount());
        check.setCorpUnmatchedAmount(s.getCorp().getUnmatchedAmount());
        check.setCcbIncome(s.getCcb().getIncomeAmount());
        check.setCcbExpense(s.getCcb().getExpenseAmount());
        check.setCcbMatchedCount(s.getCcb().getMatchedCount());
        check.setCcbUnmatchedCount(s.getCcb().getUnmatchedCount());
        check.setCcbUnmatchedAmount(s.getCcb().getUnmatchedAmount());
        check.setCcbFeeAmount(s.getCcb().getFeeAmount());
        check.setReimburseCount(s.getReimburse().getCount());
        check.setReimburseAmount(s.getReimburse().getAmount());
        check.setReferralCount(s.getReferral().getCount());
        check.setReferralAmount(s.getReferral().getAmount());
        check.setMissingBankCount(s.getMissingBankCount());
    }

    private List<LedgerCheckVO> toVOList(List<LedgerCheck> records) {
        if (records == null || records.isEmpty()) {
            return List.of();
        }
        Set<Long> userIds = new HashSet<>();
        for (LedgerCheck check : records) {
            if (check.getSubmitterId() != null) {
                userIds.add(check.getSubmitterId());
            }
            if (check.getAuditorId() != null) {
                userIds.add(check.getAuditorId());
            }
        }
        Map<Long, String> names = new HashMap<>();
        if (!userIds.isEmpty()) {
            for (UserNameDTO dto : checkMapper.selectUserNames(new ArrayList<>(userIds))) {
                names.put(dto.getUserId(), dto.getNickName());
            }
        }
        List<LedgerCheckVO> result = new ArrayList<>(records.size());
        for (LedgerCheck check : records) {
            LedgerCheckVO vo = new LedgerCheckVO();
            BeanUtils.copyProperties(check, vo);
            vo.setSubmitterName(names.get(check.getSubmitterId()));
            vo.setAuditorName(names.get(check.getAuditorId()));
            result.add(vo);
        }
        return result;
    }

    private LedgerCheck requireCheck(Long id) {
        LedgerCheck check = checkMapper.selectById(id);
        if (check == null) {
            throw new ServiceException("收支核对单不存在");
        }
        return check;
    }

    private boolean isRejectStatus(String status) {
        return WF_BACK.equals(status) || WF_INVALID.equals(status)
            || WF_TERMINATION.equals(status) || WF_CANCEL.equals(status);
    }

    private Long parseUserId(String handler) {
        if (StringUtils.isBlank(handler)) {
            return null;
        }
        try {
            return Long.valueOf(handler.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String limit(String text, int max) {
        if (text == null) {
            return null;
        }
        String trimmed = text.trim();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }

    private YearMonth resolvePeriod(BankCcbStatement statement) {
        if (StringUtils.isNotBlank(statement.getPeriod())) {
            return LedgerEntryService.parsePeriod(statement.getPeriod());
        }
        LocalDateTime time = statement.getTransactionTime();
        if (time == null && statement.getBookDate() != null) {
            time = statement.getBookDate().atStartOfDay();
        }
        if (time == null) {
            throw new ServiceException("流水缺少交易时间，无法匹配");
        }
        return YearMonth.from(time);
    }

    private LedgerCheckSummaryVO.DocRow docRow(String bizType, Long id, String docNo, BigDecimal amount,
                                               LocalDateTime paymentTime, String serialNo) {
        LedgerCheckSummaryVO.DocRow row = new LedgerCheckSummaryVO.DocRow();
        row.setBizType(bizType);
        row.setId(id);
        row.setDocNo(docNo);
        row.setAmount(nz(amount));
        row.setPaymentTime(paymentTime);
        row.setPaymentAccountType("CCB");
        row.setTransactionSerialNo(serialNo);
        row.setBankMatched(false);
        return row;
    }

    private boolean amountEquals(BigDecimal a, BigDecimal b) {
        return nz(a).subtract(nz(b)).abs().compareTo(new BigDecimal("0.01")) < 0;
    }

    private BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
