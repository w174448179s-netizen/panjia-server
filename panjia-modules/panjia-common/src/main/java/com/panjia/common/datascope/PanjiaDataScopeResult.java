package com.panjia.common.datascope;

import lombok.Getter;

import java.util.List;
import java.util.Set;

/**
 * 当前登录用户的数据权限解析结果（按角色 sys_role.data_scope 计算）。
 *
 * <ul>
 *   <li>{@code unrestricted=true}：全部数据权限，不做部门过滤；</li>
 *   <li>{@code selfOnly=true}：仅本人数据权限，列表应按 employeeId 过滤；</li>
 *   <li>{@code roots}：数据权限的部门根节点（自定权限勾选的部门 / 本人部门）；</li>
 *   <li>{@code deptIds}：允许访问的部门 ID 集合（按根节点展开，可能是多个门店的并集）。</li>
 * </ul>
 */
@Getter
public class PanjiaDataScopeResult {

    /** 是否全部数据权限（超管/角色 data_scope=1） */
    private final boolean unrestricted;

    /** 是否仅本人数据权限（角色 data_scope=5，且没有任何部门范围角色） */
    private final boolean selfOnly;

    /** 数据权限部门根节点（用于前端裁剪部门树、以及单根场景的子树过滤） */
    private final Set<Long> roots;

    /** 允许访问的部门 ID 集合（已按根节点展开到下级） */
    private final Set<Long> deptIds;

    public PanjiaDataScopeResult(boolean unrestricted, boolean selfOnly, Set<Long> roots, Set<Long> deptIds) {
        this.unrestricted = unrestricted;
        this.selfOnly = selfOnly;
        this.roots = roots == null ? Set.of() : Set.copyOf(roots);
        this.deptIds = deptIds == null ? Set.of() : Set.copyOf(deptIds);
    }

    /** 全部数据权限 */
    public static PanjiaDataScopeResult unrestricted() {
        return new PanjiaDataScopeResult(true, false, Set.of(), Set.of());
    }

    /** 允许的部门 ID 列表（不限制时返回 null，便于列表直接判空跳过过滤） */
    public List<Long> allowedDeptIdList() {
        return unrestricted ? null : List.copyOf(deptIds);
    }

    /** 数据权限根节点列表 */
    public List<Long> rootList() {
        return List.copyOf(roots);
    }
}
