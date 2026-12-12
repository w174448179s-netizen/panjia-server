package com.panjia.ledger.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.panjia.ledger.domain.LedgerEntry;
import com.panjia.ledger.domain.LedgerSubject;
import com.panjia.ledger.domain.ReimburseApply;
import com.panjia.ledger.domain.ReimburseItem;
import com.panjia.ledger.mapper.LedgerEntryMapper;
import com.panjia.ledger.mapper.ReimburseApplyMapper;
import com.panjia.ledger.mapper.ReimburseItemMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.exception.ServiceException;
import org.dromara.common.core.utils.StringUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;

/**
 * 报销成本落账（BR-002）：确认转账后按「科目 × 承担店组」写入部门收支表；
 * 作废审批通过后生成同额负数分录回冲。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReimburseLedgerService {

    public static final String SOURCE_REIMBURSE = "REIMBURSE";
    public static final String SOURCE_REIMBURSE_FEE = "REIMBURSE_FEE";
    public static final String SOURCE_REIMBURSE_VOID = "REIMBURSE_VOID";

    private final LedgerEntryMapper entryMapper;
    private final LedgerSubjectService subjectService;
    private final ReimburseApplyMapper applyMapper;
    private final ReimburseItemMapper itemMapper;

    /** 是否已落账（收支核对审核通过时用于补齐，避免重复计入） */
    public boolean isCostPosted(String applyNo) {
        Long count = entryMapper.selectCount(new LambdaQueryWrapper<LedgerEntry>()
            .eq(LedgerEntry::getSourceType, SOURCE_REIMBURSE)
            .eq(LedgerEntry::getSourceSerialNo, applyNo));
        return count != null && count > 0;
    }

    /** 报销成本落账（同一报销单只允许成功落账一次，由调用方状态机保证） */
    @Transactional(rollbackFor = Exception.class)
    public void syncCost(ReimburseApply apply) {
        List<ReimburseItem> items = itemMapper.selectByApplyId(apply.getId());
        if (items.isEmpty()) {
            throw new ServiceException("报销单缺少明细，无法落账");
        }
        LocalDate date = apply.getPaymentTime() != null
            ? apply.getPaymentTime().toLocalDate() : LocalDate.now();
        YearMonth ym = YearMonth.from(date);
        for (ReimburseItem item : items) {
            LedgerSubject subject = subjectService.getById(item.getSubjectId());
            LedgerEntry entry = new LedgerEntry();
            entry.setSubjectId(item.getSubjectId());
            entry.setDeptId(item.getDeptId());
            entry.setDirection(subject.getDirection());
            entry.setAmount(item.getAmount().setScale(2, java.math.RoundingMode.HALF_UP));
            entry.setStartDate(ym.atDay(1));
            entry.setEndDate(ym.atEndOfMonth());
            entry.setRemark(buildRemark(null, apply.getPaymentAccountName(),
                apply.getTransactionSerialNo(), item.getRemark()));
            entry.setSourceType(SOURCE_REIMBURSE);
            entry.setSourceSerialNo(apply.getApplyNo());
            entry.setCreateBy(apply.getApplicantId());
            entry.setCreateTime(LocalDateTime.now());
            entry.setUpdateTime(LocalDateTime.now());
            entryMapper.insert(entry);
        }
        log.info("[报销落账] applyNo={}, 明细 {} 笔，归属月={}", apply.getApplyNo(), items.size(), ym);
    }

    /**
     * 手续费并入转账成本（BR-004）：累计同一报销单的已关联手续费，写入/更新一条手续费成本。
     */
    @Transactional(rollbackFor = Exception.class)
    public void syncFee(Long reimburseId, BigDecimal totalFee) {
        if (reimburseId == null || totalFee == null || totalFee.signum() <= 0) {
            return;
        }
        ReimburseApply apply = applyMapper.selectById(reimburseId);
        if (apply == null || !ReimburseApply.STATUS_PAID.equals(apply.getStatus())) {
            // 未转账的报销单只记录流水关联，待转账后由出纳确认时统一落账
            return;
        }
        List<ReimburseItem> items = itemMapper.selectByApplyId(reimburseId);
        if (items.isEmpty()) {
            return;
        }
        ReimburseItem first = items.get(0);
        LedgerEntry existing = entryMapper.selectOne(new LambdaQueryWrapper<LedgerEntry>()
            .eq(LedgerEntry::getSourceType, SOURCE_REIMBURSE_FEE)
            .eq(LedgerEntry::getSourceSerialNo, apply.getApplyNo())
            .last("limit 1"));
        LocalDate date = apply.getPaymentTime() != null
            ? apply.getPaymentTime().toLocalDate() : LocalDate.now();
        YearMonth ym = YearMonth.from(date);
        if (existing != null) {
            existing.setAmount(totalFee.setScale(2, java.math.RoundingMode.HALF_UP));
            existing.setRemark(buildRemark("报销手续费", apply.getPaymentAccountName(),
                apply.getTransactionSerialNo(), null));
            existing.setUpdateTime(LocalDateTime.now());
            entryMapper.updateById(existing);
            return;
        }
        LedgerSubject subject = subjectService.getById(first.getSubjectId());
        LedgerEntry entry = new LedgerEntry();
        entry.setSubjectId(first.getSubjectId());
        entry.setDeptId(first.getDeptId());
        entry.setDirection(subject.getDirection());
        entry.setAmount(totalFee.setScale(2, java.math.RoundingMode.HALF_UP));
        entry.setStartDate(ym.atDay(1));
        entry.setEndDate(ym.atEndOfMonth());
        entry.setRemark(buildRemark("报销手续费", apply.getPaymentAccountName(),
            apply.getTransactionSerialNo(), null));
        entry.setSourceType(SOURCE_REIMBURSE_FEE);
        entry.setSourceSerialNo(apply.getApplyNo());
        entry.setCreateBy(apply.getApplicantId());
        entry.setCreateTime(LocalDateTime.now());
        entry.setUpdateTime(LocalDateTime.now());
        entryMapper.insert(entry);
    }

    /** 作废回冲：对原报销成本与手续费成本生成同额负数分录 */
    @Transactional(rollbackFor = Exception.class)
    public void reverseCost(ReimburseApply apply) {
        List<LedgerEntry> entries = entryMapper.selectList(new LambdaQueryWrapper<LedgerEntry>()
            .eq(LedgerEntry::getSourceSerialNo, apply.getApplyNo())
            .in(LedgerEntry::getSourceType, SOURCE_REIMBURSE, SOURCE_REIMBURSE_FEE));
        for (LedgerEntry original : entries) {
            LedgerEntry reversal = new LedgerEntry();
            reversal.setSubjectId(original.getSubjectId());
            reversal.setDeptId(original.getDeptId());
            reversal.setDirection(original.getDirection());
            reversal.setAmount(original.getAmount().negate());
            reversal.setStartDate(original.getStartDate());
            reversal.setEndDate(original.getEndDate());
            reversal.setRemark(buildRemark("报销作废回冲", apply.getPaymentAccountName(),
                apply.getTransactionSerialNo(), null));
            reversal.setSourceType(SOURCE_REIMBURSE_VOID);
            reversal.setSourceSerialNo(apply.getApplyNo());
            reversal.setCreateBy(apply.getVoidApplicantId());
            reversal.setCreateTime(LocalDateTime.now());
            reversal.setUpdateTime(LocalDateTime.now());
            entryMapper.insert(reversal);
        }
        log.info("[报销作废回冲] applyNo={}, 回冲 {} 笔", apply.getApplyNo(), entries.size());
    }

    /** 备注：付款账户 + 交易流水号（+ 可选前缀/明细），流水号不再重复写入“记账流水号”列 */
    private String buildRemark(String prefix, String accountName, String serialNo, String detail) {
        StringBuilder sb = new StringBuilder();
        appendPart(sb, prefix);
        appendPart(sb, StringUtils.isNotBlank(accountName) ? "付款账户 " + accountName.trim() : null);
        appendPart(sb, StringUtils.isNotBlank(serialNo) ? "交易流水号 " + serialNo.trim() : null);
        appendPart(sb, detail);
        String remark = sb.toString();
        return remark.length() > 500 ? remark.substring(0, 500) : remark;
    }

    private void appendPart(StringBuilder sb, String part) {
        if (StringUtils.isBlank(part)) {
            return;
        }
        if (sb.length() > 0) {
            sb.append("｜");
        }
        sb.append(part.trim());
    }
}
