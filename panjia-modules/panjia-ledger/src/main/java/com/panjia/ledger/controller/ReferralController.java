package com.panjia.ledger.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.panjia.common.datascope.PanjiaDataScopeService;
import com.panjia.ledger.dto.ReimbursePayAccountBo;
import com.panjia.ledger.dto.ReimbursePayAccountVO;
import com.panjia.ledger.dto.MyPayeeCardVO;
import com.panjia.ledger.dto.ReferralApplyVO;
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

import java.util.List;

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

    /** 本人收款账户（花名册工资卡），未维护返回 null */
    @SaCheckPermission("ledger:referral:add")
    @GetMapping("/my-card")
    public R<MyPayeeCardVO> myCard() {
        return R.ok(referralService.myPayeeCard(LoginHelper.getUserId()));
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

    /** 总监审核可选付款账户（门店公户默认项 + 建行私卡） */
    @SaCheckPermission("ledger:referral:list")
    @GetMapping("/{id}/pay-accounts")
    public R<List<ReimbursePayAccountVO>> payAccounts(@PathVariable Long id) {
        return R.ok(referralService.payAccountOptions(id));
    }

    /** 工作流待办审核前保存付款账户（鉴权按当前待办办理人校验，审批仍走工作流引擎） */
    @PostMapping("/{id}/audit-account")
    public R<Void> saveAuditAccount(@PathVariable Long id, @Valid @RequestBody ReimbursePayAccountBo bo) {
        referralService.saveAuditAccount(id, bo.getPayAccountId());
        return R.ok();
    }

    /** 出纳确认已转账（附图 + 交易流水号），同步部门收支 */
    @SaCheckPermission("ledger:referral:pay")
    @PostMapping("/{id}/paid")
    public R<Void> confirmPaid(@PathVariable Long id, @Valid @RequestBody ReferralPaidBo bo) {
        referralService.confirmPaid(id, bo, LoginHelper.getUserId());
        return R.ok();
    }

    /** 本人上传转账记录（收款对象为本人的推荐奖） */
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
