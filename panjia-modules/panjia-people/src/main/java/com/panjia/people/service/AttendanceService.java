package com.panjia.people.service;

import com.panjia.contracts.dto.AttendanceDetailSyncDTO;
import com.panjia.contracts.dto.AttendanceSummarySyncDTO;
import com.panjia.contracts.port.PeopleAttendanceSyncPort;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.mybatis.core.page.PageQuery;
import com.panjia.people.dto.AttendanceDetailVO;
import com.panjia.people.dto.AttendanceQuery;
import com.panjia.people.dto.AttendanceSaveDTO;
import com.panjia.people.dto.AttendanceVO;

import java.util.Collection;
import java.util.List;

/**
 * 月考勤汇总服务（一员工一月一行，对齐钉钉月度汇总，服务薪酬扣款）。
 * <p>
 * 管理端面向人事/总监；本人查询面向全员，数据隔离在服务端按登录用户强制完成。
 * 同时实现 {@link PeopleAttendanceSyncPort}：考勤导入归档后自动 upsert 本表。
 */
public interface AttendanceService extends PeopleAttendanceSyncPort {

    /**
     * 历史工资导入：考勤汇总 upsert（data_source=IMPORT，批次撤销时按此标记清理），
     * 同步成功后该期间考勤审批单直接置 APPROVED 终态（无流程实例）。
     *
     * @param period    归属期间（YYYY-MM）
     * @param summaries 考勤月度汇总
     */
    void syncHistorySummaries(String period, List<AttendanceSummarySyncDTO> summaries);

    /**
     * 历史工资导入批次撤销：删除该月 data_source=IMPORT 的考勤行 + 历史审批单。
     *
     * @param period 归属期间（YYYY-MM）
     */
    void revokeHistoryImport(String period);

    /**
     * 管理端分页查询（员工/部门/结果/日期区间）。
     *
     * @param query     筛选条件
     * @param pageQuery 分页参数
     * @return 考勤明细分页
     */
    PageResult<AttendanceVO> pageManage(AttendanceQuery query, PageQuery pageQuery);

    /**
     * 考勤明细详情（管理端）。
     *
     * @param id 记录 ID
     * @return 考勤明细
     */
    AttendanceVO getById(Long id);

    /**
     * 新增考勤记录（人工登记，data_source=MANUAL）。
     *
     * @param dto 新增请求
     * @return 记录 ID
     */
    Long create(AttendanceSaveDTO dto);

    /**
     * 修改考勤记录（员工归属不可改；日期变更仍受同人同日唯一约束保护）。
     *
     * @param id  记录 ID
     * @param dto 修改请求
     */
    void update(Long id, AttendanceSaveDTO dto);

    /**
     * 物理删除考勤记录（支持批量）。
     *
     * @param ids 记录 ID 集合
     */
    void deleteByIds(Collection<Long> ids);

    /**
     * 本人分页查询：强制只返回登录用户对应员工的记录。
     *
     * @param loginUserId 登录系统用户 ID（sys_user.user_id）
     * @param query       仅取考勤结果/日期区间条件，员工身份条件一律忽略
     * @param pageQuery   分页参数
     * @return 本人考勤明细分页（无员工档案返回空页）
     */
    PageResult<AttendanceVO> pageMy(Long loginUserId, AttendanceQuery query, PageQuery pageQuery);

    /**
     * 本人详情：非本人记录按不存在处理。
     *
     * @param id          记录 ID
     * @param loginUserId 登录系统用户 ID
     * @return 本人考勤明细
     */
    AttendanceVO getMy(Long id, Long loginUserId);

    /**
     * 导入同步：保存考勤每日明细（先删后插，同人同月覆盖，事件重投幂等）。
     *
     * @param period  归属期间（YYYY-MM）
     * @param details 每日明细列表
     */
    void syncAttendanceDetails(String period, List<AttendanceDetailSyncDTO> details);

    /**
     * 查询当前登录用户可见范围内的考勤每日明细（仅本人权限时强制本人）。
     *
     * @param userId     登录用户 ID
     * @param attendMonth 考勤月份（yyyy-MM）
     * @param employeeId 目标员工（可选，需在数据权限范围内；为空时默认本人）
     * @return 每日明细列表
     */
    List<AttendanceDetailVO> listMyDetails(Long userId, String attendMonth, Long employeeId);

    /**
     * 查询指定员工某月的考勤每日明细（人事/总监，考勤管理「考勤汇总→详情」）。
     *
     * @param employeeId  员工 ID
     * @param attendMonth 考勤月份（yyyy-MM）
     * @return 每日明细列表
     */
    List<AttendanceDetailVO> listDetails(Long employeeId, String attendMonth);
}
