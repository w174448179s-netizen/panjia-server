-- ============================================================
-- V210027 二次密码菜单可配置
-- 背景：工资查询、合同查询的二次密码门此前写死在页面内，新增敏感菜单必须改代码。
-- 方案：sys_menu 增加 second_pwd 标记，菜单管理里可配置；
--       后端 getRouters 将其透传到路由 meta.secondPwd，前端进入前统一校验二次密码。
-- 兼容：默认仅保留工资查询、合同查询开启，与改造前行为一致；其他菜单由管理员按需开启。
-- ============================================================

ALTER TABLE sys_menu ADD COLUMN IF NOT EXISTS second_pwd CHAR(1) DEFAULT 'N';

COMMENT ON COLUMN sys_menu.second_pwd IS '是否需要二次密码（Y是 N否）';

UPDATE sys_menu
SET second_pwd = 'Y', update_time = now()
WHERE component IN ('payroll/my/index', 'contract/my/index');
