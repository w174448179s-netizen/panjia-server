package com.panjia.people.mapper;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.panjia.people.domain.Contract;
import org.apache.ibatis.annotations.Mapper;
import org.dromara.common.mybatis.core.mapper.BaseMapperPlus;

import java.util.List;

/**
 * 员工合同 Mapper。
 * <p>
 * 合同表 pj_people_contract 含 dept_id，列表/到期提醒的部门过滤统一由
 * ContractServiceImpl 按角色 {@code sys_role.data_scope} 解析后显式拼装；
 * 其它内部查询保持原生方法不变。
 */
@Mapper
public interface ContractMapper extends BaseMapperPlus<Contract, Contract> {

    /**
     * 合同分页列表：部门数据权限由 Service 层按角色 data_scope 显式过滤。
     */
    default Page<Contract> selectPageWithDataScope(Page<Contract> page, Wrapper<Contract> queryWrapper) {
        return this.selectPage(page, queryWrapper);
    }

    /**
     * 合同列表 / 到期提醒：与分页列表同一套角色数据权限口径。
     */
    default List<Contract> selectListWithDataScope(Wrapper<Contract> queryWrapper) {
        return this.selectList(queryWrapper);
    }
}
