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

    /**
     * 查询用户拥有的、且已授权指定菜单的角色 ID 列表。
     *
     * @param userId 用户 ID
     * @param menuId 菜单 ID
     * @return 角色 ID 列表；用户无此菜单授权时返回空列表
     */
    List<Long> selectRoleIdsByUserIdAndMenuId(Long userId, Long menuId);

}
