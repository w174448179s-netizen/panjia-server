-- ============================================================
-- V210017 按钮级菜单补全
-- 背景：部分前端按钮未在 sys_menu 中登记为 F(按钮) 类型，
--       导致角色权限分配时看不到对应按钮，无法单独授权。
-- 内容：
--   1) 部门收支录入：导入 / 导出 / 下载模板
--   2) 部门收支表：导出报表
--   3) 员工档案：导出员工
--   4) 考勤管理：提交审批
--   5) 积分管理：修改积分 / 提交审批
--   6) 算薪批次：导入个税 / 导出工资明细
--   7) 按父菜单授权给已有角色，避免升级后现有角色权限回退
-- ============================================================

INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, query_param, is_frame, is_cache, menu_type, visible, status, perms, icon, active_menu, ext, create_dept, create_by, create_time, update_by, update_time, remark)
VALUES
-- 部门收支录入
(1761400000000003001, '导入录入', 1761400000000002403, 4, '', '', NULL, 'N', 'Y', 'F', '0', '0', 'ledger:entry:import',   '#', '', '', 1761000000000000100, 1761100000000000001, now(), NULL, NULL, '部门收支录入-导入 Excel'),
(1761400000000003002, '导出录入', 1761400000000002403, 5, '', '', NULL, 'N', 'Y', 'F', '0', '0', 'ledger:entry:export',   '#', '', '', 1761000000000000100, 1761100000000000001, now(), NULL, NULL, '部门收支录入-导出 Excel'),
(1761400000000003003, '下载模板', 1761400000000002403, 6, '', '', NULL, 'N', 'Y', 'F', '0', '0', 'ledger:entry:template', '#', '', '', 1761000000000000100, 1761100000000000001, now(), NULL, NULL, '部门收支录入-下载导入模板'),
-- 部门收支表
(1761400000000003004, '导出报表', 1761400000000002401, 1, '', '', NULL, 'N', 'Y', 'F', '0', '0', 'ledger:dept:export',    '#', '', '', 1761000000000000100, 1761100000000000001, now(), NULL, NULL, '部门收支表-导出 Excel'),
-- 员工档案
(1761400000000003005, '导出员工', 1761400000000002001, 5, '', '', NULL, 'N', 'Y', 'F', '0', '0', 'people:employee:export', '#', '', '', 1761000000000000100, 1761100000000000001, now(), NULL, NULL, '员工档案-导出 Excel'),
-- 考勤管理
(1761400000000003006, '提交审批', 1761400000000002010, 1, '', '', NULL, 'N', 'Y', 'F', '0', '0', 'people:attendance:submit', '#', '', '', 1761000000000000100, 1761100000000000001, now(), NULL, NULL, '考勤管理-提交月度审批'),
-- 积分管理
(1761400000000003007, '修改积分', 1761400000000002020, 1, '', '', NULL, 'N', 'Y', 'F', '0', '0', 'people:score:edit',     '#', '', '', 1761000000000000100, 1761100000000000001, now(), NULL, NULL, '积分管理-修改原始积分'),
(1761400000000003008, '提交审批', 1761400000000002020, 2, '', '', NULL, 'N', 'Y', 'F', '0', '0', 'people:score:submit',   '#', '', '', 1761000000000000100, 1761100000000000001, now(), NULL, NULL, '积分管理-提交月度审批'),
-- 算薪批次
(1761400000000003009, '导入个税', 1761400000000002301, 6, '', '', NULL, 'N', 'Y', 'F', '0', '0', 'payroll:batch:taximport', '#', '', '', 1761000000000000100, 1761100000000000001, now(), NULL, NULL, '算薪批次-导入个税 Excel'),
(1761400000000003010, '导出工资明细', 1761400000000002301, 7, '', '', NULL, 'N', 'Y', 'F', '0', '0', 'payroll:batch:export', '#', '', '', 1761000000000000100, 1761100000000000001, now(), NULL, NULL, '算薪批次-导出工资明细 Excel')
ON CONFLICT (menu_id) DO NOTHING;

-- 按父菜单授权：凡是已拥有父页面权限的角色，自动获得新增按钮权限，避免升级后权限回退
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT rm.role_id, m.menu_id
FROM sys_role_menu rm
JOIN sys_menu m ON m.menu_id IN (1761400000000003001, 1761400000000003002, 1761400000000003003)
WHERE rm.menu_id = 1761400000000002403
ON CONFLICT (role_id, menu_id) DO NOTHING;

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT rm.role_id, 1761400000000003004
FROM sys_role_menu rm
WHERE rm.menu_id = 1761400000000002401
ON CONFLICT (role_id, menu_id) DO NOTHING;

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT rm.role_id, 1761400000000003005
FROM sys_role_menu rm
WHERE rm.menu_id = 1761400000000002001
ON CONFLICT (role_id, menu_id) DO NOTHING;

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT rm.role_id, 1761400000000003006
FROM sys_role_menu rm
WHERE rm.menu_id = 1761400000000002010
ON CONFLICT (role_id, menu_id) DO NOTHING;

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT rm.role_id, m.menu_id
FROM sys_role_menu rm
JOIN sys_menu m ON m.menu_id IN (1761400000000003007, 1761400000000003008)
WHERE rm.menu_id = 1761400000000002020
ON CONFLICT (role_id, menu_id) DO NOTHING;

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT rm.role_id, m.menu_id
FROM sys_role_menu rm
JOIN sys_menu m ON m.menu_id IN (1761400000000003009, 1761400000000003010)
WHERE rm.menu_id = 1761400000000002301
ON CONFLICT (role_id, menu_id) DO NOTHING;

-- 校验：10 个按钮菜单均已落库
DO $$
DECLARE v_count INT;
BEGIN
    SELECT count(*) INTO v_count
    FROM sys_menu
    WHERE menu_id BETWEEN 1761400000000003001 AND 1761400000000003010
      AND menu_type = 'F';
    IF v_count <> 10 THEN
        RAISE EXCEPTION 'V210017 按钮菜单补全失败，期望 10 条，实际 % 条', v_count;
    END IF;
END $$;
