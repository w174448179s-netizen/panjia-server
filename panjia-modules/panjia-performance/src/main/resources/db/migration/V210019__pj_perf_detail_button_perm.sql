-- 新签明细(2610) / 实收明细(2640) 操作按钮权限节点补挂
-- 复用既有权限码（后端接口即使用这些码，避免新增权限域）：
--   调整 / 冲正 → perf:adjust:add（PerformanceAdjustController.add、ReceivedAdjustController.create）
--   退单        → perf:refund:add（PerfRefundController.add）
-- 目的：让「调整 / 冲正 / 退单」在角色配置的明细页节点下可见可勾选，前端按钮据此显隐。
INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, query_param, is_frame, is_cache, menu_type, visible, status, perms, icon, active_menu, ext, create_dept, create_by, create_time, update_by, update_time, remark)
VALUES (1761400000000002680, '业绩调整/冲正', 1761400000000002610, 10, NULL, NULL, NULL, 'N', 'Y', 'F', '0', '0', 'perf:adjust:add', '#', '', '', 1761000000000000100, 1761100000000000001, now(), NULL, NULL, '新签明细-调整/冲正入口（复用 perf:adjust:add）');

INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, query_param, is_frame, is_cache, menu_type, visible, status, perms, icon, active_menu, ext, create_dept, create_by, create_time, update_by, update_time, remark)
VALUES (1761400000000002681, '业绩退单', 1761400000000002610, 11, NULL, NULL, NULL, 'N', 'Y', 'F', '0', '0', 'perf:refund:add', '#', '', '', 1761000000000000100, 1761100000000000001, now(), NULL, NULL, '新签明细-退单入口（复用 perf:refund:add）');

INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, query_param, is_frame, is_cache, menu_type, visible, status, perms, icon, active_menu, ext, create_dept, create_by, create_time, update_by, update_time, remark)
VALUES (1761400000000002682, '实收调整', 1761400000000002640, 20, NULL, NULL, NULL, 'N', 'Y', 'F', '0', '0', 'perf:adjust:add', '#', '', '', 1761000000000000100, 1761100000000000001, now(), NULL, NULL, '实收明细-调整入口（复用 perf:adjust:add）');
