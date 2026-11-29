package com.panjia.people.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.dev33.satoken.annotation.SaMode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.core.domain.R;
import org.dromara.common.log.annotation.Log;
import org.dromara.common.log.enums.BusinessType;
import org.dromara.common.mybatis.core.page.PageQuery;
import org.dromara.common.satoken.utils.LoginHelper;
import org.dromara.common.web.core.BaseController;
import com.panjia.common.datascope.PanjiaDataScopeResult;
import com.panjia.common.datascope.PanjiaDataScopeService;
import com.panjia.people.domain.PeopleImportBatch;
import com.panjia.people.domain.PeopleImportIssue;
import com.panjia.people.dto.ChangeLogVO;
import com.panjia.people.dto.DeptNode;
import com.panjia.people.dto.EmployeeCreateDTO;
import com.panjia.people.dto.EmployeeImportQuery;
import com.panjia.people.dto.EmployeeQuery;
import com.panjia.people.dto.EmployeeUpdateDTO;
import com.panjia.people.dto.EmployeeVO;
import com.panjia.people.dto.PostOption;
import com.panjia.people.dto.VirtualEmployeeCandidateVO;
import com.panjia.people.dto.VirtualEmployeeInitDTO;
import com.panjia.people.dto.VirtualEmployeeInitResultVO;
import com.panjia.people.port.DeptPort;
import com.panjia.people.port.PostRolePort;
import com.panjia.people.service.EmployeeImportService;
import com.panjia.people.service.EmployeeService;
import com.panjia.people.service.PeopleImportTemplateBridge;
import com.panjia.importutil.export.TemplateExporter;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 员工管理（V6.0：主数据 + 算薪事实 + 岗位角色同步 + 员工导入）。
 * <p>
 * 无删除接口：离职 = status 改 LEFT（账户禁用，数据保留）。
 * 员工导入 V6.0 回迁本域：两阶段诊断 + 单一大事务落地，复用 common-import-util 工具层。
 */
@Slf4j
@Validated
@RequiredArgsConstructor
@RestController
@RequestMapping("/people/employee")
public class EmployeeController extends BaseController {

    private final EmployeeService employeeService;
    private final EmployeeImportService employeeImportService;
    private final PeopleImportTemplateBridge templateBridge;
    private final PostRolePort postRolePort;
    private final DeptPort deptPort;
    private final com.panjia.contracts.port.PerfSchemeQueryPort perfSchemeQueryPort;
    private final com.panjia.people.service.EmployeeExcelExporter employeeExcelExporter;
    private final PanjiaDataScopeService dataScopeService;

    /**
     * 绩效方案清单（员工编辑表单指派下拉数据源；方案本体由薪酬域配置维护）。
     */
    @SaCheckPermission(value = {"people:employee:list", "payroll:rule:list"}, mode = SaMode.OR)
    @GetMapping("/perf-schemes")
    public R<List<com.panjia.contracts.dto.PerfSchemeDTO>> perfSchemes() {
        return R.ok(perfSchemeQueryPort.listSchemes());
    }

    /**
     * 分页查询员工列表。
     *
     * @param query     筛选条件
     * @param pageQuery 分页参数
     * @return 员工分页
     */
    @SaCheckPermission("people:employee:list")
    @GetMapping("/list")
    public R<PageResult<EmployeeVO>> list(EmployeeQuery query, PageQuery pageQuery) {
        return R.ok(employeeService.pageList(query, pageQuery));
    }

    /**
     * 员工详情（基本信息 + 算薪配置 + 岗位）。
     *
     * @param employeeId 员工 ID
     * @return 员工详情
     */
    @SaCheckPermission("people:employee:list")
    @GetMapping("/{employeeId}")
    public R<EmployeeVO> getInfo(@PathVariable Long employeeId) {
        return R.ok(employeeService.getDetail(employeeId));
    }

    /**
     * 新增员工（建员工 + 系统账户 + 岗位/角色 + 初始算薪事实）。
     *
     * @param dto 新增请求
     * @return 员工 ID
     */
    @SaCheckPermission("people:employee:add")
    @Log(title = "员工管理", businessType = BusinessType.INSERT)
    @PostMapping
    public R<Long> add(@Validated @RequestBody EmployeeCreateDTO dto) {
        return R.ok("新增成功", employeeService.createEmployee(dto, LoginHelper.getUserId()));
    }

    /**
     * 修改员工（统一 diff：部门/岗位同步系统，职级/开关走事实变更）。
     *
     * @param employeeId 员工 ID
     * @param dto        修改请求
     * @return 结果
     */
    @SaCheckPermission("people:employee:edit")
    @Log(title = "员工管理", businessType = BusinessType.UPDATE)
    @PutMapping("/{employeeId}")
    public R<Void> edit(@PathVariable Long employeeId, @Validated @RequestBody EmployeeUpdateDTO dto) {
        employeeService.updateEmployee(employeeId, dto, LoginHelper.getUserId());
        return R.ok();
    }

    /**
     * 重置员工工资/合同查询密码（清空后员工首次进入查询页需重新设置）。
     * <p>
     * 管理员无法查看原密码，只能重置；权限沿用员工编辑权限。
     *
     * @param employeeId 员工 ID
     * @return 结果
     */
    @SaCheckPermission("people:employee:edit")
    @Log(title = "员工管理", businessType = BusinessType.UPDATE)
    @PostMapping("/{employeeId}/reset-query-password")
    public R<Void> resetQueryPassword(@PathVariable Long employeeId) {
        employeeService.resetSalaryQueryPassword(employeeId);
        return R.ok("查询密码已重置");
    }

    /**
     * 调整算薪事实生效日期（值不变，仅平移生效日）：用于更正录入时选错生效日的场景。
     * 请求体：{ factTypes: ["MENTOR"] 或 ["ALL"]（全部项），newDate: "2026-04-01" }
     * 权限沿用员工编辑权限（同一操作环节）。
     */
    @SaCheckPermission("people:employee:edit")
    @Log(title = "员工管理", businessType = BusinessType.UPDATE)
    @PostMapping("/{employeeId}/adjust-fact-date")
    public R<Integer> adjustFactDate(@PathVariable Long employeeId, @RequestBody Map<String, Object> body) {
        @SuppressWarnings("unchecked")
        List<String> factTypes = (List<String>) body.getOrDefault("factTypes", List.of());
        LocalDate newDate = LocalDate.parse(String.valueOf(body.get("newDate")));
        return R.ok(employeeService.adjustFactDates(employeeId, factTypes, newDate, LoginHelper.getUserId()));
    }

    /**
     * 员工变更记录时间线。
     *
     * @param employeeId 员工 ID
     * @return 变更记录
     */
    @SaCheckPermission("people:employee:list")
    @GetMapping("/{employeeId}/history")
    public R<List<ChangeLogVO>> history(@PathVariable Long employeeId) {
        return R.ok(employeeService.getHistory(employeeId));
    }

    /**
     * 店组虚拟人候选列表（全部启用部门 + 店组编码 + 是否已有虚拟人）。
     *
     * @return 候选行列表
     */
    @SaCheckPermission("people:employee:list")
    @GetMapping("/virtual/candidates")
    public R<List<VirtualEmployeeCandidateVO>> virtualCandidates() {
        return R.ok(employeeService.listVirtualCandidates());
    }

    /**
     * 一键新建店组虚拟人：写入店组编码 + 幂等补建虚拟人（不建登录账户/岗位/算薪事实）。
     *
     * @param items 待建项（部门 + 店组编码）
     * @return 新建/跳过/冲突结果
     */
    @SaCheckPermission("people:employee:add")
    @Log(title = "店组虚拟人初始化", businessType = BusinessType.INSERT)
    @PostMapping("/virtual/init")
    public R<VirtualEmployeeInitResultVO> initVirtualEmployees(
            @Validated @RequestBody List<VirtualEmployeeInitDTO> items) {
        return R.ok(employeeService.initVirtualEmployees(items, LoginHelper.getUserId()));
    }

    /**
     * 岗位选项（职位多选下拉）。
     *
     * @return 岗位选项
     */
    @GetMapping("/postOptions")
    public R<List<PostOption>> postOptions() {
        return R.ok(postRolePort.listAllPosts());
    }

    /**
     * 部门树选项（门店 → 组别，不含客户根节点）。
     *
     * @return 部门树
     */
    @GetMapping("/deptTree")
    public R<List<DeptNode>> deptTree() {
        return R.ok(deptPort.listDeptTree());
    }

    /**
     * 当前登录用户的数据权限范围（按角色 sys_role.data_scope 解析）。
     * <p>
     * 前端 useDeptScope 用它裁剪门店树：unrestricted=true 时显示全部；
     * 否则仅显示 roots/deptIds 内的部门。
     *
     * @return 数据权限范围
     */
    @GetMapping("/dataScope")
    public R<Map<String, Object>> dataScope() {
        PanjiaDataScopeResult scope = dataScopeService.resolve();
        return R.ok(Map.of(
            "unrestricted", scope.isUnrestricted(),
            "selfOnly", scope.isSelfOnly(),
            "roots", scope.rootList(),
            "deptIds", scope.allowedDeptIdList() == null ? List.of() : scope.allowedDeptIdList()
        ));
    }

    /**
     * 员工导入（V6.0 回迁本域）：上传 Excel/CSV，两阶段执行（multipart/form-data）。
     * <p>
     * 阶段 A 诊断（落批次/原始行/问题清单）；诊断通过后阶段 B 单一大事务落地，
     * 任一行失败整批回滚。成功或失败均返回批次 ID，问题清单走
     * {@code GET /people/employee/import/{batchId}/issues} 查询。
     * <p>
     * 已有工号走覆盖更新：算薪数据列切换基准默认当前时间，可通过 effectiveDate 指定。
     *
     * @param query 导入请求（file 必填；effectiveDate 可选生效时间）
     * @return 导入批次 ID
     */
    @SaCheckPermission("people:employee:import")
    @Log(title = "员工导入", businessType = BusinessType.IMPORT, excludeParamNames = {"file"})
    @PostMapping("/import")
    public R<Long> importEmployees(EmployeeImportQuery query) {
        try {
            MultipartFile file = query.getFile();
            if (file == null || file.isEmpty()) {
                return R.fail("导入文件不能为空");
            }
            Long batchId = employeeImportService.importEmployees(
                file.getBytes(), file.getOriginalFilename(), LoginHelper.getUserId(), query.getEffectiveDate());
            return R.ok("导入已提交，正在后台处理", batchId);
        } catch (Exception e) {
            log.error("员工导入失败", e);
            return R.fail("员工导入失败: " + e.getMessage());
        }
    }

    /**
     * 员工导入批次列表。
     *
     * @return 批次集合
     */
    @SaCheckPermission("people:employee:import")
    @GetMapping("/import/batches")
    public R<List<PeopleImportBatch>> importBatches() {
        return R.ok(employeeImportService.listBatches());
    }

    /**
     * 员工导入批次详情（前端轮询进度用）。
     *
     * @param batchId 批次 ID
     * @return 批次
     */
    @SaCheckPermission("people:employee:import")
    @GetMapping("/import/batches/{batchId}")
    public R<PeopleImportBatch> importBatch(@PathVariable Long batchId) {
        return R.ok(employeeImportService.getBatch(batchId));
    }

    /**
     * 员工导入批次问题清单。
     *
     * @param batchId 批次 ID
     * @return 问题集合
     */
    @SaCheckPermission("people:employee:import")
    @GetMapping("/import/{batchId}/issues")
    public R<List<PeopleImportIssue>> importIssues(@PathVariable Long batchId) {
        return R.ok(employeeImportService.listIssues(batchId));
    }

    /**
     * 下载员工导入模板（根据 EMPLOYEE 模板表生成 Excel，含表头 + 示例行）。
     *
     * @param response HTTP 响应
     */
    @SaCheckPermission("people:employee:import")
    @GetMapping("/import/template")
    public void downloadImportTemplate(HttpServletResponse response) {
        com.panjia.importutil.template.model.ImportTemplate template =
            templateBridge.resolve("EMPLOYEE");
        int colCount = template.getColumns() == null ? 0 : template.getColumns().size();
        log.info("员工导入模板: code={}, columns={}", template.getTemplateCode(), colCount);
        byte[] excel = TemplateExporter.toExcel(template);
        log.info("Excel 模板生成: {} bytes", excel.length);
        String fileName = URLEncoder.encode("员工导入模板.xlsx", StandardCharsets.UTF_8);
        response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        response.setHeader("Content-Disposition", "attachment; filename=\"" + fileName + "\"");
        response.setHeader("Cache-Control", "no-cache, no-store, must-revalidate");
        response.setHeader("Pragma", "no-cache");
        response.setHeader("Expires", "0");
        response.setContentLength(excel.length);
        try (OutputStream out = response.getOutputStream()) {
            out.write(excel);
            out.flush();
        } catch (IOException e) {
            log.warn("员工导入模板下载写入失败", e);
        }
    }

    /**
     * 员工名单导出（Excel）。
     * <p>
     * 列与导入模板完全一致，支持「导出 → 编辑 → 导入」闭环：
     * 性别输出男/女、布尔列输出是/否、部门按大区/门店/组别拆列。
     * 筛选条件与列表接口相同（工号/姓名/部门/岗位/状态/性别/入职时间范围）。
     *
     * @param query    筛选条件
     * @param response HTTP 响应
     */
    @SaCheckPermission("people:employee:export")
    @GetMapping("/export")
    public void exportEmployees(EmployeeQuery query, HttpServletResponse response) {
        com.panjia.importutil.template.model.ImportTemplate template =
            templateBridge.resolve("EMPLOYEE");
        List<EmployeeVO> employees = employeeService.listForExport(query);
        byte[] excel = employeeExcelExporter.export(template.getColumns(), employees);
        String fileName = URLEncoder.encode("员工名单.xlsx", StandardCharsets.UTF_8);
        response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        response.setHeader("Content-Disposition", "attachment; filename=\"" + fileName + "\"");
        response.setHeader("Cache-Control", "no-cache, no-store, must-revalidate");
        response.setHeader("Pragma", "no-cache");
        response.setHeader("Expires", "0");
        response.setContentLength(excel.length);
        try (OutputStream out = response.getOutputStream()) {
            out.write(excel);
            out.flush();
        } catch (IOException e) {
            log.warn("员工名单导出写入失败", e);
        }
    }
}
