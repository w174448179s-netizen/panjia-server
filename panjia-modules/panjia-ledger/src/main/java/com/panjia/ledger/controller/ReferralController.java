package com.panjia.ledger.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.panjia.common.datascope.PanjiaDataScopeService;
import com.panjia.ledger.dto.ReferralApplyVO;
import com.panjia.ledger.dto.ReferralAuditBo;
import com.panjia.ledger.dto.ReferralContractCheckVO;
import com.panjia.ledger.dto.ReferralCreateBo;
import com.panjia.ledger.dto.ReferralPaidBo;
import com.panjia.ledger.dto.ReferralQuery;
import com.panjia.ledger.dto.ReferralReceiptBo;
import com.panjia.ledger.dto.ReferralVoidBo;
import com.panjia.ledger.service.ReferralService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.core.domain.R;
import org.dromara.common.mybatis.core.page.PageQuery;
import org.dromara.common.satoken.utils.LoginHelper;
import org.springframework.web.bind.annotation.*;

/**
 * 老客户推荐奖（模块三：F-020 发起 / F-021 作废）。
 */
@RestController
@RequestMapping("/ledger/referral")
@RequiredArgsConstructor
public class ReferralController {

    private final ReferralService referralService;
    private final PanjiaDataScopeService dataScopeService;

    @SaCheckPermission("ledger:referral:list")
    @GetMapping("/list")
    public R<PageResult<ReferralApplyVO>> list(ReferralQuery query, PageQuery pageQuery) {
        return R.ok(referralService.list(query, pageQuery, dataScopeService.resolve(), LoginHelper.getUserId()));
    }

    @SaCheckPermission("ledger:referral:list")
    @GetMapping("/{id}")
    public R<ReferralApplyVO> detail(@PathVariable Long id) {
        return R.ok(referralService.detail(id));
    }

    /** 合同号新签业绩校验：未命中时发起页要求补录新签业绩信息 */
    @SaCheckPermission("ledger:referral:add")
    @GetMapping("/contract-check")
    public R<ReferralContractCheckVO> contractCheck(@RequestParam String contractNo) {
        return R.ok(referralService.checkContract(contractNo));
    }

    @SaCheckPermission("ledger:referral:add")
    @PostMapping
    public R<Long> create(@Valid @RequestBody ReferralCreateBo bo) {
        return R.ok(referralService.create(bo, LoginHelper.getUserId(), LoginHelper.getDeptId()));
    }

    @SaCheckPermission("ledger:referral:add")
    @PostMapping("/{id}/withdraw")
    public R<Void> withdraw(@PathVariable Long id) {
        referralService.withdraw(id, LoginHelper.getUserId());
        return R.ok();
    }

    /** 总监审核（通过时必须选择付款账户） */
    @SaCheckPermission("ledger:referral:audit")
    @PostMapping("/{id}/audit")
    public R<Void> audit(@PathVariable Long id, @Valid @RequestBody ReferralAuditBo bo) {
        referralService.audit(id, bo, LoginHelper.getUserId());
        return R.ok();
    }

    /** 出纳确认已转账（附图 + 交易流水号），同步部门收支 */
    @SaCheckPermission("ledger:referral:pay")
    @PostMapping("/{id}/paid")
    public R<Void> confirmPaid(@PathVariable Long id, @Valid @RequestBody ReferralPaidBo bo) {
        referralService.confirmPaid(id, bo, LoginHelper.getUserId());
        return R.ok();
    }

    /** 店长上传转账记录（转给店长的推荐奖） */
    @SaCheckPermission("ledger:referral:receipt")
    @PostMapping("/{id}/receipt")
    public R<Void> uploadReceipt(@PathVariable Long id, @Valid @RequestBody ReferralReceiptBo bo) {
        referralService.uploadReceipt(id, bo, LoginHelper.getUserId());
        return R.ok();
    }

    /** 申请作废（需总监审核） */
    @SaCheckPermission("ledger:referral:void")
    @PostMapping("/{id}/void")
    public R<Void> requestVoid(@PathVariable Long id, @Valid @RequestBody ReferralVoidBo bo) {
        referralService.requestVoid(id, bo, LoginHelper.getUserId());
        return R.ok();
    }

    /** 在途任务认领（角色后补授权时使用） */
    @SaCheckPermission("ledger:referral:list")
    @PostMapping("/{id}/claim")
    public R<Boolean> claim(@PathVariable Long id,
                            @RequestParam(defaultValue = "false") boolean voidFlow) {
        return R.ok(referralService.claim(id, voidFlow));
    }
}
