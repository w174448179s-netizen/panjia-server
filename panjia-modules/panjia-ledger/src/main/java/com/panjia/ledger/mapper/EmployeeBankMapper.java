package com.panjia.ledger.mapper;

import com.panjia.ledger.dto.MyPayeeCardVO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 员工银行卡查询（跨模块读取花名册 pj_people_employee，仅本人收款用）。
 */
@Mapper
public interface EmployeeBankMapper {

    /** 按登录用户 ID 查其花名册工资卡（取最新一条在职记录） */
    @Select("""
        SELECT employee_name AS employeeName, bank_card_no AS bankCardNo,
               bank_name AS bankName, bank_branch AS bankBranch
        FROM pj_people_employee
        WHERE user_id = #{userId}
          AND (status IS NULL OR status <> 'LEFT')
        ORDER BY update_time DESC NULLS LAST, create_time DESC
        LIMIT 1
        """)
    MyPayeeCardVO selectMyCard(@Param("userId") Long userId);
}
