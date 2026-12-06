-- ============================================================================
-- 经营报表菜单：一级目录「经营报表」+ 子菜单「部门收支表（增强）」「流动资金管理表」
-- 1) 新增经营报表目录；原「部门收支」目录下的部门收支表保持不变
-- 2) 新增增强版部门收支表（权限 ledger:dept:list / ledger:dept:export）
-- 3) 新增流动资金管理表（权限 ledger:report:wc）
-- 4) 授权角色：超管 / 财务 / 总监（0001 / 0010 / 0012）
-- ID 段：目录 1761400000000002590；增强部门收支 1761400000000002592；流动资金 1761400000000002591
-- ============================================================================

BEGIN;

INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, query_param, is_frame,
                      is_cache, menu_type, visible, status, perms, icon, active_menu, ext, create_dept,
                      create_by, create_time, update_by, update_time, remark)
SELECT 1761400000000002590, '经营报表', 0, 51, 'report', NULL, NULL, 'N', 'Y', 'M', '0', '0',
       NULL, 'chart', '', '', 1761000000000000100, '1761100000000000001', NOW(), NULL, NULL,
       '经营报表目录（部门收支表（增强） / 流动资金管理表 / 业务分析看板）'
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id = 1761400000000002590);

-- 原「部门收支表」继续保留在「部门收支」目录下
UPDATE sys_menu
SET parent_id = 1761400000000002400,
    order_num = 1,
    update_time = NOW()
WHERE menu_id = 1761400000000002401;

-- 增强版部门收支表放到经营报表目录下
INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, query_param, is_frame,
                      is_cache, menu_type, visible, status, perms, icon, active_menu, ext, create_dept,
                      create_by, create_time, update_by, update_time, remark)
SELECT 1761400000000002592, '部门收支表（增强）', 1761400000000002590, 1, 'dept-report',
       'ledger/deptReport/index', NULL, 'N', 'Y', 'C', '0', '0', 'ledger:dept:list', 'chart', '', '',
       1761000000000000100, '1761100000000000001', NOW(), NULL, NULL,
       '部门收支表增强版（KPI / 收支矩阵 / 门店对比 / 月度趋势）'
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id = 1761400000000002592);

INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, query_param, is_frame,
                      is_cache, menu_type, visible, status, perms, icon, active_menu, ext, create_dept,
                      create_by, create_time, update_by, update_time, remark)
SELECT 1761400000000002591, '流动资金管理表', 1761400000000002590, 2, 'working-capital',
       'ledger/workingCapital/index', NULL, 'N', 'Y', 'C', '0', '0', 'ledger:report:wc', 'money', '', '',
       1761000000000000100, '1761100000000000001', NOW(), NULL, NULL,
       '流动资金管理表（对公 / 建行 / 理房通账户余额与每日进出账）'
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id = 1761400000000002591);

-- 角色授权：超管 / 财务 / 总监
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT r.role_id, m.menu_id
FROM (VALUES (1761300000000000001::BIGINT),
             (1761300000000000010::BIGINT),
             (1761300000000000012::BIGINT)) AS r(role_id)
CROSS JOIN (VALUES (1761400000000002590::BIGINT),
                   (1761400000000002592::BIGINT),
                   (1761400000000002591::BIGINT)) AS m(menu_id)
WHERE NOT EXISTS (
    SELECT 1 FROM sys_role_menu rm WHERE rm.role_id = r.role_id AND rm.menu_id = m.menu_id
);

COMMIT;
