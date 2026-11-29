package com.panjia.people.mapper;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.dromara.common.mybatis.annotation.DataColumn;
import org.dromara.common.mybatis.annotation.DataPermission;
import org.dromara.common.mybatis.core.mapper.BaseMapperPlus;
import com.panjia.people.domain.Employee;

import java.util.List;

/**
 * 员工主数据 Mapper。
 * <p>
 * 数据权限：仅用户可见的「列表」查询走带 {@link DataPermission} 的方法，按角色 dataScope
 * （本部门/本部门及以下/全部）自动注入 dept_id 过滤。算薪快照、虚拟人、按工号/姓名反查等
 * 内部系统查询仍走原生 selectPage/selectList，不做隔离，保证系统内部能取到全量数据。
 */
@Mapper
public interface EmployeeMapper extends BaseMapperPlus<Employee, Employee> {

    /**
     * 员工分页列表（带数据权限）：角色配置 dataScope=3 时仅本部门，=4 时本部门及下级，=1 时全部。
     */
    @DataPermission({
        @DataColumn(key = "deptName", value = "dept_id")
    })
    default Page<Employee> selectPageWithDataScope(Page<Employee> page, Wrapper<Employee> queryWrapper) {
        return this.selectPage(page, queryWrapper);
    }

    /**
     * 员工列表导出（带数据权限）：与分页列表同一套部门过滤口径。
     */
    @DataPermission({
        @DataColumn(key = "deptName", value = "dept_id")
    })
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
