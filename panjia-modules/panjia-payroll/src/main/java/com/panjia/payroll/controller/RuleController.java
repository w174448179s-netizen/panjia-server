package com.panjia.payroll.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.dev33.satoken.annotation.SaMode;
import com.panjia.contracts.port.PeopleQueryPort;
import com.panjia.payroll.controller.dto.StoreDeptVo;
import com.panjia.payroll.domain.ConversionRule;
import com.panjia.payroll.domain.DeptMonthlyConfig;
import com.panjia.payroll.domain.PerfScheme;
import com.panjia.payroll.domain.PolicyRule;
import com.panjia.payroll.domain.RankRule;
import com.panjia.payroll.domain.RuleSnapshot;
import com.panjia.payroll.service.DeptMonthlyConfigService;
import com.panjia.payroll.service.RuleService;
import lombok.RequiredArgsConstructor;
import org.dromara.common.core.domain.R;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 薪酬规则配置（职级/政策/折算，按生效版本计算；门店配置支持显式修正历史版本）。
 * <p>配置类接口仅对持有「薪酬规则配置」权限的角色开放（当前仅超管），
 * 避免任意登录用户改写算薪口径。</p>
 */
@RestController
@RequestMapping("/payroll/rule")
@RequiredArgsConstructor
public class RuleController {

    private final RuleService ruleService;
    private final DeptMonthlyConfigService deptMonthlyConfigService;
    private final PeopleQueryPort peopleQueryPort;

    @SaCheckPermission("payroll:rule:list")
    @GetMapping("/rank")
    public R<List<RankRule>> rankList() {
        return R.ok(ruleService.listRankRules());
    }

    @SaCheckPermission("payroll:rule:list")
    @PostMapping("/rank")
    public R<Void> saveRank(@RequestBody RankRule rule) {
        ruleService.saveRankRule(rule);
        return R.ok();
    }

    @SaCheckPermission("payroll:rule:list")
    @GetMapping("/policy")
    public R<List<PolicyRule>> policyList() {
        return R.ok(ruleService.listPolicyRules());
    }

    @SaCheckPermission("payroll:rule:list")
    @PostMapping("/policy")
    public R<Void> savePolicy(@RequestBody PolicyRule rule) {
        ruleService.savePolicyRule(rule);
        return R.ok();
    }

    /** 修正指定门店配置历史版本。 */
    @SaCheckPermission("payroll:rule:list")
    @PutMapping("/policy/{id}")
    public R<Void> updateDeptPolicy(@PathVariable Long id, @RequestBody PolicyRule rule) {
        rule.setId(id);
        ruleService.updateDeptPolicyRule(rule);
        return R.ok();
    }

    @SaCheckPermission("payroll:rule:list")
    @GetMapping("/conversion")
    public R<List<ConversionRule>> conversionList() {
        return R.ok(ruleService.listConversionRules());
    }

    @SaCheckPermission("payroll:rule:list")
    @PostMapping("/conversion")
    public R<Void> saveConversion(@RequestBody ConversionRule rule) {
        ruleService.saveConversionRule(rule);
        return R.ok();
    }

    /** 绩效方案列表（方案配置页维护；员工域指派经 PerfSchemeQueryPort 读取） */
    @SaCheckPermission("payroll:rule:list")
    @GetMapping("/perf-scheme")
    public R<List<PerfScheme>> perfSchemeList() {
        return R.ok(ruleService.listPerfSchemes());
    }

    /** 保存绩效方案（code 存在则更新；默认方案唯一） */
    @SaCheckPermission("payroll:rule:list")
    @PostMapping("/perf-scheme")
    public R<Void> savePerfScheme(@RequestBody PerfScheme scheme) {
        ruleService.savePerfScheme(scheme);
        return R.ok();
    }

    /** 薪酬配置页部门枚举：有在职/兼职员工挂靠的部门（含业务组、门店、总监所在根部门），
     *  保证「哪个部门下有人就有对应配置行」；同时保留全部业务组，便于为新组预配置。
     *  配置与算薪取数统一按员工所属 deptId。 */
    @SaCheckPermission(value = {"payroll:rule:list", "payroll:batch:list"}, mode = SaMode.OR)
    @GetMapping("/stores")
    public R<List<StoreDeptVo>> storeList() {
        Map<Long, String> stores = peopleQueryPort.findStoreDepts();
        Map<Long, String> depts = new java.util.LinkedHashMap<>(peopleQueryPort.findStaffedDepts());
        stores.forEach(depts::putIfAbsent);
        return R.ok(depts.entrySet().stream()
            .map(e -> new StoreDeptVo(e.getKey(), e.getValue(), stores.containsKey(e.getKey())))
            .toList());
    }

    /** 门店月度配置列表（新签与结佣差额等，按月份）。 */
    @SaCheckPermission(value = {"payroll:rule:list", "payroll:batch:list"}, mode = SaMode.OR)
    @GetMapping("/dept-monthly")
    public R<List<DeptMonthlyConfig>> deptMonthlyList(@RequestParam String period) {
        return R.ok(deptMonthlyConfigService.listByPeriod(period));
    }

    /** 批量保存某月门店月度配置（按 dept_id+period upsert）。 */
    @SaCheckPermission("payroll:rule:list")
    @PostMapping("/dept-monthly")
    public R<Void> saveDeptMonthly(@RequestParam String period,
                                   @RequestBody List<DeptMonthlyConfig> rows) {
        deptMonthlyConfigService.saveRows(period, rows);
        return R.ok();
    }

    /** 批次规则快照：算薪批次页与规则页都可能读取，故取二者权限之一的 OR 语义。 */
    @SaCheckPermission(value = {"payroll:rule:list", "payroll:batch:list"}, mode = SaMode.OR)
    @GetMapping("/snapshot/{batchId}")
    public R<RuleSnapshot> snapshot(@PathVariable Long batchId) {
        return R.ok(ruleService.getSnapshot(batchId));
    }
}
