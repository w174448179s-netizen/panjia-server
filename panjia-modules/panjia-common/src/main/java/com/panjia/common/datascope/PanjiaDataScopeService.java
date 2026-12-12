package com.panjia.common.datascope;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.utils.ServletUtils;
import org.dromara.common.mybatis.enums.DataScopeType;
import org.dromara.common.satoken.utils.LoginHelper;
import org.dromara.system.api.DeptService;
import org.dromara.system.api.RoleService;
import org.dromara.system.api.domain.RoleDTO;
import org.dromara.system.api.model.LoginUser;
import org.springframework.stereotype.Component;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 盘家业务数据权限统一解析器：按当前访问菜单所属角色 + RuoYi 角色 {@code sys_role.data_scope} 计算可见范围。
 *
 * <p>规则（先按菜单归角色，再按角色范围取数；不同菜单各是各的，不跨菜单取大）：
 * <ul>
 *   <li>1 全部数据权限：不限；</li>
 *   <li>2 自定数据权限：{@code sys_role_dept} 勾选的部门及其下级；</li>
 *   <li>3 本部门数据权限：仅本人部门（精确）；</li>
 *   <li>4 本部门及以下数据权限：本人部门及全部下级；</li>
 *   <li>5 仅本人数据权限：仅本人（按 employeeId 过滤）；</li>
 *   <li>6 部门及以下或本人数据权限：本人部门及下级 + 本人。</li>
 * </ul>
 *
 * <p>当前菜单由前端通过 {@code X-Menu-Id} 传入，服务端校验该菜单确实授权给当前用户；
 * 未传菜单或菜单未授权时，退回原“多角色取并集”兜底，保证非菜单类接口不受影响。
 *
 * <p>超管、无角色或系统账号（无归属部门且无部门范围角色）降级为不限制，避免被锁死。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PanjiaDataScopeService {

    private final RoleService roleService;
    private final DeptService deptService;

    /**
     * 解析当前登录用户的数据权限。
     */
    public PanjiaDataScopeResult resolve() {
        LoginUser user = LoginHelper.getLoginUser();
        if (user == null || LoginHelper.isSuperAdmin()) {
            return PanjiaDataScopeResult.unrestricted();
        }
        List<RoleDTO> roles = user.getRoles();
        if (roles == null || roles.isEmpty()) {
            // 无角色（如内部系统账号）不做限制，保持原有兜底行为
            return PanjiaDataScopeResult.unrestricted();
        }
        roles = filterRolesByCurrentMenu(user, roles);

        Set<Long> roots = new LinkedHashSet<>();
        Set<Long> deptIds = new LinkedHashSet<>();
        boolean anyDeptScope = false;
        boolean anySelfScope = false;
        for (RoleDTO role : roles) {
            if (role.getDataScope() == null) {
                continue;
            }
            DataScopeType type = DataScopeType.findCode(role.getDataScope());
            if (type == null) {
                continue;
            }
            switch (type) {
                case ALL -> {
                    return PanjiaDataScopeResult.unrestricted();
                }
                case CUSTOM -> {
                    List<Long> customDeptIds = roleService.selectRoleDeptIds(role.getRoleId());
                    // 父子联动模式下 sys_role_dept 会同时保存"选中节点 + 半选祖先"。
                    // 半选祖先（尤其是根部门）若被 expandSubtree 展开会放大成全量，
                    // 因此先丢弃"是其它选中部门祖先"的节点，只展开最深的选中节点。
                    for (Long deptId : filterOutAncestors(customDeptIds)) {
                        addSubtree(roots, deptIds, deptId);
                    }
                    anyDeptScope = true;
                }
                case DEPT -> {
                    if (user.getDeptId() != null) {
                        roots.add(user.getDeptId());
                        deptIds.add(user.getDeptId());
                    }
                    anyDeptScope = true;
                }
                case DEPT_AND_CHILD, DEPT_AND_CHILD_OR_SELF -> {
                    if (user.getDeptId() != null) {
                        addSubtree(roots, deptIds, user.getDeptId());
                    }
                    anyDeptScope = true;
                }
                case SELF -> anySelfScope = true;
            }
        }

        // 没有任何部门范围角色时：
        // - 有「仅本人」角色 → selfOnly；
        // - 完全识别不到范围（如角色配置异常）→ 不限制，避免误锁。
        boolean selfOnly = !anyDeptScope && anySelfScope;
        if (!anyDeptScope && !anySelfScope) {
            log.warn("登录用户 {} 无有效数据范围角色配置，降级为不限制", user.getUserId());
            return PanjiaDataScopeResult.unrestricted();
        }
        return new PanjiaDataScopeResult(false, selfOnly, roots, deptIds);
    }

    /**
     * 只保留“当前访问菜单已授权”的角色，避免同一账号的店长 + 店东角色跨菜单取并集。
     * <p>例如店长只开 A/B/C 菜单、店东只开 D/F 菜单：访问 A/B/C 时仅按店长范围取数，
     * 访问 D/F 时仅按店东范围取数。菜单缺失或未授权时保留全部角色，兼容非菜单类接口。
     */
    private List<RoleDTO> filterRolesByCurrentMenu(LoginUser user, List<RoleDTO> roles) {
        Long menuId = currentMenuId();
        if (menuId == null) {
            return roles;
        }
        List<Long> menuRoleIds = roleService.selectRoleIdsByUserIdAndMenuId(user.getUserId(), menuId);
        if (menuRoleIds == null || menuRoleIds.isEmpty()) {
            return roles;
        }
        List<RoleDTO> matched = roles.stream()
            .filter(role -> role.getRoleId() != null && menuRoleIds.contains(role.getRoleId()))
            .toList();
        return matched.isEmpty() ? roles : matched;
    }

    /**
     * 读取前端随请求携带的当前菜单 ID（由动态路由 meta.menuId 注入）。
     */
    private Long currentMenuId() {
        try {
            String value = ServletUtils.getRequest().getHeader("X-Menu-Id");
            if (value == null || value.isBlank()) {
                return null;
            }
            return Long.valueOf(value.trim());
        } catch (Exception e) {
            log.debug("读取当前菜单 ID 失败，按角色并集兜底", e);
            return null;
        }
    }

    private void addSubtree(Set<Long> roots, Set<Long> deptIds, Long deptId) {
        if (deptId == null) {
            return;
        }
        roots.add(deptId);
        List<Long> subtree = deptService.selectDeptAndChildById(deptId);
        if (subtree == null || subtree.isEmpty()) {
            deptIds.add(deptId);
        } else {
            deptIds.addAll(subtree);
        }
    }

    /**
     * 丢弃"是其它选中部门祖先"的部门（父子联动产生的半选祖先），只保留最深的选中节点。
     * <p>例如勾选了「龙湖店A组」「西派少城店A组」时，sys_role_dept 会同时存入半选的
     * 「龙湖店」「西派少城店」以及根「天街地产」；若展开根的子树就会变成全量。
     * 去重后只剩两个 A 组，展开即得到正确的两个组范围。
     */
    private List<Long> filterOutAncestors(List<Long> deptIds) {
        if (deptIds == null) {
            return List.of();
        }
        if (deptIds.size() <= 1) {
            return deptIds;
        }
        Map<Long, String> ancestorsMap = deptService.selectDeptAncestorsByIds(deptIds);
        return deptIds.stream()
            .filter(Objects::nonNull)
            .filter(id -> deptIds.stream().noneMatch(other ->
                other != null && !other.equals(id) && isAncestorOf(ancestorsMap.get(other), id)))
            .toList();
    }

    /**
     * 判断 candidateId 是否为 target 的祖先：即 candidateId 出现在 target 的 ancestors 链（逗号分隔）中。
     */
    private boolean isAncestorOf(String targetAncestors, Long candidateId) {
        if (targetAncestors == null || targetAncestors.isEmpty() || candidateId == null) {
            return false;
        }
        return ("," + targetAncestors + ",").contains("," + candidateId + ",");
    }
}
