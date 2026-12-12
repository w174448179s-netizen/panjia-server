package com.panjia.ledger.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.panjia.common.datascope.PanjiaDataScopeService;
import com.panjia.ledger.dto.BusinessDashboardVO;
import com.panjia.ledger.service.BusinessDashboardService;
import lombok.RequiredArgsConstructor;
import org.dromara.common.core.domain.R;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 业务分析看板。
 */
@RestController
@RequestMapping("/ledger/report")
@RequiredArgsConstructor
public class BusinessDashboardController {

    private final BusinessDashboardService businessDashboardService;
    private final PanjiaDataScopeService dataScopeService;

    @SaCheckPermission("ledger:report:biz")
    @GetMapping("/business-dashboard")
    public R<BusinessDashboardVO> dashboard(@RequestParam String period) {
        return R.ok(businessDashboardService.dashboard(period, dataScopeService.resolve()));
    }
}
