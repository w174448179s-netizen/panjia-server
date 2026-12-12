package org.dromara.system.api;

import org.dromara.system.api.domain.DeptDTO;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * 通用 部门服务
 *
 * @author Lion Li
 */
public interface DeptService {

    /**
     * 通过部门ID查询部门名称
     *
     * @param deptIds 部门ID串逗号分隔
     * @return 部门名称串逗号分隔
     */
    String selectDeptNameByIds(String deptIds);

    /**
     * 根据部门ID查询部门负责人
     *
     * @param deptId 部门ID，用于指定需要查询的部门
     * @return 返回该部门的负责人ID
     */
    Long selectDeptLeaderById(Long deptId);

    /**
     * 查询部门
     *
     * @return 部门列表
     */
    List<DeptDTO> selectDeptsByList();

    /**
     * 根据部门 ID 列表查询部门名称映射关系
     *
     * @param deptIds 部门 ID 列表
     * @return Map，其中 key 为部门 ID，value 为对应的部门名称
     */
    Map<Long, String> selectDeptNamesByIds(Collection<Long> deptIds);

    /**
     * 查询某部门及其所有子部门 ID（含自身）。
     * 用于数据权限校验：判断目标部门是否在当前用户门店范围内。
     *
     * @param deptId 部门 ID
     * @return 部门 ID 列表（含自身）
     */
    List<Long> selectDeptAndChildById(Long deptId);

    /**
     * 批量查询部门的祖先链（{@code sys_dept.ancestors}，逗号分隔，如 {@code "0,100"}）。
     * 用于自定义数据权限去重：识别"半选祖先"节点，避免把根部门展开成全量。
     *
     * @param deptIds 部门 ID 集合
     * @return Map，key 为部门 ID，value 为该部门的 ancestors 字段；查不到的部门不包含在结果中
     */
    Map<Long, String> selectDeptAncestorsByIds(Collection<Long> deptIds);

}
