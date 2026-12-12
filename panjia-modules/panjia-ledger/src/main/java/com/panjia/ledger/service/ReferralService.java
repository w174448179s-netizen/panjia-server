package com.panjia.ledger.service;

import cn.hutool.core.util.RandomUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.panjia.common.datascope.PanjiaDataScopeResult;
import com.panjia.contracts.constant.BizType;
import com.panjia.contracts.dto.PerformanceFactSummaryDTO;
import com.panjia.contracts.port.ApprovalAction;
import com.panjia.contracts.port.ApprovalPort;
import com.panjia.contracts.port.ApprovalStartCmd;
import com.panjia.contracts.port.CommissionPerformanceQueryPort;
import com.panjia.contracts.port.CommissionQueryPort;
import com.panjia.ledger.domain.LedgerPayAccount;
import com.panjia.ledger.domain.ReferralApply;
import com.panjia.ledger.dto.DeptRowDTO;
import com.panjia.ledger.dto.MatchedBankRefVO;
import com.panjia.ledger.dto.MyPayeeCardVO;
import com.panjia.ledger.dto.ReimbursePayAccountVO;
import com.panjia.ledger.dto.ReferralApplyVO;
import com.panjia.ledger.dto.ReferralContractCheckVO;
import com.panjia.ledger.dto.ReferralCreateBo;
import com.panjia.ledger.dto.ReferralPaidBo;
import com.panjia.ledger.dto.ReferralQuery;
import com.panjia.ledger.dto.ReferralReceiptBo;
import com.panjia.ledger.dto.ReferralVoidBo;
import com.panjia.ledger.mapper.BankCcbStatementMapper;
import com.panjia.ledger.mapper.BankCorpStatementMapper;
import com.panjia.ledger.mapper.EmployeeBankMapper;
import com.panjia.ledger.mapper.LedgerEntryMapper;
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
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 老客户推荐奖服务（F-020 发起 / F-021 作废）。
 * <p>流程：发起（合同须在新签业绩中，或补录新签业绩）→ 总监审核 →
 * 出纳转账附图并确认 → 同步部门收支（不计入成本 BR-003）→
 * 转给店长的由店长上传转账记录。作废需总监再次审核。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReferralService {

    private static final String APPLY_NO_PREFIX = "TJ";
    private static final DateTimeFormatter APPLY_NO_DATE = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final String FACT_TYPE_EXPECT = "PERF_EXPECT";

    private static final String WF_FINISH = "finish";
    private static final String WF_BACK = "back";
    private static final String WF_INVALID = "invalid";
    private static final String WF_TERMINATION = "termination";
    private static final String WF_CANCEL = "cancel";

    /** 支付节点（系统等待节点，总监审核通过后停留于此，节点到达后自动进入出纳转账） */
    private static final String NODE_PAY_NODE = "rfa_paynode";
    /** 出纳转账工作流节点 */
    private static final String NODE_CASHIER = "rfa_cashier";

    private final ReferralApplyMapper applyMapper;
    private final EmployeeBankMapper employeeBankMapper;
    private final LedgerEntryMapper ledgerEntryMapper;
    private final BankCorpStatementMapper bankCorpStatementMapper;
    private final BankCcbStatementMapper bankCcbStatementMapper;
    private final CommissionPerformanceQueryPort performanceQueryPort;
    private final CommissionQueryPort commissionQueryPort;
    private final ReferralLedgerService referralLedgerService;
    private final LedgerPayAccountService payAccountService;
    private final ApprovalPort approvalPort;

    // ==================== 列表 / 详情 ====================

    public PageResult<ReferralApplyVO> list(ReferralQuery query, PageQuery pageQuery,
                                            PanjiaDataScopeResult scope, Long userId) {
        LambdaQueryWrapper<ReferralApply> wrapper = new LambdaQueryWrapper<>();
        if (query != null) {
            wrapper.eq(StringUtils.isNotBlank(query.getStatus()), ReferralApply::getStatus, query.getStatus());
            wrapper.eq(query.getDeptId() != null, ReferralApply::getDeptId, query.getDeptId());
            if (StringUtils.isNotBlank(query.getMonth())) {
                YearMonth ym;
                try {
                    ym = YearMonth.parse(query.getMonth());
                } catch (Exception e) {
                    throw new ServiceException("月份格式不正确，应为 yyyy-MM");
                }
                wrapper.ge(ReferralApply::getCreateTime, ym.atDay(1).atStartOfDay())
                    .lt(ReferralApply::getCreateTime, ym.plusMonths(1).atDay(1).atStartOfDay());
            }
            if (StringUtils.isNotBlank(query.getKeyword())) {
                String kw = query.getKeyword().trim();
                wrapper.and(w -> w.like(ReferralApply::getApplyNo, kw)
                    .or().like(ReferralApply::getContractNo, kw)
                    .or().like(ReferralApply::getPayeeName, kw)
                    .or().like(ReferralApply::getTransactionSerialNo, kw));
            }
        }
        if (scope != null) {
            if (scope.isSelfOnly()) {
                wrapper.eq(ReferralApply::getApplicantId, userId);
            } else if (!scope.isUnrestricted()) {
                Set<Long> allowed = scope.getDeptIds();
                if (allowed == null || allowed.isEmpty()) {
                    return PageResult.build(List.of(), 0L);
                }
                if (query != null && query.getDeptId() != null && !allowed.contains(query.getDeptId())) {
                    return PageResult.build(List.of(), 0L);
                }
                wrapper.in(ReferralApply::getDeptId, allowed);
            }
        }
        wrapper.orderByDesc(ReferralApply::getCreateTime);
        Page<ReferralApply> page = applyMapper.selectPage(pageQuery.build(), wrapper);
        return PageResult.build(toVOList(page.getRecords(), false), page.getTotal());
    }

    public ReferralApplyVO detail(Long id) {
        ReferralApply apply = requireApply(id);
        ReferralApplyVO vo = toVOList(List.of(apply), true).get(0);
        vo.setMatchedBanks(loadMatchedBanks(id));
        ReferralContractCheckVO contract = checkContract(apply.getContractNo());
        vo.setContractMatched(contract.getExists());
        vo.setContractAmount(contract.getAmount());
        vo.setContractDeptName(contract.getDeptName());
        vo.setContractSignDate(contract.getSignDate());
        return vo;
    }

    /** 合同号新签业绩校验：未命中时前端要求补录新签业绩信息。 */
    public ReferralContractCheckVO checkContract(String contractNo) {
        ReferralContractCheckVO vo = new ReferralContractCheckVO();
        vo.setExists(false);
        if (StringUtils.isBlank(contractNo)) {
            return vo;
        }
        String normalized = contractNo.trim();
        vo.setContractNo(normalized);
        List<PerformanceFactSummaryDTO> facts = performanceQueryPort
            .findActiveByBizKeys(List.of(normalized), FACT_TYPE_EXPECT);
        if (facts == null || facts.isEmpty()) {
            return vo;
        }
        vo.setExists(true);
        BigDecimal amount = facts.stream()
            .map(PerformanceFactSummaryDTO::getAmount)
            .filter(Objects::nonNull)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
        vo.setAmount(amount);
        PerformanceFactSummaryDTO first = facts.get(0);
        vo.setDeptId(first.getDeptId());
        Map<Long, String> deptNames = deptNameMap();
        vo.setDeptName(first.getDeptId() == null ? null
            : deptNames.getOrDefault(first.getDeptId(), String.valueOf(first.getDeptId())));
        LocalDate signDate = facts.stream()
            .map(PerformanceFactSummaryDTO::getBusinessDate)
            .filter(Objects::nonNull)
            .map(LocalDateTime::toLocalDate)
            .min(LocalDate::compareTo)
            .orElse(null);
        vo.setSignDate(signDate);
        return vo;
    }

    // ==================== 发起 / 撤回 ====================

    /** 本人收款账户（花名册工资卡），未维护返回 null。 */
    public MyPayeeCardVO myPayeeCard(Long userId) {
        return employeeBankMapper.selectMyCard(userId);
    }

    @Transactional(rollbackFor = Exception.class)
    public Long create(ReferralCreateBo bo, Long userId, Long deptId) {
        if (deptId == null) {
            throw new ServiceException("当前账号未归属门店，无法发起老客户推荐奖");
        }
        String contractNo = StringUtils.trimToNull(bo.getContractNo());
        if (contractNo == null) {
            throw new ServiceException("请填写合同号");
        }
        BigDecimal totalAmount = bo.getTotalAmount() == null ? BigDecimal.ZERO
            : bo.getTotalAmount().setScale(2, RoundingMode.HALF_UP);
        if (totalAmount.signum() <= 0) {
            throw new ServiceException("支出总金额必须大于 0");
        }
        String receiverType = bo.getReceiverType();
        if (!ReferralApply.RECEIVER_STORE_MANAGER.equals(receiverType)
            && !ReferralApply.RECEIVER_OTHER.equals(receiverType)) {
            throw new ServiceException("收款对象不正确");
        }
        String nodeType = bo.getPaymentNodeType();
        if (!ReferralApply.NODE_TIME.equals(nodeType)
            && !ReferralApply.NODE_COMMISSION.equals(nodeType)) {
            throw new ServiceException("请选择支付节点");
        }
        if (ReferralApply.NODE_TIME.equals(nodeType) && bo.getPaymentNodeTime() == null) {
            throw new ServiceException("请选择具体支付时间");
        }
        String payeeName = StringUtils.trimToNull(bo.getPayeeName());
        String payeeAccountNo = StringUtils.trimToNull(bo.getPayeeAccountNo());
        if (payeeName == null) {
            throw new ServiceException("请填写收款方户名");
        }
        if (payeeAccountNo == null) {
            throw new ServiceException("请填写收款方账号");
        }

        // A. 合同号：系统无新签业绩时，必须先补录新签业绩信息
        ReferralContractCheckVO contract = checkContract(contractNo);
        BigDecimal newSignAmount = null;
        LocalDate newSignDate = null;
        Long newSignDeptId = null;
        if (!Boolean.TRUE.equals(contract.getExists())) {
            newSignAmount = bo.getNewSignAmount();
            newSignDate = bo.getNewSignDate();
            newSignDeptId = bo.getNewSignDeptId();
            if (newSignAmount == null || newSignAmount.signum() <= 0
                || newSignDate == null || newSignDeptId == null) {
                throw new ServiceException("系统未查询到该合同的新签业绩，请先录入新签业绩信息后再推送总监");
            }
            newSignAmount = newSignAmount.setScale(2, RoundingMode.HALF_UP);
            assertLeafDepts(List.of(newSignDeptId));
        }

        String deptName = deptNameMap().getOrDefault(deptId, String.valueOf(deptId));
        ReferralApply apply = new ReferralApply();
        apply.setApplyNo(APPLY_NO_PREFIX + LocalDateTime.now().format(APPLY_NO_DATE)
            + RandomUtil.randomNumbers(6));
        apply.setApplicantId(userId);
        apply.setDeptId(deptId);
        apply.setContractNo(contractNo);
        apply.setTotalAmount(totalAmount);
        apply.setPayeeName(payeeName);
        apply.setPayeeAccountNo(payeeAccountNo);
        apply.setPayeeBank(StringUtils.trimToNull(bo.getPayeeBank()));
        apply.setReceiverType(receiverType);
        apply.setPaymentNodeType(nodeType);
        apply.setPaymentNodeTime(ReferralApply.NODE_TIME.equals(nodeType) ? bo.getPaymentNodeTime() : null);
        apply.setNewSignAmount(newSignAmount);
        apply.setNewSignDate(newSignDate);
        apply.setNewSignDeptId(newSignDeptId);
        apply.setStatus(ReferralApply.STATUS_SUBMITTED);
        apply.setRemark(StringUtils.trimToNull(bo.getRemark()));
        apply.setCreateTime(LocalDateTime.now());
        apply.setUpdateTime(LocalDateTime.now());
        applyMapper.insert(apply);

        ApprovalStartCmd cmd = ApprovalStartCmd.of(apply.getApplyNo(),
            "老客户推荐奖｜" + deptName + " · " + apply.getTotalAmount().toPlainString() + " 元");
        boolean started;
        try {
            started = approvalPort.startAndCompleteFirst(BizType.REFERRAL, apply.getId(), cmd);
        } catch (Exception e) {
            log.error("[推荐奖] 审批流程发起异常：applyId={}", apply.getId(), e);
            throw new ServiceException("老客户推荐奖审批流程发起失败：{}", e.getMessage());
        }
        if (!started) {
            throw new ServiceException("老客户推荐奖审批流程发起失败");
        }
        try {
            Long instanceId = approvalPort.instanceId(BizType.REFERRAL, apply.getId());
            if (instanceId != null) {
                apply.setProcessInstanceId(String.valueOf(instanceId));
                applyMapper.updateById(apply);
            }
        } catch (Exception e) {
            log.warn("[推荐奖] 流程实例ID回填失败：applyId={}", apply.getId(), e);
        }
        log.info("[推荐奖] 发起成功：applyNo={}, contractNo={}, total={}, nodeType={}",
            apply.getApplyNo(), contractNo, apply.getTotalAmount(), nodeType);
        return apply.getId();
    }

    @Transactional(rollbackFor = Exception.class)
    public void withdraw(Long id, Long userId) {
        ReferralApply apply = requireApply(id);
        if (!ReferralApply.STATUS_SUBMITTED.equals(apply.getStatus())) {
            throw new ServiceException("仅审批中的推荐奖可撤回");
        }
        if (!Objects.equals(apply.getApplicantId(), userId)) {
            throw new ServiceException("仅发起人可撤回推荐奖");
        }
        approvalPort.cancel(BizType.REFERRAL, id);
        apply.setStatus(ReferralApply.STATUS_CANCELLED);
        apply.setUpdateTime(LocalDateTime.now());
        applyMapper.updateById(apply);
        log.info("[推荐奖] 已撤回：applyNo={}, operatorId={}", apply.getApplyNo(), userId);
    }

    // ==================== 总监审核 ====================

    /**
     * 总监审核可选付款账户：门店公户（按申请门店自动带出默认项）+ 建行私卡。
     */
    public List<ReimbursePayAccountVO> payAccountOptions(Long id) {
        ReferralApply apply = requireApply(id);
        return payAccountService.selectableAccounts(apply.getDeptId());
    }

    /**
     * 工作流待办弹窗审核前保存付款账户。
     * <p>只记录账户，不改变单据状态；真正的审批通过/驳回仍由工作流引擎办理。
     * 鉴权按“当前登录人是否为本单当前待办办理人”校验。</p>
     */
    @Transactional(rollbackFor = Exception.class)
    public void saveAuditAccount(Long id, Long payAccountId) {
        ReferralApply apply = requireApply(id);
        if (!ReferralApply.STATUS_SUBMITTED.equals(apply.getStatus())) {
            throw new ServiceException("仅审批中的推荐奖可选择付款账户");
        }
        if (!approvalPort.isMyTask(BizType.REFERRAL, id)) {
            throw new ServiceException("当前账号无权办理该推荐奖");
        }
        LedgerPayAccount account = payAccountService.requireEnabledAccount(payAccountId);
        apply.setPaymentAccountType(account.getAccountType());
        apply.setPaymentAccountName(account.getAccountName());
        apply.setUpdateTime(LocalDateTime.now());
        applyMapper.updateById(apply);
    }

    // ==================== 出纳确认转账 ====================

    @Transactional(rollbackFor = Exception.class)
    public void confirmPaid(Long id, ReferralPaidBo bo, Long userId) {
        ReferralApply apply = requireApply(id);
        if (!ReferralApply.STATUS_APPROVED.equals(apply.getStatus())) {
            throw new ServiceException("仅总监审核通过、待转账的推荐奖可确认转账");
        }
        // 总监审核已指定具体付款账户时，出纳只能按该账户付款，不可改选
        String accountType = StringUtils.isNotBlank(apply.getPaymentAccountName())
            ? apply.getPaymentAccountType() : bo.getPaymentAccountType();
        if (!ReferralApply.PAY_ACCOUNT_CORP.equals(accountType)
            && !ReferralApply.PAY_ACCOUNT_CCB.equals(accountType)) {
            throw new ServiceException("付款账户类型不正确");
        }
        String serialNo = StringUtils.trimToNull(bo.getTransactionSerialNo());
        if (serialNo == null) {
            throw new ServiceException("请填写转账交易流水号");
        }
        // 出纳直接选择账户类型时，补全该门店对应的具体付款账户名称，避免台账只显示“对公账户”
        if (StringUtils.isBlank(apply.getPaymentAccountName())) {
            apply.setPaymentAccountName(payAccountService.resolveAccountName(apply.getDeptId(), accountType));
        }
        String voucherOssIds = StringUtils.trimToNull(bo.getVoucherOssIds());
        if (voucherOssIds == null) {
            throw new ServiceException("请上传转账凭证（需体现交易流水号）");
        }
        LocalDateTime paymentTime = bo.getPaymentTime() != null ? bo.getPaymentTime() : LocalDateTime.now();
        apply.setPaymentAccountType(accountType);
        apply.setPaymentTime(paymentTime);
        apply.setTransactionSerialNo(serialNo);
        apply.setVoucherOssIds(voucherOssIds);
        if (StringUtils.isNotBlank(bo.getRemark())) {
            apply.setRemark(bo.getRemark().trim());
        }
        apply.setStatus(ReferralApply.STATUS_PAID);
        apply.setUpdateTime(LocalDateTime.now());
        applyMapper.updateById(apply);

        // F-020：同步到部门收支管理（展示项，不计入成本 BR-003）
        referralLedgerService.syncExpense(apply);
        // F-003：按交易流水号自动匹配对公流水
        if (serialNo != null) {
            bankCorpStatementMapper.markMatchedBySerialAndBiz(serialNo, "REFERRAL", apply.getId(),
                LocalDateTime.now());
        }
        // 办理工作流出纳转账节点（老数据无进行中实例时自动跳过）
        completeCashierNode(apply);
        log.info("[推荐奖] 出纳确认转账：applyNo={}, accountType={}, serialNo={}, operatorId={}",
            apply.getApplyNo(), accountType, serialNo, userId);
    }

    /** 总监审核通过、进入支付节点等待：记录审核人并置为“待支付节点”。 */
    @Transactional(rollbackFor = Exception.class)
    public void handlePayNodeTaskCreated(Long id, String handler) {
        ReferralApply apply = requireApply(id);
        if (!ReferralApply.STATUS_SUBMITTED.equals(apply.getStatus())) {
            log.info("[推荐奖] 支付节点任务生成，状态不匹配，跳过：applyNo={}, status={}",
                apply.getApplyNo(), apply.getStatus());
            return;
        }
        apply.setStatus(ReferralApply.STATUS_WAIT_PAY_NODE);
        apply.setApproverId(parseUserId(handler));
        apply.setApproveTime(LocalDateTime.now());
        apply.setUpdateTime(LocalDateTime.now());
        applyMapper.updateById(apply);
        log.info("[推荐奖] 总监审核通过，进入支付节点等待：applyNo={}, nodeType={}",
            apply.getApplyNo(), apply.getPaymentNodeType());
    }

    /** 支付节点到达、生成出纳转账任务：置为“待转账”。 */
    @Transactional(rollbackFor = Exception.class)
    public void handleCashierTaskCreated(Long id, String handler) {
        ReferralApply apply = requireApply(id);
        if (ReferralApply.STATUS_APPROVED.equals(apply.getStatus())
            || ReferralApply.STATUS_PAID.equals(apply.getStatus())) {
            return;
        }
        if (!ReferralApply.STATUS_SUBMITTED.equals(apply.getStatus())
            && !ReferralApply.STATUS_WAIT_PAY_NODE.equals(apply.getStatus())) {
            log.info("[推荐奖] 出纳任务生成，状态不匹配，跳过：applyNo={}, status={}",
                apply.getApplyNo(), apply.getStatus());
            return;
        }
        apply.setStatus(ReferralApply.STATUS_APPROVED);
        if (apply.getNodeReachedTime() == null) {
            apply.setNodeReachedTime(LocalDateTime.now());
        }
        apply.setUpdateTime(LocalDateTime.now());
        applyMapper.updateById(apply);
        log.info("[推荐奖] 总监审核通过，进入出纳转账：applyNo={}", apply.getApplyNo());
    }

    /** 将当前工作流的出纳转账节点办理完成；无出纳节点实例（历史数据）时直接返回。 */
    private void completeCashierNode(ReferralApply apply) {
        Long id = apply.getId();
        String node = approvalPort.currentNodeCode(BizType.REFERRAL, id);
        if (!NODE_CASHIER.equals(node)) {
            return;
        }
        boolean completed = approvalPort.completeAsSys(
            BizType.REFERRAL, id, ApprovalAction.PASS, "出纳已转账");
        if (!completed) {
            throw new ServiceException("出纳转账节点办理失败，请稍后重试");
        }
    }

    /** 收款对象为本人的推荐奖：本人上传转账记录。 */
    @Transactional(rollbackFor = Exception.class)
    public void uploadReceipt(Long id, ReferralReceiptBo bo, Long userId) {
        ReferralApply apply = requireApply(id);
        if (!ReferralApply.STATUS_PAID.equals(apply.getStatus())) {
            throw new ServiceException("仅已转账的推荐奖可上传转账记录");
        }
        if (!ReferralApply.RECEIVER_STORE_MANAGER.equals(apply.getReceiverType())) {
            throw new ServiceException("该推荐奖收款对象不是本人，无需上传转账记录");
        }
        apply.setReceiptOssIds(StringUtils.trimToNull(bo.getReceiptOssIds()));
        apply.setReceiptTime(LocalDateTime.now());
        apply.setUpdateTime(LocalDateTime.now());
        applyMapper.updateById(apply);
        log.info("[推荐奖] 本人上传转账记录：applyNo={}, operatorId={}", apply.getApplyNo(), userId);
    }

    // ==================== 作废 ====================

    @Transactional(rollbackFor = Exception.class)
    public void requestVoid(Long id, ReferralVoidBo bo, Long userId) {
        ReferralApply apply = requireApply(id);
        if (!ReferralApply.STATUS_WAIT_PAY_NODE.equals(apply.getStatus())
            && !ReferralApply.STATUS_APPROVED.equals(apply.getStatus())
            && !ReferralApply.STATUS_PAID.equals(apply.getStatus())) {
            throw new ServiceException("仅待转账或已转账的推荐奖可申请作废");
        }
        apply.setStatusBeforeVoid(apply.getStatus());
        apply.setStatus(ReferralApply.STATUS_VOID_SUBMITTED);
        apply.setVoidReason(bo.getReason().trim());
        apply.setVoidApplicantId(userId);
        apply.setUpdateTime(LocalDateTime.now());
        applyMapper.updateById(apply);

        ApprovalStartCmd cmd = ApprovalStartCmd.of(apply.getApplyNo(), "老客户推荐奖作废｜" + apply.getApplyNo());
        boolean started;
        try {
            started = approvalPort.startAndCompleteFirst(BizType.REFERRAL_VOID, id, cmd);
        } catch (Exception e) {
            log.error("[推荐奖作废] 审批流程发起异常：applyId={}", id, e);
            throw new ServiceException("推荐奖作废审批流程发起失败：{}", e.getMessage());
        }
        if (!started) {
            throw new ServiceException("推荐奖作废审批流程发起失败");
        }
        try {
            Long instanceId = approvalPort.instanceId(BizType.REFERRAL_VOID, id);
            if (instanceId != null) {
                apply.setVoidProcessInstanceId(String.valueOf(instanceId));
                applyMapper.updateById(apply);
            }
        } catch (Exception e) {
            log.warn("[推荐奖作废] 流程实例ID回填失败：applyId={}", id, e);
        }
    }

    // ==================== 审批回调 ====================

    @Transactional(rollbackFor = Exception.class)
    public void handleApplyEvent(Long id, String status, String handler, String message) {
        ReferralApply apply = requireApply(id);
        if (WF_FINISH.equals(status)) {
            if (ReferralApply.STATUS_APPROVED.equals(apply.getStatus())
                || ReferralApply.STATUS_WAIT_PAY_NODE.equals(apply.getStatus())
                || ReferralApply.STATUS_PAID.equals(apply.getStatus())) {
                log.info("[推荐奖] 重复 finish 回调，跳过：applyNo={}", apply.getApplyNo());
                return;
            }
            if (!ReferralApply.STATUS_SUBMITTED.equals(apply.getStatus())) {
                log.warn("[推荐奖] 非审批中状态收到 finish，跳过：applyNo={}, status={}",
                    apply.getApplyNo(), apply.getStatus());
                return;
            }
            boolean reached = isNodeReached(apply);
            apply.setStatus(reached ? ReferralApply.STATUS_APPROVED : ReferralApply.STATUS_WAIT_PAY_NODE);
            if (reached) {
                apply.setNodeReachedTime(LocalDateTime.now());
            }
            apply.setApproverId(parseUserId(handler));
            apply.setApproveTime(LocalDateTime.now());
            apply.setUpdateTime(LocalDateTime.now());
            applyMapper.updateById(apply);
            log.info("[推荐奖] 总监审核通过：applyNo={}, status={}", apply.getApplyNo(), apply.getStatus());
            return;
        }
        if (isRejectStatus(status)) {
            if (!ReferralApply.STATUS_SUBMITTED.equals(apply.getStatus())) {
                return;
            }
            apply.setStatus(ReferralApply.STATUS_REJECTED);
            apply.setApproverId(parseUserId(handler));
            apply.setApproveTime(LocalDateTime.now());
            if (StringUtils.isNotBlank(message)) {
                apply.setRemark(limit(message, 500));
            }
            apply.setUpdateTime(LocalDateTime.now());
            applyMapper.updateById(apply);
            log.info("[推荐奖] 审批驳回：applyNo={}, wfStatus={}", apply.getApplyNo(), status);
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public void handleVoidEvent(Long id, String status, String handler, String message) {
        ReferralApply apply = requireApply(id);
        if (WF_FINISH.equals(status)) {
            if (ReferralApply.STATUS_VOIDED.equals(apply.getStatus())) {
                return;
            }
            if (!ReferralApply.STATUS_VOID_SUBMITTED.equals(apply.getStatus())) {
                log.warn("[推荐奖作废] 非作废审批中状态收到 finish，跳过：applyNo={}, status={}",
                    apply.getApplyNo(), apply.getStatus());
                return;
            }
            boolean wasPaid = ReferralApply.STATUS_PAID.equals(apply.getStatusBeforeVoid());
            apply.setStatus(ReferralApply.STATUS_VOIDED);
            apply.setVoidTime(LocalDateTime.now());
            apply.setUpdateTime(LocalDateTime.now());
            applyMapper.updateById(apply);
            if (wasPaid) {
                referralLedgerService.reverseExpense(apply);
            }
            // 作废通过后撤销原推荐奖流程（可能仍停留在出纳转账节点）
            try {
                approvalPort.cancel(BizType.REFERRAL, apply.getId());
            } catch (Exception e) {
                log.warn("[推荐奖作废] 撤销原流程失败：applyNo={}", apply.getApplyNo(), e);
            }
            log.info("[推荐奖作废] 审批通过：applyNo={}, wasPaid={}", apply.getApplyNo(), wasPaid);
            return;
        }
        if (isRejectStatus(status)) {
            if (!ReferralApply.STATUS_VOID_SUBMITTED.equals(apply.getStatus())) {
                return;
            }
            String restore = StringUtils.isNotBlank(apply.getStatusBeforeVoid())
                ? apply.getStatusBeforeVoid() : ReferralApply.STATUS_APPROVED;
            apply.setStatus(restore);
            apply.setStatusBeforeVoid(null);
            apply.setUpdateTime(LocalDateTime.now());
            applyMapper.updateById(apply);
            log.info("[推荐奖作废] 审批驳回，恢复原状态：applyNo={}, status={}", apply.getApplyNo(), restore);
        }
    }

    public boolean claim(Long id, boolean voidFlow) {
        return approvalPort.claim(voidFlow ? BizType.REFERRAL_VOID : BizType.REFERRAL, id);
    }

    // ==================== 支付节点推送 ====================

    /**
     * 扫描「等待支付节点」的推荐奖，节点到达后办理支付节点，进入出纳转账。
     * 由定时任务调用，可重复执行（幂等）。
     */
    public int advancePaymentNodes() {
        List<ReferralApply> list = applyMapper.selectList(new LambdaQueryWrapper<ReferralApply>()
            .eq(ReferralApply::getStatus, ReferralApply.STATUS_WAIT_PAY_NODE));
        int advanced = 0;
        for (ReferralApply apply : list) {
            try {
                if (!isNodeReached(apply)) {
                    continue;
                }
                if (advancePayNode(apply)) {
                    advanced++;
                }
            } catch (Exception e) {
                log.error("[推荐奖] 支付节点推送失败：applyNo={}", apply.getApplyNo(), e);
            }
        }
        return advanced;
    }

    /**
     * 支付节点到达：系统办理等待节点，工作流进入出纳转账；
     * 历史单据无支付节点时直接置为「待转账」。
     */
    private boolean advancePayNode(ReferralApply apply) {
        Long id = apply.getId();
        String node = approvalPort.currentNodeCode(BizType.REFERRAL, id);
        if (NODE_PAY_NODE.equals(node)) {
            LocalDateTime now = LocalDateTime.now();
            apply.setNodeReachedTime(now);
            apply.setUpdateTime(now);
            applyMapper.updateById(apply);
            boolean completed = approvalPort.completeAsSys(
                BizType.REFERRAL, id, ApprovalAction.PASS, "支付节点到达，系统推送出纳转账");
            if (!completed) {
                log.warn("[推荐奖] 支付节点办理失败，等待下次重试：applyNo={}", apply.getApplyNo());
                return false;
            }
            log.info("[推荐奖] 支付节点到达，已推送出纳转账：applyNo={}, nodeType={}",
                apply.getApplyNo(), apply.getPaymentNodeType());
            return true;
        }
        // 历史单据/未配置支付节点：直接进入待转账
        apply.setStatus(ReferralApply.STATUS_APPROVED);
        apply.setNodeReachedTime(LocalDateTime.now());
        apply.setUpdateTime(LocalDateTime.now());
        applyMapper.updateById(apply);
        log.info("[推荐奖] 支付节点到达（无等待节点），已推送出纳转账：applyNo={}, nodeType={}",
            apply.getApplyNo(), apply.getPaymentNodeType());
        return true;
    }

    private boolean isNodeReached(ReferralApply apply) {
        if (ReferralApply.NODE_TIME.equals(apply.getPaymentNodeType())) {
            return apply.getPaymentNodeTime() != null
                && !apply.getPaymentNodeTime().isAfter(LocalDateTime.now());
        }
        if (ReferralApply.NODE_COMMISSION.equals(apply.getPaymentNodeType())) {
            return commissionQueryPort.isContractCommissionApproved(apply.getContractNo());
        }
        return false;
    }

    // ==================== 内部工具 ====================

    private ReferralApply requireApply(Long id) {
        ReferralApply apply = applyMapper.selectById(id);
        if (apply == null) {
            throw new ServiceException("老客户推荐奖不存在");
        }
        return apply;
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
            return Long.parseLong(handler.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String limit(String text, int max) {
        return text.length() > max ? text.substring(0, max) : text;
    }

    private void assertLeafDepts(List<Long> deptIds) {
        List<DeptRowDTO> depts = ledgerEntryMapper.selectActiveDepts();
        Set<Long> parents = depts.stream().map(DeptRowDTO::getParentId)
            .filter(Objects::nonNull).collect(Collectors.toSet());
        Set<Long> ids = depts.stream().map(DeptRowDTO::getDeptId).collect(Collectors.toSet());
        for (Long deptId : deptIds) {
            if (!ids.contains(deptId)) {
                throw new ServiceException("门店不存在或已停用");
            }
            if (parents.contains(deptId)) {
                throw new ServiceException("请选择末级门店/组别");
            }
        }
    }

    private Map<Long, String> deptNameMap() {
        return ledgerEntryMapper.selectActiveDepts().stream()
            .collect(Collectors.toMap(DeptRowDTO::getDeptId, DeptRowDTO::getDeptName, (a, b) -> a));
    }

    private List<ReferralApplyVO> toVOList(List<ReferralApply> records, boolean detail) {
        if (records == null || records.isEmpty()) {
            return List.of();
        }
        Map<Long, String> deptNames = deptNameMap();
        Map<Long, String> applicantNames = loadApplicantNames(records);
        List<ReferralApplyVO> result = new ArrayList<>(records.size());
        for (ReferralApply apply : records) {
            ReferralApplyVO vo = new ReferralApplyVO();
            BeanUtils.copyProperties(apply, vo);
            // 历史单据可能只记录了账户类型，按申请门店补全具体付款账户名称
            if (StringUtils.isBlank(vo.getPaymentAccountName())
                && StringUtils.isNotBlank(vo.getPaymentAccountType())) {
                vo.setPaymentAccountName(payAccountService.resolveAccountName(
                    apply.getDeptId(), vo.getPaymentAccountType()));
            }
            vo.setDeptName(deptNames.getOrDefault(apply.getDeptId(), String.valueOf(apply.getDeptId())));
            vo.setApplicantName(applicantNames.get(apply.getApplicantId()));
            if (apply.getNewSignDeptId() != null) {
                vo.setNewSignDeptName(deptNames.getOrDefault(apply.getNewSignDeptId(),
                    String.valueOf(apply.getNewSignDeptId())));
            }
            if (detail) {
                ReferralContractCheckVO contract = checkContract(apply.getContractNo());
                vo.setContractMatched(contract.getExists());
                vo.setContractAmount(contract.getAmount());
                vo.setContractDeptName(contract.getDeptName());
                vo.setContractSignDate(contract.getSignDate());
            }
            result.add(vo);
        }
        return result;
    }

    private Map<Long, String> loadApplicantNames(List<ReferralApply> records) {
        Set<Long> ids = records.stream().map(ReferralApply::getApplicantId)
            .filter(Objects::nonNull).collect(Collectors.toCollection(HashSet::new));
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> result = new HashMap<>();
        for (com.panjia.ledger.dto.UserNameDTO row : applyMapper.selectUserNames(new ArrayList<>(ids))) {
            if (row.getUserId() != null) {
                result.put(row.getUserId(), row.getNickName());
            }
        }
        return result;
    }

    /** 单据 → 流水追溯：返回已匹配到该推荐奖的对公/建行流水 */
    private List<MatchedBankRefVO> loadMatchedBanks(Long applyId) {
        List<MatchedBankRefVO> result = new ArrayList<>();
        List<com.panjia.ledger.domain.BankCorpStatement> corpRows = bankCorpStatementMapper.selectList(
            new LambdaQueryWrapper<com.panjia.ledger.domain.BankCorpStatement>()
                .eq(com.panjia.ledger.domain.BankCorpStatement::getMatchBizType, "REFERRAL")
                .eq(com.panjia.ledger.domain.BankCorpStatement::getMatchBizId, applyId));
        for (com.panjia.ledger.domain.BankCorpStatement row : corpRows) {
            MatchedBankRefVO ref = new MatchedBankRefVO();
            ref.setBankType("CORP");
            ref.setSerialNo(row.getStatementNo());
            ref.setTransactionTime(row.getTransactionTime());
            ref.setAmount(row.getExpenseAmount());
            result.add(ref);
        }
        List<com.panjia.ledger.domain.BankCcbStatement> ccbRows = bankCcbStatementMapper.selectList(
            new LambdaQueryWrapper<com.panjia.ledger.domain.BankCcbStatement>()
                .eq(com.panjia.ledger.domain.BankCcbStatement::getMatchBizType, "REFERRAL")
                .eq(com.panjia.ledger.domain.BankCcbStatement::getMatchBizId, applyId));
        for (com.panjia.ledger.domain.BankCcbStatement row : ccbRows) {
            MatchedBankRefVO ref = new MatchedBankRefVO();
            ref.setBankType("CCB");
            ref.setSerialNo(row.getSerialNo());
            ref.setTransactionTime(row.getTransactionTime());
            ref.setAmount(row.getExpenseAmount());
            result.add(ref);
        }
        return result;
    }
}
