package com.panjia.ledger.mapper;

import com.panjia.ledger.domain.BankCorpStatement;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.dromara.common.mybatis.core.mapper.BaseMapperPlus;

import java.time.LocalDateTime;

/**
 * 对公账户流水 Mapper。
 */
@Mapper
public interface BankCorpStatementMapper extends BaseMapperPlus<BankCorpStatement, BankCorpStatement> {

    /** 按门店名称解析部门 ID（导入时文件内门店列） */
    @Select("""
        SELECT dept_id FROM sys_dept
        WHERE dept_name = #{deptName} AND del_flag = '0'
        ORDER BY dept_id LIMIT 1
        """)
    Long selectDeptIdByName(@Param("deptName") String deptName);

    /** 按部门 ID 取门店名称（导入时按所选门店归属） */
    @Select("""
        SELECT dept_name FROM sys_dept
        WHERE dept_id = #{deptId} AND del_flag = '0'
        LIMIT 1
        """)
    String selectDeptNameById(@Param("deptId") Long deptId);

    /** 出纳确认转账后，按交易流水号自动匹配对公流水 */
    @Update("""
        UPDATE pj_bank_corp_statement
        SET match_status = 'MATCHED', match_biz_type = 'REIMBURSE', match_biz_id = #{bizId},
            match_time = #{matchTime}, update_time = CURRENT_TIMESTAMP
        WHERE statement_no = #{statementNo}
        """)
    int markMatchedBySerial(@Param("statementNo") String statementNo,
                            @Param("bizId") Long bizId,
                            @Param("matchTime") LocalDateTime matchTime);

    /** 出纳确认转账后，按交易流水号匹配到指定业务类型（REIMBURSE / REFERRAL） */
    @Update("""
        UPDATE pj_bank_corp_statement
        SET match_status = 'MATCHED', match_biz_type = #{bizType}, match_biz_id = #{bizId},
            match_time = #{matchTime}, update_time = CURRENT_TIMESTAMP
        WHERE statement_no = #{statementNo}
        """)
    int markMatchedBySerialAndBiz(@Param("statementNo") String statementNo,
                                  @Param("bizType") String bizType,
                                  @Param("bizId") Long bizId,
                                  @Param("matchTime") LocalDateTime matchTime);
}
