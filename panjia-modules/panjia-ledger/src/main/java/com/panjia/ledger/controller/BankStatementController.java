package com.panjia.ledger.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.panjia.common.datascope.PanjiaDataScopeService;
import com.panjia.ledger.domain.BankCcbStatement;
import com.panjia.ledger.domain.BankCorpStatement;
import com.panjia.ledger.dto.BankCcbExcelRow;
import com.panjia.ledger.dto.BankCorpExcelRow;
import com.panjia.ledger.dto.BankFeeLinkBo;
import com.panjia.ledger.dto.BankImportResultVO;
import com.panjia.ledger.dto.BankMatchBo;
import com.panjia.ledger.dto.BankMatchCandidateVO;
import com.panjia.ledger.dto.BankStatementQuery;
import com.panjia.ledger.service.BankStatementImportService;
import com.panjia.ledger.service.BankStatementQueryService;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.core.domain.R;
import org.dromara.common.excel.utils.ExcelBuilder;
import org.dromara.common.mybatis.core.page.PageQuery;
import org.dromara.common.satoken.utils.LoginHelper;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;

/**
 * 银行流水导入与匹配（模块一：F-001 / F-002 / F-003）。
 */
@RestController
@RequestMapping("/ledger/bank")
@RequiredArgsConstructor
public class BankStatementController {

    private final BankStatementImportService importService;
    private final BankStatementQueryService queryService;
    private final PanjiaDataScopeService dataScopeService;

    /** 导入对公账户流水（Excel 列：交易时间/主机交易流水号/借方发生额/贷方发生额/账户余额/凭证号/摘要/对方账号/对方账号名称/对方开户行） */
    @SaCheckPermission("ledger:bank:import")
    @PostMapping(value = "/corp/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public R<BankImportResultVO> importCorp(@RequestPart("file") MultipartFile file,
                                            @RequestParam Long storeDeptId) throws Exception {
        return R.ok(importService.importCorp(file.getInputStream(), file.getOriginalFilename(),
            storeDeptId, LoginHelper.getUserId()));
    }

    /** 下载对公账户流水导入模板（仅表头） */
    @SaCheckPermission("ledger:bank:import")
    @PostMapping("/corp/importTemplate")
    public void corpImportTemplate(HttpServletResponse response) {
        ExcelBuilder.of(Collections.<BankCorpExcelRow>emptyList(), BankCorpExcelRow.class)
            .sheetName("对公账户流水").toResponse(response);
    }

    /** 下载建行私卡流水导入模板（仅表头） */
    @SaCheckPermission("ledger:bank:import")
    @PostMapping("/ccb/importTemplate")
    public void ccbImportTemplate(HttpServletResponse response) {
        ExcelBuilder.of(Collections.<BankCcbExcelRow>emptyList(), BankCcbExcelRow.class)
            .sheetName("建行私卡流水").toResponse(response);
    }

    /** 导入建行私卡流水（Excel 列：记账日/交易日期/交易时间/支出/收入/账户余额/币种/摘要/对方账号/对方户名/交易地点） */
    @SaCheckPermission("ledger:bank:import")
    @PostMapping(value = "/ccb/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public R<BankImportResultVO> importCcb(@RequestPart("file") MultipartFile file) throws Exception {
        return R.ok(importService.importCcb(file.getInputStream(), file.getOriginalFilename(),
            LoginHelper.getUserId()));
    }

    @SaCheckPermission("ledger:bank:list")
    @GetMapping("/corp/list")
    public R<PageResult<BankCorpStatement>> corpList(BankStatementQuery query, PageQuery pageQuery) {
        return R.ok(queryService.corpList(query, pageQuery, dataScopeService.resolve()));
    }

    @SaCheckPermission("ledger:bank:list")
    @GetMapping("/ccb/list")
    public R<PageResult<BankCcbStatement>> ccbList(BankStatementQuery query, PageQuery pageQuery) {
        return R.ok(queryService.ccbList(query, pageQuery, dataScopeService.resolve()));
    }

    /** 建行人工匹配候选（金额 + 日期 + 收款方建议） */
    @SaCheckPermission("ledger:bank:match")
    @GetMapping("/match/candidates")
    public R<List<BankMatchCandidateVO>> candidates(
        @RequestParam(required = false) BigDecimal amount,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime date,
        @RequestParam(required = false) String keyword) {
        return R.ok(queryService.candidates(amount, date, keyword));
    }

    @SaCheckPermission("ledger:bank:match")
    @PostMapping("/match")
    public R<Void> match(@Valid @RequestBody BankMatchBo bo) {
        queryService.match(bo);
        return R.ok();
    }

    @SaCheckPermission("ledger:bank:match")
    @PostMapping("/unmatch")
    public R<Void> unmatch(@Valid @RequestBody BankMatchBo bo) {
        queryService.unmatch(bo.getBankType(), bo.getIds());
        return R.ok();
    }

    /** 建行收费行关联转账（BR-004 手续费并入该笔转账成本） */
    @SaCheckPermission("ledger:bank:fee")
    @PostMapping("/fee/link")
    public R<Void> feeLink(@Valid @RequestBody BankFeeLinkBo bo) {
        queryService.feeLink(bo);
        return R.ok();
    }
}
