package com.panjia.ledger.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.panjia.ledger.domain.LedgerEntry;
import com.panjia.ledger.domain.LedgerSubject;
import com.panjia.ledger.domain.ReferralApply;
import com.panjia.ledger.mapper.LedgerEntryMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.exception.ServiceException;
import org.dromara.common.core.utils.StringUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;

/**
 * 老客户推荐奖落账：确认转账后写入部门收支表（展示项，不计入成本 BR-003）；
 * 作废审批通过后生成同额负数分录回冲。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReferralLedgerService {

    public static final String SOURCE_REFERRAL = "REFERRAL";
    public static final String SOURCE_REFERRAL_VOID = "REFERRAL_VOID";

    /** 推荐奖收支科目编码 */
    private static final String REFERRAL_SUBJECT_CODE = "REFERRAL01";

    private final LedgerEntryMapper entryMapper;
    private final LedgerSubjectService subjectService;

    @Transactional(rollbackFor = Exception.class)
    public void syncExpense(ReferralApply apply) {
        Long exists = entryMapper.selectCount(new LambdaQueryWrapper<LedgerEntry>()
            .eq(LedgerEntry::getSourceType, SOURCE_REFERRAL)
            .eq(LedgerEntry::getSourceSerialNo, apply.getApplyNo()));
        if (exists != null && exists > 0) {
            log.info("[推荐奖落账] 已落账，跳过：applyNo={}", apply.getApplyNo());
            return;
        }
        LedgerSubject subject = resolveSubject();
        LocalDate date = apply.getPaymentTime() != null
            ? apply.getPaymentTime().toLocalDate() : LocalDate.now();
        YearMonth ym = YearMonth.from(date);

        LedgerEntry entry = new LedgerEntry();
        entry.setSubjectId(subject.getId());
        entry.setDeptId(apply.getDeptId());
        entry.setDirection(LedgerSubjectService.DIRECTION_EXPENSE);
        entry.setAmount(apply.getTotalAmount().setScale(2, RoundingMode.HALF_UP));
        entry.setStartDate(ym.atDay(1));
        entry.setEndDate(ym.atEndOfMonth());
        entry.setRemark(buildRemark(null, apply.getPaymentAccountName(),
            "合同号 " + apply.getContractNo()));
        entry.setSourceType(SOURCE_REFERRAL);
        entry.setSourceSerialNo(apply.getApplyNo());
        entry.setCreateBy(apply.getApplicantId());
        entry.setCreateTime(LocalDateTime.now());
        entry.setUpdateTime(LocalDateTime.now());
        entryMapper.insert(entry);
        log.info("[推荐奖落账] applyNo={}, amount={}, dept={}, 归属月={}",
            apply.getApplyNo(), apply.getTotalAmount(), apply.getDeptId(), ym);
    }

    @Transactional(rollbackFor = Exception.class)
    public void reverseExpense(ReferralApply apply) {
        List<LedgerEntry> entries = entryMapper.selectList(new LambdaQueryWrapper<LedgerEntry>()
            .eq(LedgerEntry::getSourceType, SOURCE_REFERRAL)
            .eq(LedgerEntry::getSourceSerialNo, apply.getApplyNo()));
        if (entries.isEmpty()) {
            log.info("[推荐奖作废] 无落账记录，跳过回冲：applyNo={}", apply.getApplyNo());
            return;
        }
        for (LedgerEntry original : entries) {
            LedgerEntry reversal = new LedgerEntry();
            reversal.setSubjectId(original.getSubjectId());
            reversal.setDeptId(original.getDeptId());
            reversal.setDirection(original.getDirection());
            reversal.setAmount(original.getAmount().negate());
            reversal.setStartDate(original.getStartDate());
            reversal.setEndDate(original.getEndDate());
            reversal.setRemark(buildRemark("老客户推荐奖作废回冲",
                apply.getPaymentAccountName(), "合同号 " + apply.getContractNo()));
            reversal.setSourceType(SOURCE_REFERRAL_VOID);
            reversal.setSourceSerialNo(apply.getApplyNo());
            reversal.setCreateBy(apply.getVoidApplicantId());
            reversal.setCreateTime(LocalDateTime.now());
            reversal.setUpdateTime(LocalDateTime.now());
            entryMapper.insert(reversal);
        }
        log.info("[推荐奖作废回冲] applyNo={}, 回冲 {} 笔", apply.getApplyNo(), entries.size());
    }

    private LedgerSubject resolveSubject() {
        return subjectService.list(LedgerSubjectService.DIRECTION_EXPENSE).stream()
            .filter(s -> REFERRAL_SUBJECT_CODE.equals(s.getSubjectCode()))
            .findFirst()
            .orElseThrow(() -> new ServiceException("未配置老客户推荐奖收支科目（" + REFERRAL_SUBJECT_CODE + "）"));
    }

    /** 备注：付款账户 + 合同号（+ 可选前缀） */
    private String buildRemark(String prefix, String accountName, String detail) {
        StringBuilder sb = new StringBuilder();
        appendPart(sb, prefix);
        appendPart(sb, StringUtils.isNotBlank(accountName) ? "付款账户 " + accountName.trim() : null);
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
