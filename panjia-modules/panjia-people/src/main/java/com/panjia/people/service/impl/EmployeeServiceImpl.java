package com.panjia.people.service.impl;

import cn.hutool.core.bean.BeanUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.panjia.people.domain.ChangeLog;
import com.panjia.people.domain.Employee;
import com.panjia.people.domain.EmployeeStatus;
import com.panjia.people.domain.FactType;
import com.panjia.people.domain.SalaryFact;
import com.panjia.people.domain.SalaryRecord;
import com.panjia.people.dto.AccountUserInfo;
import com.panjia.people.dto.ChangeLogVO;
import com.panjia.people.dto.DeptCategoryInfo;
import com.panjia.people.dto.EmployeeCreateDTO;
import com.panjia.people.dto.EmployeeQuery;
import com.panjia.people.dto.EmployeeUpdateDTO;
import com.panjia.people.dto.EmployeeVO;
import com.panjia.people.dto.VirtualEmployeeCandidateVO;
import com.panjia.people.dto.VirtualEmployeeInitDTO;
import com.panjia.people.dto.VirtualEmployeeInitResultVO;
import com.panjia.people.mapper.ChangeLogMapper;
import com.panjia.people.mapper.EmployeeMapper;
import com.panjia.people.mapper.SalaryFactMapper;
import com.panjia.people.mapper.SalaryRecordMapper;
import com.panjia.common.datascope.PanjiaDataScopeResult;
import com.panjia.common.datascope.PanjiaDataScopeService;
import com.panjia.common.util.DeptScopeUtils;
import com.panjia.people.port.AccountPort;
import com.panjia.people.port.DeptPort;
import com.panjia.people.service.EmployeeService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.core.exception.ServiceException;
import org.dromara.common.core.utils.StringUtils;
import org.dromara.common.mybatis.core.page.PageQuery;
import org.dromara.common.satoken.utils.LoginHelper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 员工服务实现（V5.2）。
 * <p>
 * 只依赖 Port 接口操作 sys_*；变更统一走 {@code changeFact}（闭开区间），
 * 部门/岗位变更同事务同步账户，离职禁用账户。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EmployeeServiceImpl implements EmployeeService {

    /** 变更字段：入职初始化 */
    private static final String CHANGE_FIELD_ALL = "ALL";
    /** 变更字段：归属部门 */
    private static final String CHANGE_FIELD_DEPT = "DEPT";
    /** 变更字段：岗位与角色 */
    private static final String CHANGE_FIELD_POSTS = "POSTS";
    /** 变更字段：生效日调整（值不变，仅平移事实生效日） */
    private static final String CHANGE_FIELD_EFFECTIVE = "EFFECTIVE";
    /** 布尔事实真值 */
    private static final String BOOL_TRUE = "true";
    /** 布尔事实假值 */
    private static final String BOOL_FALSE = "false";
    /** 社保状态：本公司缴纳 */
    private static final String SOCIAL_STATUS_COMPANY = "COMPANY";
    /** 社保状态：他处已缴 */
    private static final String SOCIAL_STATUS_EXTERNAL = "EXTERNAL";
    /** 社保状态：未缴纳 */
    private static final String SOCIAL_STATUS_NONE = "NONE";
    /** 旧数据「他处已缴」金额哨兵上限（严格小于） */
    private static final java.math.BigDecimal EXTERNAL_SOCIAL_FEE_LIMIT = new java.math.BigDecimal("0.1");
    /** 无伯乐时 MENTOR 事实存储值 */
    private static final String NO_MENTOR = "";
    /**
     * 门店虚拟角色人识别方式（2026-09-28 改）：
     * 原方案虚拟人工号以 99999 开头识别；现改为「工号 = 店组编码」，
     * 即虚拟人 employee_code 直接等于 sys_dept.dept_category（如 CD_15_1696157）。
     * 初始化脚本见 script/sql/init_virtual_roles.sql。
     */
    private static final Long SYSTEM_OPERATOR_ID = 0L;

    private final EmployeeMapper employeeMapper;
    private final SalaryFactMapper salaryFactMapper;
    private final SalaryRecordMapper salaryRecordMapper;
    private final ChangeLogMapper changeLogMapper;
    private final AccountPort accountPort;
    private final DeptPort deptPort;
    private final PanjiaDataScopeService dataScopeService;
    private final com.panjia.contracts.port.PerfSchemeQueryPort perfSchemeQueryPort;

    // ==================== 查询 ====================

    /**
     * 行级数据权限校验：当前登录用户是否有权访问指定部门的员工数据。
     * 超管 / 无归属部门 / 无登录上下文（内部定时任务）→ 不限制；其余角色仅本部门（含下级）可见。
     */
    private void assertEmployeeDeptScope(Long deptId) {
        List<Long> scope = DeptScopeUtils.selfDeptSubtree(deptPort::findDeptAndChildIds);
        if (scope != null && (deptId == null || !scope.contains(deptId))) {
            throw new ServiceException("无权访问该员工数据");
        }
    }

    @Override
    public PageResult<EmployeeVO> pageList(EmployeeQuery query, PageQuery pageQuery) {
        LambdaQueryWrapper<Employee> wrapper = buildListWrapper(query);
        Page<Employee> page = employeeMapper.selectPageWithDataScope(pageQuery.build(), wrapper);
        List<EmployeeVO> vos = page.getRecords().stream().map(this::toVO).toList();
        enrich(vos);
        return PageResult.build(vos, page.getTotal());
    }

    @Override
    public List<EmployeeVO> listForExport(EmployeeQuery query) {
        LambdaQueryWrapper<Employee> wrapper = buildListWrapper(query);
        List<Employee> emps = employeeMapper.selectListWithDataScope(wrapper);
        List<EmployeeVO> vos = emps.stream().map(this::toVO).toList();
        enrich(vos);
        return vos;
    }

    /**
     * 列表/导出共用的筛选 + 排序条件构造。
     */
    private LambdaQueryWrapper<Employee> buildListWrapper(EmployeeQuery query) {
        List<EmployeeStatus> statuses = EmployeeStatus.fromCodes(query.getStatus());
        LambdaQueryWrapper<Employee> wrapper = new LambdaQueryWrapper<Employee>()
            .like(StringUtils.isNotBlank(query.getEmployeeCode()), Employee::getEmployeeCode, query.getEmployeeCode())
            .like(StringUtils.isNotBlank(query.getEmployeeName()), Employee::getEmployeeName, query.getEmployeeName())
            .in(!statuses.isEmpty(), Employee::getStatus, statuses)
            .eq(StringUtils.isNotBlank(query.getGender()), Employee::getGender, query.getGender())
            .ge(query.getHireDateBegin() != null, Employee::getHireDate, query.getHireDateBegin())
            .le(query.getHireDateEnd() != null, Employee::getHireDate, query.getHireDateEnd());
        applySort(wrapper, query.getSortField(), query.getSortOrder());

        if (query.getDeptId() != null) {
            List<Long> deptIds = deptPort.findDeptAndChildIds(query.getDeptId());
            wrapper.in(Employee::getDeptId, deptIds);
        }
        // 角色数据权限（sys_role.data_scope）：不再写死本部门，完全按角色配置过滤
        PanjiaDataScopeResult scope = dataScopeService.resolve();
        if (!scope.isUnrestricted()) {
            if (scope.isSelfOnly()) {
                wrapper.eq(Employee::getUserId, LoginHelper.getUserId());
            } else if (query.getDeptId() != null) {
                if (!scope.getDeptIds().contains(query.getDeptId())) {
                    throw new ServiceException("无权访问该部门员工数据");
                }
            } else if (scope.getDeptIds().isEmpty()) {
                // 角色未配置任何部门范围 → 无数据
                wrapper.eq(Employee::getEmployeeId, -1L);
            } else {
                wrapper.in(Employee::getDeptId, scope.getDeptIds());
            }
        }
        if (StringUtils.isNotBlank(query.getPostName())) {
            List<Long> userIds = accountPort.findUserIdsByPostName(query.getPostName());
            if (userIds.isEmpty()) {
                // 无匹配岗位 → 无结果（用不可能条件短路）
                wrapper.eq(Employee::getEmployeeId, -1L);
                return wrapper;
            }
            wrapper.in(Employee::getUserId, userIds);
        }
        return wrapper;
    }

    /**
     * 列表排序：hireDate=按入职时间（asc/desc，平局按工号）；默认=录入时间倒序。
     */
    private void applySort(LambdaQueryWrapper<Employee> wrapper, String sortField, String sortOrder) {
        boolean asc = "asc".equalsIgnoreCase(sortOrder);
        if ("hireDate".equalsIgnoreCase(sortField)) {
            if (asc) {
                wrapper.orderByAsc(Employee::getHireDate).orderByAsc(Employee::getEmployeeCode);
            } else {
                wrapper.orderByDesc(Employee::getHireDate).orderByDesc(Employee::getEmployeeCode);
            }
            return;
        }
        wrapper.orderByDesc(Employee::getCreateTime).orderByDesc(Employee::getEmployeeId);
    }

    @Override
    public EmployeeVO getDetail(Long employeeId) {
        Employee emp = employeeMapper.selectById(employeeId);
        if (emp == null) {
            throw new ServiceException("员工不存在，employeeId={}", employeeId);
        }
        assertEmployeeDeptScope(emp.getDeptId());
        EmployeeVO vo = toVO(emp);
        enrich(List.of(vo));
        return vo;
    }

    @Override
    public List<ChangeLogVO> getHistory(Long employeeId) {
        Employee emp = employeeMapper.selectById(employeeId);
        if (emp == null) {
            throw new ServiceException("员工不存在，employeeId={}", employeeId);
        }
        assertEmployeeDeptScope(emp.getDeptId());
        List<ChangeLog> logs = changeLogMapper.selectByEmployee(employeeId);
        Set<Long> operatorIds = logs.stream()
            .map(ChangeLog::getOperatorId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
        Map<Long, String> operatorNames = operatorIds.isEmpty()
            ? Map.of()
            : accountPort.findNicknamesByIds(operatorIds);

        return logs.stream().map(log -> {
            ChangeLogVO vo = new ChangeLogVO();
            BeanUtil.copyProperties(log, vo);
            vo.setChangeFieldName(displayFieldName(log.getChangeField()));
            vo.setOperatorName(log.getOperatorId() != null ? operatorNames.get(log.getOperatorId()) : null);
            if (FactType.MENTOR.getCode().equals(log.getChangeField())) {
                vo.setBeforeValue(displayMentor(log.getBeforeValue()));
                vo.setAfterValue(displayMentor(log.getAfterValue()));
            } else if (FactType.SOCIAL_STATUS.getCode().equals(log.getChangeField())) {
                vo.setBeforeValue(displaySocialStatus(log.getBeforeValue()));
                vo.setAfterValue(displaySocialStatus(log.getAfterValue()));
            }
            return vo;
        }).toList();
    }

    // ==================== 新增 ====================

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long createEmployee(EmployeeCreateDTO dto, Long operatorId) {
        Long exists = employeeMapper.selectCount(new LambdaQueryWrapper<Employee>()
            .eq(Employee::getEmployeeCode, dto.getEmployeeCode()));
        if (exists != null && exists > 0) {
            throw new ServiceException("工号 {} 已存在", dto.getEmployeeCode());
        }
        // 导入侧预解析后可直传 mentorId 绕过库内查询（伯乐在本批次但尚未入库的场景）；
        // 员工管理界面路径不传 mentorId，回退到 mentorCode 走库内解析
        Long mentorId = dto.getMentorId() != null
            ? dto.getMentorId()
            : resolveMentorIdByCode(dto.getMentorCode());

        Employee emp = new Employee();
        emp.setEmployeeCode(dto.getEmployeeCode().trim());
        emp.setEmployeeName(dto.getEmployeeName().trim());
        emp.setDeptId(dto.getDeptId());
        emp.setPhone(dto.getPhone());
        emp.setIdCard(dto.getIdCard());
        emp.setResidence(dto.getResidence());
        emp.setCurrentAddress(dto.getCurrentAddress());
        emp.setGender(dto.getGender());
        emp.setBankName(dto.getBankName());
        emp.setBankBranch(dto.getBankBranch());
        emp.setBankCardNo(dto.getBankCardNo());
        emp.setReportDate(dto.getReportDate());
        emp.setHireDate(dto.getHireDate());
        EmployeeStatus status = EmployeeStatus.fromCode(dto.getStatus());
        emp.setStatus(status != null ? status : EmployeeStatus.ACTIVE);
        // 离职员工：记录离职时间（未填则取入职日）并禁用登录账户
        if (emp.getStatus() == EmployeeStatus.LEFT) {
            emp.setLeaveDate(dto.getLeaveDate() != null ? dto.getLeaveDate() : emp.getHireDate());
        }
        emp.setMentorEmployeeId(mentorId);
        emp.setRemark(dto.getRemark());
        employeeMapper.insert(emp);

        // 建系统账户 + 岗位/角色（同事务）
        Long userId = accountPort.createUser(
            emp.getEmployeeCode(), emp.getEmployeeName(), emp.getDeptId(), dto.getPostNames());
        emp.setUserId(userId);
        if (emp.getStatus() == EmployeeStatus.LEFT) {
            accountPort.disableUser(userId);
        }
        employeeMapper.updateById(emp);

        Long operator = operatorId != null ? operatorId : SYSTEM_OPERATOR_ID;
        // 事实生效粒度 = 月（算薪按月）：生效日统一收敛到当月 1 日，月末切片取数与月粒度等价
        LocalDate effect = monthStart(emp.getHireDate());
        // 8 类算薪事实初始记录（change_field=ALL，生效日=入职日）
        initFact(emp.getEmployeeId(), FactType.LEVEL, dto.getLevelCode(), effect);
        initFact(emp.getEmployeeId(), FactType.STATUS, emp.getStatus().getCode(), effect);
        initFact(emp.getEmployeeId(), FactType.DEPT, String.valueOf(emp.getDeptId()), effect);
        String socialStatus = resolveSocialStatus(dto.getSocialStatus(), dto.getSocialInsured(), dto.getSocialFee());
        boolean socialInsured = !SOCIAL_STATUS_NONE.equals(socialStatus);
        java.math.BigDecimal socialFee = SOCIAL_STATUS_EXTERNAL.equals(socialStatus)
            ? java.math.BigDecimal.ZERO : dto.getSocialFee();
        initFact(emp.getEmployeeId(), FactType.SOCIAL, boolVal(socialInsured), effect);
        initFact(emp.getEmployeeId(), FactType.SOCIAL_STATUS, socialStatus, effect);
        initFact(emp.getEmployeeId(), FactType.SOCIAL_FEE, decimalVal(socialFee), effect);
        initFact(emp.getEmployeeId(), FactType.HOUSING, boolVal(dto.getHousingInsured()), effect);
        initFact(emp.getEmployeeId(), FactType.COMMERCIAL, boolVal(dto.getCommercialInsured()), effect);
        initFact(emp.getEmployeeId(), FactType.COMMERCIAL_FEE, decimalVal(dto.getCommercialFee()), effect);
        initFact(emp.getEmployeeId(), FactType.DORMITORY, boolVal(dto.getDormitory()), effect);
        initFact(emp.getEmployeeId(), FactType.HOUSING_FUND, decimalVal(dto.getHousingFund()), effect);
        initFact(emp.getEmployeeId(), FactType.DORMITORY_FEE, decimalVal(dto.getDormitoryFee()), effect);
        initFact(emp.getEmployeeId(), FactType.PARTTIME, boolVal(dto.getParttime()), effect);
        initFact(emp.getEmployeeId(), FactType.EXCLUDE_TEAM, boolVal(dto.getExcludeTeam()), effect);
        initFact(emp.getEmployeeId(), FactType.MENTOR,
            mentorId != null ? String.valueOf(mentorId) : NO_MENTOR, effect);

        writeLog(emp.getEmployeeId(), CHANGE_FIELD_ALL, null, "入职初始化", effect, operator);
        refreshRecord(emp);

        return emp.getEmployeeId();
    }

    // ==================== 修改（统一 diff） ====================

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateEmployee(Long employeeId, EmployeeUpdateDTO dto, Long operatorId) {
        Employee emp = employeeMapper.selectById(employeeId);
        if (emp == null) {
            throw new ServiceException("员工不存在，employeeId={}", employeeId);
        }
        Long operator = operatorId != null ? operatorId : SYSTEM_OPERATOR_ID;
        // 算薪事实（职级/社保/公积金/商保/宿舍/兼职/排除团队/各项费用/绩效方案）及伯乐
        // 走时间线，必须显式传入 effectiveDate 才会处理；未传则仅修改基本信息，不触碰算薪事实。
        // 状态变更（含离职）不依赖 effectiveDate，见下方 ③ 立即生效。
        LocalDate effect = dto.getEffectiveDate() != null ? monthStart(dto.getEffectiveDate()) : null;

        // ① 基本信息直改
        if (StringUtils.isNotBlank(dto.getEmployeeName())) {
            emp.setEmployeeName(dto.getEmployeeName().trim());
        }
        if (dto.getPhone() != null) {
            emp.setPhone(dto.getPhone());
        }
        if (dto.getIdCard() != null) {
            emp.setIdCard(dto.getIdCard());
        }
        if (dto.getResidence() != null) {
            emp.setResidence(dto.getResidence());
        }
        if (dto.getCurrentAddress() != null) {
            emp.setCurrentAddress(dto.getCurrentAddress());
        }
        if (dto.getGender() != null) {
            emp.setGender(dto.getGender());
        }
        if (dto.getBankName() != null) {
            emp.setBankName(dto.getBankName());
        }
        if (dto.getBankBranch() != null) {
            emp.setBankBranch(dto.getBankBranch());
        }
        if (dto.getBankCardNo() != null) {
            emp.setBankCardNo(dto.getBankCardNo());
        }
        if (dto.getReportDate() != null) {
            emp.setReportDate(dto.getReportDate());
        }
        if (dto.getHireDate() != null) {
            emp.setHireDate(dto.getHireDate());
        }
        if (dto.getRemark() != null) {
            emp.setRemark(dto.getRemark());
        }
        if (dto.getLeaveDate() != null) {
            emp.setLeaveDate(dto.getLeaveDate());
        }

        // ②~⑤ 走时间线的事实变更（伯乐/职级/算薪开关与金额/绩效方案）
        // 仅当显式传入 effectiveDate 时才处理；仅改基本信息时不触碰，避免无意义的变更记录。
        if (effect != null) {
            // ② 伯乐（mentorCode 非 null 即参与比对；空白=解除伯乐关系）
            if (dto.getMentorCode() != null) {
                Long newMentorId = resolveMentorIdByCode(dto.getMentorCode());
                if (!Objects.equals(newMentorId, emp.getMentorEmployeeId())) {
                    changeFact(employeeId, FactType.MENTOR,
                        newMentorId != null ? String.valueOf(newMentorId) : NO_MENTOR, effect, operator);
                    emp.setMentorEmployeeId(newMentorId);
                }
            }

            // ④ 职级（只走 fact，与登录/权限无关）
            if (StringUtils.isNotBlank(dto.getLevelCode())) {
                String current = salaryFactMapper.selectValueAt(employeeId, FactType.LEVEL, effect);
                if (!dto.getLevelCode().trim().equals(current)) {
                    changeFact(employeeId, FactType.LEVEL, dto.getLevelCode().trim(), effect, operator);
                }
            }

            // ⑤ 算薪开关/金额（只走 fact）
            changeSocialFacts(employeeId, dto, effect, operator);
            changeBoolFact(employeeId, FactType.HOUSING, dto.getHousingInsured(), effect, operator);
            changeBoolFact(employeeId, FactType.COMMERCIAL, dto.getCommercialInsured(), effect, operator);
            changeDecimalFact(employeeId, FactType.COMMERCIAL_FEE, dto.getCommercialFee(), effect, operator);
            changeBoolFact(employeeId, FactType.DORMITORY, dto.getDormitory(), effect, operator);
            changeDecimalFact(employeeId, FactType.HOUSING_FUND, dto.getHousingFund(), effect, operator);
            changeDecimalFact(employeeId, FactType.DORMITORY_FEE, dto.getDormitoryFee(), effect, operator);
            changeBoolFact(employeeId, FactType.PARTTIME, dto.getParttime(), effect, operator);
            changeBoolFact(employeeId, FactType.EXCLUDE_TEAM, dto.getExcludeTeam(), effect, operator);

            // ⑤-1 绩效方案指派（null=不修改；空串=清除指派回默认方案）
            if (dto.getPerfSchemeCode() != null) {
                String target = dto.getPerfSchemeCode().trim();
                String current = salaryFactMapper.selectValueAt(employeeId, FactType.PERF_SCHEME, effect);
                if (!target.equals(current != null ? current : "")) {
                    if (!target.isEmpty()) {
                        validatePerfScheme(target, emp);
                    }
                    changeFact(employeeId, FactType.PERF_SCHEME, target, effect, operator);
                }
            }
        }

        // ③ 状态变更（立即生效，不依赖变更生效月：列表/算薪名单/账户禁用均直查员工表 status 字段，
        // STATUS 事实仅作留痕，落库生效日=离职日期所在月；未传离职日期时取当天）
        if (StringUtils.isNotBlank(dto.getStatus())) {
            EmployeeStatus newStatus = EmployeeStatus.fromCode(dto.getStatus());
            if (newStatus == null) {
                throw new ServiceException("非法员工状态：{}", dto.getStatus());
            }
            if (newStatus != emp.getStatus()) {
                LocalDate statusEffect = monthStart(dto.getLeaveDate() != null ? dto.getLeaveDate() : LocalDate.now());
                changeFact(employeeId, FactType.STATUS, newStatus.getCode(), statusEffect, operator);
                emp.setStatus(newStatus);
                if (newStatus == EmployeeStatus.LEFT) {
                    emp.setLeaveDate(dto.getLeaveDate() != null ? dto.getLeaveDate() : LocalDate.now());
                    if (emp.getUserId() != null) {
                        accountPort.disableUser(emp.getUserId());
                    }
                }
            }
        }

        // ⑥ 归属部门变更 → 同步 sys_user.dept_id（立即生效），并写 DEPT 事实时间轴
        // （生效粒度 = 月；未传变更生效月时按当月），供工资/实收按归属月解析历史部门
        if (dto.getDeptId() != null && !dto.getDeptId().equals(emp.getDeptId())) {
            LocalDate deptEffect = effect != null ? effect : monthStart(LocalDate.now());
            String beforeName = deptPort.findDeptFullName(emp.getDeptId());
            if (emp.getUserId() != null) {
                accountPort.updateDept(emp.getUserId(), dto.getDeptId());
            }
            emp.setDeptId(dto.getDeptId());
            salaryFactMapper.closeActiveAt(employeeId, FactType.DEPT, deptEffect);
            // 回填更早生效月时，删除被新区间完全覆盖的后续开放事实（同 changeFact 语义）
            salaryFactMapper.deleteOpenAfter(employeeId, FactType.DEPT, deptEffect);
            SalaryFact deptFact = new SalaryFact();
            deptFact.setEmployeeId(employeeId);
            deptFact.setFactType(FactType.DEPT);
            deptFact.setValue(String.valueOf(dto.getDeptId()));
            deptFact.setEffectiveDate(deptEffect);
            deptFact.setChangeField(FactType.DEPT.getCode());
            salaryFactMapper.insert(deptFact);
            String afterName = deptPort.findDeptFullName(dto.getDeptId());
            writeLog(employeeId, CHANGE_FIELD_DEPT, beforeName, afterName, deptEffect, operator);
        }

        // ⑦ 岗位集合变更 → 重建 sys_user_post + 推导重建 sys_user_role（先清后绑，立即生效）
        if (dto.getPostNames() != null && emp.getUserId() != null) {
            List<String> target = dto.getPostNames().stream()
                .filter(StringUtils::isNotBlank)
                .map(String::trim)
                .sorted()
                .distinct()
                .toList();
            AccountUserInfo info = accountPort.loadUser(emp.getUserId());
            List<String> current = info != null && info.getPostNames() != null
                ? info.getPostNames().stream().sorted().distinct().toList()
                : List.of();
            if (!current.equals(target)) {
                accountPort.rebuildPostsAndRoles(emp.getUserId(), target);
                writeLog(employeeId, CHANGE_FIELD_POSTS,
                    String.join("/", current), String.join("/", target), LocalDate.now(), operator);
            }
        }

        employeeMapper.updateById(emp);
        refreshRecord(emp);
    }

    /**
     * 调整算薪事实生效日期（值不变，仅平移生效日）。
     * <p>
     * 逐项处理所选变更项：平移当前开放事实的起点，并把前一段闭合点对齐到新日期
     * （保持"前段终点=开放段起点"的链条不变式），写"生效日调整"日志留痕。
     * 已是指定日期的项自动跳过；全部跳过视为无操作报错，避免用户以为调成功了。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public int adjustFactDates(Long employeeId, List<String> factTypes, LocalDate newDate, Long operatorId) {
        Employee emp = employeeMapper.selectById(employeeId);
        if (emp == null) {
            throw new ServiceException("员工不存在，employeeId={}", employeeId);
        }
        if (newDate == null) {
            throw new ServiceException("新生效日期不能为空");
        }
        // 生效粒度 = 月：统一收敛到当月 1 日
        final LocalDate target = monthStart(newDate);
        boolean all = factTypes == null || factTypes.isEmpty()
            || factTypes.stream().anyMatch(t -> "ALL".equalsIgnoreCase(t));
        List<FactType> types = all
            ? List.of(FactType.values())
            : factTypes.stream().map(FactType::fromCode).filter(Objects::nonNull).distinct().toList();
        if (types.isEmpty()) {
            throw new ServiceException("未指定有效的变更项");
        }
        Long operator = operatorId != null ? operatorId : SYSTEM_OPERATOR_ID;
        int changed = 0;
        for (FactType type : types) {
            SalaryFact open = salaryFactMapper.selectOpenFact(employeeId, type);
            if (open == null || open.getEffectiveDate().equals(target)) {
                continue;
            }
            LocalDate oldDate = open.getEffectiveDate();
            salaryFactMapper.shiftPrevExpire(employeeId, type, oldDate, target, open.getFactId());
            salaryFactMapper.updateEffectiveDate(open.getFactId(), target);
            writeLog(employeeId, CHANGE_FIELD_EFFECTIVE,
                type.getDesc() + "：原生效月 " + oldDate.toString().substring(0, 7),
                "调整为 " + target.toString().substring(0, 7), target, operator);
            changed++;
        }
        if (changed == 0) {
            throw new ServiceException("所选变更项的生效月均已是 {}，无需调整", target.toString().substring(0, 7));
        }
        return changed;
    }

    /**
     * 算薪事实生效粒度 = 月：生效日统一收敛到当月 1 日（月末切片取数与月粒度天然等价）。
     */
    private static LocalDate monthStart(LocalDate date) {
        return (date != null ? date : LocalDate.now()).withDayOfMonth(1);
    }

    // ==================== 算薪快照（PeopleQueryPort） ====================

    @Override
    public Map<String, String> getSnapshotAt(Long employeeId, LocalDate pointInMonth) {
        LocalDate point = monthEnd(pointInMonth);
        Map<String, String> snap = new LinkedHashMap<>();
        for (FactType type : FactType.values()) {
            snap.put(type.getCode(), salaryFactMapper.selectValueAt(employeeId, type, point));
        }
        return snap;
    }

    @Override
    public Map<Long, Map<String, String>> getSnapshotsAt(Collection<Long> employeeIds, LocalDate pointInMonth) {
        LocalDate point = monthEnd(pointInMonth);
        List<Long> ids = List.copyOf(employeeIds);
        Map<Long, Map<String, String>> result = new LinkedHashMap<>();
        for (Long id : ids) {
            Map<String, String> snap = new LinkedHashMap<>();
            for (FactType type : FactType.values()) {
                snap.put(type.getCode(), null);
            }
            result.put(id, snap);
        }
        for (FactType type : FactType.values()) {
            for (SalaryFact fact : salaryFactMapper.selectValuesAt(ids, type, point)) {
                result.get(fact.getEmployeeId()).put(type.getCode(), fact.getValue());
            }
        }
        return result;
    }

    @Override
    public Map<Long, Long> findDeptIdsAt(Collection<Long> employeeIds, LocalDate pointInMonth) {
        if (employeeIds == null || employeeIds.isEmpty()) {
            return Map.of();
        }
        LocalDate point = monthEnd(pointInMonth);
        Map<Long, Long> result = new LinkedHashMap<>();
        for (SalaryFact fact : salaryFactMapper.selectValuesAt(List.copyOf(employeeIds), FactType.DEPT, point)) {
            Long deptId = parseLongFact(fact.getValue());
            if (deptId != null) {
                result.put(fact.getEmployeeId(), deptId);
            }
        }
        return result;
    }

    @Override
    public Map<Long, LocalDate> findLevelEffectiveDatesAt(Collection<Long> employeeIds, LocalDate pointInMonth) {
        if (employeeIds == null || employeeIds.isEmpty()) {
            return Map.of();
        }
        LocalDate point = monthEnd(pointInMonth);
        Map<Long, LocalDate> result = new LinkedHashMap<>();
        for (SalaryFact fact : salaryFactMapper.selectValuesAt(List.copyOf(employeeIds), FactType.LEVEL, point)) {
            result.put(fact.getEmployeeId(), fact.getEffectiveDate());
        }
        return result;
    }

    @Override
    public com.panjia.contracts.snapshot.EmployeeSnapshot getEmployeeSnapshot(
            Long employeeId, LocalDate pointInMonth) {
        if (employeeId == null) {
            return null;
        }
        Employee emp = employeeMapper.selectById(employeeId);
        if (emp == null) {
            return null;
        }
        com.panjia.contracts.snapshot.EmployeeSnapshot snap =
            assembleSnapshot(emp, getSnapshotAt(employeeId, pointInMonth), monthEnd(pointInMonth));
        // 填充 position（sys_user_post → sys_post.post_name）供角色判定
        if (emp.getUserId() != null) {
            Map<Long, List<String>> postNameMap = accountPort.findPostNamesByUserIds(List.of(emp.getUserId()));
            List<String> names = postNameMap.get(emp.getUserId());
            if (names != null && !names.isEmpty()) {
                snap.setPosition(names.get(0));
            }
        }
        return snap;
    }

    @Override
    public Map<Long, com.panjia.contracts.snapshot.EmployeeSnapshot> getEmployeeSnapshots(
            Collection<Long> employeeIds, LocalDate pointInMonth) {
        if (employeeIds == null || employeeIds.isEmpty()) {
            return Map.of();
        }
        LocalDate point = monthEnd(pointInMonth);
        Map<Long, Map<String, String>> facts = getSnapshotsAt(employeeIds, pointInMonth);
        List<Employee> employees = employeeMapper.selectList(
            new LambdaQueryWrapper<Employee>().in(Employee::getEmployeeId, employeeIds));
        // 批量查岗位名（sys_user_post → sys_post.post_name），填充 position 供角色判定
        List<Long> userIds = employees.stream()
            .map(Employee::getUserId)
            .filter(Objects::nonNull)
            .toList();
        Map<Long, List<String>> postNameMap = userIds.isEmpty()
            ? Map.of() : accountPort.findPostNamesByUserIds(userIds);
        Map<Long, com.panjia.contracts.snapshot.EmployeeSnapshot> result = new LinkedHashMap<>();
        for (Employee emp : employees) {
            com.panjia.contracts.snapshot.EmployeeSnapshot snap =
                assembleSnapshot(emp, facts.get(emp.getEmployeeId()), point);
            List<String> names = emp.getUserId() == null ? null : postNameMap.get(emp.getUserId());
            if (names != null && !names.isEmpty()) {
                snap.setPosition(names.get(0));
            }
            result.put(emp.getEmployeeId(), snap);
        }
        return result;
    }

    @Override
    public Collection<Long> findEmployeeIdsByLevels(Collection<String> levelCodes, LocalDate pointInMonth) {
        if (levelCodes == null || levelCodes.isEmpty()) {
            return List.of();
        }
        return salaryFactMapper.selectEmployeeIdsByFactValue(
            List.copyOf(levelCodes), FactType.LEVEL, monthEnd(pointInMonth));
    }

    @Override
    public Collection<Long> findActiveEmployeeIdsWithLevel(LocalDate pointInMonth) {
        return salaryFactMapper.selectActiveEmployeeIdsByFactType(FactType.LEVEL, monthEnd(pointInMonth));
    }

    @Override
    public Map<Long, Long> findMentorRelationsAt(LocalDate pointInMonth) {
        LocalDate monthStart = pointInMonth.withDayOfMonth(1);
        LocalDate monthEnd = monthEnd(pointInMonth);
        List<SalaryFact> facts = salaryFactMapper.selectActiveFactsWithEmployedAt(
            FactType.MENTOR, monthEnd, monthStart, monthEnd);
        Map<Long, Long> relations = new java.util.LinkedHashMap<>();
        for (SalaryFact fact : facts) {
            Long mentorId = parseMentorFact(fact.getValue());
            if (mentorId != null) {
                relations.put(fact.getEmployeeId(), mentorId);
            }
        }
        return relations;
    }

    @Override
    public Map<Long, Long> findStoreAnchors(Collection<Long> deptIds) {
        return deptPort.findStoreAnchors(deptIds);
    }

    @Override
    public Map<Long, String> findStoreDepts() {
        return deptPort.findStoreDepts();
    }

    @Override
    public Map<Long, String> findStaffedDepts() {
        // 「哪个部门下有人」按算薪口径取：员工当前部门 + 归属部门（DEPT）事实中出现过的部门（含历史生效区间，
        // 如总监 2026-11 前的归属部门"天街地产"），保证配置页覆盖到算薪实际会用到的所有部门
        Set<Long> deptIds = new HashSet<>();
        List<Employee> emps = employeeMapper.selectList(new LambdaQueryWrapper<Employee>()
            .select(Employee::getDeptId)
            .in(Employee::getStatus, EmployeeStatus.ACTIVE, EmployeeStatus.PARTTIME)
            .isNotNull(Employee::getDeptId));
        emps.forEach(e -> deptIds.add(e.getDeptId()));
        List<SalaryFact> deptFacts = salaryFactMapper.selectList(new LambdaQueryWrapper<SalaryFact>()
            .select(SalaryFact::getValue)
            .eq(SalaryFact::getFactType, FactType.DEPT)
            .isNotNull(SalaryFact::getValue));
        for (SalaryFact fact : deptFacts) {
            try {
                deptIds.add(Long.valueOf(fact.getValue().trim()));
            } catch (NumberFormatException ignored) {
                // 非部门 ID 的历史脏数据直接跳过
            }
        }
        return deptPort.findDeptNames(deptIds);
    }

    @Override
    public Map<Long, List<Long>> findDeptAndChildren(Collection<Long> deptIds) {
        if (deptIds == null || deptIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, List<Long>> result = new LinkedHashMap<>();
        for (Long deptId : deptIds) {
            if (deptId == null) continue;
            List<Long> ids = deptPort.findDeptAndChildIds(deptId);
            result.put(deptId, ids != null ? ids : new ArrayList<>());
        }
        return result;
    }

    @Override
    public Map<Long, List<Long>> findDirectChildren(Collection<Long> deptIds) {
        if (deptIds == null || deptIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, List<Long>> result = new LinkedHashMap<>();
        for (Long deptId : deptIds) {
            if (deptId == null) continue;
            result.put(deptId, deptPort.findDirectChildIds(deptId));
        }
        return result;
    }

    @Override
    public Map<Long, String> findDeptNames(Collection<Long> deptIds) {
        if (deptIds == null || deptIds.isEmpty()) {
            return Map.of();
        }
        return deptPort.findDeptFullNames(deptIds);
    }

    /**
     * 组装 §10.6 强类型快照：身份取员工主数据当前行，事实取月末闭开区间切片。
     * <p>
     * position 由调用方通过 AccountPort.findPostNamesByUserIds 查询后填充，
     * 本方法仅组装事实层字段。
     */
    private com.panjia.contracts.snapshot.EmployeeSnapshot assembleSnapshot(
            Employee emp, Map<String, String> factValues, LocalDate point) {
        com.panjia.contracts.snapshot.EmployeeSnapshot snap =
            new com.panjia.contracts.snapshot.EmployeeSnapshot();
        // 身份
        snap.setEmployeeId(emp.getEmployeeId());
        snap.setEmployeeCode(emp.getEmployeeCode());
        snap.setEmployeeName(emp.getEmployeeName());
        snap.setUserId(emp.getUserId());
        // 部门优先取 DEPT 事实（按归属月切片），无事实时回退员工主数据当前部门
        Long factDeptId = factValues == null ? null : parseLongFact(factValues.get(FactType.DEPT.getCode()));
        snap.setDeptId(factDeptId != null ? factDeptId : emp.getDeptId());
        snap.setHireDate(emp.getHireDate());
        snap.setLeaveDate(emp.getLeaveDate());
        if (factValues != null) {
            // 职级
            snap.setLevelCode(factValues.get(FactType.LEVEL.getCode()));
            // 开关类事实
            snap.setSocialInsured(parseBoolFact(factValues.get(FactType.SOCIAL.getCode())));
            snap.setHousingInsured(parseBoolFact(factValues.get(FactType.HOUSING.getCode())));
            snap.setCommercialInsured(parseBoolFact(factValues.get(FactType.COMMERCIAL.getCode())));
            snap.setDormitory(parseBoolFact(factValues.get(FactType.DORMITORY.getCode())));
            snap.setIsPartTime(parseBoolFact(factValues.get(FactType.PARTTIME.getCode())));
            // 金额类事实
            snap.setSocialFee(parseDecimalFact(factValues.get(FactType.SOCIAL_FEE.getCode())));
            String socialStatus = factValues.get(FactType.SOCIAL_STATUS.getCode());
            snap.setSocialStatus(socialStatus);
            if (SOCIAL_STATUS_EXTERNAL.equals(socialStatus)) {
                // 统一新口径：不扣未参保 2%、个人/公司社保均为 0、不计社保业绩扣款人数。
                snap.setSocialInsured(true);
                snap.setSocialFee(java.math.BigDecimal.ZERO);
            }
            snap.setCommercialFee(parseDecimalFact(factValues.get(FactType.COMMERCIAL_FEE.getCode())));
            snap.setHousingFund(parseDecimalFact(factValues.get(FactType.HOUSING_FUND.getCode())));
            snap.setDormitoryFee(parseDecimalFact(factValues.get(FactType.DORMITORY_FEE.getCode())));
            // 伯乐
            snap.setMentorId(parseMentorFact(factValues.get(FactType.MENTOR.getCode())));
            // 团队业绩排除开关
            snap.setExcludeTeam(parseBoolFact(factValues.get(FactType.EXCLUDE_TEAM.getCode())));
            // 绩效方案（空值归一为 null，快照侧语义=未指派走默认方案）
            String schemeCode = factValues.get(FactType.PERF_SCHEME.getCode());
            snap.setPerfSchemeCode(StringUtils.isNotBlank(schemeCode) ? schemeCode.trim() : null);
        }
        snap.setSnapshotDate(point);
        snap.setSnapshottedAt(java.time.LocalDateTime.now());
        return snap;
    }

    /** 布尔事实值解析："true"→TRUE，"false"→FALSE，null/空→null（不臆造默认值） */
    private Boolean parseBoolFact(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return Boolean.parseBoolean(value.trim());
    }

    /** ID 类事实值解析（如 DEPT）：空/非数字 → null */
    private Long parseLongFact(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Long.valueOf(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 金额事实值解析：空/非数字 → null */
    private java.math.BigDecimal parseDecimalFact(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return new java.math.BigDecimal(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 金额事实值解析（refreshRecord 用）：空/非数字 → null */
    private java.math.BigDecimal parseDecimal(String value) {
        return parseDecimalFact(value);
    }

    /** BigDecimal → 事实存储字符串；null → null */
    private String decimalVal(java.math.BigDecimal val) {
        return val != null ? val.toPlainString() : null;
    }

    /** MENTOR 事实值解析：空串/空白/非数字 → null（无伯乐） */
    private Long parseMentorFact(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Override
    public Map<String, Long> findEmployeeIdsByCodes(Collection<String> codes) {
        if (codes == null || codes.isEmpty()) {
            return Map.of();
        }
        List<Employee> list = employeeMapper.selectList(
            new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<Employee>()
                .in(Employee::getEmployeeCode, codes));
        Map<String, Long> map = new java.util.LinkedHashMap<>();
        for (Employee e : list) {
            map.put(e.getEmployeeCode(), e.getEmployeeId());
        }
        return map;
    }

    @Override
    public Map<String, com.panjia.contracts.dto.EmployeeMainDataDTO> findVirtualEmployeesByStoreGroups(
            Collection<String> storeGroups) {
        if (storeGroups == null || storeGroups.isEmpty()) {
            return Map.of();
        }
        // 1. 店组编码（= 部门类别编码 dept_category）→ 门店部门
        Map<String, Long> deptByCategory = deptPort.findActiveDeptIdsByCategories(storeGroups);
        if (deptByCategory.isEmpty()) {
            return Map.of();
        }
        // 2. 部门 → 虚拟人（工号 = 店组编码，即 employee_code IN storeGroups；同部门多条取工号最小的第一个）
        List<Employee> virtuals = employeeMapper.selectList(new LambdaQueryWrapper<Employee>()
            .in(Employee::getDeptId, deptByCategory.values())
            .in(Employee::getEmployeeCode, storeGroups)
            .orderByAsc(Employee::getEmployeeCode));
        Map<Long, Employee> byDept = new LinkedHashMap<>();
        for (Employee e : virtuals) {
            byDept.putIfAbsent(e.getDeptId(), e);
        }
        // 3. 组装 店组编码 → 虚拟人主数据；部门下无虚拟人 → 不含该键（调用方按匹配失败处理）
        Map<String, com.panjia.contracts.dto.EmployeeMainDataDTO> result = new LinkedHashMap<>();
        deptByCategory.forEach((category, deptId) -> {
            Employee v = byDept.get(deptId);
            if (v == null) {
                return;
            }
            com.panjia.contracts.dto.EmployeeMainDataDTO dto = new com.panjia.contracts.dto.EmployeeMainDataDTO();
            dto.setEmployeeId(v.getEmployeeId());
            dto.setEmployeeCode(v.getEmployeeCode());
            dto.setEmployeeName(v.getEmployeeName());
            dto.setDeptId(v.getDeptId());
            result.put(category, dto);
        });
        return result;
    }

    @Override
    public Collection<Long> findVirtualEmployeeIds(Collection<Long> employeeIds) {
        if (employeeIds == null || employeeIds.isEmpty()) {
            return List.of();
        }
        return employeeMapper.selectList(new LambdaQueryWrapper<Employee>()
                .select(Employee::getEmployeeId)
                .in(Employee::getEmployeeId, employeeIds)
                .eq(Employee::getStatus, EmployeeStatus.VIRTUAL))
            .stream()
            .map(Employee::getEmployeeId)
            .toList();
    }

    @Override
    public Map<String, com.panjia.contracts.dto.EmployeeMainDataDTO> findEmployeeMainDataByCodes(Collection<String> codes) {
        if (codes == null || codes.isEmpty()) {
            return Map.of();
        }
        List<Employee> list = employeeMapper.selectList(new LambdaQueryWrapper<Employee>()
            .in(Employee::getEmployeeCode, codes));
        Map<String, com.panjia.contracts.dto.EmployeeMainDataDTO> result = new LinkedHashMap<>();
        for (Employee e : list) {
            com.panjia.contracts.dto.EmployeeMainDataDTO dto = new com.panjia.contracts.dto.EmployeeMainDataDTO();
            dto.setEmployeeId(e.getEmployeeId());
            dto.setEmployeeCode(e.getEmployeeCode());
            dto.setEmployeeName(e.getEmployeeName());
            dto.setDeptId(e.getDeptId());
            result.putIfAbsent(e.getEmployeeCode(), dto);
        }
        return result;
    }

    @Override
    public List<VirtualEmployeeCandidateVO> listVirtualCandidates() {
        List<DeptCategoryInfo> depts = deptPort.listActiveDeptCategories();
        if (depts.isEmpty()) {
            return List.of();
        }
        // 虚拟人判定口径与 findVirtualEmployeesByStoreGroups 一致：部门下 工号 = 店组编码
        List<String> categories = depts.stream()
            .map(DeptCategoryInfo::getDeptCategory)
            .filter(StringUtils::isNotBlank)
            .distinct()
            .toList();
        Map<String, Long> virtualIdByKey = new LinkedHashMap<>();
        if (!categories.isEmpty()) {
            List<Employee> virtuals = employeeMapper.selectList(new LambdaQueryWrapper<Employee>()
                .in(Employee::getDeptId, depts.stream().map(DeptCategoryInfo::getDeptId).toList())
                .in(Employee::getEmployeeCode, categories));
            for (Employee e : virtuals) {
                virtualIdByKey.putIfAbsent(e.getDeptId() + "|" + e.getEmployeeCode(), e.getEmployeeId());
            }
        }
        Map<Long, String> fullNames = deptPort.findDeptFullNames(
            depts.stream().map(DeptCategoryInfo::getDeptId).toList());
        List<VirtualEmployeeCandidateVO> result = new ArrayList<>(depts.size());
        for (DeptCategoryInfo d : depts) {
            VirtualEmployeeCandidateVO vo = new VirtualEmployeeCandidateVO();
            vo.setDeptId(d.getDeptId());
            vo.setDeptFullName(fullNames.getOrDefault(d.getDeptId(), d.getDeptName()));
            vo.setDeptCategory(d.getDeptCategory());
            Long vid = StringUtils.isBlank(d.getDeptCategory()) ? null
                : virtualIdByKey.get(d.getDeptId() + "|" + d.getDeptCategory());
            vo.setHasVirtual(vid != null);
            vo.setVirtualEmployeeId(vid);
            result.add(vo);
        }
        return result;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public VirtualEmployeeInitResultVO initVirtualEmployees(List<VirtualEmployeeInitDTO> items, Long operatorId) {
        VirtualEmployeeInitResultVO result = new VirtualEmployeeInitResultVO();
        if (items == null || items.isEmpty()) {
            return result;
        }
        // 批次内编码重复 → 直接拒绝
        Set<String> batchCodes = new HashSet<>();
        for (VirtualEmployeeInitDTO item : items) {
            String code = item.getDeptCategory() == null ? "" : item.getDeptCategory().trim();
            if (code.isEmpty()) {
                throw new ServiceException("店组编码不能为空（部门 ID " + item.getDeptId() + "）");
            }
            if (!batchCodes.add(code)) {
                throw new ServiceException("店组编码在本次提交中重复: " + code);
            }
        }
        // 现有编码归属 + 部门名（一次查询两用）
        List<DeptCategoryInfo> depts = deptPort.listActiveDeptCategories();
        Map<String, Long> categoryOwner = new LinkedHashMap<>();
        Map<Long, String> nameByDept = new LinkedHashMap<>();
        for (DeptCategoryInfo d : depts) {
            nameByDept.put(d.getDeptId(), d.getDeptName());
            if (StringUtils.isNotBlank(d.getDeptCategory())) {
                categoryOwner.putIfAbsent(d.getDeptCategory(), d.getDeptId());
            }
        }
        for (VirtualEmployeeInitDTO item : items) {
            String code = item.getDeptCategory().trim();
            // 编码被其它部门占用 → 冲突剔除（防两店组同编码导致虚拟人挂靠错乱）
            Long owner = categoryOwner.get(code);
            if (owner != null && !owner.equals(item.getDeptId())) {
                log.warn("[虚拟人初始化] 编码被其它部门占用：code={}, ownerDeptId={}, requestDeptId={}",
                    code, owner, item.getDeptId());
                result.getConflictedCodes().add(code);
                continue;
            }
            // 1. 写入店组编码（sys_dept.dept_category）
            deptPort.updateDeptCategory(item.getDeptId(), code);
            // 2. 幂等建虚拟人：部门下工号=编码已存在则跳过
            Long exists = employeeMapper.selectCount(new LambdaQueryWrapper<Employee>()
                .eq(Employee::getDeptId, item.getDeptId())
                .eq(Employee::getEmployeeCode, code));
            if (exists != null && exists > 0) {
                result.getSkippedCodes().add(code);
                continue;
            }
            Employee v = new Employee();
            v.setEmployeeCode(code);
            v.setEmployeeName(nameByDept.getOrDefault(item.getDeptId(), code));
            v.setDeptId(item.getDeptId());
            v.setHireDate(LocalDate.now());
            v.setStatus(EmployeeStatus.VIRTUAL);
            employeeMapper.insert(v);
            result.getCreatedCodes().add(code);
        }
        log.info("[虚拟人初始化] operator={}, created={}, skipped={}, conflicted={}",
            operatorId, result.getCreatedCodes(), result.getSkippedCodes(), result.getConflictedCodes());
        return result;
    }

    @Override
    public Map<String, com.panjia.contracts.dto.EmployeeRef> findEmployeeRefsByNames(Collection<String> names) {
        if (names == null || names.isEmpty()) {
            return Map.of();
        }
        List<Employee> list = employeeMapper.selectList(
            new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<Employee>()
                .in(Employee::getEmployeeName, names));
        // 重名（同名命中多行）视为歧义不返回，调用方按未匹配处理（含离职员工，历史工资补录）
        Map<String, List<Employee>> byName = new java.util.LinkedHashMap<>();
        for (Employee e : list) {
            byName.computeIfAbsent(e.getEmployeeName(), k -> new java.util.ArrayList<>()).add(e);
        }
        Map<String, com.panjia.contracts.dto.EmployeeRef> map = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, List<Employee>> entry : byName.entrySet()) {
            if (entry.getValue().size() == 1) {
                Employee e = entry.getValue().get(0);
                map.put(entry.getKey(), new com.panjia.contracts.dto.EmployeeRef(e.getEmployeeId(), e.getEmployeeCode()));
            }
        }
        return map;
    }

    // ==================== 内部方法 ====================

    /**
     * 入职初始事实（change_field=ALL，不闭合旧区间）。
     */
    private void initFact(Long employeeId, FactType type, String value, LocalDate effect) {
        SalaryFact fact = new SalaryFact();
        fact.setEmployeeId(employeeId);
        fact.setFactType(type);
        fact.setValue(value != null ? value : NO_MENTOR);
        fact.setEffectiveDate(effect);
        fact.setChangeField(CHANGE_FIELD_ALL);
        salaryFactMapper.insert(fact);
    }

    /**
     * 通用变更入口：闭合旧区间 → 新增事实 → 写日志。分字段独立时间线。
     */
    private void changeFact(Long employeeId, FactType type, String newValue,
                            LocalDate effect, Long operatorId) {
        String oldValue = salaryFactMapper.selectValueAt(employeeId, type, effect);
        salaryFactMapper.closeActiveAt(employeeId, type, effect);
        // 回填生效日早于既有后续事实时（如入职初始化的无伯乐占位），删除被新区间
        // 完全覆盖的开放事实，避免"生效日最新者优先"取数遮蔽新值（2026-10-18 伯乐奖励事故）
        salaryFactMapper.deleteOpenAfter(employeeId, type, effect);

        SalaryFact fact = new SalaryFact();
        fact.setEmployeeId(employeeId);
        fact.setFactType(type);
        fact.setValue(newValue);
        fact.setEffectiveDate(effect);
        fact.setChangeField(type.getCode());
        salaryFactMapper.insert(fact);

        writeLog(employeeId, type.getCode(), oldValue, newValue, effect, operatorId);
    }

    /**
     * 社保三态与旧开关/金额同步变更。旧导入未传 socialStatus 时，按金额哨兵和开关推导。
     */
    private void changeSocialFacts(Long employeeId, EmployeeUpdateDTO dto, LocalDate effect, Long operatorId) {
        String requested = StringUtils.isBlank(dto.getSocialStatus()) ? null : dto.getSocialStatus().trim();
        if (requested == null && dto.getSocialInsured() == null && dto.getSocialFee() == null) {
            return;
        }
        Boolean insured = dto.getSocialInsured();
        java.math.BigDecimal fee = dto.getSocialFee();
        if (requested == null) {
            if (insured == null) {
                insured = parseBool(salaryFactMapper.selectValueAt(employeeId, FactType.SOCIAL, effect));
            }
            if (fee == null) {
                fee = parseDecimal(salaryFactMapper.selectValueAt(employeeId, FactType.SOCIAL_FEE, effect));
            }
        }
        String status = resolveSocialStatus(requested, insured, fee);
        changeBoolFact(employeeId, FactType.SOCIAL, !SOCIAL_STATUS_NONE.equals(status), effect, operatorId);
        changeDecimalFact(employeeId, FactType.SOCIAL_FEE,
            SOCIAL_STATUS_EXTERNAL.equals(status) ? java.math.BigDecimal.ZERO : fee, effect, operatorId);
        String current = salaryFactMapper.selectValueAt(employeeId, FactType.SOCIAL_STATUS, effect);
        if (!status.equals(current)) {
            changeFact(employeeId, FactType.SOCIAL_STATUS, status, effect, operatorId);
        }
    }

    /** 显式状态优先；旧调用按 (0, 0.1) 金额哨兵 → 他处已缴，其余按开关推导。 */
    private String resolveSocialStatus(String requested, Boolean insured, java.math.BigDecimal fee) {
        if (StringUtils.isNotBlank(requested)) {
            return switch (requested.trim()) {
                case SOCIAL_STATUS_COMPANY -> SOCIAL_STATUS_COMPANY;
                case SOCIAL_STATUS_EXTERNAL -> SOCIAL_STATUS_EXTERNAL;
                case SOCIAL_STATUS_NONE -> SOCIAL_STATUS_NONE;
                default -> throw new ServiceException("非法社保状态：{}", requested);
            };
        }
        if (isExternalSocialFee(fee)) {
            return SOCIAL_STATUS_EXTERNAL;
        }
        return Boolean.TRUE.equals(insured) ? SOCIAL_STATUS_COMPANY : SOCIAL_STATUS_NONE;
    }

    private boolean isExternalSocialFee(java.math.BigDecimal fee) {
        return fee != null && fee.signum() > 0 && fee.compareTo(EXTERNAL_SOCIAL_FEE_LIMIT) < 0;
    }

    /**
     * 布尔事实变更（新值为 null 表示本次不修改）。
     */
    private void changeBoolFact(Long employeeId, FactType type, Boolean newValue,
                                LocalDate effect, Long operatorId) {
        if (newValue == null) {
            return;
        }
        String target = boolVal(newValue);
        String current = salaryFactMapper.selectValueAt(employeeId, type, effect);
        if (!target.equals(current)) {
            changeFact(employeeId, type, target, effect, operatorId);
        }
    }

    /** 金额事实变更（null=不修改；0/null → 存 null 表示用全局默认） */
    private void changeDecimalFact(Long employeeId, FactType type, java.math.BigDecimal newValue,
                                   LocalDate effect, Long operatorId) {
        if (newValue == null) {
            return;
        }
        String target = decimalVal(newValue);
        String current = salaryFactMapper.selectValueAt(employeeId, type, effect);
        if (!target.equals(current != null ? current : "")) {
            changeFact(employeeId, type, target, effect, operatorId);
        }
    }

    /**
     * 绩效方案指派校验：方案存在 + 适用岗位匹配（店长专用方案仅岗位含"店长"的员工可指派；
     * 岗位与角色严格同名精确匹配，虚拟角色人无岗位不校验放行由算薪侧兜底）。
     */
    private void validatePerfScheme(String schemeCode, Employee emp) {
        com.panjia.contracts.dto.PerfSchemeDTO scheme = perfSchemeQueryPort.listSchemes().stream()
            .filter(s -> schemeCode.equals(s.getCode()))
            .findFirst()
            .orElseThrow(() -> new ServiceException("绩效方案 {} 不存在", schemeCode));
        if (!"MANAGER".equals(scheme.getApplicableRole())) {
            return;
        }
        if (emp.getUserId() == null) {
            return;
        }
        com.panjia.people.dto.AccountUserInfo info = accountPort.loadUser(emp.getUserId());
        List<String> posts = info != null && info.getPostNames() != null ? info.getPostNames() : List.of();
        if (!posts.contains("店长")) {
            throw new ServiceException("方案[{}]仅可指派给店长岗位员工", scheme.getName());
        }
    }

    /**
     * 写变更日志。
     */
    private void writeLog(Long employeeId, String changeField, String beforeValue,
                          String afterValue, LocalDate effect, Long operatorId) {
        ChangeLog log = new ChangeLog();
        log.setEmployeeId(employeeId);
        log.setChangeField(changeField);
        log.setBeforeValue(beforeValue);
        log.setAfterValue(afterValue);
        log.setEffectiveDate(effect);
        log.setOperatorId(operatorId);
        changeLogMapper.insert(log);
    }

    /**
     * 按最新事实切片刷新当前态物化记录。
     */
    private void refreshRecord(Employee emp) {
        LocalDate point = LocalDate.now();
        SalaryRecord record = new SalaryRecord();
        record.setEmployeeId(emp.getEmployeeId());
        record.setDeptId(emp.getDeptId());
        record.setStatus(emp.getStatus());
        record.setLevelCode(salaryFactMapper.selectValueAt(emp.getEmployeeId(), FactType.LEVEL, point));
        record.setSocialInsured(parseBool(salaryFactMapper.selectValueAt(emp.getEmployeeId(), FactType.SOCIAL, point)));
        record.setSocialFee(parseDecimal(salaryFactMapper.selectValueAt(emp.getEmployeeId(), FactType.SOCIAL_FEE, point)));
        record.setHousingInsured(parseBool(salaryFactMapper.selectValueAt(emp.getEmployeeId(), FactType.HOUSING, point)));
        record.setCommercialInsured(parseBool(salaryFactMapper.selectValueAt(emp.getEmployeeId(), FactType.COMMERCIAL, point)));
        record.setCommercialFee(parseDecimal(salaryFactMapper.selectValueAt(emp.getEmployeeId(), FactType.COMMERCIAL_FEE, point)));
        record.setDormitory(parseBool(salaryFactMapper.selectValueAt(emp.getEmployeeId(), FactType.DORMITORY, point)));
        record.setHousingFund(parseDecimal(salaryFactMapper.selectValueAt(emp.getEmployeeId(), FactType.HOUSING_FUND, point)));
        record.setDormitoryFee(parseDecimal(salaryFactMapper.selectValueAt(emp.getEmployeeId(), FactType.DORMITORY_FEE, point)));
        record.setIsPartTime(parseBool(salaryFactMapper.selectValueAt(emp.getEmployeeId(), FactType.PARTTIME, point)));
        String mentorValue = salaryFactMapper.selectValueAt(emp.getEmployeeId(), FactType.MENTOR, point);
        record.setMentorEmployeeId(StringUtils.isNotBlank(mentorValue) ? Long.valueOf(mentorValue) : null);
        salaryRecordMapper.upsert(record);
    }

    /**
     * 伯乐工号 → 伯乐员工 ID；空白返回 null；不存在抛异常。
     */
    private Long resolveMentorIdByCode(String mentorCode) {
        if (StringUtils.isBlank(mentorCode)) {
            return null;
        }
        Employee mentor = employeeMapper.selectOne(new LambdaQueryWrapper<Employee>()
            .eq(Employee::getEmployeeCode, mentorCode.trim())
            .last("LIMIT 1"));
        if (mentor == null) {
            throw new ServiceException("伯乐工号 {} 不存在", mentorCode);
        }
        return mentor.getEmployeeId();
    }

    /**
     * 员工实体 → 视图（不含部门名/岗位/算薪态，由 enrich 批量填充）。
     */
    private EmployeeVO toVO(Employee emp) {
        EmployeeVO vo = new EmployeeVO();
        BeanUtil.copyProperties(emp, vo);
        return vo;
    }

    /**
     * 批量填充视图：算薪当前态、部门全路径、岗位名集合、伯乐信息。
     */
    private void enrich(List<EmployeeVO> vos) {
        if (vos.isEmpty()) {
            return;
        }
        List<Long> employeeIds = vos.stream().map(EmployeeVO::getEmployeeId).toList();

        // 算薪当前态
        Map<Long, SalaryRecord> records = new LinkedHashMap<>();
        salaryRecordMapper.selectByIds(employeeIds)
            .forEach(r -> records.put(r.getEmployeeId(), r));
        for (EmployeeVO vo : vos) {
            SalaryRecord record = records.get(vo.getEmployeeId());
            if (record != null) {
                vo.setLevelCode(record.getLevelCode());
                vo.setSocialInsured(record.getSocialInsured());
                vo.setSocialFee(record.getSocialFee());
                vo.setHousingInsured(record.getHousingInsured());
                vo.setHousingFund(record.getHousingFund());
                vo.setCommercialInsured(record.getCommercialInsured());
                vo.setCommercialFee(record.getCommercialFee());
                vo.setDormitory(record.getDormitory());
                vo.setDormitoryFee(record.getDormitoryFee());
                vo.setIsPartTime(record.getIsPartTime());
                if (vo.getMentorEmployeeId() == null) {
                    vo.setMentorEmployeeId(record.getMentorEmployeeId());
                }
            }
        }

        // 社保状态（事实表当前态；旧数据未回填时按金额哨兵和开关兼容推导）
        Map<Long, String> socialStatusFacts = new LinkedHashMap<>();
        for (SalaryFact fact : salaryFactMapper.selectValuesAt(employeeIds, FactType.SOCIAL_STATUS, LocalDate.now())) {
            if (StringUtils.isNotBlank(fact.getValue())) {
                socialStatusFacts.put(fact.getEmployeeId(), fact.getValue().trim());
            }
        }
        for (EmployeeVO vo : vos) {
            String status = socialStatusFacts.get(vo.getEmployeeId());
            if (StringUtils.isBlank(status)) {
                status = resolveSocialStatus(null, vo.getSocialInsured(), vo.getSocialFee());
            }
            vo.setSocialStatus(status);
            if (SOCIAL_STATUS_EXTERNAL.equals(status)) {
                vo.setSocialInsured(true);
                vo.setSocialFee(java.math.BigDecimal.ZERO);
            }
        }

        // 部门全路径名
        Set<Long> deptIds = vos.stream().map(EmployeeVO::getDeptId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, String> deptNames = deptPort.findDeptFullNames(deptIds);
        vos.forEach(vo -> vo.setDeptName(deptNames.get(vo.getDeptId())));

        // 团队业绩排除开关（事实表当前态；低频配置，批量查 fact 不走物化表）
        Map<Long, String> excludeTeamFacts = new LinkedHashMap<>();
        for (SalaryFact fact : salaryFactMapper.selectValuesAt(employeeIds, FactType.EXCLUDE_TEAM, LocalDate.now())) {
            excludeTeamFacts.put(fact.getEmployeeId(), fact.getValue());
        }
        vos.forEach(vo -> vo.setExcludeTeam(
            Boolean.parseBoolean(excludeTeamFacts.get(vo.getEmployeeId()))));

        // 绩效方案（事实表当前态，空值回显 null=未指派走默认方案）
        Map<Long, String> schemeFacts = new LinkedHashMap<>();
        for (SalaryFact fact : salaryFactMapper.selectValuesAt(employeeIds, FactType.PERF_SCHEME, LocalDate.now())) {
            if (StringUtils.isNotBlank(fact.getValue())) {
                schemeFacts.put(fact.getEmployeeId(), fact.getValue().trim());
            }
        }
        vos.forEach(vo -> vo.setPerfSchemeCode(schemeFacts.get(vo.getEmployeeId())));

        // 岗位名集合
        List<Long> userIds = vos.stream().map(EmployeeVO::getUserId).filter(Objects::nonNull).toList();
        Map<Long, List<String>> postNames = accountPort.findPostNamesByUserIds(userIds);
        vos.forEach(vo -> vo.setPostNames(
            vo.getUserId() != null ? postNames.getOrDefault(vo.getUserId(), List.of()) : List.of()));

        // 伯乐姓名/工号
        Set<Long> mentorIds = vos.stream().map(EmployeeVO::getMentorEmployeeId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, Employee> mentors = new LinkedHashMap<>();
        if (!mentorIds.isEmpty()) {
            employeeMapper.selectByIds(mentorIds).forEach(m -> mentors.put(m.getEmployeeId(), m));
        }
        for (EmployeeVO vo : vos) {
            Employee mentor = vo.getMentorEmployeeId() != null ? mentors.get(vo.getMentorEmployeeId()) : null;
            if (mentor != null) {
                vo.setMentorName(mentor.getEmployeeName());
                vo.setMentorCode(mentor.getEmployeeCode());
            }
        }
    }

    /**
     * 变更字段中文名（fact_type 取枚举描述，特殊字段显式命名）。
     */
    private String displayFieldName(String changeField) {
        FactType type = FactType.fromCode(changeField);
        if (type != null) {
            return type.getDesc();
        }
        return switch (changeField) {
            case CHANGE_FIELD_ALL -> "入职初始化";
            case CHANGE_FIELD_DEPT -> "归属部门";
            case CHANGE_FIELD_POSTS -> "岗位/角色";
            case CHANGE_FIELD_EFFECTIVE -> "生效日调整";
            default -> changeField;
        };
    }

    private String displaySocialStatus(String value) {
        if (value == null) {
            return null;
        }
        return switch (value) {
            case SOCIAL_STATUS_COMPANY -> "本公司缴纳";
            case SOCIAL_STATUS_EXTERNAL -> "他处已缴";
            case SOCIAL_STATUS_NONE -> "未缴纳";
            default -> value;
        };
    }

    /**
     * MENTOR 事实值（员工 ID）→ 展示文案。
     */
    private String displayMentor(String value) {
        if (StringUtils.isBlank(value)) {
            return "无伯乐";
        }
        Employee mentor = employeeMapper.selectById(Long.valueOf(value));
        return mentor == null ? value : mentor.getEmployeeName() + "（" + mentor.getEmployeeCode() + "）";
    }

    /**
     * 取月份最后一天作为切片点（月内最新事实）。
     */
    private LocalDate monthEnd(LocalDate date) {
        return date.withDayOfMonth(date.lengthOfMonth());
    }

    /**
     * 布尔 → fact 存储值。
     */
    private String boolVal(Boolean value) {
        return Boolean.TRUE.equals(value) ? BOOL_TRUE : BOOL_FALSE;
    }

    /**
     * fact 存储值 → 布尔。
     */
    private Boolean parseBool(String value) {
        return BOOL_TRUE.equals(value);
    }

    // ==================== EmployeeCredentialPort ====================

    @Override
    public void setSalaryQueryPassword(Long employeeId, String rawPassword) {
        if (employeeId == null || rawPassword == null || rawPassword.isBlank()) {
            return;
        }
        String hash = cn.hutool.crypto.digest.BCrypt.hashpw(rawPassword,
            cn.hutool.crypto.digest.BCrypt.gensalt());
        Employee emp = new Employee();
        emp.setEmployeeId(employeeId);
        emp.setSalaryQueryPassword(hash);
        employeeMapper.updateById(emp);
    }

    @Override
    public void resetSalaryQueryPassword(Long employeeId) {
        if (employeeId == null) {
            throw new ServiceException("员工ID不能为空");
        }
        int rows = employeeMapper.clearSalaryQueryPassword(employeeId);
        if (rows == 0) {
            throw new ServiceException("员工不存在");
        }
    }
}
