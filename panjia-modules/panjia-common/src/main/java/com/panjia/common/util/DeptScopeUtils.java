package com.panjia.common.util;

import com.panjia.common.datascope.PanjiaDataScopeResult;
import com.panjia.common.datascope.PanjiaDataScopeService;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.exception.ServiceException;
import org.dromara.common.core.utils.SpringUtils;

import java.util.List;
import java.util.function.LongFunction;

/**
 * 部门数据权限工具：统一按 RuoYi 角色数据权限（sys_role.data_scope）计算，不再写死本部门。
 *
 * <p>具体范围由 {@link PanjiaDataScopeService} 解析：
 * <ul>
 *   <li>1 全部数据权限 → 不限制；</li>
 *   <li>2 自定数据权限 → 角色勾选的部门及其下级；</li>
 *   <li>3 本部门数据权限 → 仅本人部门；</li>
 *   <li>4 本部门及以下数据权限 → 本人部门及下级；</li>
 *   <li>5 仅本人数据权限 → 无部门范围（由各业务按 employeeId 过滤）；</li>
 *   <li>6 部门及以下或本人数据权限 → 本人部门及下级 + 本人。</li>
 * </ul>
 *
 * <p>单根范围可直接落到单 deptId 的子树过滤；多根（如自定义勾选两个门店）时，
 * 未指定门店会提示选择具体门店，避免把多个门店数据误合并或越权放开。
 * 后续列表接口迁移为集合过滤后，可进一步支持多门店「全部」聚合。
 */
@Slf4j
public final class DeptScopeUtils {

    private DeptScopeUtils() {
    }

    /**
     * 解析列表查询实际生效的部门 ID 集合（用于 dept_id IN 过滤，支持多门店合并查询）。
     *
     * @param requestedDeptId 调用方传入的 deptId（可空）
     * @param subtreeResolver 部门子树解析函数
     * @param bizLabel        业务标签，用于报错文案
     * @return null=不限制；否则为需要过滤的部门 ID 集合
     *         （指定部门=该部门子树；未指定=角色允许的全部部门并集）
     */
    public static List<Long> resolveQueryDeptIds(Long requestedDeptId,
                                                 LongFunction<List<Long>> subtreeResolver,
                                                 String bizLabel) {
        PanjiaDataScopeResult scope = resolve();
        if (scope == null || scope.isUnrestricted()) {
            return requestedDeptId == null ? null : subtreeResolver.apply(requestedDeptId);
        }
        if (scope.isSelfOnly()) {
            throw new ServiceException("当前账号仅有本人数据权限，无法查看" + bizLabel + "数据");
        }
        if (requestedDeptId != null) {
            if (!scope.getDeptIds().contains(requestedDeptId)) {
                throw new ServiceException("仅能查看角色数据权限范围内的" + bizLabel + "数据");
            }
            return subtreeResolver.apply(requestedDeptId);
        }
        return scope.allowedDeptIdList();
    }

    /**
     * 返回当前登录用户允许访问的部门集合，用于行级数据校验（如钻取明细逐行比对 deptId）。
     *
     * @param subtreeResolver 部门子树解析函数（保留参数以兼容既有调用）
     * @return 允许的 deptId 列表；不限制时返回 null；仅本人权限返回空列表
     */
    public static List<Long> selfDeptSubtree(LongFunction<List<Long>> subtreeResolver) {
        try {
            PanjiaDataScopeResult scope = resolve();
            if (scope == null || scope.isUnrestricted()) {
                return null;
            }
            return scope.allowedDeptIdList();
        } catch (Exception e) {
            log.warn("解析登录用户部门数据权限失败，默认不限制", e);
            return null;
        }
    }

    /**
     * 行级校验：指定部门是否在当前用户数据权限范围内。
     */
    public static void assertDeptAllowed(Long deptId, String bizLabel) {
        List<Long> allowed = selfDeptSubtree(null);
        if (allowed != null && (deptId == null || !allowed.contains(deptId))) {
            throw new ServiceException("无权访问该" + bizLabel + "数据");
        }
    }

    private static PanjiaDataScopeResult resolve() {
        return SpringUtils.getBean(PanjiaDataScopeService.class).resolve();
    }
}
