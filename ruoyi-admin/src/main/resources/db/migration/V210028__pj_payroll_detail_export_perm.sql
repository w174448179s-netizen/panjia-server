-- 工资明细（1761400000000002302）新增「导出当前视图」按钮权限节点
-- 前端 views/payroll/detail/index.vue 的导出按钮据此显隐；导出为纯前端 Excel，无对应后端接口。
-- 授权范围：跟随「工资明细」菜单已有角色授权，避免新增权限后原可见用户按钮消失。
INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, query_param, is_frame, is_cache, menu_type, visible, status, perms, icon, active_menu, ext, create_dept, create_by, create_time, update_by, update_time, remark)
SELECT 1761400000000003011, '导出当前视图', 1761400000000002302, 1, NULL, NULL, NULL, 'N', 'Y', 'F', '0', '0', 'payroll:detail:export', '#', '', '', 1761000000000000100, 1761100000000000001, now(), NULL, NULL, '工资明细-导出当前视图 Excel'
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE menu_id = 1761400000000003011)
  AND NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms = 'payroll:detail:export');

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT rm.role_id, 1761400000000003011
FROM sys_role_menu rm
WHERE rm.menu_id = 1761400000000002302
  AND NOT EXISTS (
      SELECT 1 FROM sys_role_menu x WHERE x.role_id = rm.role_id AND x.menu_id = 1761400000000003011
  );
