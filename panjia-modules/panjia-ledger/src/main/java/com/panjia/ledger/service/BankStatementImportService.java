package com.panjia.ledger.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.panjia.ledger.domain.BankCcbStatement;
import com.panjia.ledger.domain.BankCorpStatement;
import com.panjia.ledger.domain.BankImportBatch;
import com.panjia.ledger.domain.LedgerEntry;
import com.panjia.ledger.domain.LedgerSubject;
import com.panjia.ledger.domain.ReimburseApply;
import com.panjia.ledger.dto.BankCcbExcelRow;
import com.panjia.ledger.dto.BankCorpExcelRow;
import com.panjia.ledger.dto.BankImportResultVO;
import com.panjia.ledger.mapper.BankCcbStatementMapper;
import com.panjia.ledger.mapper.BankCorpStatementMapper;
import com.panjia.ledger.mapper.BankImportBatchMapper;
import com.panjia.ledger.mapper.LedgerEntryMapper;
import com.panjia.ledger.mapper.LedgerSubjectMapper;
import com.panjia.ledger.mapper.ReimburseApplyMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.utils.StringUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.DigestUtils;

import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 银行流水导入服务（F-001 对公 / F-002 建行私卡）。
 * <p>导入规则：金额保留 2 位、Excel 日期序列号转标准日期、重复流水去重、
 * 建行流水自动生成 JH-yyyyMMdd-seq 记账流水号、对公流水按交易流水号自动匹配已转账报销单。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BankStatementImportService {

    public static final String BANK_CORP = "CORP";
    public static final String BANK_CCB = "CCB";

    /** 银行手续费对方账户：命中后自动归集到「手续费」支出科目 */
    private static final String FEE_COUNTERPARTY_ACCOUNT = "2017-C070470";
    private static final String FEE_SUBJECT_NAME = "手续费";
    private static final String FEE_SUBJECT_CODE = "ZC0212";
    private static final String SOURCE_CORP_FEE = "BANK_CORP_FEE";
    /** 对公流水匹配类型：部门费用支出 */
    public static final String BIZ_TYPE_DEPT_EXPENSE = "DEPT_EXPENSE";

    private static final DateTimeFormatter PERIOD_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM");
    private static final DateTimeFormatter SERIAL_DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final BankCorpStatementMapper corpMapper;
    private final BankCcbStatementMapper ccbMapper;
    private final BankImportBatchMapper batchMapper;
    private final ReimburseApplyMapper reimburseApplyMapper;
    private final LedgerEntryMapper ledgerEntryMapper;
    private final LedgerSubjectMapper ledgerSubjectMapper;
    private final LfExpenseService lfExpenseService;

    // ==================== 对公账户流水 ====================

    @Transactional(rollbackFor = Exception.class)
    public BankImportResultVO importCorp(InputStream is, String fileName,
                                         Long storeDeptId, Long operatorId) {
        BankExcelSupport.Parsed<BankCorpExcelRow> parsed = BankExcelSupport.readCorpRows(is);
        List<BankCorpExcelRow> rows = parsed.rows();
        BankImportResultVO result = new BankImportResultVO();
        Long batchId = createBatch(BANK_CORP, fileName, rows.size(), operatorId);
        result.setBatchId(batchId);

        Set<String> seen = new HashSet<>();
        for (int i = 0; i < rows.size(); i++) {
            int rowNo = parsed.headerRowIndex() + i + 2; // Excel 行号（1 基）
            BankCorpExcelRow row = rows.get(i);
            if (row == null) {
                continue;
            }
            result.setTotal(result.getTotal() + 1);
            try {
                String statementNo = StringUtils.trimToNull(row.getStatementNo());
                if (statementNo == null) {
                    throw new IllegalArgumentException("缺少交易流水号");
                }
                LocalDateTime transactionTime = BankExcelSupport.parseDateTime(row.getTransactionTime());
                if (transactionTime == null) {
                    throw new IllegalArgumentException("交易时间格式不正确：" + row.getTransactionTime());
                }
                BigDecimal expense = BankExcelSupport.parseAmount(row.getExpenseAmount());
                BigDecimal income = BankExcelSupport.parseAmount(row.getIncomeAmount());
                String summary = StringUtils.trimToNull(row.getSummary());

                // 同一主机交易流水号可能对应多行（如主交易 + 手续费），按「流水号+摘要」判重
                String dedupKey = buildCorpDedupKey(statementNo, summary);
                if (!seen.add(dedupKey)) {
                    result.setSkipped(result.getSkipped() + 1);
                    result.getSkippedDetails()
                        .add("第 " + rowNo + " 行：与本批次前面行重复（流水号+摘要一致），已跳过");
                    continue;
                }
                // 对公流水 Excel 不含门店列，统一按导入时选择的门店归属
                if (storeDeptId == null) {
                    throw new IllegalArgumentException("未识别门店，请选择导入门店");
                }
                String resolvedStoreName = corpMapper.selectDeptNameById(storeDeptId);

                BankCorpStatement existing = corpMapper.selectOne(new LambdaQueryWrapper<BankCorpStatement>()
                    .eq(BankCorpStatement::getStatementNo, statementNo)
                    .eq(summary != null, BankCorpStatement::getSummary, summary)
                    .isNull(summary == null, BankCorpStatement::getSummary)
                    .last("limit 1"));
                BankCorpStatement entity = existing == null ? new BankCorpStatement() : existing;
                entity.setStatementNo(statementNo);
                entity.setStoreDeptId(storeDeptId);
                entity.setStoreName(resolvedStoreName);
                entity.setTransactionTime(transactionTime);
                entity.setPeriod(transactionTime.format(PERIOD_FORMATTER));
                entity.setVoucherNo(StringUtils.trimToNull(row.getVoucherNo()));
                entity.setSummary(StringUtils.trimToNull(row.getSummary()));
                entity.setCounterpartyAccount(StringUtils.trimToNull(row.getCounterpartyAccount()));
                entity.setCounterpartyName(StringUtils.trimToNull(row.getCounterpartyName()));
                entity.setCounterpartyBank(StringUtils.trimToNull(row.getCounterpartyBank()));
                entity.setIncomeAmount(income);
                entity.setExpenseAmount(expense);
                entity.setBalanceAmount(BankExcelSupport.parseAmount(row.getBalanceAmount()));
                entity.setBatchId(batchId);
                entity.setRawRowNo(rowNo);
                entity.setUpdateTime(LocalDateTime.now());
                if (existing == null) {
                    entity.setMatchStatus(BankCorpStatement.MATCH_UNMATCHED);
                }
                autoMatchCorp(entity);
                bindDeptFee(entity, operatorId);

                if (existing == null) {
                    entity.setCreateTime(LocalDateTime.now());
                    corpMapper.insert(entity);
                    result.setInserted(result.getInserted() + 1);
                } else {
                    corpMapper.updateById(entity);
                    result.setUpdated(result.getUpdated() + 1);
                }
            } catch (Exception e) {
                result.setFailCount(result.getFailCount() + 1);
                result.getErrors().add("第 " + rowNo + " 行：" + e.getMessage());
            }
        }
        finishBatch(batchId, result);
        log.info("[对公流水导入] batchId={}, total={}, inserted={}, updated={}, skipped={}, fail={}",
            batchId, result.getTotal(), result.getInserted(), result.getUpdated(),
            result.getSkipped(), result.getFailCount());
        if (!result.getSkippedDetails().isEmpty()) {
            log.info("[对公流水导入] 跳过明细 batchId={}：{}",
                batchId, String.join(" | ", result.getSkippedDetails()));
        }
        return result;
    }

    /** 对公流水按交易流水号自动匹配已转账报销单（F-003） */
    private void autoMatchCorp(BankCorpStatement entity) {
        if (!BankCorpStatement.MATCH_UNMATCHED.equals(entity.getMatchStatus())) {
            return;
        }
        ReimburseApply apply = reimburseApplyMapper.selectOne(new LambdaQueryWrapper<ReimburseApply>()
            .eq(ReimburseApply::getTransactionSerialNo, entity.getStatementNo())
            .in(ReimburseApply::getStatus, ReimburseApply.STATUS_APPROVED, ReimburseApply.STATUS_PAID)
            .last("limit 1"));
        if (apply != null) {
            entity.setMatchStatus(BankCorpStatement.MATCH_MATCHED);
            entity.setMatchBizType("REIMBURSE");
            entity.setMatchBizId(apply.getId());
            entity.setMatchTime(LocalDateTime.now());
        }
    }

    /** 对公流水判重键：同一主机交易流水号可对应主交易与手续费多行，按「流水号+摘要」区分。 */
    private String buildCorpDedupKey(String statementNo, String summary) {
        return statementNo + "|" + StringUtils.trimToEmpty(summary);
    }

    // ==================== 部门费用支出绑定 ====================

    /** 手续费流水的部门收支幂等键（同一流水号+摘要固定映射到一条分录） */
    public static String feeEntrySerialNo(String statementNo, String summary) {
        String raw = StringUtils.trimToEmpty(statementNo) + "|" + StringUtils.trimToEmpty(summary);
        return "CORP-" + DigestUtils.md5DigestAsHex(raw.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 对方账户为 {@link #FEE_COUNTERPARTY_ACCOUNT} 的支出流水，自动归集到「手续费」支出科目，
     * 按门店默认末级组写入部门收支，并把流水标记为「部门费用支出」已匹配。
     */
    private void bindDeptFee(BankCorpStatement entity, Long operatorId) {
        boolean isFee = FEE_COUNTERPARTY_ACCOUNT.equals(StringUtils.trimToEmpty(entity.getCounterpartyAccount()));
        if (!isFee) {
            return;
        }
        String serial = feeEntrySerialNo(entity.getStatementNo(), entity.getSummary());
        BigDecimal expense = entity.getExpenseAmount();
        LedgerEntry existing = ledgerEntryMapper.selectOne(new LambdaQueryWrapper<LedgerEntry>()
            .eq(LedgerEntry::getSourceType, SOURCE_CORP_FEE)
            .eq(LedgerEntry::getSourceSerialNo, serial)
            .last("limit 1"));
        if (expense == null || expense.signum() <= 0) {
            // 手续费账户出现非支出行（如退费）时，移除原自动分录
            if (existing != null) {
                ledgerEntryMapper.deleteById(existing.getId());
            }
            return;
        }
        Long subjectId = resolveFeeSubjectId();
        if (subjectId == null) {
            log.warn("[对公流水导入] 未找到「{}」支出科目，流水 {} 未归集部门费用支出",
                FEE_SUBJECT_NAME, entity.getStatementNo());
            return;
        }
        Long deptId = lfExpenseService.resolveDefaultExpenseDeptId(entity.getStoreDeptId());
        if (deptId == null) {
            log.warn("[对公流水导入] 门店 {} 没有可用末级部门，流水 {} 未归集部门费用支出",
                entity.getStoreDeptId(), entity.getStatementNo());
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        YearMonth ym = YearMonth.from(entity.getTransactionTime());
        LedgerEntry entry = existing == null ? new LedgerEntry() : existing;
        entry.setSubjectId(subjectId);
        entry.setDeptId(deptId);
        entry.setDirection("EXPENSE");
        entry.setAmount(expense.setScale(2, RoundingMode.HALF_UP));
        entry.setStartDate(ym.atDay(1));
        entry.setEndDate(ym.atEndOfMonth());
        entry.setRemark(buildFeeRemark(entity));
        entry.setSourceType(SOURCE_CORP_FEE);
        entry.setSourceSerialNo(serial);
        entry.setUpdateTime(now);
        if (existing == null) {
            entry.setCreateBy(operatorId);
            entry.setCreateTime(now);
            ledgerEntryMapper.insert(entry);
        } else {
            ledgerEntryMapper.updateById(entry);
        }

        // 标记流水已匹配为部门费用支出（matchBizId 记录手续费科目）
        entity.setMatchStatus(BankCorpStatement.MATCH_MATCHED);
        entity.setMatchBizType(BIZ_TYPE_DEPT_EXPENSE);
        entity.setMatchBizId(subjectId);
        entity.setMatchTime(now);
        log.info("[对公流水导入] 手续费归集：statementNo={}, storeDeptId={}, deptId={}, amount={}",
            entity.getStatementNo(), entity.getStoreDeptId(), deptId, entry.getAmount());
    }

    /** 取启用状态的「手续费」支出科目，优先使用内置编码 ZC0212 */
    private Long resolveFeeSubjectId() {
        List<LedgerSubject> subjects = ledgerSubjectMapper.selectList(new LambdaQueryWrapper<LedgerSubject>()
            .eq(LedgerSubject::getDirection, "EXPENSE")
            .eq(LedgerSubject::getSubjectName, FEE_SUBJECT_NAME)
            .eq(LedgerSubject::getStatus, "0"));
        if (subjects.isEmpty()) {
            return null;
        }
        return subjects.stream()
            .filter(s -> FEE_SUBJECT_CODE.equals(s.getSubjectCode()))
            .map(LedgerSubject::getId)
            .findFirst()
            .orElse(subjects.get(0).getId());
    }

    /** 手续费分录备注：对方账户 + 交易流水号 + 银行摘要 */
    private String buildFeeRemark(BankCorpStatement entity) {
        StringBuilder sb = new StringBuilder("对公流水手续费");
        sb.append("｜对方账户 ").append(FEE_COUNTERPARTY_ACCOUNT);
        if (StringUtils.isNotBlank(entity.getStatementNo())) {
            sb.append("｜交易流水号 ").append(entity.getStatementNo().trim());
        }
        if (StringUtils.isNotBlank(entity.getSummary())) {
            sb.append("｜").append(entity.getSummary().trim());
        }
        String remark = sb.toString();
        return remark.length() > 500 ? remark.substring(0, 500) : remark;
    }

    // ==================== 建行私卡流水 ====================

    @Transactional(rollbackFor = Exception.class)
    public BankImportResultVO importCcb(InputStream is, String fileName, Long operatorId) {
        BankExcelSupport.Parsed<BankCcbExcelRow> parsed = BankExcelSupport.readCcbRows(is);
        List<BankCcbExcelRow> rows = parsed.rows();
        BankImportResultVO result = new BankImportResultVO();
        Long batchId = createBatch(BANK_CCB, fileName, rows.size(), operatorId);
        result.setBatchId(batchId);

        Set<String> seen = new HashSet<>();
        Map<String, Integer> seqMap = new HashMap<>();
        for (int i = 0; i < rows.size(); i++) {
            int rowNo = parsed.headerRowIndex() + i + 2;
            BankCcbExcelRow row = rows.get(i);
            if (row == null) {
                continue;
            }
            result.setTotal(result.getTotal() + 1);
            try {
                LocalDate bookDate = BankExcelSupport.parseDate(row.getBookDate());
                LocalDateTime transactionTime = BankExcelSupport.combine(
                    StringUtils.isNotBlank(row.getTransactionDate()) ? row.getTransactionDate() : row.getBookDate(),
                    row.getTransactionTime());
                if (transactionTime == null && bookDate != null) {
                    transactionTime = bookDate.atStartOfDay();
                }
                if (transactionTime == null) {
                    throw new IllegalArgumentException("交易日期/交易时间格式不正确");
                }
                BigDecimal expense = BankExcelSupport.parseAmount(row.getExpenseAmount());
                BigDecimal income = BankExcelSupport.parseAmount(row.getIncomeAmount());

                String dedupKey = buildDedupKey(row, expense, income);
                if (!seen.add(dedupKey)) {
                    result.setSkipped(result.getSkipped() + 1);
                    result.getSkippedDetails()
                        .add("第 " + rowNo + " 行：与本批次前面行重复（记账日期+交易时间+金额+对方账号+摘要一致），已跳过");
                    continue;
                }
                BankCcbStatement existing = ccbMapper.selectOne(new LambdaQueryWrapper<BankCcbStatement>()
                    .eq(BankCcbStatement::getDedupKey, dedupKey).last("limit 1"));
                if (existing != null) {
                    result.setSkipped(result.getSkipped() + 1);
                    result.getSkippedDetails()
                        .add("第 " + rowNo + " 行：系统中已存在相同流水，已跳过");
                    continue;
                }

                LocalDate dateForSerial = bookDate != null ? bookDate : transactionTime.toLocalDate();
                String prefix = "JH-" + dateForSerial.format(SERIAL_DATE_FORMATTER) + "-";
                int seq = seqMap.computeIfAbsent(prefix, ccbMapper::selectMaxSeq) + 1;
                seqMap.put(prefix, seq);

                BankCcbStatement entity = new BankCcbStatement();
                entity.setSerialNo(prefix + String.format("%04d", seq));
                entity.setDedupKey(dedupKey);
                entity.setBookDate(bookDate != null ? bookDate : dateForSerial);
                entity.setTransactionTime(transactionTime);
                entity.setPeriod(transactionTime.format(PERIOD_FORMATTER));
                entity.setExpenseAmount(expense);
                entity.setIncomeAmount(income);
                entity.setBalanceAmount(BankExcelSupport.parseAmount(row.getBalanceAmount()));
                entity.setCurrency(StringUtils.trimToNull(row.getCurrency()));
                entity.setSummary(StringUtils.trimToNull(row.getSummary()));
                entity.setCounterpartyAccount(StringUtils.trimToNull(row.getCounterpartyAccount()));
                entity.setCounterpartyName(StringUtils.trimToNull(row.getCounterpartyName()));
                entity.setLocation(StringUtils.trimToNull(row.getLocation()));
                entity.setFeeFlag(isFeeRow(entity.getSummary(), expense));
                entity.setMatchStatus(BankCcbStatement.MATCH_UNMATCHED);
                entity.setBatchId(batchId);
                entity.setRawRowNo(rowNo);
                entity.setCreateTime(LocalDateTime.now());
                entity.setUpdateTime(LocalDateTime.now());
                ccbMapper.insert(entity);
                result.setInserted(result.getInserted() + 1);
            } catch (Exception e) {
                result.setFailCount(result.getFailCount() + 1);
                result.getErrors().add("第 " + rowNo + " 行：" + e.getMessage());
            }
        }
        finishBatch(batchId, result);
        log.info("[建行流水导入] batchId={}, total={}, inserted={}, skipped={}, fail={}",
            batchId, result.getTotal(), result.getInserted(), result.getSkipped(), result.getFailCount());
        if (!result.getSkippedDetails().isEmpty()) {
            log.info("[建行流水导入] 跳过明细 batchId={}：{}",
                batchId, String.join(" | ", result.getSkippedDetails()));
        }
        return result;
    }

    /** 收费行识别：摘要含「收费/手续费」，或 1 元跨行转账费 */
    private boolean isFeeRow(String summary, BigDecimal expense) {
        if (StringUtils.isBlank(summary)) {
            return false;
        }
        if (summary.contains("收费") || summary.contains("手续费")) {
            return true;
        }
        return summary.contains("转账") && expense != null
            && expense.compareTo(BigDecimal.ZERO) > 0 && expense.compareTo(BigDecimal.ONE) <= 0;
    }

    private String buildDedupKey(BankCcbExcelRow row, BigDecimal expense, BigDecimal income) {
        String raw = StringUtils.trimToEmpty(row.getBookDate()) + "|"
            + StringUtils.trimToEmpty(row.getTransactionTime()) + "|"
            + expense.toPlainString() + "|" + income.toPlainString() + "|"
            + StringUtils.trimToEmpty(row.getCounterpartyAccount()) + "|"
            + StringUtils.trimToEmpty(row.getSummary());
        return DigestUtils.md5DigestAsHex(raw.getBytes(StandardCharsets.UTF_8));
    }

    // ==================== 批次 ====================

    private Long createBatch(String bankType, String fileName, int totalRows, Long operatorId) {
        BankImportBatch batch = new BankImportBatch();
        batch.setBankType(bankType);
        batch.setFileName(fileName);
        batch.setTotalRows(totalRows);
        batch.setSuccessRows(0);
        batch.setFailRows(0);
        batch.setStatus("RUNNING");
        batch.setOperatorId(operatorId);
        batch.setCreateTime(LocalDateTime.now());
        batchMapper.insert(batch);
        return batch.getId();
    }

    private void finishBatch(Long batchId, BankImportResultVO result) {
        BankImportBatch batch = batchMapper.selectById(batchId);
        if (batch == null) {
            return;
        }
        batch.setSuccessRows(result.getInserted() + result.getUpdated());
        batch.setFailRows(result.getFailCount());
        batch.setStatus("DONE");
        batch.setErrorMsg(result.getErrors().isEmpty() ? null
            : String.join("\n", new ArrayList<>(result.getErrors())));
        batch.setFinishTime(LocalDateTime.now());
        batchMapper.updateById(batch);
    }
}
