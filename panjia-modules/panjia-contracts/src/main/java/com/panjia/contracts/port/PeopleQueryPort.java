package com.panjia.contracts.port;

import com.panjia.contracts.snapshot.EmployeeSnapshot;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * 员工域查询端口（people 域实现，payroll 等下游域消费）。
 * <p>
 * 按算薪月份取员工算薪事实快照：salary_fact 闭开区间
 * {@code [effective_date, expire_date)} 在该月的最新切片。
 * <p>
 * 返回 Map 的 key 为 {@link com.panjia.contracts.constant.PeopleFactFields}
 * 定义的 8 类 fact_type，value 一律为字符串：
 * 布尔类事实为 {@code "true"}/{@code "false"}，MENTOR 为伯乐员工 ID 字符串，
 * 查无记录时对应 key 的 value 为 {@code null}。
 */
public interface PeopleQueryPort {

    /**
     * 按员工工号（外部编码）批量查员工 ID。
     * <p>
     * 导入域归一化时用于 employee_external_code → employee.id 匹配。
     *
     * @param codes 员工工号集合
     * @return employeeCode → employeeId
     */
    Map<String, Long> findEmployeeIdsByCodes(Collection<String> codes);

    /**
     * 按员工工号批量查员工主数据（含归属部门）。
     * <p>
     * 实收导入写明细/合同时回填 dept_id 用：业绩查询的部门权限过滤依赖
     * pj_received_detail.dept_id / pj_received_contract.dept_id，导入不写会导致
     * 总监/财务等非超管角色实收合计恒为 0。
     *
     * @param codes 员工工号集合
     * @return employeeCode → 主数据（employeeId/employeeCode/employeeName/deptId）；未匹配的不在结果中
     */
    Map<String, com.panjia.contracts.dto.EmployeeMainDataDTO> findEmployeeMainDataByCodes(Collection<String> codes);

    /**
     * 按员工姓名批量查员工引用（ID + 工号）。
     * <p>
     * 历史工资导入归一化用：天街历史表无工号列，只能按姓名匹配员工。
     * 重名（同名命中多行）视为歧义不返回——调用方记 EMPLOYEE_NOT_MATCH issue，
     * 与老导入器「唯一匹配才取，重名跳过」语义一致。含离职员工（历史工资补录）。
     *
     * @param names 姓名集合
     * @return 姓名 → 员工引用（仅含唯一匹配项）
     */
    Map<String, com.panjia.contracts.dto.EmployeeRef> findEmployeeRefsByNames(Collection<String> names);

    /**
     * 取单个员工指定月份的算薪事实快照。
     *
     * @param employeeId   员工 ID
     * @param pointInMonth 算薪月份内任意一天（取该月 1 号所在区间，调用方传月份即可）
     * @return fact_type → value 的快照 Map（8 类 key 齐全，无记录的 value 为 null）
     */
    Map<String, String> getSnapshotAt(Long employeeId, LocalDate pointInMonth);

    /**
     * 批量取多个员工同一月份的算薪事实快照（算薪批次用，避免逐人查库）。
     *
     * @param employeeIds  员工 ID 集合
     * @param pointInMonth 算薪月份内任意一天
     * @return employeeId → 快照 Map
     */
    Map<Long, Map<String, String>> getSnapshotsAt(Collection<Long> employeeIds, LocalDate pointInMonth);

    /**
     * 批量取多个员工指定月份的归属部门（DEPT 事实时间轴，按归属月切片）。
     * <p>用于实收导入等按业务月份回填部门：员工调店后补录历史月份时仍能落到当时所属门店。
     *
     * @param employeeIds  员工 ID 集合
     * @param pointInMonth 归属月份内任意一天（取该月月末切片）
     * @return employeeId → deptId；无 DEPT 事实的 ID 不在结果中
     */
    Map<Long, Long> findDeptIdsAt(Collection<Long> employeeIds, LocalDate pointInMonth);

    /**
     * 取单个员工指定月份的<b>强类型</b>算薪事实快照（§10.6 {@link EmployeeSnapshot}）。
     * <p>
     * 与 {@link #getSnapshotAt(Long, LocalDate)} 的 String Map 同源，身份字段取自员工主数据
     * 当前行，事实字段取该月月末所在闭开区间切片；字段级契约供 payroll / commission 直接编码。
     *
     * @param employeeId   员工 ID
     * @param pointInMonth 算薪月份内任意一天（取该月月末切片）
     * @return 员工快照；员工不存在时返回 null
     */
    EmployeeSnapshot getEmployeeSnapshot(Long employeeId, LocalDate pointInMonth);

    /**
     * 批量取多个员工同一月份的强类型算薪事实快照（算薪批次用，避免逐人查库）。
     *
     * @param employeeIds  员工 ID 集合
     * @param pointInMonth 算薪月份内任意一天
     * @return employeeId → 员工快照（入参存在但员工已删除的 ID 不在结果中）
     */
    Map<Long, EmployeeSnapshot> getEmployeeSnapshots(Collection<Long> employeeIds, LocalDate pointInMonth);

    /**
     * 按职级查指定月份在职（ACTIVE/PARTTIME）员工的 ID 集合。
     * <p>算薪名单扩展用：职级规则含底薪/保底的员工（店长、带底薪职级）
     * 即使当月无结佣/手工项也应进入算薪名单。
     *
     * @param levelCodes   职级编码集合
     * @param pointInMonth 算薪月份内任意一天
     * @return 持有这些职级事实且未离职的员工 ID
     */
    Collection<Long> findEmployeeIdsByLevels(Collection<String> levelCodes, LocalDate pointInMonth);

    /**
     * 批量取多员工当前生效 LEVEL 事实的生效日期（职级晋升累计业绩窗口起点用）。
     * <p>切片口径与 {@link #getSnapshotsAt} 一致：取该月月末所在闭开区间切片。
     *
     * @param employeeIds  员工 ID 集合
     * @param pointInMonth 算薪月份内任意一天
     * @return employeeId → 当前 LEVEL 事实 effective_date；无 LEVEL 事实的 ID 不在结果中
     */
    Map<Long, LocalDate> findLevelEffectiveDatesAt(Collection<Long> employeeIds, LocalDate pointInMonth);

    /**
     * 查指定月份持有有效职级（LEVEL）事实的全体在职（ACTIVE/PARTTIME）员工 ID。
     * <p>算薪名单基线：凡当月在册且持有效职级事实的员工，即使无底薪/保底、当月
     * 零业绩，也必须进入算薪名单完成社保代扣/考勤等当月结算，否则会整月漏算。
     * 挂靠贝壳新签空经纪人行的虚拟角色人无 LEVEL 事实，天然不在此列。
     *
     * @param pointInMonth 算薪月份内任意一天
     * @return 当月持有有效 LEVEL 事实且未离职的员工 ID
     */
    Collection<Long> findActiveEmployeeIdsWithLevel(LocalDate pointInMonth);

    /**
     * 取指定月份有效的伯乐关系（MENTOR 事实切片）。
     * <p>招聘加点与伯乐奖励按「千里马入职当月生效、离职次月失效」口径：
     * 入职当月计入，离职当月仍计入、离职次月起不计入。
     * 关系起点还需满足 MENTOR 事实生效月（入职初始化=入职月，后续变更=变更生效月）；
     * 虚拟员工不参与。
     *
     * @param pointInMonth 算薪月份内任意一天（内部按当月月末切片）
     * @return 千里马员工 ID → 伯乐员工 ID；无伯乐关系/入职次月及以后（未入职）/离职次月及以后的不在结果中
     */
    Map<Long, Long> findMentorRelationsAt(LocalDate pointInMonth);

    /**
     * 批量解析部门所属的「门店级」锚点部门。
     * <p>组织约定：顶级根（parent_id=0）→ 门店 → 店组。门店自身锚点为自身；
     * 店组锚点为其祖先链上的门店；顶级根无锚点（不在结果中）。
     * <p>算薪门店级聚合用：店长可能挂门店或店组、业绩事实落在店组，统一归一到
     * 门店后再做新签/社保/差额汇总。
     *
     * @param deptIds 待解析的部门 ID 集合
     * @return 部门 ID → 门店锚点 ID（顶级根与不存在的部门不在结果中）
     */
    Map<Long, Long> findStoreAnchors(Collection<Long> deptIds);

    /**
     * 查全部门店级部门（顶级根的直接子部门）ID → 部门名。
     * <p>门店社保标准、门店月度差额配置页面枚举门店用。
     *
     * @return 门店 deptId → 部门名
     */
    Map<Long, String> findStoreDepts();

    /**
     * 查全部有在职/兼职员工挂靠的部门 ID → 部门名（单层）。
     * <p>薪酬配置页按「哪个部门下有人就出哪一行」枚举配置项，覆盖组级、门店及总监所在根部门。
     *
     * @return 有人挂靠的部门 deptId → 部门名
     */
    Map<Long, String> findStaffedDepts();

    /**
     * 批量取多个部门及其所有下级部门 ID（含自身，递归到叶子）。
     * <p>算薪时总监提成按管辖门店分别跳点：总监 deptId 下所有子孙门店的新签/社保
     * 各自独立计薪，汇总提成金额。
     *
     * @param deptIds 根部门 ID 集合
     * @return deptId → 含自身及所有子孙的部门 ID 列表；入参为空返回空 Map
     */
    Map<Long, List<Long>> findDeptAndChildren(Collection<Long> deptIds);

    /**
     * 批量取多个部门的直接子部门 ID（仅下一层，不含自身）。
     * <p>总监挂在大区，提成按门店级分行：取大区下直接子部门（门店），
     * 门店下组别级数据由调用方向上汇总，避免一个门店出现多条提成行。
     *
     * @param deptIds 根部门 ID 集合
     * @return deptId → 直接子部门 ID 列表；入参为空返回空 Map
     */
    Map<Long, List<Long>> findDirectChildren(Collection<Long> deptIds);

    /**
     * 批量取部门展示名（单层 dept_name，如"云庭店"）。
     * <p>总监多门店提成明细导出时按门店分行展示门店名。
     *
     * @param deptIds 部门 ID 集合
     * @return deptId → 部门名；入参为空返回空 Map
     */
    Map<Long, String> findDeptNames(Collection<Long> deptIds);

    /**
     * 按店组编码批量解析门店虚拟人（工号 = 店组编码，2026-09-28）。
     * <p>新签导入经纪人为空的行挂靠用：店组编码 = sys_dept.dept_category
     * （部门类别编码），虚拟人 = 该部门下 employee_code = 店组编码 的员工。
     * 未配置店组/部门或部门下无虚拟人 → 结果不含该店组键（调用方按匹配失败处理）。
     *
     * @param storeGroups 店组编码集合
     * @return 店组编码 → 虚拟人主数据（employeeId/employeeCode/employeeName）；入参为空返回空 Map
     */
    Map<String, com.panjia.contracts.dto.EmployeeMainDataDTO> findVirtualEmployeesByStoreGroups(Collection<String> storeGroups);

    /**
     * 批量筛选出虚拟人员工（门店公共占位，status=VIRTUAL）。
     * <p>虚拟人不参与结佣发起/审批与工资计算：结佣建单、算薪名单组装时须批量剔除。
     *
     * @param employeeIds 待判断员工 ID 集合
     * @return 其中状态为 VIRTUAL 的员工 ID；入参为空返回空集合
     */
    Collection<Long> findVirtualEmployeeIds(Collection<Long> employeeIds);
}
