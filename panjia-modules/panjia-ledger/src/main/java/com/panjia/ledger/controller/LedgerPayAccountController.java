package com.panjia.ledger.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.panjia.ledger.domain.LedgerPayAccount;
import com.panjia.ledger.dto.LedgerPayAccountVO;
import com.panjia.ledger.service.LedgerPayAccountService;
import lombok.RequiredArgsConstructor;
import org.dromara.common.core.domain.R;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 付款账户配置（报销总监审核时的付款账户选项）。
 */
@RestController
@RequestMapping("/ledger/pay-account")
@RequiredArgsConstructor
public class LedgerPayAccountController {

    private final LedgerPayAccountService payAccountService;

    @SaCheckPermission("ledger:payaccount:list")
    @GetMapping("/list")
    public R<List<LedgerPayAccountVO>> list() {
        return R.ok(payAccountService.list());
    }

    @SaCheckPermission("ledger:payaccount:add")
    @PostMapping
    public R<Long> create(@RequestBody LedgerPayAccount bo) {
        return R.ok(payAccountService.create(bo));
    }

    @SaCheckPermission("ledger:payaccount:edit")
    @PutMapping
    public R<Void> update(@RequestBody LedgerPayAccount bo) {
        payAccountService.update(bo);
        return R.ok();
    }

    @SaCheckPermission("ledger:payaccount:remove")
    @DeleteMapping("/{id}")
    public R<Void> remove(@PathVariable Long id) {
        payAccountService.delete(id);
        return R.ok();
    }
}
