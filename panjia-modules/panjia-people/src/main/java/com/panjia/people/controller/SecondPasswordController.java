package com.panjia.people.controller;

import cn.hutool.crypto.digest.BCrypt;
import com.panjia.contracts.dto.EmployeeMainDataDTO;
import com.panjia.contracts.port.EmployeeCredentialPort;
import com.panjia.contracts.port.EmployeeMainDataQueryPort;
import lombok.RequiredArgsConstructor;
import org.dromara.common.core.domain.R;
import org.dromara.common.satoken.utils.LoginHelper;
import org.dromara.common.web.core.BaseController;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.Map;

/**
 * 菜单二次密码（与工资/合同查询密码共用同一套员工凭据）。
 * <p>
 * 哪些菜单需要二次密码由 sys_menu.second_pwd 配置，前端按路由 meta 统一发起校验，
 * 本控制器只负责校验/首次设置，不再绑定具体业务菜单。
 */
@Validated
@RequiredArgsConstructor
@RestController
@RequestMapping("/people/second-password")
public class SecondPasswordController extends BaseController {

    private final EmployeeMainDataQueryPort employeeMainDataQueryPort;
    private final EmployeeCredentialPort employeeCredentialPort;

    /**
     * 当前登录员工是否已设置二次密码。
     */
    @GetMapping("/status")
    public R<Map<String, Boolean>> status() {
        EmployeeMainDataDTO emp = currentEmployee();
        Map<String, Boolean> result = new HashMap<>(2);
        result.put("hasPassword", emp != null && employeeMainDataQueryPort.getSalaryQueryPasswordHash(emp.getEmployeeId()) != null);
        return R.ok(result);
    }

    /**
     * 校验二次密码。
     */
    @PostMapping("/verify")
    public R<Void> verify(@RequestBody Map<String, String> body) {
        String password = body.get("password");
        if (password == null || password.isBlank()) {
            return R.fail("密码不能为空");
        }
        EmployeeMainDataDTO emp = currentEmployee();
        if (emp == null) {
            return R.fail("员工身份不存在");
        }
        String hash = employeeMainDataQueryPort.getSalaryQueryPasswordHash(emp.getEmployeeId());
        if (hash == null) {
            return R.fail("尚未设置二次密码，请先设置");
        }
        if (!BCrypt.checkpw(password, hash)) {
            return R.fail("密码错误");
        }
        return R.ok();
    }

    /**
     * 首次设置/更新二次密码（已有密码时需校验 oldPassword）。
     */
    @PutMapping
    public R<Void> setPassword(@RequestBody Map<String, String> body) {
        String password = body.get("password");
        if (password == null || password.length() < 4) {
            return R.fail("密码长度至少 4 位");
        }
        EmployeeMainDataDTO emp = currentEmployee();
        if (emp == null) {
            return R.fail("员工身份不存在");
        }
        String hash = employeeMainDataQueryPort.getSalaryQueryPasswordHash(emp.getEmployeeId());
        if (hash != null) {
            String oldPassword = body.get("oldPassword");
            if (oldPassword == null || !BCrypt.checkpw(oldPassword, hash)) {
                return R.fail("原密码错误");
            }
        }
        employeeCredentialPort.setSalaryQueryPassword(emp.getEmployeeId(), password);
        return R.ok();
    }

    private EmployeeMainDataDTO currentEmployee() {
        return employeeMainDataQueryPort.getByUserId(LoginHelper.getUserId());
    }
}
