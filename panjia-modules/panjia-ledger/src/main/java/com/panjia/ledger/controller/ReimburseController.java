package com.panjia.ledger.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.panjia.common.datascope.PanjiaDataScopeService;
import com.panjia.ledger.dto.BankMatchCandidateVO;
import com.panjia.ledger.dto.MyPayeeCardVO;
import com.panjia.ledger.dto.ReimburseApplyVO;
import com.panjia.ledger.dto.ReimburseAuditBo;
import com.panjia.ledger.dto.ReimburseCreateBo;
import com.panjia.ledger.dto.ReimbursePayAccountBo;
import com.panjia.ledger.dto.ReimbursePayAccountVO;
import com.panjia.ledger.dto.ReimbursePaidBo;
import com.panjia.ledger.dto.ReimburseQuery;
import com.panjia.ledger.dto.ReimburseVoidBo;
import com.panjia.ledger.service.BankStatementQueryService;
import com.panjia.ledger.service.ReimburseService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.core.domain.R;
import org.dromara.common.mybatis.core.page.PageQuery;
import org.dromara.common.satoken.utils.LoginHelper;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 报销管理（模块二：F-010 发起 / F-011 作废）。
 */
@RestController
@RequestMapping("/ledger/reimburse")
@RequiredArgsConstructor
public class ReimburseController {

    private final ReimburseService reimburseService;
    private final BankStatementQueryService bankStatementQueryService;
    private final PanjiaDataScopeService dataScopeService;

    @SaCheckPermission("ledger:reimburse:list")
    @GetMapping("/list")
    public R<PageResult<ReimburseApplyVO>> list(ReimburseQuery query, PageQuery pageQuery) {
        return R.ok(reimburseService.list(query, pageQuery, dataScopeService.resolve(), LoginHelper.getUserId()));
    }

    @SaCheckPermission("ledger:reimburse:list")
    @GetMapping("/{id}")
    public R<ReimburseApplyVO> detail(@PathVariable Long id) {
        return R.ok(reimburseService.detail(id));
    }

    /** 报销发起页可选支出科目（全量启用支出科目，前端做二级→三级级联） */
    @SaCheckPermission("ledger:reimburse:add")
    @GetMapping("/subject-options")
    public R<List<com.panjia.ledger.domain.LedgerSubject>> subjectOptions() {
        return R.ok(reimburseService.expenseSubjectOptions());
    }

    /** 本人收款账户（花名册工资卡），未维护返回 null */
    @SaCheckPermission("ledger:reimburse:add")
    @GetMapping("/my-card")
    public R<MyPayeeCardVO> myCard() {
        return R.ok(reimburseService.myPayeeCard(LoginHelper.getUserId()));
    }

    @SaCheckPermission("ledger:reimburse:add")
    @PostMapping
    public R<Long> create(@Valid @RequestBody ReimburseCreateBo bo) {
        return R.ok(reimburseService.create(bo, LoginHelper.getUserId(), LoginHelper.getDeptId()));
    }

    @SaCheckPermission("ledger:reimburse:add")
    @PostMapping("/{id}/withdraw")
    public R<Void> withdraw(@PathVariable Long id) {
        reimburseService.withdraw(id, LoginHelper.getUserId());
        return R.ok();
    }

    /** 总监审核可选付款账户（门店公户默认项 + 建行私卡） */
    @SaCheckPermission("ledger:reimburse:list")
    @GetMapping("/{id}/pay-accounts")
    public R<List<ReimbursePayAccountVO>> payAccounts(@PathVariable Long id) {
        return R.ok(reimburseService.payAccountOptions(id));
    }

    /** 工作流待办审核前保存付款账户（不改变单据状态，审批仍走工作流引擎） */
    @SaCheckPermission("ledger:reimburse:audit")
    @PostMapping("/{id}/audit-account")
    public R<Void> saveAuditAccount(@PathVariable Long id, @Valid @RequestBody ReimbursePayAccountBo bo) {
        reimburseService.saveAuditAccount(id, bo.getPayAccountId());
        return R.ok();
    }

    /** 总监审核：通过时必须指定付款账户 */
    @SaCheckPermission("ledger:reimburse:audit")
    @PostMapping("/{id}/audit")
    public R<Void> audit(@PathVariable Long id, @Valid @RequestBody ReimburseAuditBo bo) {
        reimburseService.audit(id, bo, LoginHelper.getUserId());
        return R.ok();
    }

    /** 出纳确认已转账（附图 + 交易流水号），并同步部门收支成本 */
    @SaCheckPermission("ledger:reimburse:pay")
    @PostMapping("/{id}/paid")
    public R<Void> confirmPaid(@PathVariable Long id, @Valid @RequestBody ReimbursePaidBo bo) {
        reimburseService.confirmPaid(id, bo, LoginHelper.getUserId());
        return R.ok();
    }

    /** 申请作废（需总监审核） */
    @SaCheckPermission("ledger:reimburse:void")
    @PostMapping("/{id}/void")
    public R<Void> requestVoid(@PathVariable Long id, @Valid @RequestBody ReimburseVoidBo bo) {
        reimburseService.requestVoid(id, bo, LoginHelper.getUserId());
        return R.ok();
    }

    /** 在途任务认领（角色后补授权时使用） */
    @SaCheckPermission("ledger:reimburse:list")
    @PostMapping("/{id}/claim")
    public R<Boolean> claim(@PathVariable Long id,
                            @RequestParam(defaultValue = "false") boolean voidFlow) {
        return R.ok(reimburseService.claim(id, voidFlow));
    }

    /** 建行流水人工匹配候选 */
    @SaCheckPermission("ledger:reimburse:list")
    @GetMapping("/match-candidates")
    public R<List<BankMatchCandidateVO>> matchCandidates(
        @RequestParam(required = false) BigDecimal amount,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime date,
        @RequestParam(required = false) String keyword) {
        return R.ok(bankStatementQueryService.candidates(amount, date, keyword));
    }
}
