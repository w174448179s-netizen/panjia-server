package com.panjia.ledger.mapper;

import com.panjia.ledger.dto.DailyFundVO;
import com.panjia.ledger.dto.LfStoreSummaryVO;
import com.panjia.ledger.dto.WorkingCapitalAccountVO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 流动资金管理表取数。
 * <p>对公/建行/理房通三类账户均为只读聚合，不写业务数据。期末余额取月末前最后一笔流水的账户余额。</p>
 */
@Mapper
public interface WorkingCapitalMapper {

    /** 对公账户当月收支汇总 */
    @Select("""
        <script>
        SELECT COALESCE(SUM(income_amount), 0) AS income,
               COALESCE(SUM(expense_amount), 0) AS expense,
               COUNT(*) AS txCount,
               COUNT(*) FILTER (WHERE match_status = 'UNMATCHED') AS unmatchedCount
        FROM pj_bank_corp_statement
        WHERE period = #{period}
        <if test="deptIds != null and deptIds.size() > 0">
          AND store_dept_id IN <foreach collection="deptIds" item="deptId" open="(" separator="," close=")">#{deptId}</foreach>
        </if>
        </script>
        """)
    WorkingCapitalAccountVO corpSummary(@Param("period") String period, @Param("deptIds") List<Long> deptIds);

    /** 对公账户期末余额：各门店月末前最后一笔流水余额之和 */
    @Select("""
        <script>
        SELECT COALESCE(SUM(b.balance_amount), 0)
        FROM (
            SELECT DISTINCT ON (store_dept_id) balance_amount
            FROM pj_bank_corp_statement
            WHERE transaction_time &lt; #{endExclusive}
              AND store_dept_id IS NOT NULL
            <if test="deptIds != null and deptIds.size() > 0">
              AND store_dept_id IN <foreach collection="deptIds" item="deptId" open="(" separator="," close=")">#{deptId}</foreach>
            </if>
            ORDER BY store_dept_id, transaction_time DESC, id DESC
        ) b
        </script>
        """)
    BigDecimal corpBalance(@Param("endExclusive") LocalDate endExclusive, @Param("deptIds") List<Long> deptIds);

    /** 建行私卡当月收支汇总（无门店归属，仅全量权限可见） */
    @Select("""
        SELECT COALESCE(SUM(income_amount), 0) AS income,
               COALESCE(SUM(expense_amount), 0) AS expense,
               COUNT(*) AS txCount,
               COUNT(*) FILTER (WHERE match_status = 'UNMATCHED') AS unmatchedCount
        FROM pj_bank_ccb_statement
        WHERE period = #{period}
        """)
    WorkingCapitalAccountVO ccbSummary(@Param("period") String period);

    /** 建行私卡期末余额：月末前最后一笔流水余额 */
    @Select("""
        SELECT balance_amount
        FROM pj_bank_ccb_statement
        WHERE transaction_time < #{endExclusive}
        ORDER BY transaction_time DESC, id DESC
        LIMIT 1
        """)
    BigDecimal ccbBalance(@Param("endExclusive") LocalDate endExclusive);

    /** 理房通当月收支汇总 */
    @Select("""
        <script>
        SELECT COALESCE(SUM(CASE WHEN income_expense_type = '收入' THEN transaction_amount ELSE 0 END), 0) AS income,
               COALESCE(SUM(CASE WHEN income_expense_type = '支出' THEN transaction_amount ELSE 0 END), 0) AS expense,
               COUNT(*) AS txCount,
               COUNT(*) FILTER (
                   WHERE match_status IS NOT NULL
                     AND match_status NOT IN ('MATCHED', 'TOLERANCE_MATCH')
               ) AS unmatchedCount
        FROM pj_lf_statement_row
        WHERE period = #{period}
        <if test="deptIds != null and deptIds.size() > 0">
          AND store_dept_id IN <foreach collection="deptIds" item="deptId" open="(" separator="," close=")">#{deptId}</foreach>
        </if>
        </script>
        """)
    WorkingCapitalAccountVO lfSummary(@Param("period") String period, @Param("deptIds") List<Long> deptIds);

    /** 理房通期末余额：各账户月末前最后一笔流水余额之和 */
    @Select("""
        <script>
        SELECT COALESCE(SUM(x.account_balance), 0)
        FROM (
            SELECT DISTINCT ON (account_id) account_balance
            FROM pj_lf_statement_row
            WHERE transaction_time &lt; #{endExclusive}
            <if test="deptIds != null and deptIds.size() > 0">
              AND store_dept_id IN <foreach collection="deptIds" item="deptId" open="(" separator="," close=")">#{deptId}</foreach>
            </if>
            ORDER BY account_id, transaction_time DESC, id DESC
        ) x
        </script>
        """)
    BigDecimal lfBalance(@Param("endExclusive") LocalDate endExclusive, @Param("deptIds") List<Long> deptIds);

    /** 当月每日进出账（三类账户合并；建行仅在 includeCcb=true 时参与） */
    @Select("""
        <script>
        WITH funds AS (
            SELECT CAST(transaction_time AS DATE) AS d,
                   COALESCE(income_amount, 0) AS income,
                   COALESCE(expense_amount, 0) AS expense,
                   1 AS tx_count
            FROM pj_bank_corp_statement
            WHERE period = #{period}
            <if test="deptIds != null and deptIds.size() > 0">
              AND store_dept_id IN <foreach collection="deptIds" item="deptId" open="(" separator="," close=")">#{deptId}</foreach>
            </if>
            UNION ALL
            <if test="includeCcb">
            SELECT CAST(transaction_time AS DATE),
                   COALESCE(income_amount, 0),
                   COALESCE(expense_amount, 0),
                   1
            FROM pj_bank_ccb_statement
            WHERE period = #{period}
            UNION ALL
            </if>
            SELECT CAST(transaction_time AS DATE),
                   CASE WHEN income_expense_type = '收入' THEN transaction_amount ELSE 0 END,
                   CASE WHEN income_expense_type = '支出' THEN transaction_amount ELSE 0 END,
                   1
            FROM pj_lf_statement_row
            WHERE period = #{period}
            <if test="deptIds != null and deptIds.size() > 0">
              AND store_dept_id IN <foreach collection="deptIds" item="deptId" open="(" separator="," close=")">#{deptId}</foreach>
            </if>
        )
        SELECT to_char(d, 'YYYY-MM-DD') AS date,
               COALESCE(SUM(income), 0) AS income,
               COALESCE(SUM(expense), 0) AS expense,
               SUM(tx_count) AS txCount
        FROM funds
        WHERE d IS NOT NULL
        GROUP BY d
        ORDER BY d
        </script>
        """)
    List<DailyFundVO> daily(@Param("period") String period,
                            @Param("deptIds") List<Long> deptIds,
                            @Param("includeCcb") boolean includeCcb);

    /** 理房通门店资金汇总（当月收支 + 账户期末余额） */
    @Select("""
        <script>
        WITH agg AS (
            SELECT store_dept_id,
                   MAX(store_name) AS storeName,
                   SUM(CASE WHEN income_expense_type = '收入' THEN transaction_amount ELSE 0 END) AS income,
                   SUM(CASE WHEN income_expense_type = '支出' THEN transaction_amount ELSE 0 END) AS expense,
                   COUNT(*) AS txCount
            FROM pj_lf_statement_row
            WHERE period = #{period}
            <if test="deptIds != null and deptIds.size() > 0">
              AND store_dept_id IN <foreach collection="deptIds" item="deptId" open="(" separator="," close=")">#{deptId}</foreach>
            </if>
            GROUP BY store_dept_id
        ), latest AS (
            SELECT DISTINCT ON (account_id) account_id, store_dept_id, account_balance
            FROM pj_lf_statement_row
            WHERE transaction_time &lt; #{endExclusive}
            <if test="deptIds != null and deptIds.size() > 0">
              AND store_dept_id IN <foreach collection="deptIds" item="deptId" open="(" separator="," close=")">#{deptId}</foreach>
            </if>
            ORDER BY account_id, transaction_time DESC, id DESC
        ), bal AS (
            SELECT store_dept_id, SUM(COALESCE(account_balance, 0)) AS balance
            FROM latest
            GROUP BY store_dept_id
        )
        SELECT a.store_dept_id AS storeDeptId,
               COALESCE(a.storeName, '未命名门店') AS storeName,
               a.income,
               a.expense,
               COALESCE(b.balance, 0) AS balance,
               a.txCount
        FROM agg a
        LEFT JOIN bal b ON b.store_dept_id = a.store_dept_id
        ORDER BY a.income DESC, a.store_dept_id
        </script>
        """)
    List<LfStoreSummaryVO> lfStoreSummary(@Param("period") String period,
                                          @Param("deptIds") List<Long> deptIds,
                                          @Param("endExclusive") LocalDate endExclusive);
}
