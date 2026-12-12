-- 门店配置从薪酬规则页签拆分为「薪酬计算」下的独立同级菜单。
BEGIN;

INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, query_param,
                      is_frame, is_cache, menu_type, visible, status, perms, icon, active_menu,
                      ext, create_dept, create_by, create_time, update_by, update_time, remark)
VALUES
(1761400000000002329, '门店配置', 1761400000000002300, 10, 'store', 'payroll/store/index', NULL,
 'N', 'Y', 'C', '0', '0', 'payroll:rule:list', 'edit', '', '',
 1761000000000000100, 1761100000000000001, now(), NULL, NULL, '门店配置（社保基数、商业保险、宿舍费及历史版本）')
ON CONFLICT (menu_id) DO NOTHING;

-- 菜单授权：管理员 + 总监。
INSERT INTO sys_role_menu (role_id, menu_id) VALUES
(1761300000000000001, 1761400000000002329),  -- 管理员
(1761300000000000010, 1761400000000002329)   -- 总监
ON CONFLICT (role_id, menu_id) DO NOTHING;

COMMIT;
