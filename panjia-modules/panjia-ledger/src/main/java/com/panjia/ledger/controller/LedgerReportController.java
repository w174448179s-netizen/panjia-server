package com.panjia.ledger.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.panjia.common.datascope.PanjiaDataScopeService;
import com.panjia.ledger.dto.LedgerDrilldownVO;
import com.panjia.ledger.dto.LedgerReportVO;
import com.panjia.ledger.service.LedgerReportService;
import lombok.RequiredArgsConstructor;
import org.dromara.common.core.domain.R;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 部门收支分析报表。
 */
@RestController
@RequestMapping("/ledger/report")
@RequiredArgsConstructor
public class LedgerReportController {

    private final LedgerReportService reportService;
    private final PanjiaDataScopeService dataScopeService;

    @SaCheckPermission("ledger:dept:list")
    @GetMapping
    public R<LedgerReportVO> report(@RequestParam String period) {
        return R.ok(reportService.report(period, dataScopeService.resolve()));
    }

    /** F-031 明细钻取：点击部门收支表金额，查看关联的收支登记信息 */
    @SaCheckPermission("ledger:dept:list")
    @GetMapping("/drilldown")
    public R<List<LedgerDrilldownVO>> drilldown(@RequestParam String period,
                                                @RequestParam Long subjectId,
                                                @RequestParam(required = false) Long deptId) {
        return R.ok(reportService.drilldown(period, subjectId, deptId));
    }
}
