-- ============================================================================
-- 经营报表菜单：新增「业务分析看板」（各店单量 / 业务类型 / 业绩 / 人均业绩）
-- 权限：ledger:report:biz；授权角色：超管 / 财务 / 总监（0001 / 0010 / 0012）
-- ============================================================================

BEGIN;

INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, query_param, is_frame,
                      is_cache, menu_type, visible, status, perms, icon, active_menu, ext, create_dept,
                      create_by, create_time, update_by, update_time, remark)
SELECT 1761400000000002593, '业务分析看板', 1761400000000002590, 3, 'business',
       'ledger/business/index', NULL, 'N', 'Y', 'C', '0', '0', 'ledger:report:biz', 'chart', '', '',
       1761000000000000100, '1761100000000000001', NOW(), NULL, NULL,
       '业务分析看板（各店单量 / 业务类型 / 业绩 / 人均业绩 / 经营分析）'
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id = 1761400000000002593);

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT 1761300000000000001, 1761400000000002593
WHERE NOT EXISTS (
    SELECT 1 FROM sys_role_menu WHERE role_id = 1761300000000000001 AND menu_id = 1761400000000002593
);

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT 1761300000000000010, 1761400000000002593
WHERE NOT EXISTS (
    SELECT 1 FROM sys_role_menu WHERE role_id = 1761300000000000010 AND menu_id = 1761400000000002593
);

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT 1761300000000000012, 1761400000000002593
WHERE NOT EXISTS (
    SELECT 1 FROM sys_role_menu WHERE role_id = 1761300000000000012 AND menu_id = 1761400000000002593
);

COMMIT;
