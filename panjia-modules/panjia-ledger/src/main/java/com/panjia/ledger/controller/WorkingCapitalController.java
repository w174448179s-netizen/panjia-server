package com.panjia.ledger.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.panjia.common.datascope.PanjiaDataScopeService;
import com.panjia.ledger.dto.WorkingCapitalVO;
import com.panjia.ledger.service.WorkingCapitalService;
import lombok.RequiredArgsConstructor;
import org.dromara.common.core.domain.R;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 流动资金管理表。
 */
@RestController
@RequestMapping("/ledger/report")
@RequiredArgsConstructor
public class WorkingCapitalController {

    private final WorkingCapitalService workingCapitalService;
    private final PanjiaDataScopeService dataScopeService;

    @SaCheckPermission("ledger:report:wc")
    @GetMapping("/working-capital")
    public R<WorkingCapitalVO> workingCapital(@RequestParam String period) {
        return R.ok(workingCapitalService.report(period, dataScopeService.resolve()));
    }
}
