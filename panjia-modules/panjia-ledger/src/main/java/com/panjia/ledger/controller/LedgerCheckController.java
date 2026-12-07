package com.panjia.ledger.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.panjia.ledger.dto.CcbMatchBo;
import com.panjia.ledger.dto.LedgerCheckQuery;
import com.panjia.ledger.dto.LedgerCheckSummaryVO;
import com.panjia.ledger.dto.LedgerCheckVO;
import com.panjia.ledger.service.LedgerCheckService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.core.domain.R;
import org.dromara.common.mybatis.core.page.PageQuery;
import org.dromara.common.satoken.utils.LoginHelper;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 收支信息管理（模块四：F-030 自动复核 / F-032 核对审核流）。
 */
@RestController
@RequestMapping("/ledger/check")
@RequiredArgsConstructor
public class LedgerCheckController {

    private final LedgerCheckService checkService;

    @SaCheckPermission("ledger:check:list")
    @GetMapping("/list")
    public R<PageResult<LedgerCheckVO>> list(LedgerCheckQuery query, PageQuery pageQuery) {
        return R.ok(checkService.list(query, pageQuery));
    }

    /** 核对单详情（工作流待办展示） */
    @SaCheckPermission("ledger:check:list")
    @GetMapping("/{id}")
    public R<LedgerCheckVO> detail(@PathVariable Long id) {
        return R.ok(checkService.detail(id));
    }

    /** 月度收支自动复核汇总（银行流水 ↔ 业务单据） */
    @SaCheckPermission("ledger:check:list")
    @GetMapping("/summary")
    public R<LedgerCheckSummaryVO> summary(@RequestParam String period) {
        return R.ok(checkService.summary(period));
    }

    /** 生成/刷新月度核对单（草稿） */
    @SaCheckPermission("ledger:check:submit")
    @PostMapping("/create")
    public R<Long> create(@RequestParam String period) {
        return R.ok(checkService.createOrRefresh(period, LoginHelper.getUserId()));
    }

    /** 出纳核对完成并提交（进入总监审核工作流） */
    @SaCheckPermission("ledger:check:submit")
    @PostMapping("/{id}/submit")
    public R<Void> submit(@PathVariable Long id) {
        checkService.submit(id, LoginHelper.getUserId());
        return R.ok();
    }

    /** 对公流水自动复核匹配 */
    @SaCheckPermission("ledger:check:match")
    @PostMapping("/auto-match")
    public R<Integer> autoMatch(@RequestParam String period) {
        return R.ok(checkService.autoMatchCorp(period));
    }

    /** 建行流水人工匹配候选 */
    @SaCheckPermission("ledger:check:match")
    @GetMapping("/ccb-candidates")
    public R<List<LedgerCheckSummaryVO.DocRow>> ccbCandidates(@RequestParam Long statementId) {
        return R.ok(checkService.ccbCandidates(statementId));
    }

    /** 建行流水人工匹配 */
    @SaCheckPermission("ledger:check:match")
    @PostMapping("/ccb-match")
    public R<Void> ccbMatch(@Valid @RequestBody CcbMatchBo bo) {
        checkService.manualMatchCcb(bo);
        return R.ok();
    }
}
