package com.panjia.ledger.mapper;

import com.panjia.ledger.domain.ReimburseApply;
import com.panjia.ledger.dto.UserNameDTO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.dromara.common.mybatis.core.mapper.BaseMapperPlus;

import java.util.List;

/**
 * 报销单 Mapper。
 */
@Mapper
public interface ReimburseApplyMapper extends BaseMapperPlus<ReimburseApply, ReimburseApply> {

    /** 批量回填申请人姓名 */
    @Select("""
        <script>
        SELECT user_id AS userId, COALESCE(NULLIF(nick_name, ''), user_name) AS nickName
        FROM sys_user WHERE user_id IN
        <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
        </script>
        """)
    List<UserNameDTO> selectUserNames(@Param("ids") List<Long> ids);
}
