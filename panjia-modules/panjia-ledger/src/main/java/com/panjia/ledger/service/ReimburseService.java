package com.panjia.ledger.service;

import cn.hutool.core.util.RandomUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.panjia.common.datascope.PanjiaDataScopeResult;
import com.panjia.contracts.constant.BizType;
import com.panjia.contracts.port.ApprovalAction;
import com.panjia.contracts.port.ApprovalPort;
import com.panjia.contracts.port.ApprovalStartCmd;
import com.panjia.ledger.domain.LedgerPayAccount;
import com.panjia.ledger.domain.LedgerSubject;
import com.panjia.ledger.domain.ReimburseApply;
import com.panjia.ledger.domain.ReimburseItem;
import com.panjia.ledger.dto.DeptRowDTO;
import com.panjia.ledger.dto.ReimburseAuditBo;
import com.panjia.ledger.dto.ReimbursePayAccountVO;
import com.panjia.ledger.dto.MatchedBankRefVO;
import com.panjia.ledger.dto.MyPayeeCardVO;
import com.panjia.ledger.dto.ReimburseApplyVO;
import com.panjia.ledger.dto.ReimburseCreateBo;
import com.panjia.ledger.dto.ReimburseItemVO;
import com.panjia.ledger.dto.ReimbursePaidBo;
import com.panjia.ledger.dto.ReimburseQuery;
import com.panjia.ledger.dto.ReimburseVoidBo;
import com.panjia.ledger.mapper.LedgerEntryMapper;
import com.panjia.ledger.mapper.ReimburseApplyMapper;
import com.panjia.ledger.mapper.ReimburseItemMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.core.exception.ServiceException;
import org.dromara.common.core.utils.StringUtils;
import org.dromara.common.mybatis.core.page.PageQuery;
import org.dromara.common.satoken.utils.LoginHelper;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 报销服务（F-010 发起 / F-011 作废）。
 * <p>流程：发起 → 总监审核 → 出纳确认转账（附图 + 交易流水号）→ 同步部门收支成本（BR-002）；
 * 作废需总监再次审核，通过后回冲已计入成本。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReimburseService {

    private static final String APPLY_NO_PREFIX = "BX";
    private static final DateTimeFormatter APPLY_NO_DATE = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final DateTimeFormatter PERIOD_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM");

    private static final String WF_FINISH = "finish";
    private static final String WF_BACK = "back";
    private static final String WF_INVALID = "invalid";
    private static final String WF_TERMINATION = "termination";
    private static final String WF_CANCEL = "cancel";

    private final ReimburseApplyMapper applyMapper;
    private final ReimburseItemMapper itemMapper;
    private final LedgerEntryMapper ledgerEntryMapper;
    private final com.panjia.ledger.mapper.EmployeeBankMapper employeeBankMapper;
    private final LedgerSubjectService subjectService;
    private final ReimburseLedgerService reimburseLedgerService;
    private final com.panjia.ledger.mapper.BankCorpStatementMapper bankCorpStatementMapper;
    private final com.panjia.ledger.mapper.BankCcbStatementMapper bankCcbStatementMapper;
    private final com.panjia.ledger.mapper.LedgerPayAccountMapper payAccountMapper;
    private final ApprovalPort approvalPort;

    // ==================== 列表 / 详情 ====================

    public PageResult<ReimburseApplyVO> list(ReimburseQuery query, PageQuery pageQuery,
                                             PanjiaDataScopeResult scope, Long userId) {
        LambdaQueryWrapper<ReimburseApply> wrapper = new LambdaQueryWrapper<>();
        if (query != null) {
            wrapper.eq(StringUtils.isNotBlank(query.getStatus()),
                ReimburseApply::getStatus, query.getStatus());
            wrapper.eq(query.getDeptId() != null, ReimburseApply::getDeptId, query.getDeptId());
            if (StringUtils.isNotBlank(query.getMonth())) {
                YearMonth ym;
                try {
                    ym = YearMonth.parse(query.getMonth());
                } catch (Exception e) {
                    throw new ServiceException("月份格式不正确，应为 yyyy-MM");
                }
                wrapper.ge(ReimburseApply::getCreateTime, ym.atDay(1).atStartOfDay())
                    .lt(ReimburseApply::getCreateTime, ym.plusMonths(1).atDay(1).atStartOfDay());
            }
            if (StringUtils.isNotBlank(query.getKeyword())) {
                String kw = query.getKeyword().trim();
                wrapper.and(w -> w.like(ReimburseApply::getApplyNo, kw)
                    .or().like(ReimburseApply::getPayeeName, kw)
                    .or().like(ReimburseApply::getTransactionSerialNo, kw));
            }
        }
        if (scope != null) {
            if (scope.isSelfOnly()) {
                wrapper.eq(ReimburseApply::getApplicantId, userId);
            } else if (!scope.isUnrestricted()) {
                Set<Long> allowed = scope.getDeptIds();
                if (allowed == null || allowed.isEmpty()) {
                    return PageResult.build(List.of(), 0L);
                }
                if (query != null && query.getDeptId() != null && !allowed.contains(query.getDeptId())) {
                    return PageResult.build(List.of(), 0L);
                }
                wrapper.in(ReimburseApply::getDeptId, allowed);
            }
        }
        wrapper.orderByDesc(ReimburseApply::getCreateTime);
        Page<ReimburseApply> page = applyMapper.selectPage(pageQuery.build(), wrapper);
        return PageResult.build(toVOList(page.getRecords(), false), page.getTotal());
    }

    public ReimburseApplyVO detail(Long id) {
        ReimburseApply apply = requireApply(id);
        ReimburseApplyVO vo = toVOList(List.of(apply), true).get(0);
        vo.setMatchedBanks(loadMatchedBanks(id));
        return vo;
    }

    /**
     * 报销可选科目：全部启用的支出科目（含各级层级）。
     * <p>前端按 level/parentId 做二级 → 三级级联，最终选中末级手工科目（提交时由 assertManualLeaf 兜底校验）。</p>
     */
    public List<LedgerSubject> expenseSubjectOptions() {
        return subjectService.list(LedgerSubjectService.DIRECTION_EXPENSE).stream()
            .filter(s -> "0".equals(s.getStatus()))
            .toList();
    }

    /** 本人收款账户：取当前登录用户在花名册维护的工资卡；未维护返回 null。 */
    public MyPayeeCardVO myPayeeCard(Long userId) {
        return employeeBankMapper.selectMyCard(userId);
    }

    // ==================== 发起 / 撤回 ====================

    @Transactional(rollbackFor = Exception.class)
    public Long create(ReimburseCreateBo bo, Long userId, Long deptId) {
        if (deptId == null) {
            throw new ServiceException("当前账号未归属门店，无法发起报销");
        }
        if (bo.getItems() == null || bo.getItems().isEmpty()) {
            throw new ServiceException("请至少添加一行报销科目");
        }
        String payeeType = bo.getPayeeType();
        if (!"SELF".equals(payeeType) && !"MANUAL".equals(payeeType)) {
            throw new ServiceException("收款方式不正确");
        }

        BigDecimal total = BigDecimal.ZERO;
        List<ReimburseItem> items = new ArrayList<>();
        List<Long> deptIds = new ArrayList<>();
        Set<String> seenKeys = new HashSet<>();
        int sort = 0;
        for (ReimburseCreateBo.SubjectAmount input : bo.getItems()) {
            if (input.getSubjectId() == null) {
                throw new ServiceException("请选择报销科目");
            }
            if (input.getDeptId() == null) {
                throw new ServiceException("请选择费用承担店组");
            }
            String key = input.getSubjectId() + "_" + input.getDeptId();
            if (!seenKeys.add(key)) {
                throw new ServiceException("同一科目 + 店组不可重复添加");
            }
            LedgerSubject subject = subjectService.getById(input.getSubjectId());
            if (!LedgerSubjectService.DIRECTION_EXPENSE.equals(subject.getDirection())) {
                throw new ServiceException("报销只能选择支出科目：" + subject.getSubjectName());
            }
            subjectService.assertManualLeaf(input.getSubjectId());
            BigDecimal amount = input.getAmount() == null
                ? BigDecimal.ZERO : input.getAmount().setScale(2, RoundingMode.HALF_UP);
            if (amount.signum() <= 0) {
                throw new ServiceException("科目金额必须大于 0");
            }
            total = total.add(amount);
            deptIds.add(input.getDeptId());

            ReimburseItem item = new ReimburseItem();
            item.setSubjectId(input.getSubjectId());
            item.setDeptId(input.getDeptId());
            item.setAmount(amount);
            item.setSortOrder(sort++);
            item.setRemark(StringUtils.trimToNull(input.getRemark()));
            items.add(item);
        }
        assertLeafDepts(deptIds);

        // 收款账户：SELF=花名册本人卡，MANUAL=前端手填
        String payeeName;
        String payeeAccountNo;
        String payeeBank;
        if ("SELF".equals(payeeType)) {
            MyPayeeCardVO card = employeeBankMapper.selectMyCard(userId);
            if (card == null || StringUtils.isBlank(card.getBankCardNo())) {
                throw new ServiceException("未在花名册维护银行卡信息，请先到花名册完善本人收款卡");
            }
            payeeName = card.getEmployeeName();
            payeeAccountNo = card.getBankCardNo().trim();
            if (StringUtils.isBlank(card.getBankName())) {
                payeeBank = null;
            } else if (StringUtils.isNotBlank(card.getBankBranch())) {
                payeeBank = card.getBankName().trim() + " " + card.getBankBranch().trim();
            } else {
                payeeBank = card.getBankName().trim();
            }
        } else {
            payeeName = StringUtils.trimToNull(bo.getPayeeName());
            payeeAccountNo = StringUtils.trimToNull(bo.getPayeeAccountNo());
            if (payeeName == null) {
                throw new ServiceException("请填写收款方户名");
            }
            if (payeeAccountNo == null) {
                throw new ServiceException("请填写收款方账号");
            }
            payeeBank = StringUtils.trimToNull(bo.getPayeeBank());
        }

        String deptName = deptNameMap().getOrDefault(deptId, String.valueOf(deptId));
        ReimburseApply apply = new ReimburseApply();
        apply.setApplyNo(APPLY_NO_PREFIX + LocalDateTime.now().format(APPLY_NO_DATE)
            + RandomUtil.randomNumbers(6));
        apply.setApplicantId(userId);
        apply.setDeptId(deptId);
        apply.setTotalAmount(total.setScale(2, RoundingMode.HALF_UP));
        apply.setPayeeName(payeeName);
        apply.setPayeeAccountNo(payeeAccountNo);
        apply.setPayeeBank(payeeBank);
        apply.setStatus(ReimburseApply.STATUS_SUBMITTED);
        apply.setRemark(StringUtils.trimToNull(bo.getRemark()));
        apply.setCreateTime(LocalDateTime.now());
        apply.setUpdateTime(LocalDateTime.now());
        applyMapper.insert(apply);

        for (ReimburseItem item : items) {
            item.setApplyId(apply.getId());
            itemMapper.insert(item);
        }

        ApprovalStartCmd cmd = ApprovalStartCmd.of(apply.getApplyNo(),
            "报销申请｜" + deptName + " · " + apply.getTotalAmount().toPlainString() + " 元");
        boolean started;
        try {
            started = approvalPort.startAndCompleteFirst(BizType.REIMBURSE, apply.getId(), cmd);
        } catch (Exception e) {
            log.error("[报销] 审批流程发起异常：applyId={}", apply.getId(), e);
            throw new ServiceException("报销审批流程发起失败：{}", e.getMessage());
        }
        if (!started) {
            throw new ServiceException("报销审批流程发起失败");
        }
        try {
            Long instanceId = approvalPort.instanceId(BizType.REIMBURSE, apply.getId());
            if (instanceId != null) {
                apply.setProcessInstanceId(String.valueOf(instanceId));
                applyMapper.updateById(apply);
            }
        } catch (Exception e) {
            log.warn("[报销] 流程实例ID回填失败：applyId={}", apply.getId(), e);
        }
        log.info("[报销] 发起成功：applyNo={}, total={}, dept={}", apply.getApplyNo(), apply.getTotalAmount(), deptName);
        return apply.getId();
    }

    @Transactional(rollbackFor = Exception.class)
    public void withdraw(Long id, Long userId) {
        ReimburseApply apply = requireApply(id);
        if (!ReimburseApply.STATUS_SUBMITTED.equals(apply.getStatus())) {
            throw new ServiceException("仅审批中的报销单可撤回");
        }
        if (!Objects.equals(apply.getApplicantId(), userId)) {
            throw new ServiceException("仅发起人可撤回报销单");
        }
        approvalPort.cancel(BizType.REIMBURSE, id);
        apply.setStatus(ReimburseApply.STATUS_CANCELLED);
        apply.setUpdateTime(LocalDateTime.now());
        applyMapper.updateById(apply);
        log.info("[报销] 已撤回：applyNo={}, operatorId={}", apply.getApplyNo(), userId);
    }

    // ==================== 总监审核 ====================

    /**
     * 总监审核可选付款账户：门店公户（按申请门店自动带出默认项）+ 建行私卡。
     */
    public List<ReimbursePayAccountVO> payAccountOptions(Long id) {
        ReimburseApply apply = requireApply(id);
        List<LedgerPayAccount> accounts = payAccountMapper.selectList(new LambdaQueryWrapper<LedgerPayAccount>()
            .eq(LedgerPayAccount::getStatus, "0")
            .orderByAsc(LedgerPayAccount::getSortOrder)
            .orderByAsc(LedgerPayAccount::getId));
        Long defaultDeptId = resolvePayAccountDeptId(apply.getDeptId(), accounts);
        List<ReimbursePayAccountVO> result = new ArrayList<>(accounts.size());
        boolean defaultAssigned = false;
        for (LedgerPayAccount account : accounts) {
            ReimbursePayAccountVO vo = new ReimbursePayAccountVO();
            vo.setId(account.getId());
            vo.setAccountType(account.getAccountType());
            vo.setAccountName(account.getAccountName());
            boolean isDefault = !defaultAssigned && defaultDeptId != null
                && defaultDeptId.equals(account.getDeptId());
            vo.setDefaultAccount(isDefault);
            defaultAssigned = defaultAssigned || isDefault;
            result.add(vo);
        }
        return result;
    }

    /** 总监审核：通过时必须指定付款账户；审核结果提交工作流 */
    @Transactional(rollbackFor = Exception.class)
    public void audit(Long id, ReimburseAuditBo bo, Long userId) {
        ReimburseApply apply = requireApply(id);
        if (!ReimburseApply.STATUS_SUBMITTED.equals(apply.getStatus())) {
            throw new ServiceException("仅审批中的报销单可审核");
        }
        String action = StringUtils.trimToNull(bo.getAction());
        if (!"PASS".equals(action) && !"REJECT".equals(action)) {
            throw new ServiceException("审核结果不正确");
        }
        ApprovalAction approvalAction;
        if ("PASS".equals(action)) {
            if (bo.getPayAccountId() == null) {
                throw new ServiceException("审核通过时请选择付款账户");
            }
            LedgerPayAccount account = requireEnabledAccount(bo.getPayAccountId());
            apply.setPaymentAccountType(account.getAccountType());
            apply.setPaymentAccountName(account.getAccountName());
            apply.setUpdateTime(LocalDateTime.now());
            applyMapper.updateById(apply);
            approvalAction = ApprovalAction.PASS;
        } else {
            approvalAction = ApprovalAction.REJECT;
        }
        boolean ok;
        try {
            ok = approvalPort.complete(BizType.REIMBURSE, id, approvalAction, bo.getComment());
        } catch (Exception e) {
            log.error("[报销] 总监审核办理异常：applyId={}", id, e);
            throw new ServiceException("报销审核失败：{}", e.getMessage());
        }
        if (!ok) {
            throw new ServiceException("报销审核失败：当前账号无权办理或任务已被处理");
        }
        log.info("[报销] 总监审核完成：applyNo={}, action={}, accountName={}, operatorId={}",
            apply.getApplyNo(), action, apply.getPaymentAccountName(), userId);
    }

    /**
     * 工作流待办弹窗审核前保存付款账户。
     * <p>只记录账户，不改变单据状态；真正的审批通过/驳回仍由工作流引擎办理。</p>
     */
    @Transactional(rollbackFor = Exception.class)
    public void saveAuditAccount(Long id, Long payAccountId) {
        ReimburseApply apply = requireApply(id);
        if (!ReimburseApply.STATUS_SUBMITTED.equals(apply.getStatus())) {
            throw new ServiceException("仅审批中的报销单可选择付款账户");
        }
        LedgerPayAccount account = requireEnabledAccount(payAccountId);
        apply.setPaymentAccountType(account.getAccountType());
        apply.setPaymentAccountName(account.getAccountName());
        apply.setUpdateTime(LocalDateTime.now());
        applyMapper.updateById(apply);
    }

    private LedgerPayAccount requireEnabledAccount(Long payAccountId) {
        if (payAccountId == null) {
            throw new ServiceException("请选择付款账户");
        }
        LedgerPayAccount account = payAccountMapper.selectById(payAccountId);
        if (account == null || !"0".equals(account.getStatus())) {
            throw new ServiceException("付款账户不存在或已停用");
        }
        return account;
    }

    /** 从申请部门向上查找已配置付款账户的门店部门 */
    private Long resolvePayAccountDeptId(Long deptId, List<LedgerPayAccount> accounts) {
        if (deptId == null) {
            return null;
        }
        Set<Long> configured = accounts.stream()
            .map(LedgerPayAccount::getDeptId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
        if (configured.isEmpty()) {
            return null;
        }
        Map<Long, Long> parents = ledgerEntryMapper.selectActiveDepts().stream()
            .filter(d -> d.getParentId() != null)
            .collect(Collectors.toMap(DeptRowDTO::getDeptId, DeptRowDTO::getParentId, (a, b) -> a));
        Long current = deptId;
        int guard = 0;
        while (current != null && guard++ < 10) {
            if (configured.contains(current)) {
                return current;
            }
            current = parents.get(current);
        }
        return null;
    }

    // ==================== 出纳确认转账 ====================

    @Transactional(rollbackFor = Exception.class)
    public void confirmPaid(Long id, ReimbursePaidBo bo, Long userId) {
        ReimburseApply apply = requireApply(id);
        if (!ReimburseApply.STATUS_APPROVED.equals(apply.getStatus())) {
            throw new ServiceException("仅总监审核通过的报销单可确认转账");
        }
        // 总监审核已指定具体付款账户时，出纳只能按该账户付款，不可改选
        String accountType = StringUtils.isNotBlank(apply.getPaymentAccountName())
            ? apply.getPaymentAccountType() : bo.getPaymentAccountType();
        if (!ReimburseApply.PAY_ACCOUNT_CORP.equals(accountType)
            && !ReimburseApply.PAY_ACCOUNT_CCB.equals(accountType)) {
            throw new ServiceException("付款账户类型不正确");
        }
        String serialNo = StringUtils.trimToNull(bo.getTransactionSerialNo());
        if (ReimburseApply.PAY_ACCOUNT_CORP.equals(accountType) && serialNo == null) {
            throw new ServiceException("对公账户转账请填写交易流水号");
        }
        LocalDateTime paymentTime = bo.getPaymentTime() != null ? bo.getPaymentTime() : LocalDateTime.now();
        apply.setPaymentAccountType(accountType);
        apply.setPaymentTime(paymentTime);
        apply.setTransactionSerialNo(serialNo);
        apply.setVoucherOssIds(StringUtils.trimToNull(bo.getVoucherOssIds()));
        if (StringUtils.isNotBlank(bo.getRemark())) {
            apply.setRemark(bo.getRemark().trim());
        }
        apply.setStatus(ReimburseApply.STATUS_PAID);
        apply.setUpdateTime(LocalDateTime.now());
        applyMapper.updateById(apply);

        // F-030：同步到部门收支管理（成本 BR-002）
        reimburseLedgerService.syncCost(apply);
        // F-003：按交易流水号自动匹配对公流水
        if (serialNo != null) {
            bankCorpStatementMapper.markMatchedBySerial(serialNo, apply.getId(), LocalDateTime.now());
        }
        log.info("[报销] 出纳确认转账：applyNo={}, accountType={}, serialNo={}, operatorId={}",
            apply.getApplyNo(), accountType, serialNo, userId);
    }

    // ==================== 作废 ====================

    @Transactional(rollbackFor = Exception.class)
    public void requestVoid(Long id, ReimburseVoidBo bo, Long userId) {
        ReimburseApply apply = requireApply(id);
        if (!ReimburseApply.STATUS_APPROVED.equals(apply.getStatus())
            && !ReimburseApply.STATUS_PAID.equals(apply.getStatus())) {
            throw new ServiceException("仅审核通过或已转账的报销单可申请作废");
        }
        apply.setStatusBeforeVoid(apply.getStatus());
        apply.setStatus(ReimburseApply.STATUS_VOID_SUBMITTED);
        apply.setVoidReason(bo.getReason().trim());
        apply.setVoidApplicantId(userId);
        apply.setUpdateTime(LocalDateTime.now());
        applyMapper.updateById(apply);

        ApprovalStartCmd cmd = ApprovalStartCmd.of(apply.getApplyNo(), "报销作废｜" + apply.getApplyNo());
        boolean started;
        try {
            started = approvalPort.startAndCompleteFirst(BizType.REIMBURSE_VOID, id, cmd);
        } catch (Exception e) {
            log.error("[报销作废] 审批流程发起异常：applyId={}", id, e);
            throw new ServiceException("报销作废审批流程发起失败：{}", e.getMessage());
        }
        if (!started) {
            throw new ServiceException("报销作废审批流程发起失败");
        }
        try {
            Long instanceId = approvalPort.instanceId(BizType.REIMBURSE_VOID, id);
            if (instanceId != null) {
                apply.setVoidProcessInstanceId(String.valueOf(instanceId));
                applyMapper.updateById(apply);
            }
        } catch (Exception e) {
            log.warn("[报销作废] 流程实例ID回填失败：applyId={}", id, e);
        }
    }

    // ==================== 审批回调 ====================

    @Transactional(rollbackFor = Exception.class)
    public void handleApplyEvent(Long id, String status, String handler, String message) {
        ReimburseApply apply = requireApply(id);
        if (WF_FINISH.equals(status)) {
            if (ReimburseApply.STATUS_APPROVED.equals(apply.getStatus())
                || ReimburseApply.STATUS_PAID.equals(apply.getStatus())) {
                log.info("[报销] 重复 finish 回调，跳过：applyNo={}", apply.getApplyNo());
                return;
            }
            if (!ReimburseApply.STATUS_SUBMITTED.equals(apply.getStatus())) {
                log.warn("[报销] 非审批中状态收到 finish，跳过：applyNo={}, status={}",
                    apply.getApplyNo(), apply.getStatus());
                return;
            }
            apply.setStatus(ReimburseApply.STATUS_APPROVED);
            apply.setApproverId(parseUserId(handler));
            apply.setApproveTime(LocalDateTime.now());
            apply.setUpdateTime(LocalDateTime.now());
            applyMapper.updateById(apply);
            log.info("[报销] 总监审核通过：applyNo={}", apply.getApplyNo());
            return;
        }
        if (isRejectStatus(status)) {
            if (!ReimburseApply.STATUS_SUBMITTED.equals(apply.getStatus())) {
                return;
            }
            apply.setStatus(ReimburseApply.STATUS_REJECTED);
            apply.setApproverId(parseUserId(handler));
            apply.setApproveTime(LocalDateTime.now());
            if (StringUtils.isNotBlank(message)) {
                apply.setRemark(limit(message, 500));
            }
            apply.setUpdateTime(LocalDateTime.now());
            applyMapper.updateById(apply);
            log.info("[报销] 审批驳回：applyNo={}, wfStatus={}", apply.getApplyNo(), status);
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public void handleVoidEvent(Long id, String status, String handler, String message) {
        ReimburseApply apply = requireApply(id);
        if (WF_FINISH.equals(status)) {
            if (ReimburseApply.STATUS_VOIDED.equals(apply.getStatus())) {
                return;
            }
            if (!ReimburseApply.STATUS_VOID_SUBMITTED.equals(apply.getStatus())) {
                log.warn("[报销作废] 非作废审批中状态收到 finish，跳过：applyNo={}, status={}",
                    apply.getApplyNo(), apply.getStatus());
                return;
            }
            apply.setStatus(ReimburseApply.STATUS_VOIDED);
            apply.setVoidTime(LocalDateTime.now());
            apply.setUpdateTime(LocalDateTime.now());
            applyMapper.updateById(apply);
            reimburseLedgerService.reverseCost(apply);
            log.info("[报销作废] 审批通过并回冲成本：applyNo={}", apply.getApplyNo());
            return;
        }
        if (isRejectStatus(status)) {
            if (!ReimburseApply.STATUS_VOID_SUBMITTED.equals(apply.getStatus())) {
                return;
            }
            String restore = StringUtils.isNotBlank(apply.getStatusBeforeVoid())
                ? apply.getStatusBeforeVoid() : ReimburseApply.STATUS_PAID;
            apply.setStatus(restore);
            apply.setStatusBeforeVoid(null);
            apply.setUpdateTime(LocalDateTime.now());
            applyMapper.updateById(apply);
            log.info("[报销作废] 审批驳回，恢复原状态：applyNo={}, status={}", apply.getApplyNo(), restore);
        }
    }

    public boolean claim(Long id, boolean voidFlow) {
        return approvalPort.claim(voidFlow ? BizType.REIMBURSE_VOID : BizType.REIMBURSE, id);
    }

    // ==================== 内部工具 ====================

    private ReimburseApply requireApply(Long id) {
        ReimburseApply apply = applyMapper.selectById(id);
        if (apply == null) {
            throw new ServiceException("报销单不存在");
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
                throw new ServiceException("费用承担店组不存在或已停用");
            }
            if (parents.contains(deptId)) {
                throw new ServiceException("费用承担店组必须选择末级门店/组别");
            }
        }
    }

    private Map<Long, String> deptNameMap() {
        return ledgerEntryMapper.selectActiveDepts().stream()
            .collect(Collectors.toMap(DeptRowDTO::getDeptId, DeptRowDTO::getDeptName, (a, b) -> a));
    }

    private List<ReimburseApplyVO> toVOList(List<ReimburseApply> records, boolean withItems) {
        if (records == null || records.isEmpty()) {
            return List.of();
        }
        Map<Long, String> deptNames = deptNameMap();
        Map<Long, String> applicantNames = loadApplicantNames(records);
        Map<Long, LedgerSubject> subjectMap = subjectService.list(null).stream()
            .collect(Collectors.toMap(LedgerSubject::getId, s -> s, (a, b) -> a));

        List<Long> applyIds = records.stream().map(ReimburseApply::getId).collect(Collectors.toList());
        Map<Long, List<ReimburseItem>> itemMap = itemMapper.selectByApplyIds(applyIds).stream()
            .collect(Collectors.groupingBy(ReimburseItem::getApplyId, LinkedHashMap::new, Collectors.toList()));

        List<ReimburseApplyVO> result = new ArrayList<>(records.size());
        for (ReimburseApply apply : records) {
            ReimburseApplyVO vo = new ReimburseApplyVO();
            BeanUtils.copyProperties(apply, vo);
            vo.setDeptName(deptNames.getOrDefault(apply.getDeptId(), String.valueOf(apply.getDeptId())));
            vo.setApplicantName(applicantNames.get(apply.getApplicantId()));
            List<ReimburseItem> items = itemMap.getOrDefault(apply.getId(), List.of());
            vo.setItemSummary(buildItemSummary(items, subjectMap));
            if (withItems) {
                List<ReimburseItemVO> itemVos = new ArrayList<>(items.size());
                for (ReimburseItem item : items) {
                    ReimburseItemVO itemVo = new ReimburseItemVO();
                    BeanUtils.copyProperties(item, itemVo);
                    LedgerSubject subject = subjectMap.get(item.getSubjectId());
                    if (subject != null) {
                        itemVo.setSubjectName(subject.getSubjectName());
                        itemVo.setSubjectPath(buildSubjectPath(subject, subjectMap));
                    }
                    itemVo.setDeptName(deptNames.getOrDefault(item.getDeptId(), String.valueOf(item.getDeptId())));
                    itemVos.add(itemVo);
                }
                vo.setItems(itemVos);
            }
            result.add(vo);
        }
        return result;
    }

    /** 列表摘要：按科目汇总各承担店组金额 */
    private String buildItemSummary(List<ReimburseItem> items, Map<Long, LedgerSubject> subjectMap) {
        if (items == null || items.isEmpty()) {
            return "";
        }
        Map<Long, BigDecimal> amountBySubject = new LinkedHashMap<>();
        for (ReimburseItem item : items) {
            amountBySubject.merge(item.getSubjectId(), item.getAmount(), BigDecimal::add);
        }
        return amountBySubject.entrySet().stream()
            .map(e -> {
                LedgerSubject subject = subjectMap.get(e.getKey());
                return (subject == null ? String.valueOf(e.getKey()) : subject.getSubjectName())
                    + " " + e.getValue().setScale(2, RoundingMode.HALF_UP).toPlainString();
            })
            .collect(Collectors.joining("；"));
    }

    private String buildSubjectPath(LedgerSubject subject, Map<Long, LedgerSubject> map) {
        List<String> names = new ArrayList<>();
        LedgerSubject current = subject;
        int guard = 0;
        while (current != null && guard++ < 6) {
            names.add(0, current.getSubjectName());
            current = current.getParentId() == null ? null : map.get(current.getParentId());
        }
        return String.join(" / ", names);
    }

    private Map<Long, String> loadApplicantNames(List<ReimburseApply> records) {
        Set<Long> ids = records.stream().map(ReimburseApply::getApplicantId)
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

    /** 单据 → 流水追溯：返回已匹配到该报销单的对公/建行流水 */
    private List<MatchedBankRefVO> loadMatchedBanks(Long applyId) {
        List<MatchedBankRefVO> result = new ArrayList<>();
        List<com.panjia.ledger.domain.BankCorpStatement> corpRows = bankCorpStatementMapper.selectList(
            new LambdaQueryWrapper<com.panjia.ledger.domain.BankCorpStatement>()
                .eq(com.panjia.ledger.domain.BankCorpStatement::getMatchBizType, "REIMBURSE")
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
                .eq(com.panjia.ledger.domain.BankCcbStatement::getMatchBizType, "REIMBURSE")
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
