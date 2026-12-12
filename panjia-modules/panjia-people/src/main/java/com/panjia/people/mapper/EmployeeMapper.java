package com.panjia.people.mapper;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.dromara.common.mybatis.core.mapper.BaseMapperPlus;
import com.panjia.people.domain.Employee;

import java.util.List;

/**
 * 员工主数据 Mapper。
 * <p>
 * 数据权限：列表/导出的部门过滤统一在 Service 层按角色 {@code sys_role.data_scope} 解析后显式拼装
 * （见 EmployeeServiceImpl#buildListWrapper），支持自定义多门店、本部门、本部门及以下、仅本人等
 * 全部内置范围。算薪快照、虚拟人、按工号/姓名反查等内部系统查询不做隔离，保证内部能取到全量数据。
 */
@Mapper
public interface EmployeeMapper extends BaseMapperPlus<Employee, Employee> {

    /**
     * 员工分页列表：部门数据权限由 Service 层按角色 data_scope 显式过滤。
     */
    default Page<Employee> selectPageWithDataScope(Page<Employee> page, Wrapper<Employee> queryWrapper) {
        return this.selectPage(page, queryWrapper);
    }

    /**
     * 员工列表导出：与分页列表同一套部门过滤口径。
     */
    default List<Employee> selectListWithDataScope(Wrapper<Employee> queryWrapper) {
        return this.selectList(queryWrapper);
    }

    /**
     * 取指定员工的工资查询密码 hash（单列查询，避免 selectById 泄露密码字段到日志等）。
     *
     * @param employeeId 员工 ID
     * @return BCrypt hash；null=未设置密码
     */
    @Select("SELECT salary_query_password FROM pj_people_employee WHERE employee_id = #{employeeId}")
    String selectSalaryQueryPasswordHash(@Param("employeeId") Long employeeId);

    /**
     * 清空指定员工的工资/合同查询密码（管理员重置；updateById 会忽略 null 字段，故用显式 UPDATE）。
     *
     * @param employeeId 员工 ID
     * @return 影响行数
     */
    @Update("UPDATE pj_people_employee SET salary_query_password = NULL, update_time = now() WHERE employee_id = #{employeeId}")
    int clearSalaryQueryPassword(@Param("employeeId") Long employeeId);
}
