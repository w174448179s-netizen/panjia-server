package com.panjia.contracts.port;

import com.panjia.contracts.dto.EmployeeChannelMappingDTO;

import java.time.YearMonth;
import java.util.List;

/**
 * 员工-渠道账号映射查询端口（people 域实现，渠道同步模块消费）。
 * <p>
 * 钉钉通讯录 {@code /topapi/v2/user/list} 不返回已离职员工，导致考勤/积分
 * 同步的「userId → 工号」名单漏掉离职员工，其历史月份数据无法拉取。
 * 本端口提供「离职日期不早于指定月份月初」的渠道映射，供同步模块兜底补全名单：
 * 离职员工在离职月及之前月份都有数据，重跑历史月份时也需要补进名单。
 */
public interface EmployeeChannelMappingQueryPort {

    /**
     * 查离职日期不早于指定月份月初的员工的渠道账号映射。
     * <p>
     * 例如补跑 2026-11：离职日期为 2026-11-04、2026-12-06、2027-01-31 的员工都会返回，
     * 因为他们在 2026-11 仍有考勤/积分数据；离职日期早于 2026-11-01 的不返回。
     *
     * @param channel 渠道标识（DINGTALK / WECOM / FEISHU）
     * @param corpId  企业标识（钉钉 corpId，可为空串）
     * @param month   同步月份
     * @return 离职日期不早于该月月初的（工号, 渠道 userId）列表；无则空列表
     */
    List<EmployeeChannelMappingDTO> listDimissionFromMonth(String channel, String corpId, YearMonth month);
}
