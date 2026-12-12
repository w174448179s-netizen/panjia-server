package com.panjia.ledger.mapper;

import com.panjia.ledger.domain.ReimburseItem;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.dromara.common.mybatis.core.mapper.BaseMapperPlus;

import java.util.List;

/**
 * 报销明细 Mapper。
 */
@Mapper
public interface ReimburseItemMapper extends BaseMapperPlus<ReimburseItem, ReimburseItem> {

    @Select("""
        SELECT * FROM pj_reimburse_item WHERE apply_id = #{applyId} ORDER BY sort_order, id
        """)
    List<ReimburseItem> selectByApplyId(@Param("applyId") Long applyId);

    @Select("""
        <script>
        SELECT * FROM pj_reimburse_item
        WHERE apply_id IN
        <foreach collection="applyIds" item="id" open="(" separator="," close=")">#{id}</foreach>
        ORDER BY apply_id, sort_order, id
        </script>
        """)
    List<ReimburseItem> selectByApplyIds(@Param("applyIds") List<Long> applyIds);
}
