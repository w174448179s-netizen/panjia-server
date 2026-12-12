package com.panjia.ledger.mapper;

import com.panjia.ledger.dto.BusinessDashboardVO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDate;
import java.util.List;

/**
 * 业务分析看板取数：基于业绩事实 pj_perf_fact（新签 PERF_EXPECT）与实收明细。
 * <p>单量按业务键（订单号优先、合同号兜底）去重；业绩含红冲负数。</p>
 */
@Mapper
public interface BusinessDashboardMapper {

    /** 全部门合计 */
    @Select("""
        <script>
        SELECT COUNT(DISTINCT biz_key) AS orderCount,
               COALESCE(SUM(performance_amount), 0) AS performance
        FROM (
            SELECT COALESCE(NULLIF(order_no, ''), NULLIF(contract_no, '')) AS biz_key,
                   performance_amount
            FROM pj_perf_fact
            WHERE fact_type = 'PERF_EXPECT'
              AND fact_status = 'ACTIVE'
              AND period = #{period}
            <if test="deptIds != null and deptIds.size() > 0">
              AND dept_id IN <foreach collection="deptIds" item="deptId" open="(" separator="," close=")">#{deptId}</foreach>
            </if>
        ) t
        WHERE biz_key IS NOT NULL
        </script>
        """)
    BusinessDashboardVO.StoreStat overall(@Param("period") String period, @Param("deptIds") List<Long> deptIds);

    /** 各门店单量与业绩 */
    @Select("""
        <script>
        SELECT dept_id AS deptId,
               COUNT(DISTINCT biz_key) AS orderCount,
               COUNT(DISTINCT biz_key) FILTER (WHERE biz_type LIKE '%二手%') AS secondHandCount,
               COUNT(DISTINCT biz_key) FILTER (WHERE biz_type LIKE '%租赁%') AS rentCount,
               COUNT(DISTINCT biz_key) FILTER (WHERE biz_type LIKE '%一手%') AS firstHandCount,
               COALESCE(SUM(performance_amount), 0) AS performance
        FROM (
            SELECT COALESCE(NULLIF(order_no, ''), NULLIF(contract_no, '')) AS biz_key,
                   biz_type, dept_id, performance_amount
            FROM pj_perf_fact
            WHERE fact_type = 'PERF_EXPECT'
              AND fact_status = 'ACTIVE'
              AND period = #{period}
              AND dept_id IS NOT NULL
            <if test="deptIds != null and deptIds.size() > 0">
              AND dept_id IN <foreach collection="deptIds" item="deptId" open="(" separator="," close=")">#{deptId}</foreach>
            </if>
        ) t
        WHERE biz_key IS NOT NULL
        GROUP BY dept_id
        </script>
        """)
    List<BusinessDashboardVO.StoreStat> storeStats(@Param("period") String period,
                                                   @Param("deptIds") List<Long> deptIds);

    /** 业务类型构成 */
    @Select("""
        <script>
        SELECT COALESCE(NULLIF(biz_type, ''), '其他') AS bizType,
               COUNT(DISTINCT biz_key) AS orderCount,
               COALESCE(SUM(performance_amount), 0) AS performance
        FROM (
            SELECT COALESCE(NULLIF(order_no, ''), NULLIF(contract_no, '')) AS biz_key,
                   biz_type, performance_amount
            FROM pj_perf_fact
            WHERE fact_type = 'PERF_EXPECT'
              AND fact_status = 'ACTIVE'
              AND period = #{period}
            <if test="deptIds != null and deptIds.size() > 0">
              AND dept_id IN <foreach collection="deptIds" item="deptId" open="(" separator="," close=")">#{deptId}</foreach>
            </if>
        ) t
        WHERE biz_key IS NOT NULL
        GROUP BY 1
        ORDER BY performance DESC
        </script>
        """)
    List<BusinessDashboardVO.BizTypeStat> bizTypeStats(@Param("period") String period,
                                                       @Param("deptIds") List<Long> deptIds);

    /** 近 N 个月单量与业绩趋势 */
    @Select("""
        <script>
        SELECT period,
               COUNT(DISTINCT biz_key) AS orderCount,
               COALESCE(SUM(performance_amount), 0) AS performance
        FROM (
            SELECT COALESCE(NULLIF(order_no, ''), NULLIF(contract_no, '')) AS biz_key,
                   period, performance_amount
            FROM pj_perf_fact
            WHERE fact_type = 'PERF_EXPECT'
              AND fact_status = 'ACTIVE'
              AND period IN <foreach collection="periods" item="p" open="(" separator="," close=")">#{p}</foreach>
            <if test="deptIds != null and deptIds.size() > 0">
              AND dept_id IN <foreach collection="deptIds" item="deptId" open="(" separator="," close=")">#{deptId}</foreach>
            </if>
        ) t
        WHERE biz_key IS NOT NULL
        GROUP BY period
        ORDER BY period
        </script>
        """)
    List<BusinessDashboardVO.TrendPoint> trend(@Param("periods") List<String> periods,
                                               @Param("deptIds") List<Long> deptIds);

    /** 当月各部门在职人数 */
    @Select("""
        <script>
        SELECT dept_id AS deptId, COUNT(*) AS employeeCount
        FROM pj_people_employee
        WHERE status IN ('ACTIVE', 'PARTTIME')
          AND (hire_date IS NULL OR hire_date &lt;= #{periodEnd})
          AND (leave_date IS NULL OR leave_date &gt;= #{periodStart})
        <if test="deptIds != null and deptIds.size() > 0">
          AND dept_id IN <foreach collection="deptIds" item="deptId" open="(" separator="," close=")">#{deptId}</foreach>
        </if>
        GROUP BY dept_id
        </script>
        """)
    List<BusinessDashboardVO.DeptCount> employeeCounts(@Param("periodStart") LocalDate periodStart,
                                                       @Param("periodEnd") LocalDate periodEnd,
                                                       @Param("deptIds") List<Long> deptIds);

    /** 各月在职人数（用于趋势人均业绩） */
    @Select("""
        <script>
        WITH months AS (
            SELECT * FROM (VALUES
            <foreach collection="periods" item="p" separator=",">(#{p})</foreach>
            ) AS v(period)
        )
        SELECT m.period AS period, COUNT(e.employee_id) AS employeeCount
        FROM months m
        LEFT JOIN pj_people_employee e
          ON e.status IN ('ACTIVE', 'PARTTIME')
         AND (e.hire_date IS NULL OR e.hire_date &lt;= (m.period || '-01')::date + INTERVAL '1 month - 1 day')
         AND (e.leave_date IS NULL OR e.leave_date &gt;= (m.period || '-01')::date)
        <if test="deptIds != null and deptIds.size() > 0">
         AND e.dept_id IN <foreach collection="deptIds" item="deptId" open="(" separator="," close=")">#{deptId}</foreach>
        </if>
        GROUP BY m.period
        ORDER BY m.period
        </script>
        """)
    List<BusinessDashboardVO.TrendPoint> employeeTrend(@Param("periods") List<String> periods,
                                                       @Param("deptIds") List<Long> deptIds);

    /** 经纪人业绩排行 */
    @Select("""
        <script>
        SELECT employee_id AS employeeId,
               COALESCE(MAX(role_name), MAX(employee_external_code)) AS employeeName,
               dept_id AS deptId,
               COUNT(DISTINCT biz_key) AS orderCount,
               COALESCE(SUM(performance_amount), 0) AS performance,
               MODE() WITHIN GROUP (ORDER BY biz_type) AS mainBizType
        FROM (
            SELECT COALESCE(NULLIF(order_no, ''), NULLIF(contract_no, '')) AS biz_key,
                   biz_type, performance_amount, employee_id, role_name, employee_external_code, dept_id
            FROM pj_perf_fact
            WHERE fact_type = 'PERF_EXPECT'
              AND fact_status = 'ACTIVE'
              AND period = #{period}
              AND employee_id IS NOT NULL
            <if test="deptIds != null and deptIds.size() > 0">
              AND dept_id IN <foreach collection="deptIds" item="deptId" open="(" separator="," close=")">#{deptId}</foreach>
            </if>
        ) t
        WHERE biz_key IS NOT NULL
        GROUP BY employee_id, dept_id
        ORDER BY performance DESC
        LIMIT #{limit}
        </script>
        """)
    List<BusinessDashboardVO.AgentRank> topAgents(@Param("period") String period,
                                                  @Param("deptIds") List<Long> deptIds,
                                                  @Param("limit") int limit);

    /** 各门店实收业绩（用于结佣率） */
    @Select("""
        <script>
        SELECT COALESCE(d.dept_id, c.dept_id) AS deptId,
               COALESCE(SUM(d.performance_amount), 0) AS receivedPerformance
        FROM pj_received_detail d
        JOIN pj_received_contract c ON c.id = d.contract_id
        LEFT JOIN pj_perf_received_apply ra ON ra.id = d.received_apply_id
        WHERE d.detail_status = 'ACTIVE'
          AND (d.received_apply_id IS NULL OR ra.status = 'APPROVED')
          AND c.period = #{period}
        <if test="deptIds != null and deptIds.size() > 0">
          AND COALESCE(d.dept_id, c.dept_id) IN <foreach collection="deptIds" item="deptId" open="(" separator="," close=")">#{deptId}</foreach>
        </if>
        GROUP BY COALESCE(d.dept_id, c.dept_id)
        </script>
        """)
    List<BusinessDashboardVO.ReceivedStat> storeReceived(@Param("period") String period,
                                                         @Param("deptIds") List<Long> deptIds);
}
