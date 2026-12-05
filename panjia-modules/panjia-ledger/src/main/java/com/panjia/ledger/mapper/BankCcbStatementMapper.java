package com.panjia.ledger.mapper;

import com.panjia.ledger.domain.BankCcbStatement;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.dromara.common.mybatis.core.mapper.BaseMapperPlus;

/**
 * 建行私卡流水 Mapper。
 */
@Mapper
public interface BankCcbStatementMapper extends BaseMapperPlus<BankCcbStatement, BankCcbStatement> {

    /** 当前前缀（JH-yyyyMMdd-）下已用的最大序号 */
    @Select("""
        SELECT COALESCE(MAX(CAST(SUBSTRING(serial_no FROM LENGTH(CAST(#{prefix} AS VARCHAR)) + 1) AS INTEGER)), 0)
        FROM pj_bank_ccb_statement
        WHERE serial_no LIKE CAST(#{prefix} AS VARCHAR) || '%'
        """)
    int selectMaxSeq(@Param("prefix") String prefix);

    /** 按建行记账流水号查找（手续费关联目标行） */
    @Select("""
        SELECT * FROM pj_bank_ccb_statement WHERE serial_no = #{serialNo} LIMIT 1
        """)
    BankCcbStatement selectBySerialNo(@Param("serialNo") String serialNo);
}
