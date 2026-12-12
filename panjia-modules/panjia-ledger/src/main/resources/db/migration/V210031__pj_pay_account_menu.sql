-- ============================================================================
-- 付款账户配置菜单：维护总监审核报销时可选的付款账户
-- 说明：V210028 已被基础模块的工资明细导出权限迁移占用，故本迁移顺延为 V210031。
-- ID 段：菜单 1761400000000002564；按钮 2565~2567
-- ============================================================================

BEGIN;

INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, query_param, is_frame,
                      is_cache, menu_type, visible, status, perms, icon, active_menu, ext, create_dept,
                      create_by, create_time, update_by, update_time, remark)
SELECT 1761400000000002564, '付款账户配置', 1761400000000002400, 9, 'pay-account', 'ledger/payaccount/index',
       NULL, 'N', 'Y', 'C', '0', '0', 'ledger:payaccount:list', '#', '', '', 1761000000000000100,
       '1761100000000000001', NOW(), NULL, NULL, '报销审核可选的付款账户维护'
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id = 1761400000000002564);

INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, query_param, is_frame,
                      is_cache, menu_type, visible, status, perms, icon, active_menu, ext, create_dept,
                      create_by, create_time, update_by, update_time, remark)
SELECT 1761400000000002565, '新增账户', 1761400000000002564, 1, '', NULL, NULL, 'N', 'Y', 'F', '0', '0',
       'ledger:payaccount:add', '#', '', '', 1761000000000000100,
       '1761100000000000001', NOW(), NULL, NULL, NULL
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id = 1761400000000002565);

INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, query_param, is_frame,
                      is_cache, menu_type, visible, status, perms, icon, active_menu, ext, create_dept,
                      create_by, create_time, update_by, update_time, remark)
SELECT 1761400000000002566, '编辑账户', 1761400000000002564, 2, '', NULL, NULL, 'N', 'Y', 'F', '0', '0',
       'ledger:payaccount:edit', '#', '', '', 1761000000000000100,
       '1761100000000000001', NOW(), NULL, NULL, NULL
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id = 1761400000000002566);

INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, query_param, is_frame,
                      is_cache, menu_type, visible, status, perms, icon, active_menu, ext, create_dept,
                      create_by, create_time, update_by, update_time, remark)
SELECT 1761400000000002567, '删除账户', 1761400000000002564, 3, '', NULL, NULL, 'N', 'Y', 'F', '0', '0',
       'ledger:payaccount:remove', '#', '', '', 1761000000000000100,
       '1761100000000000001', NOW(), NULL, NULL, NULL
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id = 1761400000000002567);

-- 角色授权：超管 / 财务
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT r.role_id, 1761400000000002564
FROM (VALUES (1761300000000000001::BIGINT), (1761300000000000012::BIGINT)) AS r(role_id)
WHERE NOT EXISTS (
    SELECT 1 FROM sys_role_menu rm WHERE rm.role_id = r.role_id AND rm.menu_id = 1761400000000002564
);

COMMIT;
