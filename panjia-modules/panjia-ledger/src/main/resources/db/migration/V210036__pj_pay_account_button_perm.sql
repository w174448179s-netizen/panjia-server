-- ============================================================================
-- 补齐「付款账户配置」按钮权限授权。
-- V210031 只授权了菜单本身，导致财务角色虽能进入页面，但新增/编辑/删除按钮无权限。
-- 说明：V210033 已被绩效工资备注迁移占用，故本迁移顺延为 V210036。
-- ============================================================================

BEGIN;

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT r.role_id, m.menu_id
FROM (VALUES (1761300000000000001::BIGINT), (1761300000000000012::BIGINT)) AS r(role_id)
CROSS JOIN (VALUES (1761400000000002565::BIGINT),
                   (1761400000000002566::BIGINT),
                   (1761400000000002567::BIGINT)) AS m(menu_id)
WHERE NOT EXISTS (
    SELECT 1 FROM sys_role_menu rm WHERE rm.role_id = r.role_id AND rm.menu_id = m.menu_id
);

COMMIT;
