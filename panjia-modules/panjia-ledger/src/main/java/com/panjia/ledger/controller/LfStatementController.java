package com.panjia.ledger.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.panjia.common.datascope.PanjiaDataScopeService;
import com.panjia.ledger.domain.LedgerSubject;
import com.panjia.ledger.domain.LfMatchResult;
import com.panjia.ledger.dto.LfAllocBo;
import com.panjia.ledger.dto.LfDiffDetailVO;
import com.panjia.ledger.dto.LfImportResultVO;
import com.panjia.ledger.dto.LfManualMatchBo;
import com.panjia.ledger.dto.LfStatementExcelRow;
import com.panjia.ledger.dto.LfStatementQuery;
import com.panjia.ledger.dto.LfStatementVO;
import com.panjia.ledger.service.LfMatchService;
import com.panjia.ledger.service.LfStatementImportService;
import com.panjia.ledger.service.LfStatementQueryService;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.core.domain.R;
import org.dromara.common.excel.utils.ExcelBuilder;
import org.dromara.common.mybatis.core.page.PageQuery;
import org.dromara.common.satoken.utils.LoginHelper;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * 部门收支 · 理房通流水。
 */
@RestController
@RequestMapping("/ledger/lf")
@RequiredArgsConstructor
public class LfStatementController {

    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final LfStatementImportService importService;
    private final LfStatementQueryService queryService;
    private final LfMatchService matchService;
    /** 角色数据权限解析（完全按 sys_role.data_scope） */
    private final PanjiaDataScopeService dataScopeService;

    @SaCheckPermission("ledger:lf:list")
    @GetMapping("/list")
    public R<PageResult<LfStatementVO>> list(@ModelAttribute LfStatementQuery query,
                                             @ModelAttribute PageQuery pageQuery) {
        return R.ok(queryService.list(query, pageQuery, dataScopeService.resolve()));
    }

    @SaCheckPermission("ledger:lf:list")
    @GetMapping("/transactionTypes")
    public R<List<String>> transactionTypes() {
        return R.ok(queryService.transactionTypes(dataScopeService.resolve()));
    }

    @SaCheckPermission("ledger:lf:list")
    @GetMapping("/expenseSubjects")
    public R<List<LedgerSubject>> expenseSubjects() {
        return R.ok(queryService.expenseSubjects());
    }

    @SaCheckPermission("ledger:lf:import")
    @PostMapping(value = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public R<LfImportResultVO> importData(@RequestPart("file") MultipartFile file,
                                          @RequestParam Long storeDeptId) throws Exception {
        return R.ok(importService.submitImport(file.getBytes(), file.getOriginalFilename(), storeDeptId,
            LoginHelper.getUserId()));
    }

    @SaCheckPermission("ledger:lf:import")
    @GetMapping("/import/result")
    public R<LfImportResultVO> importResult(@RequestParam Long batchId) {
        return R.ok(importService.getImportResult(batchId));
    }

    @SaCheckPermission("ledger:lf:alloc")
    @PutMapping("/alloc")
    public R<Integer> allocate(@RequestBody LfAllocBo bo) {
        return R.ok(queryService.allocate(bo, LoginHelper.getUserId()));
    }

    @SaCheckPermission("ledger:lf:match")
    @PostMapping("/rematchSubject")
    public R<Integer> rematchSubject(@RequestParam(required = false) Long storeDeptId) {
        return R.ok(queryService.rematchPendingSubjects(storeDeptId, LoginHelper.getUserId()));
    }

    @SaCheckPermission("ledger:lf:list")
    @GetMapping("/pendingSubjects")
    public R<PageResult<java.util.Map<String, Object>>> pendingSubjects(
        @RequestParam(required = false) Long storeDeptId,
        @ModelAttribute PageQuery pageQuery) {
        return R.ok(queryService.pendingSubjects(storeDeptId, pageQuery));
    }

    @SaCheckPermission("ledger:lf:list")
    @GetMapping("/diff/list")
    public R<PageResult<LfMatchResult>> diffList(@RequestParam(required = false) String matchStatus,
                                                 @RequestParam(required = false) String contractNo,
                                                 @RequestParam(required = false) Long storeDeptId,
                                                 @ModelAttribute PageQuery pageQuery) {
        return R.ok(queryService.diffList(matchStatus, contractNo, storeDeptId, pageQuery));
    }

    @SaCheckPermission("ledger:lf:list")
    @GetMapping("/diff/detail")
    public R<LfDiffDetailVO> diffDetail(@RequestParam String contractNo) {
        return R.ok(queryService.diffDetail(contractNo));
    }

    /** 手工匹配：人工确认差异并填写原因，标记后不再参与自动匹配 */
    @SaCheckPermission("ledger:lf:match")
    @PutMapping("/diff/manual")
    public R<LfMatchResult> manualMatch(@RequestBody LfManualMatchBo bo) {
        return R.ok(matchService.manualMatch(bo.getContractNo(), bo.getRemark(),
            LoginHelper.getUserId(), LoginHelper.getLoginUser().getNickname()));
    }

    @SaCheckPermission("ledger:lf:export")
    @PostMapping("/export")
    public void export(@ModelAttribute LfStatementQuery query, HttpServletResponse response) {
        List<LfStatementVO> list = queryService.listAll(query, dataScopeService.resolve());
        List<LfStatementExcelRow> rows = new ArrayList<>(list.size());
        for (LfStatementVO vo : list) {
            LfStatementExcelRow row = new LfStatementExcelRow();
            row.setTransactionTime(vo.getTransactionTime() == null ? "" : vo.getTransactionTime().format(TIME_FORMAT));
            row.setIncomeExpenseType(vo.getIncomeExpenseType());
            row.setTransactionType(vo.getTransactionType());
            row.setTransactionAmount(vo.getTransactionAmount() == null ? "" : vo.getTransactionAmount().toPlainString());
            row.setAccountBalance(vo.getAccountBalance() == null ? "" : vo.getAccountBalance().toPlainString());
            row.setBusinessDesc(vo.getBusinessDesc());
            row.setAddress(vo.getAddress());
            row.setHouseNo(vo.getHouseNo());
            row.setContractNo(vo.getContractNo());
            row.setTransactionRemark(vo.getTransactionRemark());
            row.setCounterpartyName(vo.getCounterpartyName());
            row.setBizOrderNo(vo.getBizOrderNo());
            row.setVoucherNo(vo.getVoucherNo());
            row.setPaymentNo(vo.getPaymentNo());
            rows.add(row);
        }
        ExcelBuilder.of(rows, LfStatementExcelRow.class).sheetName("理房通流水").toResponse(response);
    }

}
