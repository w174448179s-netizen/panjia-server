package org.dromara.system.api;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * 通用 角色服务
 *
 * @author AprilWind
 */
public interface RoleService {

    /**
     * 根据角色 ID 列表查询角色名称映射关系
     *
     * @param roleIds 角色 ID 列表
     * @return Map，其中 key 为角色 ID，value 为对应的角色名称
     */
    Map<Long, String> selectRoleNamesByIds(Collection<Long> roleIds);

    /**
     * 查询角色自定义数据权限勾选的部门 ID 列表（sys_role_dept）。
     *
     * @param roleId 角色 ID
     * @return 部门 ID 列表；未配置时返回空列表
     */
    List<Long> selectRoleDeptIds(Long roleId);

}
